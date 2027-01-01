# AGENTS.md — ModLab Sandbox 协同开发指南

本文件是面向所有人类开发者与 Coding Agents（含 `/swarm` 并行 Worker）的权威入口规范。开始任何开发前必须阅读本文件及 `docs/` 下对应文档。

---

## 1. 绝对架构红线（违反即拒绝合并）

1. **系统与 ABI 红线**：仅支持 **Android 14–17+**（`minSdk = 34`、`compileSdk = 37`、`targetSdk = 35`），仅支持 **`arm64-v8a`**。严禁引入 `Build.VERSION.SDK_INT < 34` 的死分支或 `armeabi-v7a` 兼容代码。
2. **16KB Page Size 红线**：所有 Native `.so` 必须启用 `-Wl,-z,max-page-size=16384` 与 `-fvisibility=hidden`，禁止引入未对齐的预编译二进制库；LSPlant 固定使用 16KB 对齐版本 `org.lsposed.lsplant:lsplant-standalone:6.4-afa9007`，且 C++ STL 统一使用 `c++_static`。
3. **Hook 技术栈红线**：
   - **ART Hook / Xposed 层**：统一基于 **LSPlant（`6.4-afa9007`）+ ShadowHook** + `.gnu_debugdata` MiniDebugInfo 符号索引，以 **`libxposed API 101–102`（`102.0.0`）** 为一等公民与推荐开发标准（外加 `sdk:hook-dsl`），同时正式支持**受控、隔离的旧版 Xposed API 82–93 兼容层**（复用现有 LSPlant + `XposedChainDispatcher` + `XposedInternalBypass`）；并内置 `hasMatchingModules` 纯 Kotlin 懒加载快速路径（当客体无命中任何现代或旧版模块且启用 `lazyLoadXposedRuntime` 时，100% 跳过加载 `libmodlab_xposed.so` / `liblsplant.so` / `libshadowhook.so`，实现零 Hook 库内存痕迹）。
     - **严禁引入 Pine 或 SandHook**；
     - **严禁放宽不兼容的纯 `libxposed API 100` 运行时**（坚守 `MIN_SUPPORTED_API = XposedInterface.API_101`；现代元数据按声明区间 `[minApiVersion, targetApiVersion]` 与 `[101, 102]` 重叠校验：拒绝纯 API 100 模块，允许 `minApiVersion=100` 且 `targetApiVersion >= 101` 的区间声明以 API 101–102 无参构造/`Chain` ABI 加载，加载期缺少无参构造器直接返回 `ENG_XP_UNSUPPORTED_API`）；
     - 开发 `engine:xposed` 与 `sdk:hook-dsl` 时，**必须严格遵循 `libxposed API 102` 的拦截器链（`Chain`）签名**（如 `Hooker.intercept(chain: Chain)` / `chain.proceed(...)`），**禁止误用 API 100 的旧式分离 `before`/`after` 接口签名**；
     - 旧版 Java 兼容桩类（`de.robv.android.xposed.*`、`android.content.res.XResources` / `XModuleResources` / `XResForwarder`、`android.app.AndroidAppHelper`、`external.org.apache.commons.lang3.*` 最小子集）必须严格隔离在 `engine/xposed/src/main/java/` 下、保留标准 Apache-2.0 License Header，并按职责模块化拆分（单文件 ≤ 450 行，严禁堆砌上千行单体 Java 文件），对外通过 `ModuleApiFilterClassLoader` 白名单暴露且不得污染宿主或现代 API 102 路径。
   - **Native IO 拦截**：统一通过 `engine/native-io/src/main/cpp/plt_hook_backend.h` 定义的 **`PltHookBackend`** 抽象接口访问。默认编译期后端为 **`MODLAB_PLT_BACKEND=LSPLT`**（`gradle.properties` 中 `modlab.pltBackend=LSPLT`）：纯 C++20 `ElfGotPatcher` + `ProcMapsProtector`（精确按 `/proc/self/maps` 原权限恢复 RELRO/可写段，避免 `rw-` 被误降为 `r--`）+ `DlopenPltMonitor`（仅监听 `libnativeloader.so` 与非系统/客体库的公开 C ABI `dlopen`/`android_dlopen_ext`/`__loader_*`，并使用 ARM64 `xpaclri` (`hint #7`) 剥离返回地址 PAC 位），**默认 APK 中彻底移除 `libbytehook.so`**；同时保留 `-Pmodlab.pltBackend=BYTEHOOK` 一键回退对比能力。**严禁在 POSIX IO 路径重定向规则、`/proc` 虚拟化与回调代码中直接 `#include <bytehook.h>` 或调用 ByteHook 宏**，也严禁手写 `ArtMethod` 偏移修改或引入预编译 Dobby 静态库。
   - **冲突 Native Hook 库防护**：
     - **严禁客体自带真实 `libshadowhook.so` / `libshadowhook_nothing.so`**：`NativeLibExtractor` 100% 禁止提取客体 APK 内自带的真实 `libshadowhook*.so`，且 `isSafeRealNativeLibDir` 拒绝复用含真实 `libshadowhook*.so` 的宿主机 `nativeLibraryDir`（防双份 ShadowHook 同进程改写 `linker64` 触发 `SIGTRAP`）。
     - **按需部署无害空壳 Shim**：仅当客体或外部插件的存活 `.so` 存在 `DT_NEEDED` 依赖 `libshadowhook*.so` 时，由 `GuestHookLibShimDeployer` 将构建期隔离打包在 `assets/modlab_guest_shadowhook_shim.arm64.so` 的 16KB 对齐、零 `linker64` 修改空壳 Shim（含完整 ShadowHook 1.x/2.x C ABI 与 `com.bytedance.shadowhook.ShadowHook` JNI 桩）部署为只读 `libshadowhook.so`；清理/启动时通过 SHA-256 校验保留合法 Shim、立即删除任何真实或被篡改的 `libshadowhook*.so`。无依赖的普通应用绝不部署该文件。
     - **`LSPLT` 下按 `DT_NEEDED` 保留客体 `libbytehook.so`**：宿主 APK 在 `LSPLT` 后端下保持 **0 宿主 `libbytehook.so`**；客体目录中的 `libbytehook.so` 仅在被非冲突业务/插件 `.so` 的 `DT_NEEDED` 强依赖时保留或自愈恢复。
   - **隐藏 API 绕过**：统一使用 **`AndroidHiddenApiBypass`**（`6.2`）+ 轻量 Kotlin 反射封装；**严禁引入 APT 反射代码生成器**。
