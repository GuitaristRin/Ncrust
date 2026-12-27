# Agent Notes 目录规则

进入 `.agents/notes/` 前必须先读取 `.agents/skills/agent-notes/SKILL.md`。
本目录只保存 Ncrust 的中文架构决策笔记：架构取舍、被否方案、长期约束、验证依据和适用范围。

## 放置规则

路径表达生命周期：

- `implemented/`：已经落地、默认可信的当前决策。
- `proposed/`：尚未落地或等待确认的方案。
- `rejected/`：明确否决、但以后容易再次提出的方案。
- `archived/`：曾经有效、后来被新决策替代的历史决策。

生命周期下只使用以下六类：

- `architecture`
- `bug-fix`
- `feature`
- `process`
- `simplification`
- `testing`

文件名格式：`yyyy-mm-dd-topic.md`（首次提出日期 + 小写英文连字符 slug）。

## 读取规则

默认只读取 `implemented/` 中与当前任务相关的 Note。只有设计新方案时读取 `proposed/`，只有排查重复方案或做技术选型时读取 `rejected/`，默认不读取 `archived/`。

不要启动任务时全文读取本目录。先看代码入口附近的 `// Note:` 反向引用，再按关键词检索最窄范围。

## 写入规则

- 正文使用简体中文；状态行后先写 `## 先说结论`（2～4 句话）。
- 首次出现的专业术语顺手解释；每条核心规则翻译为具体开发动作。
- 避免只写“统一、解耦、收敛、下沉、编排”等抽象词，必须后接具体对象与动作。
- 不放 API 参考、字段全集、发布说明、日常 Bug 流水、开发日志或一次性计划。
- 不创建集中 `INDEX.md`；看板由脚本生成，不是第二份文档。
- 写完后运行 `node .agents/skills/agent-notes/scripts/verify-agent-notes.mjs`。
