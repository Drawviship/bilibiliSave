# AGENTS.md

给接手这个仓库的 agent 的交接文档。这里只写**看代码看不出来、但会浪费你半天时间**的东西。

## 项目是什么

Android 单端 B 站第三方客户端，核心特色是**推荐流驱动的自动预缓存**：下载队列变少时，后台按剩余
存储预算把新的推荐视频（DASH 视频流 + 音频流 + 弹幕 + 简介 + 首页评论 + UP 头像 + 楼中楼）整条落盘，
点开秒开、断网可看。

## 硬约束

- **以 GPL-3.0 开源、本地构建、不上架应用商店**。不要引入番剧解锁、批量搬运、验证码自动识别、
  `buvid_fp` 伪造、gaia 挑战破解。`bili_ticket` / `buvid3` / `_uuid` / 头部一致性属于"像正常客户端"，
  可以做；再往下就是绕过风控，不做。这类改动即使以 PR 形式提交也一律拒收。
- 遇到 `-352` / `-412` 就明确报错，不要重试风暴。
- 用户数据（cookie）只存 SharedPreferences，不上传任何地方，也不要写进日志或崩溃上报。

## 构建与验证

```powershell
.\gradlew.bat :app:assembleDebug
adb install -r app\build\outputs\apk\debug\app-debug.apk
```

- `compileSdk = 37` + `compileSdkMinor = 2`，需要 `platforms;android-37.2`。`sdkmanager` 的分号参数会被
  PowerShell 拆开，必须用 `--package_file`。
- `gradle.properties` 里有 `android.builtInKotlin=false` / `android.newDsl=false`，
  AGP 9 会警告过期，**不要"顺手升级"**，会直接把构建搞崩。
- **agent 的交付标准 = 构建通过 + `adb install -r` 成功，不做冒烟测试**：不启动 App、不
  `uiautomator dump`、不 `adb shell input` 点按验证，也不在 todo/汇报里安排"冒烟"步骤。
  验收由作者本人在真机上完成；只有用户明确要求时才做交互验证。
- 排障时可以按需读 `adb logcat` / `dumpsys`；`uiautomator dump` 拿 Compose 节点 bounds
  只在用户要求定位某个控件时用。

## 架构

```
core/model/   数据模型（FeedItem、PlayInfo、Danmaku、Comment、VideoDetail、History…）
core/net/     BiliConstants、BiliCrypto（WBI/appkey 签名）、WbiSigner、BiliCookieJar、
              BiliHttp、NetworkMonitor、ApiResponse
data/         BiliApi（所有 REST 调用）、AccountStore
media/cache/  VodCache（SimpleCache 单例）、Prefetch*、DanmakuStore、CommentStore、
              AvatarStore、WatchHistory、PlaybackGuard、CacheSettings
playback/     PlaybackSession（进程级 ExoPlayer）、PlaybackService（MediaSessionService + 通知）
di/           ServiceLocator（手工单例，没有 Koin）
ui/           feed / player / cache / download / history / login / space / settings /
              search / collection（收藏+稍后再看）/ components（共享卡片）
```

导航是 `ui/App.kt` 里一个手写的回退栈（`sealed interface Screen`），没有用 navigation-compose。

## 缓存设计（改动前必读）

1. **缓存 key 稳定，URL 不持久化**：`v_{videoKey}_{cid}_{qualityId}` / `a_..._audioId`。
   `playurl` 的 `baseUrl` 带签名约 120 分钟过期，存 URL 会让缓存永远 miss。
2. **identity 统一用 `videoKey`**：`bvid ?: "av$aid"`。App 源没有 bvid，只有 aid。
3. **完整缓存优先**：`VodCache.isFullyCached(meta)` 为真时**根本不发 playurl**，
   直接把 `CachedMeta` 拼成 MediaSource。这是"离线打开要等几秒"的修复点。
4. **配额运行时可调**：`AdaptiveEvictor` 每次决策都读 `VodCache.maxBytesLimit`，
   `VodCache.updateQuota()` 立即生效，不需要重启（旧实现在 `SimpleCache` 构造时固定）。
