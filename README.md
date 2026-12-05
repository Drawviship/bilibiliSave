# bilibiliSave

`v0.7.9` · Android + · Kotlin + Jetpack Compose · GPL-3.0

这是一个用 vibeCoding 做出来的 **Android 单端** B 站第三方客户端。

与常见竞品不同，它的核心特色不是「刷得更爽」，而是
**推荐流驱动的自动预缓存**：后台沿着推荐流（从第 3 页起，避开首页那几屏）自己往后翻，把翻到的视频
（DASH 视频流 + 音频流 + 弹幕 + 简介 + 评论 + 楼中楼）整条写入本地磁盘缓存，点开即秒开，断网也能看。
首页的推荐流只负责展示与续命，不再决定缓存什么。交互遵循 B 站传统观看模式（信息流 → 播放页），
不做抖音式全屏竖滑。



> 这个项目就是解决我的真实痛点：在教室有学校的wifi正常刷b站，回到宿舍流量却卡成狗，因此我想到了
> 
> dy很早就有的离线推荐流缓存功能，利用大肥鱼，做出了这一个简陋的项目。



> **项目性质**：非官方第三方客户端，与哔哩哔哩及其关联公司无任何隶属关系。仅用于学习
> Android 客户端开发与个人离线观看，不实现番剧解锁、批量搬运、验证码绕过等能力；遇到风控
> （`-352` / `-412`）直接报错而不做规避。

## 当前状态（可用）

| 能力                                            | 状态                                     |
| --------------------------------------------- | -------------------------------------- |
| 首页推荐流（双列、翻页、封面/时长/UP/播放量）                     | ✅ 已接通真实接口                              |
| PC / 移动端推荐流切换（两套接口、两套游标）                      | ✅ 设置页切换                                |
| **扫码登录（Web 二维码，端内完成）**                        | ✅ 已实现                                  |
| DASH 播放（音视频分离 → `MergingMediaSource`）         | ✅ 真机播放正常                               |
| **播放器：全屏横屏 / 手势 / 清晰度 / 倍速 / 续播**             | ✅ 已实现                                  |
| **弹幕（`seg.so` protobuf → Compose Canvas 渲染）** | ✅ 已实现                                  |
| **弹幕随视频一起缓存（离线也有弹幕）**                         | ✅ 已落盘 `files/danmaku/`                 |
| **弹幕设置**                                      | ✅ 按内容质量分级 / 按类型 / 关键词屏蔽                |
| **简介 / 评论区 / 楼中楼**                            | ✅ 已实现（tab 切换，评论分页）                     |
| **评论图片（缩略图 / 全屏查看 / 保存到相册）**                  | ✅ 已实现（点缩略图全屏，可缩放、可保存原图）                |
| **评论点赞（点赞 / 取消）**                             | ✅ 已实现（乐观提交 + 点赞动画，失败回滚并提示）             |
| **相关推荐**                                      | ✅ 简介 tab 底部，点击直接切视频（不缓存，仅联网）           |
| **简介与评论随视频一起缓存**                              | ✅ 已落盘 `files/comments/`                |
| 推荐流自动预缓存（下载队列变少时按剩余空间补足，第 3 页起）               | ✅ 已落盘 4.9GB+ / 配额减一条视频，尽量用满            |
| 缓存元数据持久化 + 断网离线播放                             | ✅ 飞行模式验证通过                             |
| **后台播放（`MediaSessionService`）**               | ✅ 退到后台继续播，通知栏/锁屏可控制                    |
| **分P 切换**                                     | ✅ 播放页顶部 P1/N，缓存/弹幕/进度跟随分P              |
| 离线模式列表（断网时展示已缓存内容）                            | ✅ 已实现                                  |
| 缓存管理页（占用统计、排序、单条删除、清空）                        | ✅ 删除一条实测释放 172MB                       |
| 预取策略设置（开关/条数/时长上限/Wi-Fi/配额）                   | ✅ 生效（关掉后不再预取）                          |
| 不感兴趣（本地屏蔽类似内容 + 上报 B 站）                       | ✅ 已实现（长按卡片）                            |
| **搜索（视频 / UP主 + 本地历史 + 热搜）**                  | ✅ 已实现（推荐页顶栏「搜索」）                       |
| **收藏夹（多夹切换、浏览、取消收藏）**                         | ✅ 已实现（入口在设置页「我的内容」；推荐页顶栏自 0.7.0 起只有搜索） |
| **稍后再看（观看进度 + 移出）**                           | ✅ 已实现                                  |
| **关注的UP主（列表 + 空间页关注/取关）**                     | ✅ 已实现                                  |
| **播放页互动：点赞 / 投币 / 收藏 / 稍后再看 / 关注**            | ✅ 已实现（简介页操作栏）                          |
| **收藏夹 / 稍后再看作为预取源**                           | ✅ 可开关（设置页，默认关闭；与推荐流共用配额与预算）            |
| 动态（关注时间线）                                     | ⏳ 暂不做（接口重、风控严；用关注列表 + 空间页替代）           |
| 竖屏 Story 流                                    | ❌ 已放弃                                  |
| 评论/弹幕发送                                       | ⏳ 待评估（需 csrf + WBI + 可能的验证码）           |