4. **Binder 回环与零框架 ART Hook / 零 `InMemoryDexClassLoader` 红线**：
   - 沙盒引擎自身统一采用 **`RegisterNatives(BinderProxy.transactNative)` + 系统 `IXxx$Stub` 本地回环反序列化**（含 23 个专属服务代理 + 动态 Stub 生成写入只读磁盘 DEX 并经标准 `PathClassLoader` 加载），**严禁修改 `ServiceManager.sCache`、`sServiceManager` 或各 Manager 挂载 JDK 动态代理**，**严禁用 LSPlant Hook 任何 Android 系统框架类**，**严禁使用 `InMemoryDexClassLoader`**。
   - LSPlant + `libxposed API 101–102`（及受控旧版 API 82–93 兼容层）仅服务于用户启用的 Xposed 模块；无命中模块且启用 `lazyLoadXposedRuntime` 时严禁强拉 LSPlant；回环内部转发必须经过 `XposedInternalBypass` 防止现代或旧版模块递归。
   - 参数改写必须使用 `TypeBasedArgRewriter` 按**参数类型或语义特征**匹配，**严禁硬编码参数下标**（如 `args[2] = hostPkg`）。
   - 客体 `ContextImpl` 归属身份统一由 `GuestContextIdentityPatcher` 对齐宿主 `mOpPackageName`/`mAttributionSource`（保留 `mBasePackageName` 为客体包名），覆盖 `AudioTrack`/`AudioFlinger`/`ClipboardManager` 等原生与框架调用。
