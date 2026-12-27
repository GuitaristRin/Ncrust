# Rust 与 TypeScript（Node / Bun）测试稳定性指南

## 1. TypeScript（Node Test Runner / Bun / Jest）

- 防抖、冷却、重试与定时任务优先注入 `ManualTimer` / 调度器函数并手动推进，不使用真实 `setTimeout` / `setInterval` 同步状态。
- 使用 deferred Promise 时，确保每条路径都可控地 resolve/reject，且在 teardown 中清理悬挂 Promise，避免测试失败后进程挂起。
- 禁止使用 `Atomics.wait` 阻塞测试 worker，禁止无截止时间的 `while (true)` 轮询。
- 测试结束后不残留未清除的定时器、事件监听、WebSocket、Worker 或子进程。

## 2. Rust

- 用 Channel、Barrier、Condvar（带 timeout）和注入时钟替代 `std::thread::sleep`。
- 协调测试用 Channel 接收必须使用 `recv_timeout(...)`，禁止无界 `.recv()`。
- 仅在有界信号证明工作线程已进入退出路径后再 `join()`；清理路径必须能先解除屏障并终止子进程，防止断言失败时主线程死锁在 `join()` 上。
- 测试启动的子进程必须配 watchdog 与进程树终止逻辑；仅读到 EOF 或裸 `wait()` 不是超时策略。
- 避免修改进程级全局环境变量；确实不可避免时使用互斥锁 + RAII Guard 在 `Drop` 时自动恢复原值。

## 3. 耗时预算与慢测试定位

- 为单元测试与集成测试区分合理耗时预算（如单测毫秒至秒级，重型子进程/Git 集成测试单独标注预算）。
- 发现慢测试或偶发超时时，先区分瓶颈来自「测试 setup / 外部 IO / 子进程 / 真实被测逻辑」，再针对责任层修复，不靠盲目调大全局超时掩盖问题。
