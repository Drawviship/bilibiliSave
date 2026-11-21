# AGENTS.md

给接手这个仓库的 agent 的交接文档。这里只写**看代码看不出来、但会浪费你半天时间**的东西。

## 项目是什么

Android 单端 B 站第三方客户端，核心特色是**推荐流驱动的自动预缓存**：推荐流一刷新，后台就把队首若干条
视频（DASH 视频流 + 音频流 + 弹幕 + 简介 + 首页评论 + UP 头像 + 楼中楼）整条落盘，点开秒开、断网可看。

## 硬约束

- **仅作者个人自用、本地构建、不公开分发**。不要引入番剧解锁、批量搬运、验证码自动识别、
  `buvid_fp` 伪造、gaia 挑战破解。`bili_ticket` / `buvid3` / `_uuid` / 头部一致性属于"像正常客户端"，
  可以做；再往下就是绕过风控，不做。
- 遇到 `-352` / `-412` 就明确报错，不要重试风暴。
- 用户数据（cookie）只存 SharedPreferences，不上传任何地方。

## 构建与验证

```powershell
.\gradlew.bat :app:assembleDebug
adb install -r app\build\outputs\apk\debug\app-debug.apk
```

- `compileSdk = 37` + `compileSdkMinor = 2`，需要 `platforms;android-37.2`。`sdkmanager` 的分号参数会被
  PowerShell 拆开，必须用 `--package_file`。
- `gradle.properties` 里有 `android.builtInKotlin=false` / `android.newDsl=false`，
  AGP 9 会警告过期，**不要"顺手升级"**，会直接把构建搞崩。
- 真机验证优先：`adb shell input motionevent DOWN/MOVE/UP` 能精确复现下拉手势中间态，
  `adb shell uiautomator dump` 能拿到 Compose 节点的真实 bounds（点击坐标靠猜会连错三次）。

## 架构

```
core/model/   数据模型（FeedItem、PlayInfo、Danmaku、Comment、VideoDetail、History…）
core/net/     BiliConstants、BiliCrypto（WBI/appkey 签名）、WbiSigner、BiliCookieJar、
              BiliHttp、NetworkMonitor、ApiResponse
data/         BiliApi（所有 REST 调用）、AccountStore
media/cache/  VodCache（SimpleCache 单例）、Prefetch*、DanmakuStore、CommentStore、
              AvatarStore、WatchHistory、PlaybackGuard、CacheSettings
di/           ServiceLocator（手工单例，没有 Koin）
ui/           feed / player / cache / history / login / space / settings
```

导航是 `ui/App.kt` 里一个手写的回退栈（`sealed interface Screen`），没有用 navigation-compose。

## 缓存设计（改动前必读）

1. **缓存 key 稳定，URL 不持久化**：`v_{videoKey}_{cid}_{qualityId}` / `a_..._audioId`。
   `playurl` 的 `baseUrl` 带签名约 120 分钟过期，存 URL 会让缓存永远 miss。
2. **identity 统一用 `videoKey`**：`bvid ?: "av$aid"`。App 源没有 bvid，只有 aid。
3. **完整缓存优先**：`VodCache.isFullyCached(meta)` 为真时**根本不发 playurl**，
   直接把 `CachedMeta` 拼成 MediaSource。这是"离线打开要等几秒"的修复点。
4. 缓存配额（`CacheSettings.quotaGb`）在 `SimpleCache` 构造时固定，改配额要重启 App。
5. **评论缓存有独立配额**（`commentCacheMb`），和视频配额分开——两者价值密度差两个数量级。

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
现在楼中楼降到 3 个、每次间隔 400ms，并且有 `backfillComments` 每轮补 3 个缺口。

### 7. LRU 淘汰不会清理 `CachedMetaStore`

Media3 淘汰 `CachedContent` 之后 meta 还在，缓存页出现一堆 0 字节的"幽灵条目"，
而 `cacheSpace` 仍报着几 GB。实测因此堆积了 2.79 GB 不可回收数据。
`VodCache.purgeOrphans()` 负责清理，缓存页有对应按钮。

### 8. WorkManager

- `ExistingWorkPolicy.APPEND_OR_REPLACE` 会继承上一次的退避时间（实测延迟 1 分 11 秒），
  排后台任务用 `REPLACE`。
- 播放时必须让路：`PlaybackGuard` 置位，Worker 在任务边界 `retry()` 退出。
  预取和播放抢同一条带宽 + 同一个 SimpleCache，不让路就是"前台一直缓冲中"。

### 9. `playurl` 需要 cid，而空间接口不返回 cid

`/x/space/wbi/arc/search` 只给 aid/bvid。从 UP 空间点进视频会报"缺少 cid"，
要在 PlayerScreen 里用 `resolvedCid` 懒解析（`view` 接口的 `pages[0].cid`）。
同理 `CachedMeta.aid` 要持久化，否则离线时评论 tab 拿不到 aid。

## 未完成的方向

- 评论**发送**（需要 csrf + WBI + 可能的验证码）
- 搜索 / 动态 / 收藏
- 画中画、后台播放（`MediaSessionService`）、投屏
- 竖屏 Story 流
- 分P 切换（目前只用 `pages[0]`）