5. **`seccomp` / `SIGSYS` 异步信号安全与栈预算红线**：
   - `SIGSYS` 处理路径必须 100% 异步信号安全（零 `malloc`/`new`/互斥锁/`std::string`，仅使用栈缓冲 + 无锁 `SeccompFlatSnapshot` + `modlab_raw_syscall6`）；关键分发函数控制栈帧远低于 16KB `sigaltstack`（目标 `< 3 KB`，必要时标注 `__attribute__((noinline))`），非自有 `SIGSYS` 必须透明透传原处理器。
6. **全局单槽点链式共存与宿主消息隔离红线**：
   - 接管 `ActivityThread.mH.mCallback` 等进程级单槽回调点时，必须以线程安全、去重的有序链（如 `CopyOnWriteArrayList`）保留全部被顶替的客体 SDK 回调，禁止单字段覆盖丢弃。
   - 宿主 `StubService$P*` 的内部生命周期消息（`CREATE_SERVICE` / `SERVICE_ARGS` / `STOP_SERVICE` / `BIND_SERVICE` / `UNBIND_SERVICE`）必须屏蔽客体 `mCallback` 劫持直达 `ActivityThread$H`；重排守卫仅限必要 Service 生命周期方法，禁止在无关广播路径滥用。
7. **可见代码路径单一真源与沙盒内升级三重校验红线**：
   - `PackageManager`、`LoadedApk`、`/proc/self/maps`、`readlink` 与 Native IO 的代码路径必须统一经由 `StealthVirtualCodePath.resolveVisiblePaths(...)`；走真实安装布局（`usesRealInstallLayout == true`）时严禁再叠加冗余 IO 重定向。
   - 复用宿主机真实安装路径前必须同时校验 **`versionCode` + `base.apk` 文件大小 + split APK 数量 + `realInstallNativeLibDirSafe`**，确保沙盒内升级/降级/替换后透明加载沙盒新版。
8. **`/proc/*/maps` 零页洞与共享无锁 vfd 表红线**：
   - `maps` / `smaps` 规范化严禁粗暴删行制造可执行页洞（使用匿名化或截断标签规范化代替）；PLT 与 `seccomp` 双路径必须共享同一无锁 `(fd, kind, tid)` `proc_vfd_table`，确保 `/proc/<pid>/task/<tid>/*` 与 `/proc/thread-self/*` 跨通道 `readlinkat` 一致还原。
9. **模块单向依赖禁区**：
   - `feature:*` 之间**禁止**互相依赖。
   - `feature:*` 与 `core:*` **禁止**依赖 `engine:sandbox`、`engine:binder`、`engine:native-io`、`engine:xposed`、`engine:stealth`；只能依赖 `engine:api`。
   - `engine:binder`、`engine:native-io`、`engine:xposed`、`engine:stealth` 四者平级隔离，禁止互相依赖，仅由 `engine:sandbox` 统一编排。
   - `core:model` 与 `core:error` 必须保持为纯 JVM Kotlin 模块，禁止依赖 Android SDK。
10. **UI 与动效规范红线（Pixel Android 17 M3 Expressive，详见 `docs/UI_AND_MOTION_SPEC.md`）**：
   - 100% Jetpack Compose + Material 3 Expressive（`MaterialExpressiveTheme` + `MotionScheme.expressive()`）；统一采用 `surfaceContainer` 画布 + `surfaceContainerLowest` 分组圆角卡片层级与 `ModLabTonalIconBadge` 语义圆形底托。
   - `feature/*` 中禁止硬编码 `Color(...)`、`sp`、`dp` 魔法值，必须使用 `core:designsystem` 提供的 Token 与组件。
   - **动效红线（`ModLabMotion`）**：统一使用 `core/designsystem/motion/ModLabMotion.kt`（基于 `MaterialTheme.motionScheme` 的 Spatial / Effects 分层，并支持系统「移除动画」`LocalModLabReducedMotion` 自动降级），**严禁硬编码 `tween(300)` 等魔法毫秒数**。
   - **组件与文案红线**：主 Tab 统一使用 `ModLabCollapsingTopAppBar`（`MediumTopAppBar`）、`ExtendedFloatingActionButton`、`PullToRefreshBox`（模块页）与 `PrimaryTabRow + HorizontalPager`（诊断页）；布尔开关统一 `ModLabExpressiveSwitch`、单选分段统一 `ModLabSingleChoiceSegmentedRow`；复杂配置走渐进披露 `ModalBottomSheet`，严禁 `onClick = {}` 假水波纹，高危操作必弹确认框；用户可见文案严格遵循全 App 统一通俗术语表并配 `?` 说明弹窗（`ModLabOptionInfoDialog`）。
