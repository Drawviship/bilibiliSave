# 版本号与发布规则

本文是这个仓库**唯一的版本号规则来源**。`app/build.gradle.kts` 是版本号的唯一事实来源，
README / CHANGELOG 只能引用，不能各自定义。

## 1. 版本号格式

```
MAJOR.MINOR.PATCH[-预发布标识]
```

- 主体三段数字，禁止四段、禁止日期版本（`2026.12`）、禁止 `v` 前缀出现在 `versionName` 里
  （`v` 只出现在 git tag 上）。
- `versionName` 与 git tag 一一对应：tag = `v` + versionName。
- debug 包的 `-dev` 后缀由 `build.gradle.kts` 的 `versionNameSuffix` 自动加，不要手写进 `versionName`。

## 2. 语义（0.x 阶段的特例）

通用 SemVer 在 0.x 阶段的"任何改动都可能破坏兼容"过于宽松，本仓库按**用户可感知的影响**判定：

| 变更类型                 | 0.x 阶段                        | 1.0 之后 | 例子                      |
| -------------------- | ----------------------------- | ------ | ----------------------- |
| 只修 bug，不改行为契约        | PATCH                         | PATCH  | 修 AUD-01 的 40s 超时       |
| 新增用户可见能力             | MINOR                         | MINOR  | 后台播放、搜索页、分P 切换          |
| 修改既有行为/默认值/交互        | MINOR                         | MINOR  | 预取默认条数 8→5、推荐源默认值       |
| 移除或废弃一个能力            | MINOR                         | MAJOR  | 放弃 Story 流（本次 ADR-001）  |
| 破坏缓存/存储格式且**不提供迁移**  | MINOR（必须写进 CHANGELOG "需清理缓存"） | MAJOR  | 改 `CachedMeta` 的 key 结构 |
| 破坏缓存/存储格式但**提供自动迁移** | PATCH（迁移本身是修复）                | MINOR  | 给索引加 `schemaVersion` 字段 |
| 仅内部重构、无行为变化          | PATCH                         | PATCH  | 拆 `PlayerScreen.kt`     |
| 只改文档/注释/构建脚本         | 不单独发版，随下一个版本进 CHANGELOG       | 同左     | README 订正               |

判定顺序：先问"用户会不会感知到行为变了"，再问"旧数据还能不能用"。
两者都否 → PATCH；任一为是 → 至少 MINOR。

## 3. `versionCode` 规则

```
versionCode = MAJOR × 10000 + MINOR × 100 + PATCH
```

| versionName | versionCode |
| ----------- | ----------- |
| 0.2.0       | 200         |
| 0.2.1       | 201         |
| 0.3.0       | 300         |
| 1.0.0       | 10000       |
| 1.4.2       | 10402       |

约束：

1. **正式版本之间只能严格递增**，上限 2,000,000,000（预发布按第 2 条与目标版同码）。
2. **预发布不参与升级链**：`0.3.0-rc.1` 的 `versionCode` 与目标正式版相同（300），只在
   `versionName` 上加 `-rc.1`。本项目不上架应用商店、通过 GitHub Releases 分发 APK，同码覆盖是允许的；
   这样既不用为 rc 发明第二套编码，也不会出现"rc 码大于正式版导致无法覆盖"的坑。
   只有确实需要 rc 之间区分安装时，才把目标版本降一档 Patch 发（例：先发 `0.2.9-rc.1`，再发 `0.3.0`）。
3. **一次发布只有一个版本号**：同一次 release 不允许 debug 与 release 使用不同的主体版本
   （debug 只允许 `-dev` 后缀差异）。
4. 历史包袱：`0.2.0` 实际发布时 `versionCode=2`。自本规则生效起 `0.2.0` 记为 **200**，
   下一次发版至少 201；Android 侧 2 → 200 是正常升级，不会造成降级安装失败。

发布前自检（值必须等于公式，写进 PR/commit 描述）：

```powershell
# 打印当前值，人工核对公式
Select-String -Path app\build.gradle.kts -Pattern 'versionCode|versionName'
```

## 4. 分支、提交与标签

