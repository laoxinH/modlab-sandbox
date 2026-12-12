# 系统架构说明（ARCHITECTURE）

## 1. 架构目标与原则

ModLab Sandbox 是面向 **Android 15–17+ (`arm64-v8a`)** 的无 Root 应用虚拟容器与现代 Xposed（**LSPlant `6.4-afa9007` + ShadowHook + `libxposed API 102` (`102.0.0`)**）运行时。设计遵循四大原则：

1. **单向依赖与契约隔离**：UI/Domain 只面向 `engine:api`，底层引擎变更不波及业务页面。
2. **引擎内部解耦**：`binder`、`native-io`、`xposed` 平级独立，仅由 `engine:sandbox` 编排；其中 `native-io` 内部进一步通过 `PltHookBackend` 隔离具体 PLT Hook 库。
3. **版本前瞻性**：不做历史 Android 5–14 兼容（`minSdk = 35`、`compileSdk = 37`、`targetSdk = 35`），所有反射与 Binder 拦截围绕 Android 15+ 设计并按参数类型匹配。
4. **多 Agent 并行友好**：每个模块拥有清晰的文件边界、独立单测和稳定接口。

---

## 2. 进程模型与占坑组件

宿主 APK 运行时包含三类进程：

| 进程名 | 角色 | 职责 |
| :--- | :--- | :--- |
| `com.modlab.sandbox`（主进程） | Host UI Process | 运行 Compose Material 3 Expressive 界面、SplashScreen、Room/DataStore、宿主已安装应用扫描克隆、SAF APK 导入、IPC 控制桥 (`SandboxIpcProvider`) 与诊断聚合 |
| `com.modlab.sandbox:core` | Sandbox Core Server | 承载虚拟 `SandboxPackageService`、`SandboxActivityService`、`ProcessSlotPool`（管理 16 个槽位生命周期） |
| `com.modlab.sandbox:p0` .. `:p15` | Guest Slot Processes | 16 个由 `StubManifestGeneratorPlugin` 自动声明的占坑进程槽，每个槽位包含 `StubActivity$PN`、`StubTranslucentActivity$PN`（`@android:style/Theme.Translucent.NoTitleBar`）、`StubService$PN`、`StubContentProvider$PN` |

---

## 3. 客体 App 启动与 Hook 注入时序

1. **宿主触发启动**：`feature:apps` 调用 `SandboxAppController.launchApp(packageName, userId = 0)`；宿主通过 `SandboxHostIpcBridge` 发布启动快照（同时重置该槽位的熔断计数器）。
2. **槽位分配与 Intent 封装**：
   - `SandboxCoreCoordinator` 从 `ProcessSlotPool` 分配空闲槽位 `:pN`。
   - `StubIntentRewriter` + `AndroidIntentCarrierBridge` 将客体目标 `Intent` 改写为 `StubActivity$PN` 或 `StubTranslucentActivity$PN`（依据 `ApkPackageParser` 通过 `Resources.Theme` 解析的 `windowIsTranslucent`/`windowIsFloating`/`windowShowWallpaper`）；所有目标元信息以扁平原始类型 + `Parcel.marshall()` 字节数组封装（不嵌套 `Intent` extra），完全兼容 Android 17 `[IntentRedirect Hardening]`。
3. **客体进程早挂载与熔断保护（`GuestSlotRuntimeCoordinator`）**：
   - 在 `ModLabApplication.attachBaseContext()` 尽早执行 `HiddenApiBypass`，`onCreate()` 安装进程内唯一共享的 `ActivityThreadHandlerProxy`、`StubRuntimeHooks.lifecycleHook` 与 `VirtualActiveServices`（`StubServiceDispatcher`）。
   - `CrashLoopCircuitBreaker` 按 `slotIndex + packageName` 持久化冷启动时间戳：若 10 秒内连续异常重启 ≥ 3 次，主动触发熔断（`ENG_PROC_CRASH_LOOP`），在 `StubActivity.onCreate()` 先执行 `finishAndRemoveTask()`，随后经 IPC 通知宿主释放槽位并提示用户，杜绝加固壳导致的无限黑屏循环。
4. **6 步客体进程初始化（`GuestProcessBootstrapper`）**：
   - **步骤 1**：调用 `HiddenApiBypass.addHiddenApiExemptions("")` 解除 Android 15+ 非 SDK 接口限制。
   - **步骤 2**：预创建沙盒内部与外部目录（`external/Android/data/<pkg>/{files,cache}`、`external/Android/obb/<pkg>`），向 `engine:native-io` 推送路径映射快照（含 `/sdcard`、`/storage/emulated/0`、`/storage/self/primary`），通过 `PltHookBackend` 激活 32 个 POSIX IO PLT/GOT 钩子。
   - **步骤 3**：将客体所有 `ContentProvider` authority 注册至 `:pN` 的 `StubIntentRewriter`，安装 `engine:binder` 的 **23 个核心 SystemService Proxy**（含 `AutofillManagerProxy`、`InputMethodManagerProxy`、`AppWidgetManagerProxy`、`AlarmManagerProxy`、`ContentServiceProxy` 等）及 `ServiceManagerFallbackHook` + `GenericPackageRewriteProxy`（同时清扫 `ServiceManager.sCache` 中预缓存的次级 Java AIDL 服务，如 `clipboard`）。
   - **步骤 4**：构建客体 `LoadedApk`、`PathClassLoader` 与隔离 `ContextImpl`（补齐 `ApplicationInfo.credentialProtectedDataDir = dataDir`），调用 `GuestContextIdentityPatcher` 将 `ContextImpl.mOpPackageName` 与 `mAttributionSource` 对齐宿主身份（保留 `mBasePackageName` 为客体包名），并将当前主线程 `Thread.currentThread().contextClassLoader` 切换为客体 `ClassLoader`（确保后续 `ServiceLoader` 与子线程均命中客体 APK）。
   - **步骤 5**：初始化 `engine:xposed`（16KB 对齐 **`lsplant-standalone:6.4-afa9007`** + **`ShadowHook`** + `.gnu_debugdata` MiniDebugInfo `libart.so` 符号索引），加载命中作用域的 **`libxposed API 102`（`102.0.0`）** 模块（宿主机已装 + 本地导入），按拦截器链（`Chain`）契约注册 Hook。
   - **步骤 6**：注册 `GuestContextIdentityPatcher.installActivityContextPatcher`（在每个客体 `Activity` `onActivityPreCreated` 时自动补齐其新派生 `ContextImpl` 的 `mOpPackageName`/`mAttributionSource`），回调客体 `Application.attachBaseContext()` → 安装客体 `ContentProvider` → `Application.onCreate()` → 放行 `LaunchActivityItem` 启动真实客体 `Activity`。

