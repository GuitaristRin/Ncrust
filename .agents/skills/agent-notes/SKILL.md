---
name: agent-notes
description: 架构决策笔记（Agent Notes）规范与工具链。当需要记录或更新架构取舍、归档被否方案、查阅历史决策，或校验与构建 .agents/notes/ 决策看板时使用；不用于开发日志、缺陷流水、发布说明或 API 契约全集。
---

# Agent Notes（架构决策笔记规范）

本 Skill 负责维护仓库内的 `.agents/notes/`（也可按项目配置位于 `docs/notes/`，默认 `.agents/notes/`）。这里是架构决策、工程取舍、被否方案和长期约束的唯一中文真源。

## 1. 基本原则

- **中文正文，真实标识符**：正文用简体中文；代码路径、命令、协议字段、类型名按真实拼写保留。
- **先服务人，再服务 Agent**：读者必须在前几行（`## 先说结论`）内明白“解决什么问题、最终决定什么、开发时要注意什么”，不要求先读完实现细节。
- **渐进式披露，禁止全量通读**：
  - 默认只读取 `implemented/` 中与当前任务相关的 Note。
  - 设计新方案时读取 `proposed/`。
  - 做技术选型、重构或排查重复争议时读取 `rejected/`。
  - 默认不读取 `archived/`，也不得将其作为当前实现依据。
- **优先更新原 Note**：路径、类名、默认值、验证命令变化时，直接修改持有该决策的原 Note，不写流水账。
- **决策变更才新建**：当新决策完全取代旧决策时，新建 Note 承接仍有价值的理由，旧 Note 迁入 `archived/` 并补写 `归档日期：yyyy-mm-dd`。
- **只记决策，不搬手册**：记录“为什么这样做、放弃了什么、怎么证明仍然成立”；不复制 API 文档、字段全集、命令手册或源码细节。
- **先查后改**：修改架构边界、跨端契约、安全策略、测试策略、存储模型或高风险模块前，先检索相关 Note，再改代码。

## 2. 目录与生命周期

路径即状态：

```text
.agents/notes/
├── AGENTS.md
├── README.md
├── manifest.json
├── proposed/<class>/yyyy-mm-dd-topic.md
├── implemented/<class>/yyyy-mm-dd-topic.md
├── rejected/<class>/yyyy-mm-dd-topic.md
└── archived/<class>/yyyy-mm-dd-topic.md
```

四个生命周期目录各自保留局部 `AGENTS.md` 和完整分类骨架（空目录保留 `.gitkeep`）。

`class` 固定使用以下六类：

- `architecture`：源码组织、模块边界、依赖方向、拓扑与数据流。
- `feature`：用户或外部可观察的新能力或非显然产品行为。
- `bug-fix`：沉淀出长期防回归约束的缺陷复盘（日常修 Bug 过程走 `bug-record`）。
- `simplification`：明确删减能力、表面、依赖或复杂度。
- `process`：围绕代码的协作、验证、发布和自动化流程。
- `testing`：测试策略、测试基础设施与稳定性约束。

文件名格式：`yyyy-mm-dd-<kebab-case-slug>.md`（使用首次提出日期和英文小写连字符 slug），例如：

```text
2026-10-20-introduce-agent-notes-system.md
```

## 3. 写作格式

### 3.1 「先讲人话，再讲技术」八原则

1. **开头先给结论**：紧接状态行写 `## 先说结论`，用 2～4 句话交代背景、最终决定和对日常开发的直接影响。
2. **首次出现的术语顺手解释**：先写通俗中文含义，再附真实术语名（如“Outbox 模式（在同一事务内先落库待发消息，再异步投递）”）。
3. **一段只表达一个意思**：避免堆砌长定语和无主语被动句，能拆成“因为……所以……”就拆开。
4. **把抽象边界翻译成开发动作**：每条重要规则都要回答“写在哪里、不要写在哪里、违反后会怎样”。
5. **区分可观察现象与内部实现**：先说用户或调用方看到的行为，再说内部机制。
6. **代码细节只留定位锚点**：路径、类名、字段和验证命令用于定位和复验，不粘贴大段实现代码。
7. **拒绝空洞口号**：“统一管理”“解耦”“收敛”“下沉”后必须紧跟具体对象、责任人与动作。
8. **复杂边界配正反例**：至少给出一个“正确做法”和一个“不要这样做”的短例。