11. **代码规模红线**（详见 `docs/CODING_STANDARDS.md`，由 Detekt 与 Gradle `checkCppFileLineLimits` 强制拦截）：
   - Kotlin 单文件推荐 ≤ 300 行，**硬上限 450 行**；
   - 单函数 ≤ 50 行；圈复杂度 ≤ 12；参数 ≤ 6；
   - 单个 `@Composable` ≤ 80 行；C/C++ 单文件 ≤ 400 行。
12. **错误处理红线**（详见 `docs/ERROR_HANDLING.md`）：跨模块公开 API 必须返回 `AppResult<T>` 或 `Flow<AppResult<T>>`，禁止跨层裸抛 `RuntimeException` 或空 `catch {}` 吞异常。

---

## 2. 仓库地图与模块所有权

| 模块路径 | 职责边界 | 允许依赖 |
| :--- | :--- | :--- |
| `build-logic/` | Gradle Convention Plugins、质量门禁、`StubManifestGeneratorPlugin`（每槽独立 `taskAffinity` + 4 个真内核 `StubIsolatedService$I0..I3` 隔离槽位 + 日夜自适应 `Theme.ModLab.StubLaunch`） | 仅 Gradle / AGP 9 插件 API |
| `app/` | 壳工程、`Application`（含 `:iso*` 最小 Hidden API 豁免与模块包变更监听）、Hilt 根 DI 装配、Type-Safe `NavHost`、SplashScreen、M3 Expressive 启动过渡页 (`GuestLaunchSplashActivity`)、桌面快捷方式直达 (`SandboxShortcutLaunchActivity`)、`releaseVerify` R8 验测构建 | `feature:*`, `core:*`, `engine:api`, `engine:sandbox` |
| `core/model/` | 纯领域模型（`VirtualApp` 含 `iconPath`, `IconBadgePolicy`, `SharedPublicDirectory`, `SandboxBackupSummary`, `StealthPolicy`, `PackageSignatureSnapshot`, `XposedModule` 含 `hostingMode`/`advertiseSystemCapCompat`, `ModuleScope`, `XposedLogEntry`） | 无（纯 JVM Kotlin） |
| `core/error/` | `ModLabError` 密封错误树与 `AppResult<T>` | 无（纯 JVM Kotlin） |
| `core/common/` | 协程 `DispatcherProvider`、`HiddenApi` 轻量封装、日志抽象、共享 `SandboxIconBadgeRenderer` 与 `SandboxIconMemoryCache` | `core:model`, `core:error` |
| `core/data/` | DataStore 偏好设置（含 `sharedPublicDirectories`、`stealthPolicy`、`iconBadgePolicy`、`acceptedTermsVersion`/`onboardingCompleted`）+ Room v6（`MIGRATION_1_2`..`MIGRATION_5_6` 非破坏性迁移，严禁破坏性清空） | `core:model`, `core:error`, `core:common` |
| `core/designsystem/` | M3 Expressive Theme、`ModLabMotion`、`ModLabIcons`、`ModLabCollapsingTopAppBar`、`ModLabExpressiveSwitch`、`ModLabSingleChoiceSegmentedRow`、`ModLabTonalIconBadge`、`ModLabOptionInfoDialog`、`ModLabSearchBar`、Adaptive 导航壳、Segmented 列表项、ErrorBanner | `core:error`, Compose Material 3 (`1.5.0+`) |
| `core/testing/` | 测试调度器、Fake `engine:api` 实现、共享测试夹具 | `core:model`, `core:error`, `core:common`, `engine:api` |
| `engine/api/` | 引擎对外稳定契约接口（`SandboxAppController` 含 `launchAppWithProgress`、`XposedModuleController`、`EngineDiagnosticsProvider` 含 `xposedLogs`） | `core:model`, `core:error` |
| `engine/binder/` | `RegisterNatives(BinderProxy.transactNative)` + `IXxx$Stub` 本地回环引擎（只读磁盘 DEX + `PathClassLoader`）、23 个核心系统服务代理、`GenericPackageRewriteProxy`、`ActivityThreadHandlerProxy` 链式共存与 `StubService$P*` 消息隔离 | `core:common`, `core:error` |
| `engine/native-io/` | C++20 + `PltHookBackend`（默认静态 `LSPLT` 零宿主 `libbytehook.so` / `-Pmodlab.pltBackend=BYTEHOOK` 回退）、`seccomp`/`SIGSYS` 低栈帧过滤、共享无锁 `(fd, kind, tid)` `proc_vfd_table`、零页洞 `/proc` 虚拟化、Native 崩溃信号落盘、隔离打包的 16KB 空壳 `assets/modlab_guest_shadowhook_shim.arm64.so` | `core:error` |
| `engine/stealth/` | 纯 Kotlin/Android 可插拔隐蔽扩展（零 `.so`）：原包签名提取/缓存、`SigningInfo` 构建、`/proc` 过滤规则、`StealthVirtualCodePath.resolveVisiblePaths` 单一真源可见代码路径与可疑包过滤 | `core:model`, `core:error`, `core:common` |
| `engine/xposed/` | C++20 + LSPlant (`6.4-afa9007`) + ShadowHook + `.gnu_debugdata` 解析 + `libxposed API 101–102` 主运行时 + 受控隔离的旧版 Xposed API 82–93 兼容层（按需懒加载 + `XposedInternalBypass` + `ModuleAwareXposedLogSink` 日志回流）与双来源加载器 | `core:model`, `core:error`, `core:common` |
| `engine/sandbox/` | 16 槽多进程池 + 4 个真内核 `StubIsolatedService` 隔离槽位、`GuestHookLibShimDeployer` 按需空壳 Shim 部署、`HostModulePathReconciler` 路径实时对账、`GuestAbnormalExitRecorder` 精准死因归档、两段式预热与死槽重试、无损跨槽 `StubContentProvider`、离线真图标水合、`SandboxTaskWatcherService` + `SlotDeathMonitor` 与 6 步启动管线 | `engine:api`, `engine:binder`, `engine:native-io`, `engine:xposed`, `engine:stealth`, `core:common` |
| `feature/apps/` | 沙盒应用与分身列表（离线真图标 + 角标、实时搜索、`ModLabSearchBar`）、宿主应用克隆选择器、SAF APK 导入、添加到桌面快捷方式、SAF 数据备份/恢复 | `core:designsystem`, `core:data`, `core:model`, `core:error`, `engine:api` |
| `feature/modules/` | Xposed 模块列表（真实应用图标 + Shape-morphing 容器 + 实时搜索）、一键直达模块日志、按 `(packageName, userId)` 粒度可搜索作用域绑定（展示沙盒应用真图标） | 同上 |
| `feature/diagnostics/` | 引擎健康状态（含 `LSPLT` 后端与 Xposed 懒加载正常态）、顶部双分段「模块日志」实时调试视图（过滤/搜索/展开堆栈/复制/清空）、诊断包导出 | `core:designsystem`, `core:model`, `core:error`, `engine:api` |
| `feature/settings/` | 主题/动态取色、应用图标角标开关与位置（右下角/左下角）、公共存储目录共享开关、隐私与隐蔽模式总/子开关、引擎配置 | `core:designsystem`, `core:data`, `engine:api` |
| `sdk/hook-dsl/` | 面向插件开发者的 `libxposed API 102` (`Chain`) Kotlin DSL 扩展 | `io.github.libxposed:api:102.0.0` |