## 技术栈

- Kotlin 2.4.21 + Jetpack Compose（Material3），单模块 `:app`，包内分层
- Gradle 9.9.2 / AGP 9.5.2 / compileSdk 37.2 / minSdk 26 / targetSdk 36
- media3 1.11.1：ExoPlayer + `SimpleCache` + `CacheDataSource`；预取用
  `CacheDataSource` 把视频轨切成 4MB 段并发写入、音频轨单流并行，下载速度由
  `OkHttpDataSource` 的 `TransferListener` 统计（见 `DownloadMeter`）
- OkHttp 5.5.1、kotlinx-serialization 1.13.0、Coil 3.6.3、ZXing core（本地生成登录二维码）
- 未引入 Koin / Room（首版用 AI 辅助实现的 ServiceLocator + SharedPreferences，后续替换）
- 未引入 `protobuf-javalite` / `DanmakuFlameMaster`：弹幕 protobuf 解码器与渲染都是
  AI 辅助实现、无第三方依赖，渲染用 Compose Canvas（`DanmakuFlameMaster` 是 View 体系，
  且已多年未更新）

### 为什么不是 Flutter / KMP

可复用的 B 站生态轮子（media3 播放、bilimiao2 的接口与 gRPC 实现）全部是 JVM/Android。
Flutter 侧的 PiliPala 已停更归档，且 media3 的磁盘缓存/预加载需要自写平台通道；
单端项目引入 KMP 只增加复杂度（bilimiao2 的 "KMP" 实为 JVM-only）。

## 目录结构

```
app/src/main/java/app/bilibilisave/
├── core/
│   ├── model/      FeedItem、PlayInfo、AppFeed、LoginModels、Danmaku（含 protobuf 解码）
│   └── net/        BiliConstants、BiliCrypto（WBI/appkey 签名）、WbiSigner、
│                   BiliCookieJar、BiliHttp、ApiResponse
├── data/           BiliApi（推荐 / playurl / 扫码登录 / 弹幕段）、AccountStore
├── media/cache/    VodCache（SimpleCache 单例）、Prefetch*、CachedMeta(Store)、CacheSettings
├── di/             ServiceLocator
└── ui/             theme / feed / player / cache（缓存库）/ download（下载队列）/ settings / login
```

## 核心设计：推荐流自动缓存

1. **只缓存字节，key 稳定。** B 站 `playurl` 的 `baseUrl` 带签名，约 120 分钟过期。
   `VodCache` 用稳定 key（`v_{bvid}_{cid}_{qn}` / `a_{bvid}_{cid}_{audioId}`）写入
   `MediaItem.setCustomCacheKey`，URL 变了也能命中旧字节。
