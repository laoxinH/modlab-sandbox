# 编码规范与代码规模红线（CODING_STANDARDS）

本规范由 `Spotless (ktlint)`、`Detekt 2`、`Android Lint` 与 `clang-format` 自动化强制执行。

> **系统与 ABI 编码基线**：项目统一面向 **Android 14–17+**（`minSdk = 34`、`compileSdk = 37`、`targetSdk = 35`）与纯 **`arm64-v8a`**。所有仅存在于 API 35+ 的公开 SDK 调用必须配合 `Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM` 显式守卫并通过 Android Lint `NewApi` 零报错检查；严禁引入 `Build.VERSION.SDK_INT < 34` 的死分支或 `armeabi-v7a` 兼容代码。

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
| C / C++ 单文件行数 | ≤ 300 行 | **400 行** | Gradle `checkCppFileLineLimits` (`verifyAll`) + Code Review |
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
5. **旧版 Xposed Java 兼容层拆分**：`engine/xposed/src/main/java/` 下的旧版 API 82–93 兼容类（如 `XposedHelpers`）必须按职责拆分为包内私有协作小文件（反射查找、字段读写、方法调用、附加字段/资源辅助等），保持单个 Java 文件 ≤ 450 行、保留标准 Apache-2.0 License Header，且严禁破坏对外公开静态方法签名。

---

## 3. Jetpack Compose & Pixel Android 17 M3 Expressive 规范

完整视觉与动效细则见 `docs/UI_AND_MOTION_SPEC.md`。

1. **主题与 Surface 色阶**：
   - 全局必须包裹 `ModLabTheme`（基于 `MaterialExpressiveTheme` + `MotionScheme.expressive()`，并自动向下注入 `LocalModLabReducedMotion`）。
   - 页面画布底色统一使用 `MaterialTheme.colorScheme.surfaceContainer`，分组圆角卡片使用 `surfaceContainerLowest`，图标容器使用 `ModLabTonalIconBadge`（40dp 语义圆形底托）。
   - **禁止**在 `feature/*` 中直接写 `Color(0xFF...)`、`16.dp` 魔法间距或硬编码字号，一律通过 `MaterialTheme.colorScheme`、`MaterialTheme.typography`（含 `*Emphasized` 强调排版）、`MaterialTheme.shapes` 与 `ModLabSpacing` 获取。
2. **全局统一动效规范（`ModLabMotion`）**：
   - 所有页面切换、视图切换、折叠展开、列表重排与微交互必须经由 `core/designsystem/motion/ModLabMotion.kt` 获取，100% 基于 `MaterialTheme.motionScheme`（**Spatial** 空间弹簧 vs **Effects** 透明/颜色效果弹簧），并在系统「移除动画」（`ANIMATOR_DURATION_SCALE == 0f`）时自动降级为无位移/即时过渡。
   - **严禁硬编码 `tween(300)`、`spring(dampingRatio = ...)` 等魔法毫秒数或散落物理参数**。
3. **组件选型与通俗文案红线**：
   - **顶栏与主操作**：主 Tab 顶栏统一使用 `ModLabCollapsingTopAppBar`（`MediumTopAppBar` 折叠大标题）；列表页主操作使用自动收缩 `ExtendedFloatingActionButton`；模块页使用 `PullToRefreshBox` 下拉刷新；诊断页使用 `PrimaryTabRow + HorizontalPager`。
   - **控件 100% 统一**：布尔开关统一 `ModLabExpressiveSwitch`（禁止宽大 `FilledTonalToggleButton`）；单选分段统一 `ModLabSingleChoiceSegmentedRow`；列表项优先 `ModLabSegmentedListItem`。
   - **渐进披露与防误触**：二级复杂配置收口至 `ModalBottomSheet`；**严禁**只读行使用 `onClick = {}` 假水波纹；高危操作必弹 M3 `AlertDialog` 二次确认。
   - **通俗术语与 `?` 说明弹窗**：统一使用「沙盒应用 / 本机 / 隐身与防检测 / 沙盒角标 / 公共文件夹共享 / 运行进程」，高阶选项配 `ModLabInfoIconButton` + `ModLabOptionInfoDialog`。
4. **性能与稳定性**：`LazyColumn` / `LazyVerticalGrid` 必须提供稳定 `key` 与 `Modifier.animateItem(...)`，所有 `UiState` 字段使用不可变数据结构。

---

## 4. C / C++20 Native 规范（`engine:native-io` / `engine:xposed`）

- 遵循 `config/clang-format/.clang-format`（基于 Google C++20 风格，4 空格缩进，120 列宽）；单文件硬上限 400 行，由 `verifyAll` 内置的 `checkCppFileLineLimits` 自动拦截。
- `engine:native-io` 中 POSIX IO 回调与路径规则**严禁直接包含 `<bytehook.h>` 或 `<lsplt.hpp>`**，必须经由 `plt_hook_backend.h` 解耦。
- `seccomp` / `SIGSYS` 处理函数必须 100% 异步信号安全（零堆分配、零互斥锁、零 `std::string`），栈帧严格控制在 16KB `sigaltstack` 安全预算内（目标 `< 3 KB`），非自有 `SIGSYS` 必须透传原处理器。
- `/proc/*/maps` 与 `smaps` 规范化严禁粗暴删行制造可执行页洞；PLT 与 `seccomp` 必须共享无锁 `(fd, kind, tid)` `proc_vfd_table`。
- 禁止手动 `malloc`/`free` 返回给调用方导致内存泄漏；路径拼装优先使用栈缓冲或 RAII 容器。
- 严格管理 JNI 局部引用（`ScopedLocalRef`），避免热路径（如 IO Hook）产生局部引用表溢出。
- 所有 CMake 目标必须显式链接 `-Wl,-z,max-page-size=16384` 并启用 `-fvisibility=hidden`；面向客体按需部署的空壳 Shim（`guest_shadowhook_shim.c`）必须隔离打包进 `assets/`，严禁泄漏进宿主 `jniLibs/`，且不得包含宿主包名或引擎特征字符串。
