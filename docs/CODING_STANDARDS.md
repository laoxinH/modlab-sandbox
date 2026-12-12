# 编码规范与代码规模红线（CODING_STANDARDS）

本规范由 `Spotless (ktlint)`、`Detekt 2`、`Android Lint` 与 `clang-format` 自动化强制执行。

---

## 1. 代码规模红线（硬门禁）

| 指标 | 推荐目标 | 硬性上限（门禁阻断） | 强制工具 |
| :--- | :--- | :--- | :--- |
| Kotlin / Java 单文件行数 | ≤ 300 行 | **450 行** | Detekt `LargeClass` / `TooManyFunctions` |
| 单个普通函数行数 | ≤ 35 行 | **50 行** | Detekt `LongMethod` |
| 单个 `@Composable` 行数 | ≤ 60 行 | **80 行** | Code Review + 拆分子组件 |
| 函数参数个数 | ≤ 4 个 | **6 个** | Detekt `LongParameterList` |
| 函数圈复杂度 | ≤ 8 | **12** | Detekt `CyclomaticComplexMethod` |
| 嵌套深度 | ≤ 3 层 | **4 层** | Detekt `NestedBlockDepth` |
| C / C++ 单文件行数 | ≤ 300 行 | **400 行** | Code Review + 按职责拆分 |
| 单行最大字符数 | ≤ 100 | **120** | Spotless (ktlint) / `clang-format` |

---

## 2. 可执行拆分规则

1. **Feature 页面拆分（严格 5 类文件）**：
   - `*Route.kt`：负责与 `NavController`、`hiltViewModel()`、`collectAsStateWithLifecycle()` 绑定。
   - `*Screen.kt`：纯无状态 Composable，仅接收 `uiState` 与事件回调 lambda（必须附带 `@Preview`）。
   - `*UiState.kt`：不可变 `data class` / `sealed interface`，以及用户意图 `UiEvent`。
   - `*ViewModel.kt`：单向数据流（UDF）状态机，严禁持有 `Context` 或 `View` 引用。
   - `components/*.kt`：将列表卡片、对话框、空态、错误横幅拆为独立小组件。
2. **Binder 代理拆分**：每个系统服务独占一个文件（如 `ActivityManagerProxy.kt`、`PackageManagerProxy.kt`），公共参数匹配逻辑沉淀在 `TypeBasedArgRewriter.kt`。
3. **复杂转换抽纯函数**：Entity ↔ Domain ↔ UiModel 映射统一抽为独立 `Mapper.kt` 顶层扩展函数，便于单元测试。
4. **长流程拆 UseCase**：超过 3 步协调的业务逻辑（如“解析 APK → 复制文件 → 写库 → 注册沙盒”）拆分为独立 `UseCase` 类。

---

## 3. Jetpack Compose & Material 3 Expressive (`1.5.0+`) 规范

1. **主题与设计 Token**：
   - 全局必须包裹 `ModLabTheme`（基于 `MaterialExpressiveTheme` + `MotionScheme.expressive()`，提供 Dynamic Color 与静态品牌色回退）。
   - **禁止**在 `feature/*` 中直接写 `Color(0xFF...)`、`16.dp` 魔法间距或硬编码字号，一律通过 `MaterialTheme.colorScheme`、`MaterialTheme.typography`（含 `*Emphasized` 强调排版）、`MaterialTheme.shapes` 与 `ModLabSpacing` 获取。
2. **动效规范（强制使用 `MotionScheme`）**：
   - 所有交互与状态过渡动效必须取自 `MaterialTheme.motionScheme`：
     - **Spatial（空间弹簧）**：`defaultSpatialSpec()` / `fastSpatialSpec()` / `slowSpatialSpec()` 用于位置移动、尺寸缩放、形状形变与容器展开；
     - **Effects（效果弹簧）**：`defaultEffectsSpec()` / `fastEffectsSpec()` / `slowEffectsSpec()` 用于透明度（alpha）与颜色渐变（无过冲）。
   - **严禁硬编码 `tween(300)`、`spring(dampingRatio = ...)` 等魔法毫秒数或散落物理参数**。
3. **Expressive 组件选型红线**：
   - **列表**：应用列表、模块列表、设置项优先采用 `ModLabSegmentedListItem`（分段圆角列表项 + `ListItemDefaults.SegmentedGap` 间距）。
   - **主操作**：页面级高频主操作优先采用 **Floating Toolbar** 或 **Split Button**，替代传统孤立文本按钮堆叠。
   - **选中与开关反馈**：Toggle 按钮、Filter Chip、列表选中态优先采用 **Shape-morphing** 形状过渡反馈。
   - **全局导航与全面屏**：全局导航统一基于 `ModLabAdaptiveNavigationScaffold`（`NavigationSuiteScaffold`），并完整处理 Edge-to-Edge `WindowInsets` 与冷启动深浅色 SplashScreen 防白屏。
4. **性能与稳定性**：`LazyColumn` 必须提供稳定 `key`，所有 `UiState` 字段使用不可变数据结构。

---

## 4. C++20 Native 规范（`engine:native-io` / `engine:xposed`）

- 遵循 `config/clang-format/.clang-format`（基于 Google C++20 风格，4 空格缩进，120 列宽）。
- `engine:native-io` 中 POSIX IO 回调与路径规则**严禁直接包含 `<bytehook.h>` 或 `<lsplt.hpp>`**，必须经由 `plt_hook_backend.h` 解耦。
- 禁止手动 `malloc`/`free` 返回给调用方导致内存泄漏；路径拼装优先使用栈缓冲或 RAII 容器。
- 严格管理 JNI 局部引用（`ScopedLocalRef`），避免热路径（如 IO Hook）产生局部引用表溢出。
- 所有 CMake 目标必须显式链接 `-Wl,-z,max-page-size=16384` 并启用 `-fvisibility=hidden`。