> 参考源码位于同级只读目录 `../NewBlackbox/`，严禁修改 `../NewBlackbox/` 内任何文件，也严禁直接复制粘贴未清洗的旧代码。

---

## 3. 黄金命令表（提交前必须全绿）

在 `modlab-sandbox/` 根目录执行：

```bash
# 1. 自动格式化全部 Kotlin / Gradle 文件
./gradlew spotlessApply

# 2. 一键运行全部静态门禁与 JVM 单元测试（Spotless + Detekt 2 + Android Lint + C++ ≤400 行检查 + JUnit 5）
./gradlew verifyAll

# 3. 仅运行某模块单元测试（示例）
./gradlew :engine:binder:testDebugUnitTest

# 4. 构建 Debug 与 R8 混淆验测 APK（arm64-v8a）
./gradlew :app:assembleDebug :app:assembleReleaseVerify

# 5. 检查 C++ 代码格式（如本机安装 clang-format）
clang-format --dry-run --Werror -style=file:config/clang-format/.clang-format engine/native-io/src/main/cpp/*.cpp engine/native-io/src/main/cpp/*.h engine/xposed/src/main/cpp/*.cpp
```

---

## 4. 标准操作清单（SOP）

### SOP-A：新增一个 Binder SystemService Proxy
1. 在 `engine/binder/src/main/kotlin/com/modlab/sandbox/engine/binder/proxies/` 下新建 `<ServiceName>Proxy.kt`（1 Service = 1 File，≤ 300 行）。
2. 继承 `AbstractBinderProxy`，声明 `serviceName` 并注册需要拦截的 `MethodInterceptor`。
3. 所有包名、`AttributionSource`、`ComponentName`、`Intent` 改写**必须**调用 `TypeBasedArgRewriter`，禁止下标硬编码。
4. 失败或反射缺失时通过 `BinderHookResult` 转换为 `EngineError.Binder` 上报诊断流，禁止静默吞异常。
5. 在 `BinderProxyRegistry` 注册该代理，并在 `engine/binder/src/test/` 补齐 JVM 参数改写单元测试。
6. 执行 `./gradlew :engine:binder:spotlessCheck :engine:binder:detekt :engine:binder:testDebugUnitTest`。

