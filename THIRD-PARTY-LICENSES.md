# 第三方组件与许可证

bilibiliSave 本体以 **GPL-3.0** 发布（见 [`LICENSE`](LICENSE)）。软件同时链接了下列第三方组件，
它们各自的许可证如下。

**为什么单独写这份文件**：`app/build.gradle.kts` 里的
`packaging.resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"` 会把 Apache-2.0 的许可声明文件
从 APK 中剔除，于是安装包里只剩 androidx 自己的几份 `LICENSE.txt`。Apache-2.0 第 4(d) 条要求
分发衍生作品时保留 NOTICE / 许可声明，所以这份清单是随每个 Release 一并提供的合规声明。

所有依赖均为 **Apache-2.0**，与 GPL-3.0 兼容（Apache-2.0 与 GPLv3 互相兼容）。
未引入任何 GPL/LGPL/MPL/CDDL 或闭源二进制依赖。

| 组件 | 用途 | 许可证 | 版权 |
|---|---|---|---|
| [AndroidX Core KTX](https://developer.android.com/jetpack/androidx) | 基础 KTX 扩展 | Apache-2.0 | © The Android Open Source Project |
| [AndroidX Activity Compose](https://developer.android.com/jetpack/androidx) | `ComponentActivity` / `setContent` | Apache-2.0 | © The Android Open Source Project |
| [AndroidX Lifecycle](https://developer.android.com/jetpack/androidx) | ViewModel / 生命周期 | Apache-2.0 | © The Android Open Source Project |
| [AndroidX WorkManager](https://developer.android.com/jetpack/androidx) | 后台预取任务调度 | Apache-2.0 | © The Android Open Source Project |
| [AndroidX Navigation Compose](https://developer.android.com/jetpack/androidx) | 已引入但导航仍走手写返回栈（`ui/App.kt`）；当前无 import，计划后续迁移 | Apache-2.0 | © The Android Open Source Project |
| [Jetpack Compose](https://developer.android.com/jetpack/compose)（ui / foundation / material3 / material-icons-core，经 BOM 管理） | 全部 UI | Apache-2.0 | © The Android Open Source Project |
| [AndroidX Media3](https://developer.android.com/media/media3)（exoplayer / exoplayer-dash / ui / session / datasource-okhttp） | DASH 播放、`SimpleCache`、`MediaSessionService` | Apache-2.0 | © The Android Open Source Project |
| [Kotlin / kotlinx.coroutines / kotlinx.serialization](https://kotlinlang.org) | 语言运行时、协程、JSON 序列化 | Apache-2.0 | © JetBrains s.r.o. and Kotlin Programming Language contributors |
| [OkHttp](https://square.github.io/okhttp/) | HTTP 客户端（含媒体下载数据源） | Apache-2.0 | © Square, Inc. |
| [Okio](https://square.github.io/okio/) | OkHttp 的 I/O 层（传递依赖） | Apache-2.0 | © Square, Inc. |
| [Coil 3](https://coil-kt.github.io/coil/)（coil-compose / coil-network-okhttp） | 封面与头像加载 | Apache-2.0 | © Coil Contributors |
| [ZXing Core](https://github.com/zxing/zxing) | 本地渲染登录二维码 | Apache-2.0 | © ZXing Authors |
| [AndroidX Graphics Path](https://developer.android.com/jetpack/androidx) | 由 Compose 间接引入（APK 内唯一的原生 `.so`） | Apache-2.0 | © The Android Open Source Project |

## 未被打包的声明

`gradle/libs.versions.toml` 中声明了 Room、Koin、DataStore，但
`app/build.gradle.kts` 的 `dependencies` 并未引入它们，因此上述组件**不进入 APK**，也就不在
本清单的责任范围内。保留声明只是为了后续可能的迁移，不影响分发合规性。

## 图标与品牌素材

应用图标（`res/drawable/ic_launcher_foreground.xml`）与主题色为**本项目自绘**，但配色
（`#FB7299`）与播放页部分图标的几何形状参考了哔哩哔哩官方客户端的视觉风格。相关商标与
图形著作权归上海幻电信息科技有限公司所有，本项目不以任何方式主张其权利。详见 README 的
免责声明一节。

## 如何更新

改了 `gradle/libs.versions.toml` 或 `app/build.gradle.kts` 的依赖后：

```powershell
.\gradlew.bat :app:dependencies --configuration releaseRuntimeClasspath
```

对照输出增删本表，并同步更新每个 Release 的说明。
