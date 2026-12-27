# Java / Spring 测试稳定性指南

## 1. 测试分层与外部依赖隔离

- **纯业务逻辑（校验、转换、状态机、解析）**：普通 JUnit 5 单元测试（`*Test.java` / `*Tests.java`），不启动 Spring 容器，不碰数据库与网络。
- **外部 HTTP 客户端**：使用 **WireMock**（或等价本地桩）验证超时、非 2xx、畸形响应与重试退避，绝不在单测中直连真实第三方或大模型服务。
- **SQL / Mapper / 数据库方言行为**：使用 **Testcontainers** 或显式门控的隔离真实数据库实例（如 `*IntegrationTest` / `*DbValidationIT` 配合 `@EnabledIfEnvironmentVariable`）。**不要用 H2 冒充 MySQL / PostgreSQL 方言验证**，方言差异极易制造假绿；迁移验证应校验迁移历史表与真实表结构。
- **`External` / `Live` 测试约定**：依赖真实外部环境/云服务/GPU 的测试在类名中显式标注 `External` 或 `Live`，默认不随常规单测运行，并在类级 Javadoc 写清外部依赖、启动方式与预期耗时。

## 2. 有界等待与确定性同步

- 异步结果用 `assertTimeoutPreemptively(Duration.ofSeconds(n), () -> ...)` 或带超时的 `CompletableFuture.get(n, TimeUnit.SECONDS)`，禁止无参 `future.get()` / `latch.await()` / `thread.join()`。
- 状态收敛优先用可注入回调、事件、`CountDownLatch`（带超时）或 **Awaitility**：

  ```java
  await().atMost(Duration.ofSeconds(5)).pollInterval(Duration.ofMillis(100))
      .untilAsserted(() -> assertThat(repo.count()).isEqualTo(1));
  ```

- **禁 `Thread.sleep(n)` 同步状态**：业务时间逻辑注入 `java.time.Clock`，调度逻辑注入 `TaskScheduler` / 调度接口，测试通过可控替身推进时间。
- 手写轮询必须带单调截止时间（`System.nanoTime()`）和超时诊断（打印最后观测状态），禁裸 `while (true)`。

## 3. 资源与状态清理

- 数据库集成测试自备并自净测试数据（唯一前缀或记录主键在 `@AfterEach` 清理，断言失败也执行）；复用共享 Testcontainers 基础设施避免每个测试类重复拉容器。
- Mockito 使用 `@ExtendWith(MockitoExtension.class)`，stub 留在单个测试内，不跨测试共享可变 mock。
- 测试内创建的 `ExecutorService` / 线程 / 客户端在 `finally` 中 `shutdownNow()` 并有界等待终止。
- 改动系统属性或环境变量必须在 `try/finally` 中还原。

## 4. 并发与事务边界

- 并发测试明确编排：启动线程 → 屏障/Future 确认到达同步点 → 释放或取消 → 有界等待结束并断言副作用。
- 不要用测试类 `@Transactional` 自动回滚去验证“事务提交后的跨连接可见性、锁竞争或事件监听 `AFTER_COMMIT`”；这类场景须用真实提交 + 显式清理。
- 跨测试不得依赖执行顺序或共享可变静态字段。