5. **只有预取写缓存**：播放用 `CacheDataSource` 但不挂 `CacheDataSink`。每一条
   `CachedMeta` 都是"两条轨道整条下载完成"之后才写的，所以缓存页里没有不可播放的条目。
   `VodCache.isFullyCached` 同时是缓存页列表的过滤条件与 `reconcile()` 的清理判据——只剩
   单条轨道的半成品会被连元数据一起删掉。下载中/排队中的视频只出现在独立的「下载」页
   （`ui/download/DownloadScreen`，缓存页顶部入口压栈 `Screen.Downloads` 进入），**不要再往
   缓存页列表里塞队列行**，否则页面会宣称一些离线打不开的条目。
   想恢复"边播边缓存"必须先解决它产生的无主字节问题。
6. **下载中的 key 必须保护**：`PrefetchEngine.prefetchOne` 在下载视频/音频前
   `VodCache.protectKey(videoKey)`，写完 meta 后 `releaseKeys`。否则 `reconcile()`/淘汰
   会把正在写的 key 当成无引用数据删掉，视频永远下载不完。
7. **自洽性靠对账**：`VodCache.reconcile()` 删不完整（缺任一轨道）的 meta（连带弹幕/评论
   sidecar）与无引用 key，启动/Worker/缓存页定时跑；索引 `loadFailed` 时直接跳过，避免把整个
   缓存清空。
   **索引丢失绝不能等于"什么都没缓存"**（0.7.9 修，此前会删光整个离线库）：`quarantine()` 把坏
   索引改名后会写一个空索引，而空索引下一次启动看起来完全正常。所以判断依据是
   `CachedMetaStore.indexIncomplete`——它由**持久化标记** `files/cached_meta.lost` 承载，跨进程
   有效；`reconcile()` 见到它就跳过无引用 key 的清理。只有缓存页「清理」按钮
   （`purgeOrphans()` → `allowOrphanSweep()`）能放行。删字节是唯一不可逆的操作，留孤儿字节是可
   逆的：缓存 key 稳定，重新预取会复用已有字节。
   索引写入必须 `tmp` + `fd.sync()` + rename，**rename 失败就保留旧索引**——不要退回
   `target.writeText(raw)`，那会同时毁掉新旧两份。
8. **索引是 JSON 原子写**：`files/cached_meta.json`（tmp + rename），旧的 SharedPreferences
   key 首次启动迁移后删除；写坏了改名 `cached_meta.corrupt.json` 隔离。
9. **评论缓存有独立配额**（`commentCacheMb`），和视频配额分开——两者价值密度差两个数量级。
10. **评论/弹幕缓存是"完整"语义**：楼中楼按页缓存（每次预取 6 个请求预算，后台每次补
    10 个），弹幕最多 20 段（2 小时）。播放页 `readAllReplies` 读全部已缓存页，
    弹幕上限两边（`PrefetchEngine.MAX_SEGMENTS` 与 `PlayerScreen.MAX_DANMAKU_SEGMENTS`）要一起改。
    **页大小只允许是 20**（`CommentStore.PAGE_SIZE`）：服务端默认 10，两边不一致时预取的 p1 会是
    半页，而"文件存在即已缓存"的判据会让第 11–20 条永久缺失。判断是否已缓存一律用
    `CommentStore.hasFullReplies(...)`（按 `min(count, 20)` 比对条数），不要再用 `hasReplies`。
    **预算没补完的楼进 `ThreadHintStore`**（评论第 2 页起出现的楼、用户点开过的楼），由
    `backfillComments` 每轮取最旧 4 条、各补 2 页，补完才移除；遇到 `-352`/断网立刻结束本轮，
    不要 `runCatching{}.getOrNull()` 后接着烧预算。
11. **首页不喂缓存队列**：`ServiceLocator.observeFeedPage()` 只刷新保留时钟并确保 Worker 在跑，
    不往队列里塞视频；缓存的**内容**永远由 `PrefetchWorker.refill()` 从 `feedSource` 的第 3 页
    起自己翻（`REFILL_START_PAGE = 3`，包到 20 页），所以缓存里不会出现首页那几屏。
    **补货由下载队列低水位驱动**（队列 ≤ 2 条时才补，一次最多 4 条），数量取
    `min(设置条数, PrefetchBudget 剩余容量, 本轮还能处理的条数)`；剩余配额（`quota − 一条平均视频 − 已用`）
    除以已缓存视频的平均大小，装不下一条就停。不要再回到"刷新时排队"或"队列空了就塞满一页"。
    回到推荐页也不刷新列表（只 `ensureCacheFiller()` 让 Worker 活着），否则列表和滚动位置会被重置。