### SOP-B：新增一个 `feature/*` 页面（Pixel Android 17 M3 Expressive）
1. 在目标 feature 模块按职责拆分为独立文件：`*Route.kt`（NavEntry + ViewModel 绑定）、`*Screen.kt`（无状态 Composable）、`*UiState.kt`（不可变状态 + UiEvent）、`*ViewModel.kt`（UDF 状态机）、`components/*.kt`（子组件，单个 ≤ 80 行）。
2. 必须复用 `core:designsystem` 的 `ModLabCollapsingTopAppBar` / `ModLabTopAppBar`、`ModLabSegmentedListItem`、`ModLabTonalIconBadge`、`ModLabExpressiveSwitch`、`ModLabSingleChoiceSegmentedRow`、`ModLabOptionInfoDialog`、`ModLabErrorBanner` 与 `ModLabSpacing`；动效一律经由 `ModLabMotion`（基于 `MaterialTheme.motionScheme` 且自动支持 Reduced Motion 降级），禁止写死毫秒数。
3. 页面画布使用 `surfaceContainer`、卡片使用 `surfaceContainerLowest`，主操作使用滚动收缩 `ExtendedFloatingActionButton`，二级复杂配置收口至 `ModalBottomSheet`；严禁 `onClick = {}` 假水波纹；文案遵循 `docs/UI_AND_MOTION_SPEC.md` 统一通俗术语表。
4. 仅注入 `engine:api` 或 `core:data` 接口，禁止直接依赖引擎实现。
5. 在 `app` 的 Type-Safe `NavHost` 注册路由，并补齐 `ViewModel`（JUnit 5 + Turbine）单测与关键 Compose UI 测试。
6. 执行 `./gradlew verifyAll`。

