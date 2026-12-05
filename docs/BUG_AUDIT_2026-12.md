# bilibiliSave 全量缺陷审查报告

- 审查基线：`2ec3031`（2026-12-04，versionName `0.2.0`）
- 审查范围：`app/src/main/java/app/bilibilisave/` 全部 Kotlin 源码（约 10k 行，74 个文件）、
  `app/build.gradle.kts`、`AndroidManifest.xml`、README 与 AGENTS.md 中的设计约定
- 方法：逐文件静态阅读 + 跨文件调用链推演 + 与 AGENTS.md 中已踩过的坑逐条对照；
  所有条目都给出可定位的 `文件:行号`、触发条件与修复方向。标注"可疑"的条目需要真机/抓包复核，
  其余为代码路径可确定的问题。
- 结论口径：**P0 = 核心功能（预取/离线/播放）失效或数据丢失**；**P1 = 特定场景功能错误或
  状态错乱**；**P2 = 体验/性能/边界**；**P3 = 清理项与文档**。
  共 63 条：P0 8 条、P1 26 条、P2 20 条、P3 9 条。

## 修复状态（截至 v0.7.6）

本报告是**历史审查记录**：正文保留审查当时（v0.2.0）的发现与修复方向，条目前面的
`✅ / 🟡 / ❌` 才是当前代码的真实状态，判断依据是逐条回读 HEAD 源码而不是看提交信息。
对应的发版记录见 [`CHANGELOG.md`](../CHANGELOG.md)。

| 优先级 | 总数 | 已修复 | 部分修复 | 未修复 |
|---|---|---|---|---|
| P0 | 8 | **8** | 0 | 0 |
| P1 | 26 | **26** | 0 | 0 |
| P2 | 20 | **20** | 0 | 0 |
| P3 | 9 | **8** | 1 | 0 |
| 合计 | 63 | **62** | 1 | 0 |

**唯一剩下的部分项**：

- **AUD-62（P3）** `CHANGELOG` 与 git tag 已补齐（0.2.3–0.7.6），`app/src` 下仍没有
  `test` / `androidTest`。这一项是维护者主动决定不做的：项目的验证方式是真机构建 +
  手工回归，补一套覆盖 Compose UI 与 media3 缓存的测试成本远高于收益。保留此条是为了
  让后来者知道"这里没有自动化回归保护"，而不是当成待办。

其余 62 条（含 AUD-53/59/60/61 这批最后的资源与工程项）已在 0.7.6 修复。0.7.6 的
`assembleRelease` 通过、APK 已签名并安装到真机。

## 摘要：四个系统性缺陷

单条修复只能止血，下面四条是"同一类错误在多处重复出现"，建议按主题整批改：

| 主题 | 表现 | 涉及条目 |
|---|---|---|
| **S1 网络层语义混淆**（超时/取消/能力信号被当成"断网"或"正常"） | 长视频整轨下载 40s 必失败；下拉刷新两次就自我判定离线；飞行模式下每次回前台都翻回在线 | AUD-01/03/04/44 |
| **S2 缓存保留策略与预取来源冲突** | 深层页预取的视频 `lastSeenAt=0`，首页刷新 3 次后被当成"滑出推荐流"清掉——预取做了白做 | AUD-02/12/47 |
| **S3 索引与字节的自洽性** | 合并写丢更新、索引损坏后孤儿字节永不清、单轨缺失留下不可播条目 | AUD-09/10/11 |
| **S4 组合销毁与主线程 IO** | 返回栈独占组合导致播放中进空间视频重开；清空缓存/删单条/设置页统计在主线程跑 | AUD-07/18/30/31 |

---

## P0（阻断，0.2.1 必须修）

### AUD-01 下载与播放复用 40 秒 `callTimeout`，长视频整轨必失败

> **状态**：✅ 已修复（v0.2.3）
- 位置：`app/src/main/java/app/bilibilisave/core/net/BiliHttp.kt:28`、
  `app/src/main/java/app/bilibilisave/media/cache/VodCache.kt:164-165,247-273`、
  `app/src/main/java/app/bilibilisave/media/PlaySourceBuilder.kt:22-23`
- 机制：`createClient()` 设了 `.callTimeout(40, TimeUnit.SECONDS)`，媒体链路用同一个 client 建
  `OkHttpDataSource.Factory(client)`。`downloadTrack` 一次 `open()` 之后 `while(true) read()` 直到
  EOF（`VodCache.kt:262-269`），而 OkHttp 的 `callTimeout` 覆盖**整个 call 含响应体读取**，不是每次
  read 重置。
- 触发：任意一轨完整下载超过 40s（10 分钟以上 1080P，或带宽 < 3–4 MB/s）。播放侧同理：
  一次 range 请求在 40s 内填不满缓冲即被掐。
- 影响：`PrefetchEngine` 记 `failed <bvid>: timeout` 返回 false（`PrefetchEngine.kt:93-95`），
  而下载前已 `CachedMetaStore.remove`，半截字节成孤儿，下一轮 `reconcile()` 再删掉 —— 每轮白下，
  长视频永远进不了缓存。表现就是"队列不动 / 缓存页没有新条目"，且 logcat 里 40s 整出现一次 timeout。
- 修复：
  ```kotlin
  // BiliHttp.kt：媒体专用 client，不做整 call 超时，只保留连接/读写卡死检测
  val mediaClient: OkHttpClient = client.newBuilder()
      .callTimeout(0, TimeUnit.MILLISECONDS)
      .build()
  ```
  `VodCache.upstreamFactory`、`playingDataSourceFactory`、`PlaySourceBuilder.dataSourceFactory`
  全部改接 `mediaClient`；接口层保留 40s，需要时用 `withTimeout` 包 `execute`。

### AUD-02 保留策略把"深层页预取"当成"滑出推荐流"，刷新 3 次即清空

> **状态**：✅ 已修复（v0.2.3）
- 位置：`app/src/main/java/app/bilibilisave/media/cache/PrefetchEngine.kt:64-81`、
  `app/src/main/java/app/bilibilisave/media/cache/CacheRetention.kt:61-74,130-136`、
  `app/src/main/java/app/bilibilisave/media/cache/CachedMeta.kt:131-142`