2. **两级，但只有预取会管理缓存**：播放只读缓存（`CacheDataSource` 不挂 `CacheDataSink`），
   预取（`PrefetchEngine`）把 video/audio 两条轨道整条下完才写 `CachedMeta`。因此缓存页里
   每一条都一定可播放、可统计、可删除，不会再出现“播放写下的、谁也管不到的字节”。下载中
   和排队中的视频不进缓存页，集中在独立的「下载」页（缓存页顶部的入口），可看进度与取消。
3. **配额运行时可调**：`AdaptiveEvictor` 按访问顺序淘汰，上限从 `CacheSettings` 实时读取，
   设置页改完立即生效（不必重启）。下载中的 key 由 `VodCache.protectKey` 保护，淘汰不会
   从下载中间截断。
4. **自洽靠对账**：`VodCache.reconcile()` 在启动、后台任务和缓存页定时运行，删除 0 字节的
   幽灵元数据（连带弹幕/评论 sidecar）和无引用的 key。元数据索引改成 JSON 文件 + 原子写
   （`tmp` + `rename`），文件损坏时隔离而不是清空全部缓存。
5. **智能保留**：`CacheRetention` 记录每条缓存最近一次出现在推荐流的时间、连续缺席次数与
   最近播放时间。6h 内出现过的优先保留；连续 3 次没出现在推荐流、且 12h 没打开过的先淘汰；
   播放过的 24h 内不动；总量超过「95% 与预取目标中较高者」时主动收缩到 90%，最多保留 60 条。
6. **离线可播且完整**：`playurl` 失败时用 `CachedMeta` 拼 `MediaSource` 直接读盘。简介、
   评论首页、楼中楼每一页（预算内增量补齐）与整段弹幕一起落盘，断网时「共 N 条回复」能
   展开全部回复。
7. **离线入口**：`FeedViewModel` 请求失败且磁盘有缓存时，用元数据渲染列表并提示「离线模式」。
   回到推荐页不会重新拉取列表（只让缓存 Worker 保持运行），所以在离线列表里点开视频再返回，
   列表和滚动位置都还在原处。
8. **策略可控**：`CacheSettings` 控制自动预缓存开关、每次条数、单条时长上限、仅 Wi-Fi、
   磁盘配额；`PrefetchWorker` 每次调用前读取，`ServiceLocator.isUnmetered()` 做网络类型判断。
9. **按剩余空间补货**：`PrefetchBudget` 用 `配额 − 一条平均视频 − 已用` 除以已缓存视频的
   **平均大小**，算出还能装几条；下载队列降到 2 条时才补，一次最多 4 条。剩余空间不足一条时
   不再排队或下载，避免"刚下完就被淘汰器删掉"的空转。

## 界面

- **推荐**：双列信息流，点开进入播放页；卡片右上角 `⋯` 或长按卡片标记「不感兴趣」
- **缓存**：只列已下载完成、可离线播放的视频；占用进度条、待看/已看完分区、每条显示视频/评论/
  弹幕占用、按最近或大小排序、单条删除、清空全部、点条目直接播放；顶部一行入口显示下载中的
  速度与排队数
- **下载**：点击缓存页顶部的下载入口进入，显示当前下载标题与速度、排队序号、重试次数，可逐条
  取消、清空队列、手动「开始下载」（自动预缓存关闭时也能用）
- **设置**：账号（扫码登录 / 退出）、推荐流来源、预取策略、磁盘配额、不感兴趣列表管理

## 扫码登录

端内完整实现，不依赖 adb 注入：

1. `GET passport.bilibili.com/x/passport-login/web/qrcode/generate` 拿 `qrcode_key` + 二维码内容
2. 用 ZXing 在本地把二维码内容画成 Bitmap（不请求任何图片接口）
3. 每 2s 轮询 `/x/passport-login/web/qrcode/poll`，状态机为
   `86101 未扫码 → 86090 已扫码待确认 → 0 成功` / `86038 过期`
4. 成功后 **从 `poll.data.url` 的 query 参数里取 Cookie**，而不是靠 `Set-Cookie`：
   这次跳转的落地域名是 `passport.biligame.com`，不在 `.bilibili.com` 下，浏览器拿不到，
   我们也拿不到。这是很多人卡住的地方。