---

## 4. 关键运行时子系统说明

### 4.1 虚拟 Service 分派（`VirtualActiveServices`）
- `StubService$P0..P15` 将 `onStartCommand` / `onBind` / `onRebind` / `onUnbind` / `onDestroy` 全部委托给 `VirtualActiveServices`。
- `AndroidIntentCarrierBridge` 为每个目标客体 Service 生成唯一 `action`（`com.modlab.sandbox.stub.SERVICE:<pkg>/<class>`），保证 Android AMS `Intent.filterEquals()` 为同一槽位上的不同客体 Service 独立维护 `IntentBindRecord` 与 `IBinder`。
- `VirtualActiveServices` 在客体 `ClassLoader` 下实例化目标 `Service`，通过反射执行 `Service.attach()` 与 `GuestContextIdentityPatcher`，精准调度生命周期并向绑定方返回真实客体 `IBinder`；`stopService` 仅停止目标虚拟服务而不误杀共享 `StubService$PN`。

### 4.2 冲突 Native Hook 库隔离（`NativeLibExtractor`）
- 宿主进程已加载 16KB 对齐的 `libshadowhook.so` 与 `libbytehook.so`。若大型客体 APK（如 Bilibili）内自带同名库，解压后会在同一进程内产生双份实例并重复 Inline Hook `linker64`，直接引发 `SIGTRAP`。
- `NativeLibExtractor` 在解压与启动 `hydrateInstalledPackage()` 阶段主动跳过并清理 `CONFLICTING_HOST_HOOK_LIBS`（`libshadowhook.so`、`libshadowhook_nothing.so`、`libbytehook.so`），同时完整保留全部客体业务 `.so`。

### 4.3 `engine:native-io` 的 `PltHookBackend` 后端解耦与 Android 17 GOT 回退
为兼顾一期快速稳定落地、Android 17+ 兼容性与二期强反检测需求（避免 `/proc/self/maps` 暴露 `libbytehook.so` / `libshadowhook.so`），`engine:native-io` 在 C++20 层强制设立 `PltHookBackend` 边界（`engine/native-io/src/main/cpp/plt_hook_backend.h`）：

```text
POSIX IO 回调（32 符号：posix_io_callbacks.cpp）& 不可变路径快照（path_redirector.cpp）
          │  严禁 include bytehook.h / lsplt.hpp
          ▼ 仅依赖 plt_hook_backend.h (PltHookBackend / PltCallScope / CallOriginal)
┌──────────────────────────────────┴──────────────────────────────────┐
│ MODLAB_PLT_BACKEND=BYTEHOOK (默认)                                  │ MODLAB_PLT_BACKEND=LSPLT (二期预留)
│ bytehook_backend.cpp + elf_got_fallback.cpp                         │ lsplt_backend.cpp
│ • Android 15-16：ByteHook >= 1.1.2 AUTOMATIC 模式                   │ • LSPlt 静态链入 libmodlab_io.so（零外露 .so）
│ • Android 17+：检测到 ByteHook dl_monitor 因 linker64 PKv 签名失效  │ • 自建 linker dlopen 线程安全刷新监听
│   时，自动启用基于 dl_iterate_phdr + sysconf(_SC_PAGESIZE) 的       │
│   ELF64 GOT/PLT 直接修补（无硬编码偏移，4KB/16KB 页大小自适应）      │
└─────────────────────────────────────────────────────────────────────┘
```

- 切换后端仅需更改 CMake 缓存参数 `-DMODLAB_PLT_BACKEND=LSPLT` 并补全 `lsplt_backend.cpp`，上层路径重定向、32 个 POSIX 回调与 Kotlin 桥接零改动。

---

## 5. `build-logic` 约定插件体系

所有 Gradle 配置收敛在 `build-logic/convention`（基于 AGP 9 Built-in Kotlin + Gradle 9）：
- `modlab.android.application` / `modlab.android.library`：统一 `minSdk=35`、`compileSdk=37`、`targetSdk=35`、`arm64-v8a`、JDK 21、JUnit 5。
- `modlab.android.compose`：Compose Compiler + BOM (`2026.12.00`) + Material 3 (`1.5.0` Expressive)。
- `modlab.android.hilt`：KSP 2 + Hilt。
- `modlab.android.feature`：一键组合 Library + Compose + Hilt + Serialization + 标准 Feature 依赖。
- `modlab.jvm.library`：纯 JVM Kotlin 模块配置。
- `modlab.quality.gate`：绑定 `Spotless (ktlint)` 与 `Detekt 2 (dev.detekt)`。
- `modlab.stub.manifest`：在构建期自动生成 16 个进程槽的 `StubActivity`、`StubTranslucentActivity`、`StubService`、`StubContentProvider` Manifest 片段，消除手写 XML 膨胀。