- 机制：`PrefetchEngine` 写 `CachedMeta` 时只设 `savedAt`，**不设 `lastSeenAt`**（默认 0）。
  `CachedMetaStore.init` 的迁移只修启动时已存在的行。`CacheRetention.observeFeed` 对每个缓存条目
  执行"不在本页 → `missStreak+1`"；`sweep` 第 1 步的条件是
  `value==0 && missStreak>=3 && now-lastSeenAt>=12h`。`lastSeenAt=0` 让第二个条件恒真，而深层页
  的内容永远不在首页 feed 里，于是每刷新一次首页就给它记一次 miss。
- 触发：用户下拉刷新推荐流 3 次，且缓存条目数 > `MIN_KEEP=8`。
- 影响：Worker 从第 3 页起预取的全部视频被 `removeCached` 删除，而首页那 8 条留在缓存里。
  **这直接废掉项目核心卖点**，且用户毫无感知（缓存页条目自己消失）。
- 修复：
  ```kotlin
  CachedMeta(… savedAt = now, lastSeenAt = now)   // PrefetchEngine.kt:64
  ```
  并在 `observeFeed` 里只对"曾经在 feed 出现过"的条目计 miss（`lastSeenAt > 0`），
  或者干脆不要把首页 miss 当成清理信号，改用 `savedAt + 播放记录` 排序。

### AUD-03 协程取消被当成网络失败 → 误判离线、刷新被自己吞掉

> **状态**：✅ 已修复（v0.2.3）
- 位置：`app/src/main/java/app/bilibilisave/core/net/BiliHttp.kt:48-62`、
  `app/src/main/java/app/bilibilisave/ui/feed/FeedViewModel.kt:109-160`
- 机制：`Call.await()` 的 `onFailure`（`BiliHttp.kt:53`）无条件 `NetworkMonitor.reportFailure()`，
  而协程取消走 `invokeOnCancellation { cancel() }`（`:62`）也会触发 OkHttp 的 `onFailure`。
  `NetworkMonitor.reportFailure` 连续 2 次即 `markOffline`。`FeedViewModel.refresh()` 每次先
  `job?.cancel()`（`:115`），所以**两次下拉刷新就足以把在线判成离线**；`refresh()` 开头
  `if (!NetworkMonitor.online.value) { switchToOffline(); return }`（`:111`）随后让下拉刷新彻底失效，
  直到 `startWatch` 连续 2 次探测成功（≥20–30s）才恢复。
  同一条链上还有两个次生问题：
  1. `FeedViewModel.refresh` 的 `runCatching` 会捕获 `CancellationException` 并走 `onFailure`，
     把 `StandaloneCoroutine was cancelled` 写进 UI（`toUserMessage` 的 `else` 分支）。
  2. 被取消的旧 job 的 `onFailure` 会把 `items` 覆盖成缓存列表，可能盖掉新 job 刚拿到的结果
     （`FeedViewModel.kt:145-158`）。
  3. 播放页把"缓冲 8 秒"直接当网络失败上报（`PlayerScreen.kt:610-615`），弱网/seek 也会翻转在线状态。
- 修复：
  ```kotlin
  // BiliHttp.kt onFailure
  if (!call.isCanceled()) NetworkMonitor.reportFailure()
  // FeedViewModel
  }.onFailure { error ->
      if (error is CancellationException) throw error
      …
  }
  ```
  `failureStreak` 换 `AtomicInteger`；播放页的缓冲上报删除，离线判定只留给请求失败。

### AUD-04 生命周期与冷启动用不可信的 capability 信号翻回在线

> **状态**：✅ 已修复（v0.2.3）
- 位置：`app/src/main/java/app/bilibilisave/core/net/NetworkMonitor.kt:67-75,177-190,205-210`、
  `app/src/main/java/app/bilibilisave/MainActivity.kt:25`、
  `app/src/main/java/app/bilibilisave/di/ServiceLocator.kt:169-176`
- 机制：`init()` 与 `refresh()` 都是 `_online.value = probe(app)`，`probe()` 只查
  `NET_CAPABILITY_INTERNET`。而 AGENTS.md 已实测：飞行模式下该能力与 `VALIDATED` 仍为 true。
- 触发：断网状态下每次 `ON_START`（切后台再回来、解锁）。
- 影响：在线状态被翻回 true → `FeedViewModel` 的观察者看到 `online && offlineMode` 自动 `refresh()`
  → 请求挂满 15s 连接超时；离线横幅消失；`ServiceLocator.isOnline()` 在历史/播放页也给出错误结论。
- 修复：`init/refresh` 不再直接写 `_online`；`refresh()` 改为后台跑两次 `probeReal()` 再决定，
  否则维持原状态。`onAvailable/onCapabilitiesChanged` 只当作"触发一次真实探测"的信号。

### AUD-05 推荐接口不检查 `code`：风控时静默清空推荐流并让预取停摆

> **状态**：✅ 已修复（v0.2.3）
- 位置：`app/src/main/java/app/bilibilisave/data/BiliApi.kt:159-161,563-569`、
  `app/src/main/java/app/bilibilisave/media/cache/PrefetchWorker.kt:139-150`
- 机制：`recommendPc`/`recommendApp` 直接 `parsed.data?.item.orEmpty()`，`-352/-412` 时 `data` 为 null
  就返回空表，调用方走"成功"分支。
- 影响：`FeedViewModel.refresh` 的 onSuccess 用空 `visible` 整体替换列表并置 `endReached=true`
  （`FeedViewModel.kt:133-141`）→ 一次风控就清空当前推荐流，用户只看到"没有更多内容"；
  `PrefetchWorker.refill()` 把 -352 当"这一页没内容"，重置游标（`PrefetchWorker.kt:146-150`），
  预取静默停摆。**违反 AGENTS.md「遇到 -352/-412 明确报错」。**
- 修复：两个接口解析后 `if (parsed.code != 0) throw BiliApiException(parsed.code, parsed.message)`；
  `refill` 只吞 `IOException`，`BiliApiException` 交给 Worker 记错误、不重置游标。

### AUD-06 「不感兴趣」在 UP 信息缺失时清空整个推荐列表

> **状态**：✅ 已修复（v0.2.3）
- 位置：`app/src/main/java/app/bilibilisave/ui/feed/FeedViewModel.kt:229-239`
- 机制：`val mid = item.owner?.mid ?: 0L`，随后 `filterNot { it.owner?.mid == mid }`。离线列表由
  `CachedMeta.toFeedItem()` 拼成，`owner = Owner(name = upName)` 没有 mid，`owner` 也可能整体为 null
  （`FeedViewModel.kt:243-250`）→ `mid=0` 匹配所有无 UP 信息的卡片。