12. **下载是多线程分段 + 双轨并行**：`media/cache/TrackDownloader` 先 `probe`（`Range: bytes=0-0`
    看是否 206 与 `Content-Range` 总长），支持 Range 时把视频轨按 4MB 切成互不重叠的段，
    每段一个 `CacheDataSource` + `DataSpec(position, length)` 并发读（`Semaphore` 限流，
    **每次 `download()` 调用内新建**，不是全局共享的），音频轨同时用单流下载。**不要手写
    `SimpleCache.startFile/commitFile`**：
    `CacheDataSource`/`CacheDataSink` 已经把每段写成独立 span、补洞、commit 和释放 hole 都做完了。
    服务器无视 Range 返回 200 时必须降级单线程（`probe.supportsRange == false`），否则 200 的
    响应体会从段偏移写进缓存，整轨永久损坏。已缓存段用 `cache.getCachedBytes(key, start, len)`
    跳过（断点续传）。`DownloadMeter.onBytes` 由 `OkHttpDataSource` 的 `TransferListener`
    上报，只统计真实网络字节。推荐页右上角、缓存页顶部下载入口和下载页头部的"↓ X MB/s"都来自
    `DownloadMeter`（2.5 秒滑窗，静默 2.5 秒归零）；评论/弹幕阶段速度显示 0 但"正在缓存"仍在。
    `DownloadMeter.setTotal/setDone/progress` 提供本次下载进度（下载页进度条）。
    播放让路由 `TrackDownloader.YieldToPlayback` 承担：每 512KB 检查 `PlaybackGuard.isActive`，
    `PrefetchEngine` 捕获后返回 `Outcome.YIELDED`（任务重新入队、**不消耗尝试次数**、不降优先级，
    已写完的段保留）。**不要退回成 `Boolean`**：让路和真失败共用一个返回值时，`MAX_ATTEMPTS = 2`
    意味着边看边缓存时打开播放器两次，排队的视频就永久消失。
13. **收藏夹 / 稍后再看是第二类预取源（可开关，默认关）**：`CacheSettings.prefetchFavorites` /
    `prefetchToView` 打开后，`CollectionPrefetch` 在 Worker 补货时先于推荐流被尝试（每个源
    10 分钟最多一次），通过 `PrefetchQueue.submitExtra` 入队——它**不**重置队列、**不**改
    `queue_source`、允许 `cid = 0`（这两类列表不带 cid，由 `PrefetchEngine.prefetchOne` 用
    `view` 解析一次）。时长上限、条目上限、已缓存/已看完/已屏蔽这些过滤与推荐流共用，配额和
    `PrefetchBudget` 也共用。`CollectionPrefetch.watchedKeys` 同时是 `CacheRetention` 的保留保护：
    只要还在列表里就不累计 `missStreak`，也不会被"滑出推荐流"和条目上限规则删掉（配额压力下
    仍可能被淘汰）。收藏夹按轮转取各夹的一页，稍后再看取第 1 页；开关关闭时对应保护立即释放。
14. **评论图片只存 URL，字节不落盘**：`/x/v2/reply` 的 `content.pictures[]` 里只有 `img_src` 与
    宽高（`img_src` 常是 `http://`，必须过 `normalizeImageUrl`，否则 `usesCleartextTraffic=false`
    直接拒绝）。所以评论页码的缓存里只有引用，**预取不会下载图片**——`files/comments/` 存的是
    JSON，一个图片评论几百 KB，塞进评论配额会把整页文字挤掉。缩略图和看图都走 Coil 的磁盘缓存
    （默认开启），断网时只有看过的图片还在，缩略图会显示「图片未加载」。保存到相册走
    `media/ImageSaver`：API 29+ 用 MediaStore（无需权限），API 26–28 才需要
    `WRITE_EXTERNAL_STORAGE`（清单里已带 `maxSdkVersion=28`，由看图页在按下「保存」时申请）。
    保存的是**重新下载的原图**，不是 Coil 缓存里那张缩图。

## 踩过的坑（按踩坑代价排序）

### 1. `SimpleCache.isCached(key, 0, Long.MAX_VALUE)` 永远返回 false

它比较的是"已缓存字节数 >= 请求长度"，`Long.MAX_VALUE` 不可能满足。这个错误让
`isFullyCached` 恒为 false，离线播放每次都先等 playurl 超时才回退。
**正确写法**：`cache.getCachedBytes(key, 0, Long.MAX_VALUE) > 0`。

### 2. 系统网络回调在这类设备上完全不可信

实测（Mi 10 Pro / MIUI + VPN）：

