## 改动点

<!-- 逐条列出改了什么、为什么改，以及涉及的平台线（Android / Windows / Linux / Lumia / Walkman / Spec）；哪怕是小改动也写清楚，让 reviewer 一眼看懂。 -->

## 目标分支

> 本仓库采用单主干模式（默认合入 `GuitaristRin/Ncrust` 的 `master`）；通过 fork 贡献时请基于最新 `master` 独立开分支。

- [ ] 目标仓库与分支已确认（默认合入 `GuitaristRin/Ncrust` 的 `master`）
- [ ] 已与最新目标分支同步（rebase / merge）
- [ ] 一个 PR 只聚焦一件事，且提交遵循仓库 Commit Convention（Android 无 scope，其余带 `(windows)` / `(linux)` / `(lumia)` / `(walkman)` / `docs(spec)`）
- [ ] 已关联 Issue 并完成 `/claim` 认领（见「关联材料」）

## 验证

| 检查项 | 命令 | 结果 |
| :--- | :--- | :--- |
| <!-- 例：Android 单测 / Windows Core 单测 / Linux cargo test / 笔记与链接校验 --> | <!-- `<实际命令>` --> | <!-- 通过 / 未运行（原因） --> |

<!-- 未运行的检查必须如实写原因，不得留空或声称通过；严格区分「编译通过 / 单元测试 / 模拟器 / 真机实测 / 真实账号实测」。 -->

## 关联材料

- 关联 Issue：#<N>（必填；未走 Issue 流程的在此说明原因）

<!-- 合并时自动关闭 Issue：另起一行写纯文本 Closes #<N> 或 Fixes #<N>，不要放进反引号或代码块，否则 GitHub 不会识别。 -->
- 跨端规格 / 夹具：`spec/...`（如涉及协议、加密、音质、队列、歌词、权益或更新规则）
- 决策笔记：`.agents/notes/...`（如涉及架构、协议、安全、发布或防回归长期约束）
- 缺陷记录：`docs/bug-records/...`（如为缺陷修复）
- 开发计划：`docs/plans/...`（如涉及复杂任务前置计划）

## 安全与仓库自查

- [ ] 不含真实凭据、网易 `MUSIC_U` Cookie、签名私钥（`keystore.properties` / `*.pfx` / `*.jks`）、`benchmark/cookie.secret` 或用户隐私
- [ ] 不含构建产物、缓存、`.artifacts/` 或本地私有目录（`.local/`、`.zcode/` 等）
- [ ] 若涉及跨端协议或业务规则：已遵循「先改 `spec/`、各端直接引用夹具不复制」，并已说明其余平台线的跟进状态
- [ ] 文档相对链接（`check-docs-links.mjs`）与决策笔记格式（`verify-agent-notes.mjs`）校验通过