- 触发：离线/缓存列表（或任何 owner 缺失的卡片）长按 →「不感兴趣」。
- 影响：列表瞬间被清空，同时 `if (mid > 0) blockUploader` 被跳过，该 UP 并没有被真正屏蔽；
  `error == null` 且无数据，页面进入纯白（叠加 AUD-25）。
- 修复：`filterNot { it.videoKey == item.videoKey || (mid > 0 && it.owner?.mid == mid) }`，
  上报时 `mid=0` 的情况只报视频、不报 UP。

### AUD-07 返回栈独占组合：下层页面被销毁，播放中进空间视频重开

> **状态**：✅ 已修复（v0.2.3）
- 位置：`app/src/main/java/app/bilibilisave/ui/App.kt:71-95`
- 机制：栈顶非空时直接 `PlayerScreen(...); return`，底部 tab 层整体离开组合；`FeedScreen` 的
  `rememberLazyGridState()` 随之释放，`PlayerScreen` 的 ExoPlayer 与 `DisposableEffect` 也被销毁。
- 触发：滑到第 30 条点开视频 → 返回；或播放中点头像进 UP 空间 → 返回。
- 影响：返回后列表跳回顶部；播放中进空间再返回会重新发 playurl、从心跳进度恢复（表现为
  "看完一半进空间再回来，视频从头缓冲"）。这是"返回即重建"的系统性问题，不是单页 bug。
- 修复：App.kt 用 `rememberSaveableStateHolder()` 给每个 tab/栈内页面套 `SaveableStateProvider`，
  至少保证 tab 层不销毁；播放器/列表状态提到 ViewModel 或 `movableContentOf` 持有。

### AUD-08 楼中楼首屏按 10 条拉、页码按 20 条算，评论永久缺段

> **状态**：✅ 已修复（v0.2.3）
- 位置：`app/src/main/java/app/bilibilisave/ui/player/PlayerScreen.kt:504-535`、
  `app/src/main/java/app/bilibilisave/data/BiliApi.kt:416-423`
- 机制：`commentReplies` 的 `pageSize` 默认 **10**，首屏调用不传参（`PlayerScreen.kt:505`），拿到
  第 1–10 条；"加载更多"传 `REPLIES_PER_PAGE=20` 且 `pn=2`，服务端按 offset 20 返回第 21–40 条。
- 影响：30 条回复的楼只显示 10 条，点加载更多直接跳到第 21 条，**第 11–20 条在任何路径下都不出现**，
  且被 `CommentStore.writeReplies` 写进缓存固化。预取侧首屏用的是 20（`PrefetchEngine.kt:315-344`），
  两条路径不一致。
- 修复：首屏也传 `REPLIES_PER_PAGE`；`commentReplies` 默认值改成 20 并删除魔法数。

---

## P1（严重，0.2.2 修）

### AUD-09 索引合并写丢失更新：新写入的行可能永远不落盘

> **状态**：✅ 已修复（v0.2.3）
- 位置：`app/src/main/java/app/bilibilisave/media/cache/CachedMeta.kt:218-227`
- 机制：`scheduleWrite()` 用 `compareAndSet(false,true)` 合并写；writer 正在 `persistNow()`（已读过
  map 快照）时到来的 `save()` CAS 失败直接 return；`persistNow` 的 `finally set(false)` 之后不会补写。
- 影响：这条新条目只存在于内存，进程被后台杀掉后丢失；下次启动 `reconcile()` 把它的字节当孤儿删除。
  低概率但后果是"缓存了一条却打不开/被清掉"。
- 修复：`finally { writeScheduled.set(false); if (dirtyAgain) scheduleWrite() }`，或在 `persistNow`
  前后各取一次 `cache.size`/版本号做脏判定。

### AUD-10 索引损坏被隔离后，孤儿字节永久占用配额

> **状态**：✅ 已修复（v0.2.3）
- 位置：`app/src/main/java/app/bilibilisave/media/cache/CachedMeta.kt:112-129,164-169`、
  `app/src/main/java/app/bilibilisave/media/cache/VodCache.kt:340-360`
- 机制：文件损坏 → `loadFailed=true` + 改名为 `cached_meta.corrupt.json`；但 `filePresent` 仍是 true。
  下次启动目标文件已不存在 → 走 `migrateLegacy` → `filePresent=false`、`loadFailed=false`、索引为空；
  `reconcile` 的 `if (!filePresent && size()==0) return` 保护分支让 key 清理永远跳过。
- 影响：损坏一次之后，磁盘上的残留字节再也回收不了，用户只能"清空全部"。
- 修复：隔离成功后把 `filePresent=false` 并且**本轮**就允许 reconcile 清理（或写一个空索引占位），
  让"索引为空 + 没有任何迁移来源"成为"可以安全清 key"的判据。

### AUD-11 单轨缺失的条目留下不可播"幽灵"

> **状态**：✅ 已修复（v0.2.3）
- 位置：`app/src/main/java/app/bilibilisave/media/cache/VodCache.kt:343-352`
- 机制：`reconcile` 只在 `videoBytes==0 && audioBytes==0` 时 `forgetEntry`；`isFullyCached` 却要求
  video>0 且（有音频时）audio>0（`VodCache.kt:139-145`）。
- 影响：淘汰器删掉音频轨但留下视频轨时，条目永远显示在缓存页、点开必然失败（playurl 失败回退
  `buildMediaSourceFromMeta` 也拼不出音轨），`removeCached` 前的 reconcile 不会清掉它。
- 修复：reconcile 的判据改成"不满足 isFullyCached"（含单轨缺失），并同时清理 sidecar。

### AUD-12 预取把弹幕/评论塞进下载循环且不带 deadline

> **状态**：✅ 已修复（v0.7.6）
- 位置：`app/src/main/java/app/bilibilisave/media/cache/PrefetchEngine.kt:83-86,199-230`
- 机制：`prefetchOne` 下完两条轨后同步抓最多 20 段弹幕（间隔 250ms）+ 详情 + 6 个楼中楼请求
  （间隔 400ms），全程不接收 Worker 的 `deadlineMillis`。AGENTS.md 明确要求"后台补弹幕/评论必须
  在下载循环之后并带 deadline"。