技术细节较多时，建议行文顺序：

```text
先说结论 → 为什么要这样做 → 开发者怎么做 → 哪些做法不要用 → 代价与例外 → 验证方式
```

### 3.2 章节骨架与模板

- 已落地决策：使用 [templates/implemented.md](templates/implemented.md)（`状态：已实现`）
- 提议中方案：使用 [templates/proposed.md](templates/proposed.md)（`状态：提议中`）
- 已否决方案：使用 [templates/rejected.md](templates/rejected.md)（`状态：已否决：一句话原因`）

写完后运行校验脚本：

```bash
node .agents/skills/agent-notes/scripts/verify-agent-notes.mjs
```

脚本会自动从当前工作目录向上探测仓库根（也可用 `--root <仓库根>` 或 `--notes-dir <目录>` 显式指定），读取 `manifest.json` 校验目录骨架、文件命名、必备章节、相对链接、适用范围路径与验证脚本存在性。

## 4. 检索流程

改动前按最窄范围查找：

1. 查看代码入口附近的 `// Note:` 反向引用。
2. 按类别浏览 `implemented/<class>/` 文件名。
3. 关键词检索 active Notes（默认排除 `archived/`）：

   ```bash
   rg --hidden --glob '!.agents/notes/archived/**' '<关键词>' .agents/notes/
   ```

   Windows PowerShell 环境：

   ```powershell
   Get-ChildItem -Recurse .agents/notes -Filter *.md |
     Where-Object { $_.FullName -notmatch '\\archived\\' } |
     Select-String '<关键词>'
   ```

4. 做新选型或排查重复争议时再读 `rejected/`。

## 5. 只读可视化看板

看板由当前 `.agents/notes/` 生成，不作为第二份人工维护文档，产物默认输出到 `.artifacts/`（不入库）：

```bash
# 本地交互模式（浏览器打开后选择仓库根目录读取）
node .agents/skills/agent-notes/scripts/build-agent-notes-board.mjs --init

# 打包静态单文件（含完整正文，可直接发布至 GitHub Pages）
node .agents/skills/agent-notes/scripts/build-agent-notes-board.mjs \
  --bundle .agents/notes .artifacts/agent-notes-board/index.html "工程决策看板"

# 仅元数据与引用关系（脱敏发布）
node .agents/skills/agent-notes/scripts/build-agent-notes-board.mjs \
  --bundle --metadata-only .agents/notes .artifacts/agent-notes-board/index.html "工程决策看板"
```

可选参数：`--root <仓库根>`、`--repo-url <仓库地址>`、`--force`。

## 6. 代码入口反向绑定

只在架构承重墙或高风险入口加一行注释指向 Note，不给普通函数加引用：

```text
// Note: 模块依赖边界见 .agents/notes/implemented/architecture/yyyy-mm-dd-module-boundaries.md
```

适合绑定的位置：启动/装配入口、安全认证配置、核心协议与状态机入口、外部客户端适配层、数据库迁移目录说明、测试基础设施入口。

## 7. 文档边界与迁移规则

- 长期架构/工程取舍 → `.agents/notes/`。
- 一次性开发计划、开发日志、运维手册、交接记录、API 契约、日常修 Bug 过程 → 保留在 `docs/`，不迁入 Note。
- 若旧文档混杂了当前事实与未来计划，先按生命周期拆为 `implemented/` 与 `proposed/`，再归档或清理旧副本。

## 8. 提交前自检

- `## 先说结论` 能让不了解背景的开发者 30 秒内看懂。
- 首次出现的术语已解释，核心规则均有可落地的开发动作。
- Note 与对应的代码/流程变更在同一提交中。
- `## 考虑过的备选方案` 包含真实备选，而非敷衍写“做或不做”。
- `## 后果` 同时说明收益、代价与重新评估触发条件。
- `## 验证` 中的脚本与 `## 适用范围` 中的路径均真实存在。
- `verify-agent-notes.mjs` 校验通过。
