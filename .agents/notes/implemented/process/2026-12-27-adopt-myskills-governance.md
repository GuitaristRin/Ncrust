# Agent 笔记：以原版落盘与治理层定制方式接入工程规范与 Skill 体系

状态：已实现

## 先说结论

为了让 Ncrust 在多平台线并行演进时拥有可复用的架构决策笔记、Issue 先行与 `/claim` 认领、PR 自审、缺陷台账及文档链接体检能力，本仓库以「**上游 Skill 原版落盘 + 治理层项目定制**」的方式接入了 6 个通用 Skill 及配套 `.github/` 模板。开发时记住三条硬边界：第一，`.agents/skills/` 下的 6 个 Skill 目录保持与上游通用规范库原版逐字节一致、**不要就地修改**；第二，所有 Ncrust 专属规则（保留本地按逻辑单元主动 commit、主仓 `GuitaristRin/Ncrust` 的 `master` 单主干、`spec/` 先行、五端 scope 与 `CrateStack-*` 班次规则）只写在 `AGENTS.md`、`.agents/notes/`、`docs/bug-records/AGENTS.md` 与 `.github/` 中；第三，`.agents/notes/` 只记长期架构取舍与防回归约束，不建平行 `*_log.md` 开发流水账。

## 问题

Ncrust 已成长为包含 Android（`app/`）、Windows（`windows/`）、Linux（`rust/`）、Lumia 950（`lumia/`）、Walkman Android 4（`walkman/`）和跨端真源（`spec/`）的多平台 Monorepo。此前仓库只有各模块 `AGENTS.md` 与零散的专题文档，缺少统一的 PR 模板、Issue 表单、开工前防重复认领流程、长期架构决策沉淀目录（`.agents/notes/`）以及自动化文档链接校验，不同会话、外部 fork 协作者和 CI 之间容易出现规范漂移、重复认领和历史决策丢失。同时，上游通用规范库会持续迭代，需要一种仓库自包含、且未来升级不会覆盖 Ncrust 专属规则的接入结构。

## 决策

本仓库采用「**上游只读 Skill 层 + Ncrust 治理定制层**」的两层分离架构：

1. **精选 6 个通用 Skill 原版落盘至 `.agents/skills/`**：引入 `agent-notes`、`bug-record`、`code-review`、`git-workflow`、`project-docs`、`stable-tests`（接入时对应通用规范库的 `universal` 预设）。不引入 `database-standards`（Ncrust 无数据库）、云端 `ops-runbook`（纯客户端项目无服务端部署运维）和 `release-notes`（Ncrust 已有独立的多平台 `CrateStack-*` 滚动班次体系，规范见 [docs/RELEASES.md](../../../../docs/RELEASES.md)）。
2. **保持 `.agents/skills/` 原版只读边界**：上述 6 个目录及其内置 `.mjs` 脚本不做本地魔改。上游通用规范库更新后，通过单向覆盖同步命令**显式指定这 6 个 Skill**（不使用动态 `--preset`，防止上游预设增减时静默引入未审查目录），仅刷新这 6 个目录而不触碰根 `AGENTS.md` 或 `.github/` 中的项目定制：

   ```powershell
   node <myskills-repo>/scripts/init-project.mjs `
     --target <ncrust-repo> `
     --skills agent-notes,bug-record,code-review,git-workflow,project-docs,stable-tests `
     --no-agents-md `
     --force
   ```

3. **在治理层集中做 Ncrust 专属适配**：
   - 根目录 [AGENTS.md](../../../../AGENTS.md) 保留原有 350 行技术架构、Monorepo scope 与 `CrateStack-*` 发布规范，在顶部增量加入「任务路由」「协作与交付红线（Issue / PR / 安全）」「最小验证矩阵」。其中明确说明：**本地按逻辑单元主动 commit 延续本仓原约定**（覆盖 `git-workflow` 默认的本地 commit 询问条款），而远端 `git push`、新建/更新 PR、对外发 Issue 与 `/claim` 评论均须确认目标仓库 `GuitaristRin/Ncrust` 与分支 `master`；审查时 PR 未关联 Issue 或未见认领记录按 P2 报告，不阻塞外部贡献者。
   - `.github/` 模板（[pull_request_template.md](../../../../.github/pull_request_template.md)、双语多平台 Issue 表单、[review-prompt.md](../../../../.github/ai-pr-review/review-prompt.md)）清除与客户端无关的数据库迁移与 `preview` 分支文案，替换为 `spec/` 先行、网易 `MUSIC_U` Cookie / 签名私钥脱敏、五端平台选择与各端硬红线核对。
   - [docs/bug-records/AGENTS.md](../../../../docs/bug-records/AGENTS.md) 补充面向多平台线的缺陷编号约定（通用 `BUG-XX`，或按端细分 `A-XX` / `W-XX` / `L-XX` / `M-XX` / `X-XX`）。
   - [.editorconfig](../../../../.editorconfig) 覆盖仓库实际语言（Kotlin / Java / C# / XAML / Rust / C++ / Go / PowerShell / Markdown），[SECURITY.md](../../../../SECURITY.md) 补充 Cookie 与签名私钥私密报告说明，[.gitignore](../../../../.gitignore) 忽略 `.artifacts/` 防止本地决策看板产物被误提交。
