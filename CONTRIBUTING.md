# 参与贡献

感谢你愿意改进 bilibiliSave。这个项目是单模块 Android 应用，代码都在
`app/src/main/java/app/bilibilisave/`，没有复杂的构建链。

## 环境

- JDK 17+
- Android SDK：`platforms;android-37.2`（`compileSdk = 37` + `compileSdkMinor = 2`）
- 设备或模拟器：Android 8.0（API 26）及以上

```powershell
.\gradlew.bat :app:assembleDebug
adb install -r app\build\outputs\apk\debug\app-debug.apk
```

如果 Gradle 下载依赖需要代理，把配置写在 `~/.gradle/gradle.properties`
（`systemProp.http.proxyHost` 等），不要提交到仓库。

## 提交前

1. `.\gradlew.bat :app:assembleDebug` 必须通过；涉及缓存/预取/播放的改动，请在真机覆盖安装验证。
2. 涉及缓存键、`CachedMeta` 结构、评论/弹幕存储格式的改动，先读 [`AGENTS.md`](AGENTS.md)
   的「缓存设计」与「踩过的坑」，并在 PR 描述里说明兼容与迁移策略。
3. 不要提交：`local.properties`、`*.jks` / `*.keystore`、`signing.properties`、
   `.tmp/`、任何真实 cookie 或账号截图。

## 分支与提交信息

- 分支：`feat/<slug>`、`fix/<aud-id>-<slug>`、`docs/<slug>`，保持短生命周期。
- 提交信息用 Conventional Commits：`type(scope): subject`，
  type ∈ `feat|fix|perf|refactor|docs|test|build|chore`，
  scope 用模块名：`feed|player|cache|net|auth|ui|docs|build`。
- 版本号规则见 [`docs/VERSIONING.md`](docs/VERSIONING.md)，由维护者在发版时统一修改，
  PR 不要自行改 `versionName` / `versionCode`。

## 不接受的改动

以下内容与项目定位冲突，PR 会被直接关闭：

- 番剧 / 付费内容的解锁或绕过
- 批量搬运、批量下载、账号池、自动化养号
- 验证码自动识别、`buvid_fp` 伪造、gaia 挑战破解、任何风控规避
- 上传用户 cookie、设备指纹或观看记录到第三方服务
- 引入闭源二进制依赖或来源不明的预编译库

## 行为准则

- 对事不对人，技术分歧用数据与代码路径说明。
- 不要催促维护者合并；这是一个业余时间维护的项目，没有 SLA。
- 提交 issue 时请附上设备型号、Android 版本、App 版本（设置页「关于」）与复现步骤。
