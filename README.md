# bilibiliSave

一个 **Android 单端** 的 B 站第三方客户端。与常见竞品不同，它的核心特色不是「刷得更爽」，而是
**推荐流驱动的自动预缓存**：首页推荐流每次刷新后，后台把队首若干条视频（DASH 视频流 + 音频流）
整条写入本地磁盘缓存，点开即秒开，断网也能看。交互遵循 B 站传统观看模式（信息流 → 播放页），
不做抖音式全屏竖滑。

> **用途声明**：本项目仅作者个人自用、本地构建、不公开分发、不上架。不实现番剧解锁、
> 批量搬运、验证码绕过等能力。B 站接口文档仓库 `bilibili-API-collect` 已于 2026-01 收律师函关停，
> `PiliPala` 于 2025-07 收侵权告知函停更，公开发布此类似项目存在明确法律风险。

## 当前状态（可用）

| 能力 | 状态 |
|---|---|
| 首页推荐流（双列、翻页、封面/时长/UP/播放量） | ✅ 已接通真实接口 |
| 登录态（Cookie 持久化，1080P+ 可用） | ✅ 已验证（Lv6 账号返回 1080P/1080P+） |
| DASH 播放（音视频分离 → `MergingMediaSource`） | ✅ 真机播放正常 |
| 推荐流自动预缓存（前 N 条整条落盘） | ✅ 已落盘 1.5GB+ / 14 条 |
| 缓存元数据持久化 + 断网离线播放 | ✅ 飞行模式验证通过 |
| 离线模式列表（断网时展示已缓存内容） | ✅ 已实现 |
| 缓存管理页（占用统计、排序、单条删除、清空） | ✅ 删除一条实测释放 172MB |
| 预取策略设置（开关/条数/时长上限/Wi-Fi/配额） | ✅ 生效（关掉后不再预取） |
| 不感兴趣（本地屏蔽类似内容 + 上报 B 站） | ✅ 已实现（长按卡片） |
| 扫码登录 UI / 弹幕 / 竖屏 Story / 搜索 / 评论 | ⏳ 待实现 |

## 技术栈

- Kotlin 2.4.21 + Jetpack Compose（Material3），单模块 `:app`，包内分层
- Gradle 9.9.2 / AGP 9.5.2 / compileSdk 37.2 / minSdk 26 / targetSdk 36
- media3 1.11.1：ExoPlayer + `SimpleCache` + `CacheDataSource` + `CacheWriter`
- OkHttp 5.5.1、kotlinx-serialization 1.13.0、Coil 3.6.3
- 未引入 Koin / Room（首版手工 ServiceLocator + SharedPreferences，后续替换）

### 为什么不是 Flutter / KMP

可复用的 B 站生态轮子（media3 播放、`DanmakuFlameMaster` 弹幕、bilimiao2 的接口与 gRPC 实现）
全部是 JVM/Android。Flutter 侧的 PiliPala 已停更归档，且 media3 的磁盘缓存/预加载需要自写平台通道；
单端项目引入 KMP 只增加复杂度（bilimiao2 的 "KMP" 实为 JVM-only）。

## 目录结构

```
app/src/main/java/app/bilibilisave/
├── core/
│   ├── model/      FeedItem、PlayInfo（FlexibleLongSerializer 兼容 "12:34" 与秒数）
│   └── net/        BiliConstants、BiliCrypto（WBI/appkey 签名）、WbiSigner、
│                   BiliCookieJar、BiliHttp、ApiResponse
├── data/           BiliApi（recommend / playUrl / ensureBuvid）
├── media/cache/    VodCache（SimpleCache 单例）、Prefetcher、CachedMeta(Store)、CacheSettings
├── di/             ServiceLocator
└── ui/             theme / feed / player / cache（缓存管理）/ settings
```

## 核心设计：推荐流自动缓存

1. **只缓存字节，绝不缓存 URL。** B 站 `playurl` 的 `baseUrl` 带签名，约 120 分钟过期。
   `VodCache` 用稳定 key（`v_{bvid}_{cid}_{qn}` / `a_{bvid}_{cid}_{audioId}`）写入
   `MediaItem.setCustomCacheKey`，URL 变了也能命中旧字节。