5. 补 `buvid3`/`_uuid`，重新签发 `bili_ticket`，再调 `/x/web-interface/nav` 落库昵称/头像/等级

退出登录会先调 `/login/exit/v2` 让服务端作废 `SESSDATA`，再清本地会话 Cookie（保留设备指纹）。

## 播放器

不使用 `PlayerView` 自带控制器（`useController = false`），控制层自绘，弹幕层夹在视频与控制栏之间。

- **挖孔 / 状态栏避让**：视频上方留一条与播放器同色的黑条，高度取
  `max(statusBars, displayCutout)`，状态栏图标在播放页切成白色、离开时还原。
  视频本体是干净的 16:9 矩形，摄像头开孔下面不会有画面或文字
- **控制栏只留必要信息**：进度条 + `00:03 / 05:33` + 播放/暂停 + 弹幕开关 + 倍速 +
  清晰度 + 全屏。「已缓冲 00:54」「拖动以跳转」这类说明文字整行删掉了，拖动进度时
  改在画面中央的气泡里显示目标时间
- **图标**：播放/暂停、全屏都是 `Canvas` 画的矢量图形，不是 `⏸` / `▶` 字符。
  这两个 Unicode 符号在 Android 上分别落进 emoji 字体和普通字体，一个渲染成彩色方块、
  一个是单色三角，看起来不像一对；现在两者同处 20dp 画布、同色同圆角
- **视频下方**：标题（最多 2 行）+ UP 主 + 状态 chips（弹幕数 / 离线可看），
  高度压到最小；再往下是简介 / 评论两个 tab（B 站同款的两段式结构）
- **竖屏投稿不旋转**：全屏时只有横向视频转横屏；竖屏视频保持竖屏铺满，
  否则只会得到两边黑边、画面更小。播放器区域本身也按视频真实比例（`dimension`）选高度，
  上限约可用高度的 62%，下方 tab 永远留得住
- **滚动收窗口**：在简介页或评论页向下滚动时，竖屏视频会连续收缩到 16:9 的占位高度，
  边看边翻内容；回到顶部自动展开
- **左右滑切换**：简介 / 评论用 `HorizontalPager`，tab 和滑动双向同步
- **加载有反馈**：解析地址显示「正在解析播放地址…」，解码器缺数据显示「缓冲中…」，
  都带 spinner。之前这两种情况屏幕上什么都没有，看起来就是卡死
- **后台预取让路**：打开播放页时 `PlaybackGuard` 置位，`PrefetchWorker` 在每个任务边界
  检查并 `retry()` 退出，离开播放页再恢复调度。预取和播放抢的是同一条带宽、同一个
  磁盘缓存，不让路就会出现「前台一直缓冲中」
- **全屏**：点右下角四角箭头走 `SENSOR_LANDSCAPE`，同时隐藏系统栏；返回键先退全屏再退出播放
  （`MainActivity` 已声明 `configChanges`，旋转不重建 Activity，播放状态不丢）
- **手势**：左半屏上下滑 = 亮度，右半屏上下滑 = 音量，横向滑 = 拖进度（中央提示气泡）；
  单击显隐控制栏，双击暂停/继续；播放中 4.5s 自动隐藏
- **清晰度 / 倍速**：用列表对话框而不是锚定下拉菜单 —— 下拉菜单在视频全屏面上要自己找窗口
  凭证，控制栏一自动隐藏锚点就没了；对话框点击区域大、行为稳定
- **清晰度切换**：重新取流并 seek 回原位置
- **续播**：`WatchHistory` 每 5s 落一次进度，再进同一视频从断点开始；
  但进度 ≥95% 视为看完，从头播
- **完整缓存优先**：`VodCache.isFullyCached` 为真时直接读本地、根本不发 `playurl` 请求，
  这是"离线打开要等几秒"的修复：以前总是先联网、等连接超时后才回退到缓存
- **看完才删缓存**：进度 ≥90% 才标记 `pendingDelete`，且真正删除发生在**离开播放页时**
  （播放中删文件会打断解码器）

## 弹幕

