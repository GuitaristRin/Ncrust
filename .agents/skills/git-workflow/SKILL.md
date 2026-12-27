---
name: git-workflow
description: 开工前 Issue 查重与认领、Git 提交信息、分支模型、原子提交、敏感信息防护与安全推送/PR 交付规范。当需要在开始开发任务前查重、新建或认领 Issue，或需要创建分支、暂存提交、编写 commit message、核对推送目的地、处理脏工作区、提交或更新 Pull Request 时使用。
---

# Git 提交、分支与安全交付规范

本 Skill 规定日常开发的 Git 协作规范与安全推送红线。开工前的 Issue 查重、认领状态判定与认领评论格式见 [references/issue-intake.md](references/issue-intake.md)；涉及复杂推送核验、fork 双仓、脏工作区 worktree 隔离或固定 SHA 先审后推时，按需阅读 [references/safe-delivery.md](references/safe-delivery.md)。

## 1. Issue 先行与认领（开工前必做）

会改动仓库的任务（代码、测试、文档、配置、CI、依赖）先在**目标主仓库**完成 Issue 查重与认领，再动手；纯咨询、只读调研与独立审查不需要 Issue。本流程以主仓库启用 Issue 为前提：仓库未启用 Issue、没有远端或不由 GitHub 托管时，经用户同意后在仓库 `AGENTS.md` 声明替代的任务入口，之后不再逐次豁免。除此之外，仅当用户在当前任务中明确要求跳过时才可豁免，并在交付报告中写明。查重命令、认领状态判定表与认领评论格式见 [references/issue-intake.md](references/issue-intake.md)。

- **查重**：按关键词检索全部状态的 Issue，同时核对开放 PR 与任务分支；有人不开 Issue 直接提 PR 同样算「已在做」。
- **无 Issue → 先建再认领**：按仓库 Issue 模板起草；新建 Issue 与认领评论都是对外发布动作，草稿先经用户确认再发，用户已在当前任务明确授权直接发布时除外。
- **有 Issue → 先看认领状态**：无人认领则认领后开工；已被他人认领且在推进则**不开工**，向用户报告 Issue 编号、认领人与关联 PR；长期无进展的认领，先评论询问，不擅自接管。
- **认领方式**：在 Issue 下评论 `/claim` 并写明任务分支与范围，以评论为准，不依赖仓库写权限；放弃时评论 `/unclaim`。
- **全程回链**：任务分支优先带 Issue 编号（`<type>/<N>-<主题>`，如 `feat/123-topic`），commit footer 与 PR 描述用 `Closes #<N>` / `Refs #<N>` 关联。

## 2. 授权边界（默认规则，以仓库 `AGENTS.md` 为准）

- **只读优先**：单独咨询、规划或独立代码审查保持只读，不修改文件、不执行写类 Git 操作。
- **提交与推送授权**：未经用户明确要求或仓库 `AGENTS.md` 明确授权，不擅自执行 `git commit`、`git push`。
- **提 PR 前先询问**：新建 PR（含草稿）、重开 PR 或向已有开放 PR 的来源分支推送新提交前，先向用户写明**仓库、来源分支、目标分支与操作**并获明确同意（用户已明确指示本次具体 PR 操作时直接执行；仅同意开发计划不算自动同意提 PR）。
- **破坏性操作红线**：合并 PR、强推（`--force`）、改写已发布历史（rebase/reset 已推提交）、删除远端分支等操作必须获得另行明确授权。

## 3. Commit Message 规范（Conventional Commits）

```text
<type>(<scope>): <中文摘要>

- 可选正文：逐条说明具体变更、原因与影响范围

Footer（如 Closes #123）
```

常用 `type`：

| type | 说明 |
| :--- | :--- |
| `feat` | 新功能 |
| `fix` | 修复缺陷 |
| `docs` | 文档变更 |
| `refactor` | 重构（既非新功能也非修 Bug） |
| `perf` | 性能优化 |
| `test` | 增加或修改测试 |
| `style` | 纯代码格式（不影响逻辑） |
| `chore` | 构建、脚本、工具或依赖调整 |
| `ci` | CI/CD 工作流与仓库治理配置 |

`scope` 按当前仓库的实际模块或目录命名（如 `server`、`web`、`db`、`skills`、`docs`、`ci`）。

示例：

```text
feat(auth): 增加滑动令牌轮换支持

- 在刷新接口签发新访问令牌并吊销旧会话
- 补充过期与并发刷新单元测试

Closes #42
```

## 4. 分支模型与命名

推荐双主干集成模式（单主干项目可将 `preview` 替换为 `main`）：

| 分支类型 | 命名格式 | 用途说明 |
| :--- | :--- | :--- |
| 生产主分支 | `main`（或 `master`） | 始终保持可部署状态，由维护者从集成分支合入 |
| 集成分支 | `preview`（若启用） | 日常功能 PR 的默认合入目标，禁止直接作为任务分支推送 |
| 功能分支 | `feat/<主题>` | 新功能开发，关联 Issue 时优先写 `feat/123-topic` |
| 修复分支 | `fix/<主题>` | 缺陷修复 |
| 文档分支 | `docs/<主题>` | 纯文档或规范调整 |
| 重构/杂项 | `refactor/<主题>`、`chore/<主题>` | 重构、构建与 CI 调整 |

**分支复用纪律**：仅当任务分支主题相同、仍在开发中且整条 PR 差异均属于当前任务时才复用；处于 `main` / `preview` / 分离 HEAD 或已有不相关改动时，从目标仓最新基线新建独立任务分支。

## 5. 原子提交与提交前检查清单

- **一个小步一件事**：每次提交对应一个可独立说明、独立审查、独立回退的意图。
- **精准暂存**：按明确路径或 `git add -p` 分块暂存，不盲目 `git add -A` 夹带无关或临时文件。
- **提交前逐项核对**：
  1. `git status --short --branch`：确认分支归属正确、无未预期文件。
  2. `git diff --cached` 与 `git diff --cached --check`：阅读完整暂存补丁，消除尾随空白/冲突标记。
  3. 排除构建产物、依赖目录与本地缓存（`node_modules/`、`target/`、`dist/`、`build/`、`.artifacts/`、IDE 状态、临时日志）。
  4. **敏感信息零泄露**：不含 `.env`、密码、Token、API Key、证书、私钥、内网真实凭据或个人隐私数据。
  5. 确认 `git config user.email` 与目标 Git 托管账号邮箱一致。
  6. 钩子（pre-commit / commit-msg）失败时排查根因，**禁止使用 `--no-verify` 绕过**。
  7. 已推送历史优先新提交，不随意 `--amend`。

## 6. 交付前验证与安全推送

- **按范围验证，诚实报告**：日常提交跑受影响范围的最小验证；发版/提审按项目要求跑全量验证。未运行的检查如实标明「未运行」。
- **交付前自审**：创建 PR 或向开放 PR 追加提交前，结合 `code-review` 对目标分支最新 `baseSha` 至最终 `headSha` 的三点差异 `git diff <baseSha>...<headSha>` 与 `git diff --check <baseSha>...<headSha>` 做最终复核。
- **安全推送与脏工作区处理**：遇到脏工作区隔离（`git worktree`）、fork 双仓核对、多 pushUrl 防护、条件快进推送（`--force-with-lease=<ref>:<tip>`）或合并性预检（`git merge-tree --write-tree`）时，严格按 [references/safe-delivery.md](references/safe-delivery.md) 执行。