- 影响：一个 20 分钟视频可占用数分钟，挤压 `MAX_RUN_MILLIS=8min` 的任务窗口，Worker 一轮只完成
  1–2 条，队列长期不消化；与 AUD-05 叠加时还会触发限流。
- 修复：`prefetchOne` 增加 `deadlineMillis` 并在每个请求前检查；弹幕/评论改为只做首屏，其余交给
  `backfillDanmaku/backfillComments`（它们已有 deadline 逻辑）。

### AUD-13 WBI mixin key 缓存 6 小时且 `invalidate()` 全仓库无调用

> **状态**：✅ 已修复（v0.2.3）
- 位置：`app/src/main/java/app/bilibilisave/core/net/WbiSigner.kt:53-65,90`
- 机制：`TTL_SECONDS = 6*3600`，`invalidate()` 只有定义没有调用点。
- 影响：B 站轮换 key 后，进程内继续用旧 key 签所有 WBI 接口（rcmd/space/history/playurl/view/
  danmaku），全部 -352，最长持续 6h，期间没有自愈路径。
- 修复：WBI 接口捕获 `isRiskControlled` 时 `wbi.invalidate()` 重签一次；TTL 降到 1h。

### AUD-14 `bili_ticket` 只看存在不看过期

> **状态**：✅ 已修复（v0.2.3）
- 位置：`app/src/main/java/app/bilibilisave/data/BiliApi.kt:109-110,133-135`
- 机制：`if (cookieJar.has("bili_ticket")) return`，而 `bili_ticket_expires` 只写不读（无任何读取点）。
- 影响：ticket 过期（ttl 默认 3 天）后永久携带旧值，-352 概率回升，且永远不会重签。
- 修复：`exp > now + 60` 才复用；`bili_ticket_expires` 存 prefs 而不是塞进 cookie jar。

### AUD-15 服务端判定未登录时只清账号缓存，不清 cookie

> **状态**：✅ 已修复（v0.2.3）
- 位置：`app/src/main/java/app/bilibilisave/data/AccountStore.kt:43-46`、
  `app/src/main/java/app/bilibilisave/di/ServiceLocator.kt:134-140`
- 机制：`updateFromNav` 未登录分支只 `clear()` 账号，cookieJar 仍保留 `SESSDATA/bili_jct/DedeUserID`；
  而 `refreshAccount` 注释声称会清会话。
- 影响：死 cookie 继续签 `bili_ticket`（`ensureTicket` 用 `bili_jct`）、每 30s 继续发心跳（-101 被吞）；
  与 `logout()` 的 `clearSession()` 行为不一致。
- 修复：未登录分支调 `cookieJar.clearSession()`（保留 buvid3/`_uuid`）。

### AUD-16 CookieJar 不处理删除/过期，内部键会被拼进 Header

> **状态**：✅ 已修复（v0.2.3）
- 位置：`app/src/main/java/app/bilibilisave/core/net/BiliCookieJar.kt:42-58`
- 机制：`saveFromResponse` 只按 name 覆盖，不看 `expiresAt/maxAge`，不处理 `SESSDATA=; Max-Age=0`
  这类删除型 cookie；`loadForRequest` 无白名单。
- 影响：被踢下线后 jar 里留下空串或过期值，`has("SESSDATA")` 仍 true、`get` 返回空串；
  `bili_ticket_expires` 被当 cookie 发进请求头。
- 修复：空值/过期即 `remove`；`Cookie.Builder` 带上 `expiresAt/domain`；内部键改存 prefs。

### AUD-17 拖动进度条后进度条永久冻结

> **状态**：✅ 已修复（v0.7.6）
- 位置：`app/src/main/java/app/bilibilisave/ui/player/PlayerScreen.kt:683-698,896,922-934`
- 机制：`LaunchedEffect(controlsVisible, isPlaying)` 在 4500ms 后置 `controlsVisible=false`，此时
  `PlayerBottomBar` 离开组合，`Slider` 的 `onValueChangeFinished` 不再触发，`scrubbing` 永久为 true；
  而 `positionMs` 的更新被 `if (!scrubbing)` 挡住，`:896` 又用 `scrubTargetMs` 覆盖显示。
- 影响：画面/弹幕继续播放，但进度条与时间戳钉死在拖动位置，只能再点屏幕唤出控件重拖一次。
- 修复：effect 条件加 `&& !scrubbing`；`PlayerBottomBar` 内 `DisposableEffect` 在 `onDispose` 调
  `onScrubEnd()` 兜底。

### AUD-18 看完退出时在主线程删缓存，且早于 `exoPlayer.release()`

> **状态**：✅ 已修复（v0.7.6）
- 位置：`app/src/main/java/app/bilibilisave/ui/player/PlayerScreen.kt:683-690`（对照 `:237-260`）
- 机制：两个 `DisposableEffect(Unit)` 逆序销毁，删除 effect（后声明）先执行，此时 `CacheDataSource`
  仍持有 Cache 文件句柄；且 `VodCache.removeCached` 在主线程同步删几百 MB。
- 影响：卡顿乃至 ANR 风险；`removeResource` 在句柄未释放时可能抛异常或留下孤儿 span（AGENTS.md 第 7 条）。
- 修复：删除挪到 `release()` 之后（用 IO scope + `delay`），或把删除 effect 声明在 release 之前。

### AUD-19 楼中楼后台补齐的页只写缓存、不并入界面状态

> **状态**：✅ 已修复（v0.2.3）
- 位置：`app/src/main/java/app/bilibilisave/ui/player/PlayerScreen.kt:518-535`
- 机制：`CommentStore.writeReplies` 后没有把 `more.comments` 合并进 `threadReplies`。
- 影响：展开 30+ 条的楼，"加载更多"点了没反应或直接"没有更多"，实际内容已在磁盘；退出重进才齐。
- 修复：循环内 `threadReplies = mergeById(threadReplies + more.comments); threadTotal = more.total`。

### AUD-20 评论"加载更多"的自动触发条件永远不会失效/重算

> **状态**：✅ 已修复（v0.7.6）
- 位置：`app/src/main/java/app/bilibilisave/ui/detail/VideoDetailPane.kt:295-303`
- 机制：`remember { derivedStateOf { … hasMore && last >= comments.lastIndex - 2 } }` 无 key，
  闭包捕获首帧的 `comments`/`hasMore` 参数（普通值，非 State）。首帧 `comments` 为空时
  `lastIndex=-1`，之后列表变化不会让 `derivedStateOf` 失效。