- 接口 `/x/v2/dm/wbi/web/seg.so`（WBI 签名，`type=1&oid={cid}&pid={aid}&segment_index=N`），
  按 6 分钟一段拉取，最多 20 段（覆盖 2 小时视频；`PrefetchEngine.MAX_SEGMENTS` 与
  `PlayerScreen.MAX_DANMAKU_SEGMENTS` 必须同步修改）。实测 `pid` 可以省略/传 0，只有 `oid`（cid）是必需的
- 返回的是 protobuf，`core/model/Danmaku.kt` 里是 AI 辅助实现的 wire-format 解码器
  （varint / length-delimited / fixed32 / fixed64），不引入 `protobuf-javalite` 与代码生成。
  段长度是不受信输入（CDN 错误页、写了一半的文件都会到这里），所以解码器校验每一段边界，
  畸形段丢弃而不是让整段弹幕静默消失
- 渲染用 Compose `Canvas` + `withFrameNanos` 逐帧驱动，位置直接读 `ExoPlayer.currentPosition`，
  **seek 之后弹幕自动跟着跳**（时间轴动画做不到这一点）
- 支持滚动弹幕（mode 1-3/6）与顶部/底部固定弹幕（5/4）。轨道用**防追尾**算法分配：
  新弹幕与同轨前一条不相撞的条件是前一条要有 `T * 新宽度 / (屏宽 + 前一条宽度)` 的先跑时间，
  用固定间隔会让长弹幕追上短弹幕；轨道全满时该弹幕丢弃而不是叠着画（B 站同样会丢）
- 每帧只遍历当前时间窗口内的弹幕（`progressMs` 有序 + 二分），不是全量扫描。
  一个 20 分钟视频有上万条弹幕，全量遍历会让整页掉帧
- 文字带 1px 黑描边保证在亮画面上可读
- **弹幕随视频一起缓存**：预取视频时把每段弹幕的原始字节写进 `files/danmaku/{cid}_{seg}.bin`
  （`DanmakuStore`），播放时先读本地、缺了才请求网络并落盘。所以飞行模式下缓存的视频
  **弹幕也还在**；删缓存时弹幕文件一起删
- 老缓存没有弹幕文件，`PrefetchWorker` 每次运行会挑 3 条缺弹幕的补上（`backfillDanmaku`），
  现有缓存会自动补齐
- 空分段也会写一个空文件，记下「这段没有弹幕」，避免每次打开都重新请求

## 简介与评论

视频下方是 B 站同款的两段式结构：一条 tab（简介 / 评论 N），下面是可滚动内容。

- **简介**：`/x/web-interface/wbi/view` 拿标题、简介、发布时间、播放量。竖屏投稿的像素尺寸
  也来自这里（`dimension`），用来决定播放器区域是竖屏还是 16:9。简介默认最多展开 4 行，
  超出显示「展开」、可再「收起」；高度随内容自适应，短简介不留白
- **评论**：`/x/v2/reply`（经典未签名接口，对风控最宽容），按热度排序、每页 20 条，
  滚到底自动加载下一页。楼中楼走 `/x/v2/reply/reply`，点「共 N 条回复」展开
- **评论图片**：`content.pictures` 里的图片评论在评论和楼中楼里显示缩略图——单图按原比例，
  多图最多 3 张、第 4 张起标「+N」，纯图片评论不会显示 `[图片]` 占位文字。点缩略图全屏查看：
  多图左右滑、双指缩放、放大后拖动、双击在 1×/2.5× 之间切换。
  右上角「保存」把**原图**写进相册 `Pictures/BiliSave`（Android 10+ 走 MediaStore 不需要权限，
  Android 8/9 首次保存时申请存储权限）
- **评论点赞**：评论区与楼中楼都支持点赞/取消点赞（`/x/v2/reply/action`，`action=1/0`）。
  点下去的瞬间拇指染色、放大并放出一次光环+粒子动画，计数同步变化；请求失败会回滚图标并说明原因
  （未登录 / 离线 / 被风控）。"我赞没赞过"取自服务端每条评论的 `action`，所以重开视频状态是准的。
  UP 主赞过的评论在点赞数旁边带一枚「UP主觉得很赞」标签（来源是服务端的 `up_action.like`）