- 分支：`master` 保持可构建；改动走短生命周期分支 `fix/<aud-id>-<slug>`、`feat/<slug>`。
  项目不直接提交 master，**发版提交必须是独立 commit**。
- 提交信息：Conventional Commits，type ∈ `feat|fix|perf|refactor|docs|test|build|chore`，
  scope 用模块名：`feed|player|cache|net|auth|ui|docs|build`。
  例：`fix(cache): keep lastSeenAt on prefetch save (AUD-02)`。
- 每个修复提交在标题或正文里引用审计编号（`AUD-xx`），便于回溯。
- 标签：annotated tag，格式 `vX.Y.Z`，打在**发版提交**上：

```powershell
git tag -a v0.2.1 -m "bilibiliSave 0.2.1"
git show v0.2.1 --stat
```

- 标签一旦推送不得移动/删除；发错了就发下一个 PATCH。

## 5. CHANGELOG 规则

- 仓库根 `CHANGELOG.md`，格式遵循 [Keep a Changelog](https://keepachangelog.com/zh-CN/1.1.0/)。
- 分类固定：`新增 / 变更 / 修复 / 移除 / 安全 / 需清理缓存`。
- 开发期所有改动先写进 `## [未发布]`；发版时把该段改名为 `## [X.Y.Z] - YYYY-MM-DD`，
  并补上版本链接。
- 每条修复写**用户可感知的结果**，不写实现细节：
  - 好：`修复长视频预取必然超时失败（40s 整轨超时）`
  - 差：`把 callTimeout 改成 0`
- 破坏性变更必须显式写 `### 需清理缓存`（或"自动迁移"），否则发版检查不通过。

## 6. 兼容性边界（什么算"破坏"）

按"用户数据"排序，越靠前越不能随便改：

1. **缓存内容本身**：`files/vod_cache` 的 key 结构（`v_{videoKey}_{cid}_{qualityId}`）、
   `CachedMeta` 字段、`cached_meta.json` 格式。
2. **sidecar**：`files/danmaku/{cid}_{segment}.bin`、`files/comments/*.json`、`files/up_avatars`。
3. **队列与偏好**：`bili_prefetch`（`prefetch_queue_v1`）、`bili_cache_settings`、
   `bili_cookies`（`cookies_v1`）、`bili_watch_history`（`watch_history_v1`）、`bili_dislike`、`bili_account`。
4. **接口契约**：无对外 API；唯一"契约"是 B 站接口，随时可能变。

规则：

- 任何持久化结构改动**必须**同时改版本标识（建议新增字段）：
  - `CachedMeta` 增加 `schemaVersion: Int = 1`，写入时带当前版本，读取时按版本分支迁移；
  - 队列仍用 `prefetch_queue_v1`，结构变动则改 `_v2` 并写一次性迁移；
  - prefs 同样用 `_v1` 后缀，禁止就地改语义。
- 能自动迁移的走 PATCH，并在启动时迁移 + 删除旧键；不能迁移的走 MINOR，CHANGELOG 写"需清理缓存"，
  且 App 内提供"清理全部缓存"的显眼入口（已有）。
- 不要为了省事把"改结构"塞进 PATCH：用户升级后缓存页空白会被当成 bug 报上来（开发者自己也是用户）。

## 7. 发布检查清单

发版前逐项核对：

1. [ ] `CHANGELOG.md` 的 `[未发布]` 已改为 `[X.Y.Z] - 日期`，分类齐全，"需清理缓存"已确认。
2. [ ] `app/build.gradle.kts` 的 `versionName` / `versionCode` 符合公式与上表。
3. [ ] 覆盖安装成功（`adb install -r`，验证 versionCode 递增）。
4. [ ] 若涉及缓存/存储：升级安装后旧缓存仍能打开；或在 CHANGELOG 明示需清理。
5. [ ] git 工作区干净，发版提交独立（`chore(release): X.Y.Z`）。
6. [ ] 打 annotated tag `vX.Y.Z` 并确认 `git show` 指向该提交。

## 8. 节奏

- 默认**功能批次发 MINOR，修复批次发 PATCH**，不为单个修复单独发版（除非 P0 阻断且用户当天要用）。
- 每个 MINOR 之前跑一次"稳定性收口"：把 P0/P1 审计项清零再动新功能。