- 影响：滚到底不触发下一页，评论停在第一页 20 条。
- 修复：`rememberUpdatedState(comments.size)` 后再在 `derivedStateOf` 里读；或用
  `snapshotFlow { layoutInfo.visibleItemsInfo.lastOrNull()?.index }` 收集。

### AUD-21 播放结束后卡住，播放键对 ENDED 无效

> **状态**：✅ 已修复（v0.7.5）
- 位置：`app/src/main/java/app/bilibilisave/ui/player/PlayerScreen.kt:621-637`
- 机制：唯一的 `Player.Listener` 只实现 `onPlayerError`，没有 `onPlaybackStateChanged`；
  `repeatMode=REPEAT_MODE_OFF` 时视频停在 `STATE_ENDED`，控件不自动出现，`play()` 对 ENDED 无效。
- 修复：`onPlaybackStateChanged` 里 `if (state == STATE_ENDED) controlsVisible = true`；
  播放键内 `if (playbackState == STATE_ENDED) seekTo(0)` 再 `play()`。

### AUD-22 切换清晰度不生效（选轨永远取最高）

> **状态**：✅ 已修复（v0.7.5）
- 位置：`app/src/main/java/app/bilibilisave/media/PlaySourceBuilder.kt:33-39`、
  `app/src/main/java/app/bilibilisave/media/cache/VodCache.kt:413-419`、
  `app/src/main/java/app/bilibilisave/ui/player/PlayerScreen.kt:944-951`
- 机制：`pickVideo` 只按 `height` 取最高、同高优先 AVC，完全不看请求的 `qn` / `info.quality`；
  清晰度菜单只改 `selectedQualityIndex` 后重新 `load(qn)`，返回的 DASH 仍是账号可用全集。
- 影响：切到 480P 后画面/码率无变化，只有标签变了；缓存 key 仍落最高档。
- 修复：`videos.firstOrNull { it.id == info.quality } ?: 最高档回落`；或 `pickVideo(info, qn)` 显式传 qn。

### AUD-23 `endReached` 用"过滤后列表为空"判定，整页被屏蔽即永久停止分页

> **状态**：✅ 已修复（v0.7.6）
- 位置：`app/src/main/java/app/bilibilisave/ui/feed/FeedViewModel.kt:130-141,170-181`
- 机制：`endReached = visible.isEmpty()`，`visible` 是 `DislikeStore.isBlocked` 过滤后的结果。
- 影响：屏蔽了几个高频 UP 后，某页恰好全是他们 → `endReached=true`，`loadMore` 的守卫直接 return，
  后续内容永远翻不到；游标已 +1，被跳过的内容也补不回来。
- 修复：`endReached = raw.isEmpty()`；`visible.isEmpty() && raw.isNotEmpty()` 时自动再拉一页。

### AUD-24 `loadMore` 不在 `job` 里，与 refresh 并发时游标双增、跳过整页

> **状态**：✅ 已修复（v0.7.6）
- 位置：`app/src/main/java/app/bilibilisave/ui/feed/FeedViewModel.kt:163-189`（对照 `:115,124`）
- 机制：`loadMore` 用独立 `viewModelScope.launch`，`refresh()` 的 `job?.cancel()` 取消不到它；
  两侧都会 `advanceCursor`（`:199-201`），且 refresh 还会把游标重置为 1。
- 影响：滑到底触发加载更多、请求未回时下拉刷新 → 游标跳成 3，第 2 页永久跳过；loadMore 的旧列表
  还会覆盖刷新结果，列表"闪一下、少一段"。
- 修复：`loadMoreJob` 一并 cancel；更稳的是加 `generation`，回调里丢弃过期响应。

### AUD-25 空列表没有空态：`items` 为空且无 error 时渲染空白网格

> **状态**：✅ 已修复（v0.7.6）
- 位置：`app/src/main/java/app/bilibilisave/ui/feed/FeedScreen.kt:157-178`
- 机制：`when` 只处理"空 + loading"与"空 + error"；成功但 `visible` 全被过滤、或接口静默返回空表时
  落到 `else` 分支的空 `LazyVerticalGrid`。
- 影响：整屏纯白，没有"没有内容/重试/检查网络"任何入口。
- 修复：补 `items.isEmpty() && !isLoading` 分支，给文案 + 重试按钮。

### AUD-26 `refreshKey` 用递增 Int 表意一次性事件，登录后每次进入推荐页都强制刷新

> **状态**：✅ 已修复（v0.4.0）
- 位置：`app/src/main/java/app/bilibilisave/ui/App.kt:59-68`、
  `app/src/main/java/app/bilibilisave/ui/feed/FeedScreen.kt:90-96`
- 机制：`LaunchedEffect(refreshKey) { if (refreshKey > 0) { scrollToItem(0); refresh() } }` —— key 每次
  重新组合都执行，而 `feedRefreshKey` 登录后永久 ≥1。
- 影响：登录过一次后，切到缓存/设置再切回推荐 tab 就强制刷新、列表跳顶、多发一次请求。
- 修复：`rememberSaveable` 记 `handled` 并比较，或改用 Channel/SharedFlow 事件。

### AUD-27 加载更多失败后没有重试入口，且 effect 不会重新触发

> **状态**：✅ 已修复（v0.7.6）
- 位置：`app/src/main/java/app/bilibilisave/ui/feed/FeedScreen.kt:98-108,208-221`
- 机制：`shouldLoadMore` 由 `derivedStateOf` 得出，失败不改变它的值；底部错误只是一行红字 Text。
- 影响：一次网络抖动后底部永久停在一行红字，继续滑不再请求，只能整页下拉刷新（清空已翻列表）。
- 修复：错误行改为可点击"加载失败，点击重试"，并让 effect 的 key 包含重试计数。

### AUD-28 历史分页失败被完全吞掉

> **状态**：✅ 已修复（v0.7.6）
- 位置：`app/src/main/java/app/bilibilisave/ui/history/HistoryScreen.kt:109-125`
- 机制：`runCatching { api.remoteHistory(...) }.onSuccess { … }` 没有 `onFailure`。
- 影响：翻页断网/风控时列表不动、无提示，用户不知道是失败还是到底。
- 修复：`onFailure` 写 `notice`，底部渲染重试；`shouldLoadMore` 加 `error == null`。