- **评论缓存**：预取视频时把简介和评论第 1 页一起写进 `files/comments/`，离线打开先渲染
  缓存、再后台刷新。JSON 存储，一页约 20-40KB（相比视频的几百 MB 可以忽略）
- **配额独立**：评论缓存有自己的一条上限（关闭 / 20 / 50 / 100 / 200 MB），和视频配额互不影响
  —— 两者的"价值密度"差了两个数量级。每次写入后按修改时间从旧到新清理，不会超太多
- **头像策略**：评论头像**不落盘**（纯装饰，几千个小文件不值得），磁盘缓存显式禁用；
  加载失败时整个头像位直接移除、文字左对齐，而不是留一个灰圈。UP 主头像相反——
  它是视频身份的一部分，预取时下载到 `files/up_avatars/{mid}.img`，离线也在
- **删除联动**：删缓存时视频字节、弹幕、简介、评论一起删
- **相关推荐**：简介 tab 底部列出 `/x/web-interface/archive/related` 的结果（封面 / 时长 / 标题 /
  UP / 播放量），点击直接在栈顶打开该视频，返回回到上一个视频。列表**不写缓存**，离线时只显示一行
  提示、联网后自动加载；接口里「视频已失效」的占位条目会被过滤掉
- **失败文案**：离线且没有缓存时不再抛 `connection closed`，而是「当前没有网络，
  而这个视频没有缓存」

## UP 主空间

从简介里点 UP 主名字进入：头像、粉丝数、投稿视频网格（`/x/space/wbi/arc/search`，
WBI 签名，每页 25 条），点任意投稿直接进播放页。

这个接口是 B 站风控最严的几个之一，裸请求会返回 `-799 请求过于频繁`；App 带着
`buvid` + `bili_ticket` 去请求成功率高得多，失败时页面会明确提示而不是显示空列表。

## 网络热切换

系统网络回调在部分 ROM（实测 MIUI + VPN）上不可信：飞行模式下 `onLost` 不派发，
`NET_CAPABILITY_VALIDATED` 断网时仍为 `true`。所以在线状态**以请求成败驱动**
（`BiliHttp.await()` 的 `onFailure` → `NetworkMonitor.reportFailure()`），
用真实 HTTP 探测确认恢复（每 2 秒一次，连续 2 次成功才翻回在线），
再叠一个前台 10 秒心跳（否则"停在已加载的列表上断网"永远检测不到）。

`NetworkMonitor` 暴露成 `StateFlow<Boolean>`。播放页订阅它：断网期间加载失败的简介和评论，
在恢复联网后自动重新加载，不需要退出重进。

## 不感兴趣

长按推荐卡片 → 「不感兴趣」，语义是**减少相似内容**（不是只屏蔽这一条）：

1. 本地立即隐藏该 UP 主的全部卡片
2. `DislikeStore` 记录被屏蔽的 UP 主，`PrefetchQueue` 会跳过它们，**不会消耗磁盘和流量**
3. 同时调用 B 站官方的 `POST /x/web-interface/feedback/dislike`
   （`reason_id=2` = 不想看此 UP 主，与 PC 网页端同一个接口），让服务端也减少推荐

上报是 best-effort：失败只影响服务端偏好，本地屏蔽不受影响。设置页可查看数量并清空。

## 版本与发布

- 版本规则见 [`docs/VERSIONING.md`](docs/VERSIONING.md)：**0.x 阶段，MINOR 加功能并允许破坏，
  PATCH 只修 bug**；`versionCode = major * 10000 + minor * 100 + patch`（`0.2.1` → `201`）。
