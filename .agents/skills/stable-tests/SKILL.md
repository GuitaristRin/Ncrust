---
name: stable-tests
description: 跨语言测试稳定性规范与静态扫描门禁。当创建、修改或审查测试代码、测试基础设施、并发/定时/轮询/子进程/异步测试，或排查偶发失败（flaky）与挂起测试时使用。
---

# 稳定测试规范（Stable Tests）

本 Skill 的目标是让坏测试在**本地带明确诊断快速失败**，而不是偶发通过、随机抖动，或拖到 CI 整体超时才被迫终止。

## 1. 跨语言硬性不变量

1. **每个等待都有显式本地截止时间**：任何异步/锁/进程/IO 等待必须设有限超时，CI 任务总超时绝不能成为第一道终止机制。
2. **禁止用真实 `sleep` 同步状态**：不写 `Thread.sleep` / `setTimeout` / `thread::sleep` / `time.Sleep` 来“等后台跑完”；通过注入时钟（`Clock`）、调度器、事件、回调、Channel、`CompletableFuture` 或可控替身实现确定性同步。
3. **不为凑编译把阻塞等待藏进后台任务**：禁止把阻塞等待挪进 detached 线程/任务、后台 Executor 或 fire-and-forget Promise；严禁阻塞事件循环或主线程。
4. **每个资源有唯一 owner 与必然清理路径**：线程、定时器、子进程、容器、Socket/WS 连接、Mock stub、事件监听器与环境变量改动，即使断言失败也必须在 `finally` / `defer` / `@AfterEach` / `afterEach` 中释放。
5. **并发测试显式控制事件序列**：启动 → 到达同步点 → 释放或取消 → 终止，四步都应有显式屏障与断言，竞态回归须在测试名或替身命名中交代预期顺序。
6. **轮询是最后手段**：必须带单调截止时间与超时诊断信息（打印最后观测值），只轮询可观察外部边界，不探测私有内部字段。
7. **单元测试隔离外部世界**：单元测试不得依赖真实外网、共享数据库实例、机器速度、个人本机路径或墙钟时间；需要真实依赖的场景显式划入集成测试或 `External`/`Live` 门控测试。
8. **断言可观察行为，不削弱质量门**：不得为了消除抖动而弱化生产语义、放宽断言、盲目放大超时上限、删除测试，或加无追踪原因的 `@Disabled` / `skip`。

## 2. 按技术栈阅读专项指南

按当前改动语言加载对应参考：

- Java / Spring / JUnit 5 / WireMock / Testcontainers：[references/java-spring.md](references/java-spring.md)
- React / Vitest / TanStack Query / Zustand：[references/vitest-react.md](references/vitest-react.md)
- Rust / TypeScript（Node / Bun）：[references/rust-and-ts.md](references/rust-and-ts.md)

涉及跨端契约或共享逻辑时，阅读两侧指南。

## 3. 推荐工作流

1. 先读被改实现与邻近测试，列出测试需要等待的每个异步边界与需清理的资源。
2. 先设计确定性同步方案，再写断言。
3. 迭代期运行静态扫描门禁（默认只扫 Git diff 新增行与未跟踪测试文件，毫秒级返回）：

   ```bash
   node .agents/skills/stable-tests/scripts/verify-test-stability.mjs
   ```

   常用参数：

   ```bash
   # 扫描全仓测试文件
   node .agents/skills/stable-tests/scripts/verify-test-stability.mjs --all

   # 仅扫描指定语言（all | ts | java | rust | swift | go）与提交范围
   node .agents/skills/stable-tests/scripts/verify-test-stability.mjs \
     --lang java --base origin/preview --head HEAD
   ```

4. 先跑聚焦测试，交付前跑受影响范围的完整验证，并如实报告「跑了什么、什么没跑、本机跑不了什么」。
5. 测试/验证结束后确认没有残留子进程、测试服务或孤儿容器。

## 4. 豁免规则

确在原生同步边界（如等待本地子进程/PTY 或被测代码本身需模拟时间流逝）无法完全避免真实等待时，必须同时满足：

- 隔离在非事件循环/非主线程中；
- 设置短且有界的本地超时并保证清理；
- 在该行正上方（或同行末尾）写明不少于 16 个字符的架构原因注释：

```text
test-stability: allow(<rule-id>) reason: <说明架构约束，不得只复述代码>
```

新增豁免必须在交付说明或 PR 描述中主动披露，不得为了绕过扫描器随意添加。