### AUD-29 UP 空间没有分页，`page/hasMore/loadingMore` 是死状态

> **状态**：✅ 已修复（v0.7.6）
- 位置：`app/src/main/java/app/bilibilisave/ui/space/SpaceScreen.kt:75-77,184-199`
- 机制：全文件只请求 `spaceVideos(mid, 1)`，`loadingMore=true` 从未赋值，spinner 分支不可达。
- 影响：最多只能看到 25 条投稿，更早的视频没有任何入口。
- 修复：接 `gridState` + 阈值触发下一页，`hasMore = list.size >= 25`。

### AUD-30 清空全部缓存 / 删除单条在主线程执行

> **状态**：✅ 已修复（v0.2.3）
- 位置：`app/src/main/java/app/bilibilisave/ui/cache/CacheManagerScreen.kt:304-307,356-360`
- 机制：`onClick` 里直接 `VodCache.clearAllCached()` / `removeCached(meta)`；同文件的"清理失效数据"
  是刻意切到 IO 的（`:330-334`），这里漏了。`clearAllCached` 会逐 key `removeResource` + 删 sidecar 文件。
- 影响：缓存按设计可达 10GB、数百条，点"清空"后主线程冻结数秒到十几秒，极易 ANR。
- 修复：与 reconcile 一致 `withContext(Dispatchers.IO)`，执行期间禁用按钮并显示进度。

### AUD-31 设置页在组合期主线程遍历弹幕/评论目录

> **状态**：✅ 已修复（v0.2.3）
- 位置：`app/src/main/java/app/bilibilisave/ui/settings/SettingsScreen.kt:200-206,223-229`、
  `app/src/main/java/app/bilibilisave/media/cache/DanmakuStore.kt:76-77`、
  `app/src/main/java/app/bilibilisave/media/cache/CommentStore.kt:166-167`
- 机制：`totalBytes()` 是 `dir.listFiles()?.sumOf { it.length() }`，每次重组都两次全目录 stat。
  设置页所有开关都是本地 `remember` 状态，点任意开关都会整体重组。
- 影响：缓存积累后设置页掉帧、点击延迟。
- 修复：统计放 `LaunchedEffect(refreshTick)` + IO，正文只读状态（缓存页已有同样做法）。

### AUD-32 云端历史里的直播/番剧条目被当成普通稿件打开

> **状态**：✅ 已修复（v0.7.6）
- 位置：`app/src/main/java/app/bilibilisave/core/model/History.kt:36-43`、
  `app/src/main/java/app/bilibilisave/ui/history/HistoryScreen.kt:360-375`
- 机制：`HistoryItem` 没有 `business` 字段（`ignoreUnknownKeys` 直接丢弃），`videoKey` 对任何行都回退
  `"av$oid"`，`toFeedItem()` 把 `aid=oid` 原样交给播放器。
- 影响：点开直播间/番剧会报"稿件不存在"，或打开一个 aid 恰好等于该数字的无关视频。
- 修复：`HistoryItem` 加 `business`，只保留 `archive` 行可点；其余显示为不可点或提示。

### AUD-33 `isVideo` 不看 `goto`，直播/活动卡进入推荐流并被预取

> **状态**：✅ 已修复（v0.7.6）
- 位置：`app/src/main/java/app/bilibilisave/core/model/FeedItem.kt:39`、
  `app/src/main/java/app/bilibilisave/data/BiliApi.kt:160`、
  `app/src/main/java/app/bilibilisave/media/cache/PrefetchQueue.kt:96-140`
- 机制：`isVideo = !bvid.isNullOrBlank() || id > 0`，`goto=live` 的卡 `id` 是房间号，同样为 true；
  队列只过滤 `cid<=0`，直播卡的 cid 可能非 0 或后续解析失败。
- 影响：点开"缺少 cid"或打开无关稿件；预取队列白跑请求、占用配额。
- 修复：`isVideo` 判定带头 `goto` 白名单（先实测取值），或两个推荐接口统一 `filter { goto != "live" }`。

### AUD-34 弹幕 protobuf 解码不校验段长度，畸形段整段静默丢失

> **状态**：✅ 已修复（v0.7.6）
- 位置：`app/src/main/java/app/bilibilisave/core/model/Danmaku.kt:50-54,117-137`
- 机制：`length.toInt()` 未判负/溢出，`reader.position = end.coerceAtMost(bytes.size)` 兜不住下界；
  `end < position` 时 position 回退，后续 `readTag` 越界抛 AIOOBE，被 `runCatching{}.getOrDefault(emptyList())`
  整体吞掉。`readVarint` 的 `shift > 63` 提前返回也会让畸形 varint 错位。
- 影响：磁盘写一半、CDN 返回 HTML 错误页时，最多 6 分钟的一整段弹幕凭空消失，无提示。
- 修复：`if (length <= 0 || length > bytes.size - reader.position) break`；`end` 用
  `coerceIn(position + 1, bytes.size)`；`readString` 以 `end` 为界。

---

## P2（体验 / 性能 / 边界）

- ✅ 已修复（v0.2.3）　**AUD-35 竖屏方向抖动**：`PlayerScreen.kt:262-270` 全屏方向由异步到达的 `videoAspect` 决定，
  比例未知时先锁横屏，1–2 秒后切回竖屏。改为 `Float?`，未知时不设方向。
- ✅ 已修复（v0.2.3）　**AUD-36 弹幕暂停仍满帧重绘**：`DanmakuOverlay.kt:85-90` 逐帧循环无 `isPlaying` 门控，暂停/缓冲时
  120Hz 空转。传 `isPlaying` 进去，非播放时 `delay(100)` 跳过。
- ✅ 已修复（v0.2.3）　**AUD-37 弹幕每段全量重排 + draw 内测量**：`DanmakuOverlay.kt:81-83,206-252`，`items` 每次新 list
  都 `assignLanes` 全量 `sortedBy`；`measure()` 在 draw lambda 里。改为增量分区、宽度按 id 缓存。
- ✅ 已修复（v0.2.3）　**AUD-38 手势模式阈值过松**：`PlayerScreen.kt:818-829` 由首帧位移方向锁定 mode，想调音量时横向
  微动即被判 SEEK，视频直接跳走。改为超过 `2*touchSlop` 再判定，且 SEEK 要求 `|dx| > 2|dy|`。