4. **工作流与既有基线防误报处理**：
   - [verify-agent-notes.yml](../../../../.github/workflows/verify-agent-notes.yml) 与 [verify-docs.yml](../../../../.github/workflows/verify-docs.yml) 不加 `paths` 过滤，确保未来设为必选检查时每次 PR 都能稳定上报状态。
   - [deploy-agent-notes-board.yml](../../../../.github/workflows/deploy-agent-notes-board.yml) 默认仅启用手动触发（`workflow_dispatch`），将 `push` 触发块指向 `master` 并保持注释状态，避免仓库未在 GitHub Settings 开启 Pages（GitHub Actions 模式）前每次推 `master` 即报错。
   - `verify-test-stability.mjs` 默认只扫描 Git diff 新增行与未跟踪测试文件（且目前仅自动解析 TS / Java / Rust / Swift / Go）。接入时基线全量扫描（`--all`）检出存量 `rust/ncrust-app/tests/audio_smoke.rs` 有 3 处 `thread::sleep`，本治理变更不顺手改动业务测试源码；Android（Kotlin）与 Windows（C#）测试在脚本支持前按 `stable-tests` 红线人工自查。

### 正确做法

- 需要增补 Ncrust 专属开发红线或平台验证命令时，修改根目录 [AGENTS.md](../../../../AGENTS.md)、对应子平台 `AGENTS.md`，或在 `.agents/notes/implemented/` 新增/更新决策笔记。
- 涉及架构边界、跨端协议取舍或长期防回归缺陷约束时，同步更新 `.agents/notes/`，提交前运行 `verify-agent-notes.mjs` 与 `check-docs-links.mjs`。
- 上游规范库升级后，先执行上文单向同步命令，再用 `diff` 复核 6 个 Skill 目录一致性并重跑文档与笔记校验。

### 不要这样做

- 不要直接编辑 `.agents/skills/` 下的 6 个上游 Skill 或脚本来塞入 Ncrust 专属规则；下次同步时这些修改会被 `--force` 静默覆盖。
- 不要为了给文档补历史而在仓库内新建平行 `*_log.md` 文件；提交历史以 `git log` 为准，长期决策写 `.agents/notes/`。
- 不要在 GitHub Pages（GitHub Actions 模式）未开启前取消 `.github/workflows/deploy-agent-notes-board.yml` 中 `push` 触发块的注释。

## 考虑过的备选方案

### 备选方案一：通过全局目录或本机插件零拷贝挂载规范库

优点是不增加仓库文件数、上游改动立即在本机全部仓库生效。未采用是因为它强绑定个人机器路径和特定客户端，换机器、其他 AI 助手、外部 fork 贡献者以及 GitHub Actions 工作流（`verify-agent-notes.yml`、`verify-docs.yml`）均无法直接访问 `.agents/skills/.../scripts/*.mjs`，无法实现仓库自包含与 CI 自动化门禁。

### 备选方案二：全量引入 `full` 预设（含 `database-standards` 与 `release-notes`）

优点是无需裁剪参数。未采用是因为 Ncrust 无数据库，引入 `database-standards` 会持续带来上下文噪声；且 Ncrust 已形成多平台独立版本号 + `CrateStack-YYYYMMDD<A..Z>` 滚动班次的既定发布体系（见 [docs/RELEASES.md](../../../../docs/RELEASES.md)），直接引入单仓 `v<version>` 导向的 `release-notes` Skill 反而会产生规则冲突。

### 备选方案三：照搬通用模板覆盖 Ncrust 原有的主动 commit 约定

优点是与上游模板文本完全一致。未采用是因为 Ncrust 长期运行「一个逻辑单元主动 commit」的高频本地交付节奏，且 `git-workflow` 本身明确约定授权边界以仓库 `AGENTS.md` 为准；保留本地主动 commit、只把对外/远端操作（Issue、push、PR、发版）纳入确认闸门，兼顾了日常效率与外部协作安全。

## 后果

- **收益**：仓库自包含完整的架构决策笔记、Issue 先行 `/claim` 认领、PR 自审与文档链接校验体系；`.agents/skills/` 与上游零分叉，后续升级成本极低；与 Ncrust 既有五端规范及 `CrateStack-*` 体系无冲突。
- **代价**：仓库新增 6 个 Skill 目录与 `.agents/notes/`、`.github/` 治理骨架；上游规范更新时需人工执行一次单向覆盖同步；Kotlin / C# 的测试稳定性在扫描脚本扩展前仍依赖人工自查。
- **需要重新评估的触发条件**：
  - 上游 `verify-test-stability.mjs` 新增 Kotlin / C# 规则时，执行单向同步并更新根 `AGENTS.md` 最小验证矩阵说明。
  - 主仓库 `GuitaristRin/Ncrust` 在 GitHub Settings 开启 Pages（GitHub Actions 模式）后，取消 `deploy-agent-notes-board.yml` 中 `push` 触发块注释并更新本笔记。
  - 主仓库若启用 `master` 分支保护 Ruleset，可将 `Verify Agent Notes` 与 `Verify Docs Links` 接入必选检查，并另写决策笔记记录声明式 Ruleset。

## 验证

- `node .agents/skills/agent-notes/scripts/verify-agent-notes.mjs`
- `node .agents/skills/project-docs/scripts/check-docs-links.mjs`
- `node .agents/skills/stable-tests/scripts/verify-test-stability.mjs`
- `node .agents/skills/agent-notes/scripts/build-agent-notes-board.mjs --bundle .agents/notes .artifacts/agent-notes-board/index.html "Ncrust 工程决策看板"`

## 适用范围

- `AGENTS.md`
- `.agents/skills/`
- `.agents/notes/`
- `docs/bug-records/`
- `.github/`
- `.editorconfig`
- `SECURITY.md`
- `.gitignore`
