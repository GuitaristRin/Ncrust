# Bug 记录目录规则

进入 `docs/bug-records/` 前，先读取 `.agents/skills/bug-record/SKILL.md`。

## 放置规则

- 一条 Bug 一篇 Markdown：`yyyy-mm-dd-BUG-XX-<slug>.md`；按平台线细分时可选用 `A-XX`（Android）、`W-XX`（Windows）、`L-XX`（Linux）、`M-XX`（Lumia / Walkman）或 `X-XX`（跨端协议 / `spec/` 待归因），与 `bug-record` Skill 体系保持一致。
- 集中测试索引或零缺陷核查记录以 `yyyy-mm-dd-<主题>.md` 存放，不占用编号序列。
- 建新编号前先列目录确认下一个可用编号；同一问题复发补充到原记录，不另立新号。

## 写入规则

- 严格区分已验证事实与待实测推断（并注明来源：源码走读 / 单元测试 / 模拟器 / 真机 / 真实账号）；未运行的检查不得写成通过。
- 修复在**同一篇**记录内追加 `## 解决记录`（解决日期、思路与取舍、真实命令与验证结果、提交/PR 链接），并同步更新轮次测试索引表。
- 正文使用中文，绝不包含网易 `MUSIC_U` Cookie、签名私钥、测试账号凭据或个人隐私。
- 若沉淀为长期架构或防回归约束，另在 `.agents/notes/implemented/bug-fix/` 记决策笔记并互链；公开问题追踪仍以主仓 `GuitaristRin/Ncrust` 的 GitHub Issues 为准。
