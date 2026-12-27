# 安全交付、脏工作区隔离与条件推送细则

本文件用于高可靠交付场景（多仓库协作、fork 贡献、工作区含并行半成品、或需要防止远端误覆盖时），按需加载。

## 1. 开工前工作区核对与隔离

开工前先完成 Issue 查重与认领（见 [issue-intake.md](issue-intake.md)），再在本地检查现状（原始远端 URL、补丁与未跟踪文件可能含凭据，向对话或 PR 仅输出脱敏结论与 SHA）：

1. 运行 `git status --short --branch`，并分别检查：
   - 已暂存：`git diff --cached --name-status`
   - 未暂存：`git diff --name-status`
   - 未跟踪：`git ls-files --others --exclude-standard`
2. 刷新目标仓库默认基线（如 `preview` 或 `main`）并记录其 `baseSha`。
3. 按归属处理已有未提交工作：
   - **归属明确且已完成**：先验证、自审并交付到对应分支。
   - **可安全拆分的半成品**：独立提交并推到新的任务分支，暂不开 PR（推前确认该分支没有指向任意目标的开放 PR）。
   - **来源不明、含敏感信息或无法安全拆分**：**保留原工作区不动，严禁覆盖或回滚**，使用独立工作树继续当前任务：
     ```bash
     git worktree add -b feat/<topic> ../<repo>-<topic> <baseSha>
     ```

## 2. 单一推送目的地核实

Git 会向一个 remote 配置的所有 `pushurl` 同时推送。推送前必须确认读写地址单一且指向获授权的仓库：

```bash
git remote get-url --all <remote>
git remote get-url --push --all <remote>
```

- 仅当 fetch 与 push 各有且仅有一个有效地址，且均指向同一获准写入的来源仓时，直接复用该 remote。
- 若存在多个地址、读写地址分离或 fork 混用，使用命令级临时远端配置（不污染本地 `.git/config`）：
  ```bash
  git -c remote.delivery.url=<verifiedUrl> \
      -c remote.delivery.pushurl=<verifiedUrl> \
      ls-remote --quiet --exit-code --refs delivery refs/heads/<task-branch>
  ```
- 认证交由凭据管理器或 SSH Agent 处理，**绝不在命令、文档或 URL 中嵌入账号令牌**。

## 3. 远端分支实时状态与待推历史审查

推送前用 `ls-remote --quiet --exit-code --refs <remote> refs/heads/<task-branch>` 核实目标引用实时状态：

- **退出码 0**：核对完整引用名与提交号，记为 `<destTip>`；审查 `git rev-list <destTip>..<headSha>` 全部待推提交。
- **退出码 2 且无输出**：确认为新分支（`<destTip>` 为空）；仅排除已确认该目的仓持有的共同祖先，检查全部待上传提交。
- **其他退出码**：查询失败，停止推送并排障。

逐提交检查消息、文件清单与补丁（包含后来被删除的敏感文件或凭据）：仅看最终净 diff 无法暴露中间提交里残留的密钥。

## 4. 固定 SHA 先审后推与条件快进

1. 固定候选提交对象：`headSha=$(git --no-replace-objects rev-parse --verify HEAD^{commit})`。
2. 确认所有必需验证代表这个精确 `headSha`；若工作区脏文件或本地配置可能影响构建/测试输入，在干净分离工作树复验：
   ```bash
   git worktree add --detach ../verify-<shortSha> <headSha>
   ```
3. 对 `<baseSha>...<headSha>` 执行空白检查与代码自审：
   ```bash
   git merge-base <baseSha> <headSha>
   git diff --check <baseSha>...<headSha>
   git diff <baseSha>...<headSha>
   ```
   若浅克隆导致共同祖先不可得，先补深历史（`git fetch --deepen=100` 或 `--unshallow`），不得将取不到差异当作无差异。
4. 推送时锁定精确旧值并确保快进（非受保护分支）：
   - 已有分支先验证快进：`git --no-replace-objects merge-base --is-ancestor <destTip> <headSha>`。
   - 使用显式旧值 lease 推送固定 SHA：
     ```bash
     git push --no-follow-tags \
       --force-with-lease=refs/heads/<task-branch>:<destTip> \
       <remote> <headSha>:refs/heads/<task-branch>
     ```
     （新建分支时 `<destTip>` 留空：`--force-with-lease=refs/heads/<task-branch>:`，仅允许创建。）
   - 若被远端拒绝，**严禁移除约束或改用 `--force`**；重新核对远端变更、历史与开放 PR 归属后再决定下一步。

## 5. 基线推进后的无侵入合并性预检

即使三点差异清晰，目标基线推进仍可能引入冲突。在 Git 2.38+ 可在不改动工作树与索引的前提下预检合并性：

```bash
git --no-replace-objects merge-tree --write-tree <baseSha> <headSha>
```

- 退出码 `0` 且首行为合法对象哈希 → 可无冲突合并；
- 退出码 `1` → 存在冲突，先合入/变基解冲突并重跑验证与自审；
- 发生冲突解决或基线显著变更后，受影响路径需重新验证。

## 6. PR 创建与回读核对

- 每次推送前按来源仓库与分支查询是否已有指向任意目标分支的开放 PR，防止误把半成品推入他人或另一任务的 PR。
- 获用户同意创建/更新 PR 后，回读 PR 链接、状态、目标仓/分支、来源仓/分支与远端 `head.sha`，确认与已审 `headSha` 一致。
- 分别报告**本地验证结果**与**远端 CI 状态**（排队/运行中/通过/失败/无检查），不混淆两者。
