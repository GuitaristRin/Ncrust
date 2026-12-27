# React / Vitest 测试稳定性指南

适用于前端组件、自定义 hooks、状态管理与数据层测试。单元测试不连真实后端、不依赖真实墙钟时间与外网。

## 1. 渲染与清理

- 每个测试在 `afterEach` 中统一收口释放：

  ```ts
  afterEach(() => {
    cleanup();
    vi.restoreAllMocks();
    vi.useRealTimers();
  });
  ```

- 不要手工挂载节点到 `document.body`；Portal / 弹层内容使用 Testing Library 的 `screen` 与 `within` 断言。
- 涉及订阅、事件监听或卸载清理的组件，必须补充专门的 unmount 清理测试。

## 2. 确定性时间控制

- 防抖、节流、轮询、倒计时与自动刷新优先注入定时器/调度器，或使用 `vi.useFakeTimers()` + `vi.advanceTimersByTime()`（异步链路用 `advanceTimersByTimeAsync`）。
- 仅需冲刷微任务时使用 `await Promise.resolve()`，不写 `new Promise((r) => setTimeout(r, 50))`。
- 依赖延迟显现的 UI 断言，用 fake timers 精确推进后再断言，不用 `waitFor` 空等真实时间。

## 3. 数据层、路由与全局状态隔离

- **TanStack Query**：每个测试独立构造新 `QueryClient`（`retry: false`、`gcTime: 0`），禁止跨测试共享缓存实例。
- **网络请求**：统一 mock `fetch` 或注入请求层替身返回受控响应，严禁发起真实网络请求。
- **路由**：使用内存历史（如 `createMemoryHistory`），不依赖全局 `window.location`。
- **Zustand / Store**：每个测试前重置为初始状态或创建独立实例，禁止测试间共享可变状态。

## 4. 可观察断言与禁止事项

- 异步收敛优先断言用户可见输出（文本、`role`、`aria-*`、外部回调调用），使用 `findBy*` 或带显式超时的 `vi.waitFor`。
- 快照仅用于极小且稳定的结构；快照失败先区分回归与预期演进，不无脑 `-u`。
- 禁止：真实 `setTimeout` 等待、跨测试共享可变模块状态、用未 await 的 detached Promise 掩盖异步未收敛。