- 飞行模式下 `registerDefaultNetworkCallback` **不派发 `onLost`**
- `NET_CAPABILITY_INTERNET` / `NET_CAPABILITY_VALIDATED` 在断网时**仍然为 true**

结论：**用请求成败驱动在线状态**（`BiliHttp.await()` 的 `onFailure` → `NetworkMonitor.reportFailure()`），
用**真实 HTTP 探测**确认恢复（每 2 秒一次，连续 2 次成功才算恢复），再叠一个前台 10 秒一次的心跳探测
（否则"停在已加载的列表上断网"永远检测不到）。所有判定都要**连续 N 次**才翻转，否则 UI 会闪。

### 3. `/x/web-interface/nav` 的 JSON 有两个坑

- `data.money` 是**浮点**（`1097.6`），声明成 `Long` 会让整个响应解析失败
- `level_info.next_exp` 对 Lv6 账号是**字符串 `"--"`**

这两个任一踩中，表现都是"登录成功了但页面显示未登录"——因为 `runCatching` 把解析异常吞了。
任何"看起来没反应"的接口，先把 body 打出来看字段类型。

### 4. Compose 布局的四个陷阱

- `LazyColumn(Modifier.weight(1f))` 写在 `if/else` 分支里时，父 `Column` 拿不到撑开的子项，
  列表会塌成内容高度，下面的按钮浮在半空。**weight 放在外层容器上**。
- 外层已有 `NavigationBar` 时，内层 `Scaffold` 的 `innerPadding.bottom` 会再避让一次系统手势条，
  底部多出一条空隙。用 `innerPadding.calculateTopPadding()`。
- `HorizontalPager` 和 tab 做双向同步时，不要两边都 `animateScrollToPage`——会互相打架，
  pager 卡在两页中间。**让 pager 当唯一事实来源**，tab 点击时才主动滚。
- 每帧读 `state` 做动画会把整个列表重组。把 `distanceFraction` / 相位这类东西放进
  `Modifier.graphicsLayer { }` 或 `DrawScope` 里读。

### 5. 弹幕渲染

- **轨道不能只用固定间隔**，长弹幕会追上短弹幕。防追尾条件：
  前一条需要 `T × 新弹幕宽度 / (屏宽 + 前一条宽度)` 的先跑时间。
- **每帧遍历全部弹幕会掉帧**（20 分钟视频上万条）。`prepared` 按 `progressMs` 有序 + 二分出时间窗口。
- 轨道全满时**丢弃**，不要叠着画。
- 字号 12sp（1080p 下约 33px）比较接近 B 站，再大会让轨道数不够用。

### 6. 预取会把自己限流致死

一次预取原本要发 view ×1 + 评论页 ×1 + 楼中楼 ×6 = 8 个请求，Worker 一轮 4 个视频 = 32 个，
B 站开始掐。表现：约 10% 的视频只有简介没有评论。
现在预取的楼中楼请求有**总预算**（`MAX_INITIAL_REPLY_REQUESTS = 6`），按"每楼先补第一页"轮转、
热门楼优先（`cacheThreads`），间隔 400ms；剩下的缺口由 `backfillComments` 每轮补
`MAX_REPLY_BACKFILL = 10` 个请求（先消费 `ThreadHintStore`，再兜底扫首页楼），跨轮次把热门楼补齐。
**加请求前先改预算，不要直接加循环次数。** 求预算时不要用 `sortedBy { count }` 升序——那会让
6 个请求全花在几个一条回复的小楼上，热门楼反而永远缺页。

### 7. 淘汰器不会清理 `CachedMetaStore`

淘汰只删字节、不删我们的索引，缓存页会出现 0 字节的"幽灵条目"，而 `cacheSpace` 仍报着几 GB。
实测因此堆积了 2.79 GB 不可回收数据。现在 `VodCache.reconcile()` 负责对账（旧名
`purgeOrphans`，缓存页按钮保留），启动、Worker、缓存页每 10s 都会跑一次。

### 8. WorkManager

- `ExistingWorkPolicy.APPEND_OR_REPLACE` 会继承上一次的退避时间（实测延迟 1 分 11 秒），
  排后台任务用 `REPLACE`。