- 变更记录见 [`CHANGELOG.md`](CHANGELOG.md)（Keep a Changelog 格式，按 SemVer 分组）。
- 路线图与决策不再单独维护文档，未完成项直接列在下方「[待办](#待办)」。
- 最近一轮缺陷审查（63 条）见 [`docs/BUG_AUDIT_2026-12.md`](docs/BUG_AUDIT_2026-12.md)。
  截至 0.7.6，P0（8 条）与 P1（26 条）已全部修复，P2/P3 的剩余项在该文档里逐条标注了状态。

## 构建与安装

```powershell
git clone https://github.com/Drawviship/bilibiliSave.git
cd bilibiliSave
.\gradlew.bat :app:assembleDebug
adb install -r app\build\outputs\apk\debug\app-debug.apk
```

需要 JDK 17+ 与 Android SDK（`compileSdk 37.2`）。Gradle 默认直连 Maven/Google 仓库；
如果你的网络需要代理，把代理配置写在 `~/.gradle/gradle.properties`（不要提交到仓库）。

**注意**：`compileSdk = 37` + `compileSdkMinor = 2` 需要 `platforms;android-37.2`：

```powershell
# sdkmanager 的分号参数会被 PowerShell/cmd 拆开，用 package_file 最稳
Set-Content pkg.txt 'platforms;android-37.2'
& "$env:ANDROID_HOME\cmdline-tools\latest\bin\sdkmanager.bat" --package_file=pkg.txt
```

登录态：在 App 内「设置 → 扫码登录」用哔哩哔哩 App 扫码即可。Cookie 落在
`BiliCookieJar` 的 `cookies_v1` 字段（`shared_prefs/bili_cookies.xml`），格式为每行 `name\tvalue`。

## 已知限制

- 推荐流接口若 Web 端 `wbi/index/top/feed/rcmd`，翻页参数一旦异常易触发风控（`-352`）。
- 1080P 以上需要登录；未登录只能拿到 720P 以下。
- 预取按整条下载：B 站 DASH 是单文件 + SegmentBase，无法「只缓存前 30 秒」。
- 单条 1080P 视频可能达到 200-500MB，20 分钟上限仍可能一条吃掉 1/6 配额。
- 配额修改即时生效（`AdaptiveEvictor` 每次决策都读当前上限，`VodCache.updateQuota()` 立即 trim）。
- 弹幕只渲染滚动与顶部/底部三种，高级弹幕（JSON 定位）与 BAS 弹幕跳过。
- `playurl` 返回的 CDN 列表不保证可用：P2P（`*.mcdn.bilivideo.cn`）和新的边缘节点
  （`*.edge.mountaintoys.cn`）在部分运营商网络下直接拒绝连接。播放优先选常见的
  `*.bilivideo.com`，连不上时按 `baseUrl` + `backupUrl` 候选自动换源；全部候选都不可用才会报错
- 后台播放依赖通知权限（Android 13+）；拒绝后播放仍继续，只是通知栏不显示控制条。
- 评论图片**不随预取落盘**：预取只缓存评论文字（图片只是 URL），所以断网时没看过的图片显示
  「图片未加载」，看过的图片由 Coil 的磁盘缓存兜住。一个图片评论几百 KB，塞进评论配额会把
  整页文字挤掉。
- 未做 `gaia` 风控绕过，遇到 `-352` 明确报错而不是硬闯。

## 待办

- 画中画、连播（自动下一P）
- 预取单条体积上限、充电/电量约束
- 动态（关注时间线）
- 手动下载、缓存导出导入、订阅式预取
- 弹幕发送（`/x/v2/dm/post`，需 WBI + csrf，需单独评估）
- ~~竖屏 Story 流~~（已放弃）

## 参与贡献

欢迎大佬fork这个项目，本人由于学业繁忙加之知识浅薄，没有能力专业维护本项目

## 许可证

Copyright (C) 2026 Drawviship

本项目以 [GNU General Public License v3.0](LICENSE) 发布。你可以自由使用、修改和分发本软件，
但分发修改版时必须同样以 GPL-3.0 公开源代码，且本软件不提供任何担保。

## 免责声明

所有视频、弹幕、评论内容的版权归原权利人所有。本软件只提供播放与本地缓存能力，不存储、
不分发任何内容，也不代表哔哩哔哩官方立场。使用本软件产生的一切后果由使用者自行承担。