- ✅ 已修复（v0.2.3）　**AUD-39 缓存回退时清晰度标签与实际不符**：`PlayerScreen.kt:364-388,947`，playurl 失败回退缓存
  但不改 `selectedQualityIndex`，菜单显示 720P 实际播 1080P。
- ✅ 已修复（v0.2.3）　**AUD-40 从 UP 空间进入的视频 `duration=0`**：`PlayerScreen.kt:328-332,362`，
  `WatchHistory.markWatched(durationMs = video.durationSeconds*1000)` 对空间入口为 0 →
  历史进度恒 0/0、`isCompleted` 恒真、续播起点被判定为 0。用 `playInfo.timelength`/`CachedMeta.duration`
  兜底，为 0 时不覆写已有记录。
- ✅ 已修复（v0.2.3）　**AUD-41 双击卡片叠两层播放页**：`App.kt:57` `push` 无去重。按返回像"没反应"，实为第二个播放页。
  加 `if (backStack.lastOrNull() != it) add(it)` 或 300ms 节流。
- ✅ 已修复（v0.2.3）　**AUD-42 退出登录不刷新推荐流**：`SettingsScreen.kt:92-97` 只 `refreshTick++`，`App.kt`/`FeedViewModel`
  收不到通知，列表残留登录态数据。给 `onAccountChanged` 统一驱动。
- ✅ 已修复（v0.2.3）　**AUD-43 真实错误被"离线模式"文案覆盖**：`FeedViewModel.kt:144-158` 只要有缓存就写
  "离线模式：显示已缓存的 N 条"，-352/-101 也被说成断网。改为 `if (!online) 离线… else 接口错误…`。
- ✅ 已修复（v0.2.3）　**AUD-44 HTTP 412 未被识别为风控**：`ApiResponse.kt:31` 只认 `-352/-412`，而 `BiliApi.rawGet` 对
  非 2xx 抛 `code=412`（`BiliApi.kt:580`）。补 `|| code == 412`，或统一映射成 -412。
- ✅ 已修复（v0.2.3）　**AUD-45 App 源游标语义可疑**：`FeedViewModel.kt:196-201` 注释说"用最后一条的 idx"，实现是
  `appCursor += 1`，而 `AppCard` 根本没解析 `idx`。需抓包确认服务端语义；若是 idx 语义则第 2 页起
  重复/跳页，列表不增长但 `endReached=false`，滑到底无限空转。
- ✅ 已修复（v0.2.3）　**AUD-46 历史末页重复追加可能触发重复 key 崩溃**：`HistoryScreen.kt:118-120,232`，`cursor==null`
  时游标不变且 `endReached` 不置位，同页被追加两次，`key = videoKey` 重复 → LazyColumn 抛
  `Key was already used`。`cursor == null` 直接置 `endReached`，追加前去重。
- ✅ 已修复（v0.2.3）　**AUD-47 `WatchHistory.isWatched` 让只看过 2 秒的视频永久不再预取**：
  `PrefetchQueue.kt:120-126` 用 `WatchHistory.isWatched(key)`（= containsKey）过滤，而
  `WatchHistory.markWatched` 在进播放页时就写入。改为"播放进度 ≥ 90% 或观看次数 ≥ 2 才跳过"。
- ✅ 已修复（v0.7.6）　**AUD-48 评论配额按文件修改时间删，可能删掉 page1 留下楼中楼**：
  `CommentStore.kt:186-206` 的 `trimToQuota` 按 `lastModified` 从旧到新删，不区分页序/线程。
  删完 page1 后 `hasPage(1)=false` 触发重拉，而楼中楼页仍占配额。改为按"条目完整度"优先淘汰。
- ✅ 已修复（v0.2.3）　**AUD-49 `VodCache.init` 在主线程 `trim()`**：`VodCache.kt:70-80`，`SimpleCache` 构造后立即
  `evictor.trim(cache)`；缩小配额后重启冷启动要同步删大量文件，ANR 风险。挪到 IO。
- ✅ 已修复（v0.2.3）　**AUD-50 `downloadTrack` 的 `open()` 在 `try` 之外**：`VodCache.kt:262`，`open` 抛异常时
  dataSource 未 `close`，潜在连接泄漏。把 `open` 放进 try，或在 catch 里 close。
- ✅ 已修复（v0.2.3）　**AUD-51 `PlaybackGuard` 是单个布尔而非计数**：`PlaybackGuard.kt:20-30`，两个播放实例重叠时
  先退出的一方会把预取放行。改 `AtomicInteger` 计数。
- ✅ 已修复（v0.7.6）　**AUD-52 `PrefetchQueue.submit` 非同步，persist 快照可交错**：`PrefetchQueue.kt:96-176`
  `submit` 无 `@Synchronized`，与 `requeue/remove` 并发时可能把刚移除的 job 写回。给整个 mutation
  路径统一加锁。
- ✅ 已修复（v0.7.6）　**AUD-53 启动时 `force=true` 的 REPLACE 可能取消刚被拉起的 Worker**：`ServiceLocator.kt:104`、
  `BiliSaveApp.kt:18`，进程由 WorkManager 启动时 `Application.onCreate` 先 REPLACE 再入队，存在
  "刚建的任务被自己取消"的窗口（可疑，需看 `dumpsys jobscheduler` 验证）。
- ✅ 已修复（v0.2.3）　**AUD-54 评论配额改小后不立即 trim**：`SettingsScreen.kt:215-220` 只改 `CommentStore.quotaBytes`，
  超配额数据要等下次写入才清。改小后主动 `trimToQuota()`（IO）。

## P3（清理 / 工程）

- ✅ 已修复（v0.7.6）　**AUD-55 `FeedItem.toJob` 死代码**：`PrefetchEngine.kt:159` 只有定义无调用，且语义要求 `bvid` 非空，
  与队列用 `videoKey` 冲突。删除或改造后复用。
- ✅ 已修复（v0.7.6）　**AUD-56 `cookieHeader()` 死代码**：`BiliCookieJar.kt:89-90` 无调用点，注释却称 media3 用它。
- ✅ 已修复（v0.7.6）　**AUD-57 未使用的依赖**：`gradle/libs.versions.toml` 声明了 room/koin/datastore/media3-session，
  `app/build.gradle.kts` 未引入或引入未用。要么用起来（见路线图），要么删掉避免误导。