2. **两级**：播放时 `CacheDataSource` 边播边写（L2）；推荐流加载后 `Prefetcher` 主动整条下载（L3），
   并发 2 路，跳过 >20 分钟的视频，`LeastRecentlyUsedCacheEvictor` 默认上限 3GB。
3. **离线可播**：`CachedMetaStore` 持久化 playurl 的 URL 与 cacheKey。断网时 `playUrl` 失败，
   播放页回退到元数据构造 `MediaItem`；`CacheDataSource` 发现缓存完整就直接读盘，不发起网络请求。
4. **离线入口**：`FeedViewModel` 请求失败且磁盘有缓存时，用元数据渲染列表并提示「离线模式」。
5. **策略可控**：`CacheSettings` 控制自动预缓存开关、每次条数、单条时长上限、仅 Wi-Fi、
   磁盘配额；`Prefetcher` 每次调用前读取，`ServiceLocator.isUnmetered()` 做网络类型判断。
   配额在 `SimpleCache` 构造时固定，所以改配额需重启 App（设置页已明确标注）。

## 界面

- **推荐**：双列信息流，点开进入播放页，**长按卡片**标记「不感兴趣」
- **缓存**：占用进度条、待看/已看分区（含后台待下载数）、按最近或大小排序、单条删除、
  清空全部、点条目直接播放
- **设置**：预取策略、磁盘配额、不感兴趣列表管理

## 不感兴趣

长按推荐卡片 → 「不感兴趣」，语义是**减少相似内容**（不是只屏蔽这一条）：

1. 本地立即隐藏该 UP 主的全部卡片
2. `DislikeStore` 记录被屏蔽的 UP 主，`PrefetchQueue` 会跳过它们，**不会消耗磁盘和流量**
3. 同时调用 B 站官方的 `POST /x/web-interface/feedback/dislike`
   （`reason_id=2` = 不想看此 UP 主，与 PC 网页端同一个接口），让服务端也减少推荐

上报是 best-effort：失败只影响服务端偏好，本地屏蔽不受影响。设置页可查看数量并清空。

## 构建与安装

```powershell
# 首次需要本地代理下载依赖（gradle.properties 已配置 127.0.0.1:7890）
.\gradlew.bat :app:assembleDebug
adb install -r app\build\outputs\apk\debug\app-debug.apk
```

**注意**：`compileSdk = 37` + `compileSdkMinor = 2` 需要 `platforms;android-37.2`：

```powershell
# sdkmanager 的分号参数会被 PowerShell/cmd 拆开，用 package_file 最稳
Set-Content pkg.txt 'platforms;android-37.2'
& "$env:ANDROID_HOME\cmdline-tools\latest\bin\sdkmanager.bat" --package_file=pkg.txt
```

登录态：当前版本通过 `adb` 注入 `shared_prefs/bili_cookies.xml`（扫码登录 UI 尚未实现）。
Cookie 落在 `BiliCookieJar` 的 `cookies_v1` 字段，格式为每行 `name\tvalue`。

## 已知限制

- 推荐流接口为 Web 端 `wbi/index/top/feed/rcmd`，翻页参数一旦异常易触发风控（`-352`）。
- 1080P 以上需要登录；未登录只能拿到 720P 以下。
- 预取按整条下载：B 站 DASH 是单文件 + SegmentBase，无法「只缓存前 30 秒」。
- 单条 1080P 视频可能达到 200-500MB，20 分钟上限仍可能一条吃掉 1/6 配额。
- 配额修改需重启 App 才生效。
- 未做 `bili_ticket` / `gaia` 风控绕过，遇到 `-352` 明确报错而不是硬闯。

## 待办（按里程碑）

- M1.5 扫码登录 UI、Cookie 过期处理
- M4 弹幕：`/x/v2/dm/wbi/web/seg.so` protobuf 解析 + `DanmakuFlameMaster` 渲染
- M5 竖屏 Story 流：`app.bilibili.com/x/v2/feed/index/story` + `VerticalPager`
- M3.5 预取改为 WorkManager（后台/充电/电量约束、跨进程存活）、单条体积上限
- M6 搜索 / UP 空间 / 评论 / 动态 / 收藏历史
- M7 画中画、后台播放（`MediaSessionService`）、投屏
