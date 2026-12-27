# Ncrust Agent Notes

`.agents/notes/` 保存 Ncrust 的工程决策：为什么这样做、放弃了什么、怎么证明仍然成立、适用于哪些路径。写入与读取规则以 [AGENTS.md](AGENTS.md) 为准。

## 目录说明

```text
implemented/   已落地，默认读取
proposed/      提案中，设计新方案时读取
rejected/      已否决，避免重复踩坑时读取
archived/      已归档，默认不读取
```

每个生命周期下按 `architecture` / `bug-fix` / `feature` / `process` / `simplification` / `testing` 分类，文件名格式 `yyyy-mm-dd-topic.md`。

## 常用命令

```bash
# 校验格式、路径、链接与验证命令
node .agents/skills/agent-notes/scripts/verify-agent-notes.mjs

# 生成只读可视化看板（产物输出至 .artifacts/，不入库）
node .agents/skills/agent-notes/scripts/build-agent-notes-board.mjs \
  --bundle .agents/notes .artifacts/agent-notes-board/index.html "Ncrust 工程决策看板"
```

## 快速检索

```bash
rg --hidden --glob '!.agents/notes/archived/**' '<关键词>' .agents/notes/
```

Windows PowerShell：

```powershell
Get-ChildItem -Recurse .agents/notes -Filter *.md |
  Where-Object { $_.FullName -notmatch '\\archived\\' } |
  Select-String '<关键词>'
```
