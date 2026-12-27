---
name: project-docs
description: 项目文档目录组织、开发计划、开发日志、OpenAPI 契约、通信协议、交接/运维手册、凭据交接与文档引用体检规范。当需要创建或维护 docs/ 下的开发计划、开发日志、接口契约、协议文档、交接文档、运维手册，记录凭据保存与调用方式，或校验 Markdown 链接有效性时使用；不用于架构决策笔记（agent-notes）或缺陷台账（bug-record）。
---

# 项目文档规范（`docs/`）

本 Skill 规定项目 `docs/` 的目录分类、核心模板、契约同步工作流，以及提交前的文档引用体检机制。

## 1. 推荐文档目录结构

按需选用以下标准子目录（未使用的目录可不建）：

```text
docs/
├── plans/           # 开发计划（YYYYMMDD-计划标题.md）
├── logs/            # 开发日志（YYYYMMDD-日志标题.md）
├── openapi/         # REST 接口契约（openapi-<模块名>.json，唯一事实源）
├── protocol/        # WebSocket、SSE、RPC、消息队列等通信协议文档
├── bug-records/     # 缺陷记录与轮次测试索引（规范见 bug-record Skill）
├── difficulty-log/  # 踩坑与排障难点复盘
├── handoff/         # 阶段性开发/部署交接文档（YYYYMMDD-主题交接.md）
├── ops-manual/      # 部署、升级、回滚、备份、安全检查等运维手册
├── releases/        # 版本发版说明（规范见 release-notes Skill）
└── architecture/    # 高层架构概览图与入职导读（具体架构取舍进 .agents/notes/）
```

> **与 `.agents/notes/` 的职责分工**：`docs/` 存放操作说明、契约、计划、日志、交接与手册；**长期架构取舍、被否方案与跨模块红线**应写入 `.agents/notes/`（见 `agent-notes` Skill），避免两份真相漂移。

## 2. 各文档类型编写要求

### 2.1 开发计划（`docs/plans/`）

- 命名：`YYYYMMDD-<计划标题>.md`
- 必备要素：目标、拆分后的任务清单、依赖关系、风险与验收标准。
- 模板见 [references/develop-plan-template.md](references/develop-plan-template.md)。

### 2.2 开发日志（`docs/logs/`）

- 命名：`YYYYMMDD-<日志标题>.md`
- 必备要素：日期、改动摘要（新增/修改/删除）、涉及文件、真实执行的验证命令与结果（未运行的如实标明）、当前进度与未完成项。
- 模板见 [references/develop-log-template.md](references/develop-log-template.md)。

### 2.3 OpenAPI 接口契约（`docs/openapi/`）

- 优先采用 **OpenAPI 3.1**（JSON Schema 2020-12，空值用类型数组如 `"type": ["string", "null"]` 替代旧版 `nullable`）；兼容存量 3.0.x 仓库时在 `docs/openapi/README.md` 标明实际版本。
- 命名：`openapi-<模块名>.json` 或后端导出的统一快照 `api-docs.json`。
- 每次新增或修改 REST 接口时，同步更新契约并通知/核对下游调用方类型定义。
- 模板见 [references/openapi-template.json](references/openapi-template.json)。

### 2.4 协议文档（`docs/protocol/`）

- 覆盖 WebSocket、SSE、消息队列契约、外部 AI/第三方服务交互协议。
- 文档中的地址示例统一使用占位符（如 `SERVER_IP_OR_DOMAIN`、`example.com`），**严禁写入真实生产域名、内网 IP 或真实密钥**。

### 2.5 交接与运维文档（`docs/handoff/`、`docs/ops-manual/`）

- 交接文档写清分支与提交 SHA、运行现状、未完成事项与风险提示。
- 运维手册覆盖部署、升级、回滚（特别提醒数据库迁移不可自动回滚）、备份恢复与安全检查。
- 公共或常规文档中不得出现明文密码、Token、私钥或真实生产凭据。

### 2.6 凭据保存与使用

- 访问说明记录服务入口、所需角色或权限、凭据库引用、运行时变量名，以及使用结束后的清理方式。共享文档示例使用占位符，例如 `SERVICE_URL` 和 `SECRET_NAME`。
- 在系统加密存储或团队凭据库中保存和更新凭据。仅在经过授权的操作中安全输入新值。采用本机加密文件时，先核对文件受 Git 忽略且未被追踪，再确认能用指定账户读取。
- 在调用进程中临时加载所需凭据，通过受支持的认证接口或进程级环境变量交给目标程序。使用 `try/finally` 在成功或失败后恢复原有环境变量，并释放临时秘密对象。文档、命令行参数、日志和交付物中只写引用或占位符。
- 缺少凭据、无权限或解密失败时，停止依赖该凭据的操作。仅说明受影响的服务、凭据引用和值的获取方式。用假凭据验证运行与清理流程。

## 3. 文档工作流

1. 领复杂任务 → 先在 `docs/plans/` 建计划。
2. 变更接口或消息协议 → 同步更新 `docs/openapi/` 或 `docs/protocol/`。
3. 阶段开发完成 → 在 `docs/logs/` 记录真实变更与验证结果。
4. 换人接手或里程碑收尾 → 在 `docs/handoff/` 补交接说明。
5. 提交前执行链接与路径体检脚本，确保相对链接与文档内引用的仓库路径真实存在：

```bash
node .agents/skills/project-docs/scripts/check-docs-links.mjs
```

支持按需传入参数：

```bash
node .agents/skills/project-docs/scripts/check-docs-links.mjs \
  --root <仓库根> \
  --dirs .agents,docs,.github \
  --prefixes .agents/,docs/,.github/
```

（若需写尚不存在的示例路径，请放入代码围栏内，或使用 `*` / `{}` / `<>` / 全大写占位符。）