### SOP-C：新增 Native IO 规则与 `PltHookBackend` 边界约束
1. **严格隔离后端**：所有 POSIX IO 拦截回调、`/proc` 虚拟化与路径重定向 Trie 代码**只能 `#include "plt_hook_backend.h"`**，通过 `GetPltHookBackend()`、`PltCallScope` 与 `CallOriginal()` 交互，**严禁直接引入 `<bytehook.h>` 或 ByteHook 宏**。
2. 路径映射规则采用不可变快照 + 原子共享指针（线程安全、零 `malloc` 泄漏），并在对应测试中覆盖最长前缀匹配与防递归重定向；虚拟 `/proc` fd 必须通过 `close` 钩子清理并经 `readlink` 前缀校验防整数 fd 复用误伤。
3. 保持 `CMakeLists.txt` 的 `MODLAB_PLT_BACKEND`（默认 `LSPLT` / 回退 `BYTEHOOK`）编译期开关、`-fvisibility=hidden` 与 `-Wl,-z,max-page-size=16384`，编译后使用 `scripts/verify_16kb_and_smoke.ps1` 验证全部宿主 `.so` 与 `assets/modlab_guest_shadowhook_shim.arm64.so` 的 `LOAD` 段 `Align` 为 `0x4000`，且宿主 `lib/` 中不含 `libbytehook.so` 或 `libmodlab_guest_shadowhook_shim.so`。

### SOP-D：网络下载与 Git 拉取/推送代理规范
1. 在执行外部文件下载（`curl` / `Invoke-WebRequest` / Gradle 依赖同步）或 `git fetch` / `git pull` / `git push` 时，**优先读取并使用当前系统代理**（Windows 下可通过 `HKCU:\Software\Microsoft\Windows\CurrentVersion\Internet Settings` 的 `ProxyEnable` / `ProxyServer` 或环境变量 `HTTP_PROXY` / `HTTPS_PROXY` 获取）。
2. 使用 `curl` 时显式传入 `-x <system_proxy>`；使用 `git` 时按需传入 `-c http.proxy=<system_proxy> -c https.proxy=<system_proxy>`（或写入本机 `git config`），避免裸连海外源导致超时或限速。

### SOP-E：Git 分支、提交与合并规范
1. **分支隔离**：严禁直接在 `main` 分支开发或提交未验证代码；所有任务必须从最新 `main` 切出独立分支（`feat/*`、`fix/*`、`refactor/*`、`perf/*`、`docs/*`、`test/*`、`chore/*`）。
2. **原子化 Conventional Commits**：提交信息严格遵循 `<type>(<scope>): <subject>`（完整规范见 `CONTRIBUTING.md`），禁止无意义提交信息（如 `fix` / `update` / `wip`）。
3. **合并前强制门禁**：合入 `main` 前必须顺序通过 `./gradlew spotlessApply verifyAll`、`:app:assembleReleaseVerify` 以及 16KB ELF 对齐检查；本地合入使用 `git merge --no-ff <branch>` 并清理已合并分支，PR 合入优先 Squash 或 `--no-ff`；严禁对 `main` 执行 `git push --force`。
4. **推送审批边界**：仅在用户明确要求推送时执行 `git push`，日常任务默认只完成本地分支合并并保持工作区干净。

---

## 5. 延伸阅读
- 架构与进程启动管线：`docs/ARCHITECTURE.md`
- Phase 1 真机兼容性报告与 Phase 2 规划：`docs/COMPATIBILITY_REPORT.md`
- 编码规模、M3 Expressive 风格与拆分规范：`docs/CODING_STANDARDS.md`
- UI 设计系统、统一术语与 `ModLabMotion` 全局动效规范：`docs/UI_AND_MOTION_SPEC.md`
- 统一错误层级与边界转换：`docs/ERROR_HANDLING.md`
- 分层测试金字塔与真机烟测：`docs/TESTING.md`