- ✅ 已修复（v0.7.6）　**AUD-58 README 与实现不符**：`README.md:26`（"前 N 条"实际是第 3 页起翻页）、
  `README.md:32`（评论已实现却列在待实现；Story 流已放弃）、`README.md:38`（已不用 `CacheWriter`）、
  `README.md:200-202`（把 `registerDefaultNetworkCallback` 描述为可靠，与 AGENTS.md 相反）、
  `README.md:239`（配额已即时生效）。
- ✅ 已修复（v0.7.6）　**AUD-59 `AdaptiveEvictor` 的 LRU order 只增不减**：`AdaptiveEvictor.kt:40-75`，已从 cache 删除的 key
  仍留在 `order`，长会话内存缓慢膨胀。
- ✅ 已修复（v0.7.6）　**AUD-60 `ServiceLocator` 两处裸 `CoroutineScope` 无引用/无取消**：`ServiceLocator.kt:116-140`，
  重复调用会堆积；改注入作用域或在 `init` 里只建一次。
- ✅ 已修复（v0.7.6）　**AUD-61 无缓存格式版本号**：`CachedMeta` / `PrefetchJob` / prefs key 都没有 schema 版本字段，
  格式一改只能靠"删文件/清缓存"（见 `docs/VERSIONING.md` 的兼容性章节）。
- 🟡 部分修复　**AUD-62 无自动化测试、无 CHANGELOG、无 tag**：全部验证靠真机手工，回归成本高（见路线图 M0）。
- ✅ 已修复（v0.7.6）　**AUD-63 `Prefetcher.kt` 只剩注释**：`app/src/main/java/app/bilibilisave/media/cache/Prefetcher.kt:1-5`
  是历史残留，删除以免误导。

---

## 已核查、判定"不是 bug"的项

- `DanmakuOverlay` 传 `topInsetPx=0f`：`TOP_INSET_RATIO` 已在 `assignLanes` 内按高度插值，有意为之。
- `DanmakuStore` 写空 payload 表示"该段无弹幕"：缓存语义，正确。
- `CachedMeta` 持久化 `videoUrl/audioUrl`：CacheDataSource 命中完整 range 不联网，过期 URL 无害
  （AGENTS.md 第 1 条的既有例外，不是"存了会过期"的 bug）。
- 各处 `BackHandler`：同一时刻只有栈顶组合，不存在重复拦截；Player/Space/Login 各自注册正确。
- `CacheManagerScreen` 的 2s 轮询与 10s reconcile：在 `LaunchedEffect(Unit)` 内，离页即取消；
  `reload()` 只读内存态。
- `combinedClickable` 长按不会同时触发 onClick，只有快速双击会（= AUD-41）。
- 弹幕 `mode 5/4/6` 归为固定/滚动：既定设计。
- WBI 签名算法本身（`BiliCrypto.wbiKeysFromUrls`、mixin 查表、`signedQuery`、`rfc3986Encode`）
  未发现错误。
- `prefetchDanmaku` 传 `pid=0`：与 `DanmakuStore` 注释一致，按作者实测可用，仅记为"若服务端收紧需复核"。

## 复现与验证建议

| 条目 | 验证方式 |
|---|---|
| AUD-01 | 缓存一条 >15 分钟 1080P；`logcat | grep PrefetchEngine`，若 `failed … timeout` 恰在 open 后 40s 出现即确认；临时 `callTimeout(0)` 对照 |
| AUD-02 | 预取若干条 → 看 `CachedMetaStore.all()` 的 `lastSeenAt`（应为 0）→ 首页下拉刷新 3 次 → 缓存页条目消失 |
| AUD-03 | 弱网下连点两次下拉刷新，然后立刻再下拉：`refresh()` 直接 return、离线横幅出现即确认 |
| AUD-04 | 飞行模式下反复切后台/回前台，看 `NetworkMonitor._online` 变 true、推荐页开始 15s 转圈 |
| AUD-05 | 用改过的 `fresh_idx` 触发 -352，观察列表是否被清空、缓存是否停止新增 |
| AUD-08 | 找一条 >20 条回复的评论，展开 → 加载更多：第 11–20 条是否缺失 |
| AUD-17 | 进播放页点一下唤出控件，第 5 秒开始慢慢拖进度条，松手后看进度条是否冻结 |
| AUD-30 | 缓存 ≥3GB 时在缓存页点"清空"，用 `adb shell dumpsys gfxinfo` / 人为感知卡顿 |

## 0.7.6 复核记录

状态标注来自对 HEAD 源码的逐条回读，不是看提交信息。复核过程中有三点值得留在文档里：

1. **AUD-48 的真实原因比报告写的更深。** 报告说 `trimToQuota` 按 `lastModified` 删、不区分
   页序。v0.2.3 把它改成"按 videoKey 整组删"，看起来修好了，但分组用的正则
   `^(.*)_(?:detail|p\d+|r\d+_p\d+)\.json$` 里 `(.*)` 是**贪婪**的——`BV1xx_r111_p1.json`
   分组得到的是 `BV1xx_r111` 而不是 `BV1xx`，于是每个楼中楼页都自成一个组，整组删除根本
   覆盖不到它。v0.7.6 改成非贪婪 `(.*?)` 才真正成立。**只看"改成了整组删"会误判为已修**，
   这也是本条状态标注写 v0.7.6 而不是 v0.2.3 的原因。
2. **AUD-57 里报告本身写错了一条。** 报告称 `media3-session` 是未使用的依赖，实际上
   `PlaybackService` 离不开它。真正未使用的是 `navigation-compose`（已移除）和版本目录里
   只声明、没引入的 `room` / `koin` / `datastore`。
3. **AUD-18 的修复依赖 Compose 的销毁顺序。** 自动删除缓存的 `DisposableEffect` 必须声明在
   释放播放器/`PlaybackGuard` 的那个之前——Compose 逆序销毁，声明在前才能"先释放、后删除"。
   以后调整 `PlayerScreen` 里 effect 的顺序时，这条约束不能破坏。

复核时同时确认：`app/src` 下没有任何 `test` / `androidTest`，上述状态全部靠源码阅读与
APK 构建验证，没有自动化回归保护（即 AUD-62 仍然成立）。