- **`retry()` 只能因为"确实还有活"才返回**。旧实现只要磁盘没到配额目标就 `retry()`，队列空
  也一样，于是退避 30s→60s→…→15min 一路涨（`dumpsys jobscheduler` 里能看到
  `Minimum latency: +13m`）。而唯一任务在退避等待时，`KEEP` 让之后每一次 enqueue 都变成空操作，
  界面表现就是缓存页一列"等待下载"永远不动、下载速度也不出现。
  现在 `PrefetchWorker` 只在 `pending > 0` 时 `retry()`，App 启动用
  `PrefetchScheduler.ensureScheduled(force = true)`（`REPLACE`）把卡住的退避顶掉一次。
- **队列不能比一轮处理量还长**。Worker 一轮最多 8 条（墙钟 8 分钟），补货只在队列降到 2 条时
  发生、一次最多 4 条，且不超过"本轮还能处理的数量"；否则每轮结束都 `pending > 0` → `retry()`，
  退避又会涨回 15 分钟。能不能补由 `PrefetchBudget` 决定：`quota − 一条平均视频 − 已用` 除以已缓存视频的
  **平均大小**，装不下一条就停，作业保留到用户腾出空间。调度器也用同一个判断，不要再写死百分比。
- 播放时必须让路：`PlaybackGuard` 置位，Worker 在任务边界 `retry()` 退出。
  预取和播放抢同一条带宽 + 同一个 SimpleCache，不让路就是"前台一直缓冲中"。
- 后台补弹幕/评论必须在**下载循环之后**跑，并带 `deadlineMillis`；放在前面会让一个 20 分钟
  视频的 20 段弹幕把整轮 worker 时间吃光，表现同样是"队列不动"。

### 9. `playurl` 需要 cid，而空间接口不返回 cid

`/x/space/wbi/arc/search` 只给 aid/bvid。从 UP 空间点进视频会报"缺少 cid"，
要在 PlayerScreen 里用 `resolvedCid` 懒解析（`view` 接口的 `pages[0].cid`）。
同理 `CachedMeta.aid` 要持久化，否则离线时评论 tab 拿不到 aid。

### 10. 后台播放 / 分P

- ExoPlayer 是**进程级单例**（`playback/PlaybackSession`）。播放页只 `stop()`，**永远不要 `release()`**
  ——`PlaybackService` 的 `MediaSession` 包的是同一个实例，通知栏和屏幕控制的是同一条流。
- Service 用 `startService` 启动，不要 `startForegroundService`：`MediaSessionService` 在播放开始时
  自己转前台；`startForegroundService` 若撞上"还没开始播"的空闲 player，会触发 5 秒前台超时崩溃。
  播放开始时由 `Player.Listener.onIsPlayingChanged(true)` 启动，`onPlaybackStateChanged(IDLE)` 时
  `stopSelf()`，否则通知会在播放结束后赖着不走。
- `CachedMetaStore` 每条视频只有**一行**。分P 切换必须 `get(videoKey)?.takeIf { it.cid == cid }`，
  否则会拿另一个分P 的缓存字节去播（k 歌/教程类多P 视频必现）。
- 后台播放元数据（通知标题/UP/封面）通过 `VodCache.buildMediaSource(..., metadata = ...)` 传进
  `MediaItem`；不传的话通知是一行空白。

### 11. 点赞有两套完全不同的参数语义

- 视频：`/x/web-interface/archive/like` 的 `like` 是 **1 = 赞，2 = 取消**，发 `0` 直接 `-400`
  （`BiliApi.likeVideo` 的注释里记着这个坑）。
- 评论：`/x/v2/reply/action` 的 `action` 是 **1 = 赞，0 = 取消**。

两者不要抽成一个共用 helper，也不要"取反传 boolean"去猜服务端要哪个值。另外每条评论的
"我赞过没有"来自 reply 对象的 `action` **位标志**（bit0；`like` 只是总数），所以判断一律用
`Comment.isLiked`。点赞状态必须存在 `PlayerScreen` 的 `comments` / `threadReplies` 列表里，**不要**
放在评论行内 `remember`：行是 LazyColumn item，滑出屏幕就被回收——这正是当年视频点赞"点得亮、
取消不掉"的根因。点赞动画由行内的 `burstToken` 驱动（只有被接受的点击才 +1），别改成"状态变成
已赞就播"，否则每次从服务端刷新列表都会重放一次。

## 未完成的方向

- 评论**发送**（需要 csrf + WBI + 可能的验证码）
- **动态（关注时间线）**：0.7.0 明确不做——`/x/polymer/web-dynamic/v1/feed/all` 卡片类型多、
  风控最重，收益已被「关注列表 + 空间页」覆盖
- 画中画、投屏、连播（自动下一P）
- 竖屏 Story 流
