# 分层测试与验证规范（TESTING）

## 1. 测试金字塔与覆盖率目标

| 层级 | 技术栈 | 必测范围 | 运行命令 |
| :--- | :--- | :--- | :--- |
| **L1：纯 JVM 单元测试** | JUnit 5 + MockK + Coroutines Test + Turbine | `core:error`、`core:model`、路径重定向规则、Binder `TypeBasedArgRewriter`、模块元数据解析器、所有 `ViewModel` UDF 状态机（核心逻辑覆盖率目标 ≥ 85%） | `./gradlew testDebugUnitTest`（聚合在 `verifyAll`） |
| **L2：Compose UI 测试** | `androidx.compose.ui:ui-test-junit4` | `core:designsystem` 核心组件（SegmentedListItem / ErrorBanner / TopAppBar / Adaptive 导航壳）、`feature/*` 关键页面状态渲染（加载/空态/数据态/错误态）与交互 | `./gradlew connectedDebugAndroidTest` |
| **L3：API 35+ 真机/模拟器烟测** | Android Instrumentation + 烟测脚本 | 16KB 页对齐校验、`PltHookBackend` IO 隔离生效验证、Demo 客体 APK 冷启动、LSPlant + `libxposed API 102`（`Chain`）模块 Hook 生效验证 | 真机/AVD API 35+ |

---

## 2. 必测核心边界清单

1. **`core:error`**：`AppResult.map` / `flatMap` / `recover` / `runCatchingResult` 组合子测试；确保 `CancellationException` 永远重新抛出、不被吞掉。
2. **`engine:binder`**：构造多版本模拟方法签名（含/不含 `AttributionSource`、包名位于不同参数位），验证 `TypeBasedArgRewriter` 不依赖硬编码下标仍能 100% 精准改写。
3. **`engine:native-io`**：路径前缀最长匹配、符号链接/多斜杠规范化、防递归重定向（已是沙盒路径时不二次改写），以及 `PltHookBackend` 后端切换编译（`BYTEHOOK` / `LSPLT`）。
4. **`engine:xposed`**：宿主机与本地导入 `META-INF/xposed/module.prop` 解析、作用域过滤、`libxposed API 102` `Chain` 拦截器链调度顺序与单模块异常隔离（单模块失败不影响其他模块或客体启动）。
5. **`feature/*` ViewModel**：借助 `core:testing` 的 Fake `engine:api` 与 `Turbine`，验证每个 `UiEvent` 对应的状态迁移与错误码映射。

---

## 3. API 35+ 16KB Page Size 烟测检查项

每次修改 `engine:native-io` 或 `engine:xposed` 的 CMake / Native 代码后，必须在打包产物上执行 ELF 对齐核验：

```bash
# 检查 arm64-v8a 下所有 .so 的 LOAD 段对齐值是否为 0x4000 (16384)
llvm-readelf -l <extracted_so_path> | grep LOAD
```

所有 `LOAD` 段 `Align` 必须为 `0x4000`（16KB）或更高。
