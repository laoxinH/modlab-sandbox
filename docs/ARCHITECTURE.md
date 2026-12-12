# 系统架构说明（ARCHITECTURE）

## 1. 架构目标与原则

ModLab Sandbox 是面向 **Android 15–17+ (`arm64-v8a`)** 的无 Root 应用虚拟容器与现代 Xposed（**LSPlant + `libxposed API 102` (`102.0.0`)**）运行时。设计遵循四大原则：

1. **单向依赖与契约隔离**：UI/Domain 只面向 `engine:api`，底层引擎变更不波及业务页面。
2. **引擎内部解耦**：`binder`、`native-io`、`xposed` 平级独立，仅由 `engine:sandbox` 编排；其中 `native-io` 内部进一步通过 `PltHookBackend` 隔离具体 PLT Hook 库。
3. **版本前瞻性**：不做历史 Android 5–14 兼容（`minSdk = 35`、`compileSdk = 37`、`targetSdk = 35`），所有反射与 Binder 拦截围绕 Android 15+ 设计并按参数类型匹配。
4. **多 Agent 并行友好**：每个模块拥有清晰的文件边界、独立单测和稳定接口。

---

## 2. 进程模型

宿主 APK 运行时包含三类进程：

| 进程名 | 角色 | 职责 |
| :--- | :--- | :--- |
| `com.modlab.sandbox`（主进程） | Host UI Process | 运行 Compose Material 3 Expressive 界面、SplashScreen、Room/DataStore、SAF APK 导入与用户交互 |
| `com.modlab.sandbox:core` | Sandbox Core Server | 承载虚拟 `SandboxPackageService`、`SandboxActivityService`、`ProcessSlotPool`（管理 16 个槽位生命周期） |
| `com.modlab.sandbox:p0` .. `:p15` | Guest Slot Processes | 16 个由 `StubManifestGeneratorPlugin` 自动声明的占坑进程槽，每个槽位动态装载一个客体 App 进程与命中作用域的 `libxposed API 102` 模块 |

---

## 3. 客体 App 启动与 Hook 注入时序

1. **宿主触发启动**：`feature:apps` 调用 `SandboxAppController.launchApp(packageName, userId = 0)`。
2. **槽位分配**：`:core` 服务进程查询虚拟包信息，从 `ProcessSlotPool` 分配空闲槽位 `:pN`，并将目标 `Intent` 改写为对应 `StubActivity$PN`。
3. **客体进程初始化（`GuestProcessBootstrapper`）**：
   - 步骤 1：调用 `HiddenApiBypass.addHiddenApiExemptions("")` 解除 Android 15+ 非 SDK 接口限制。
   - 步骤 2：向 `engine:native-io` 推送沙盒路径映射快照，通过 `PltHookBackend` 初始化 PLT Hook 后端（默认 `ByteHookBackend` `AUTOMATIC` 模式）接管 POSIX 文件 IO。
   - 步骤 3：安装 `engine:binder` 中注册的核心 SystemService Proxy 及 `ActivityThread.mH` 事务拦截器。
   - 步骤 4：构建客体 `LoadedApk`、`PathClassLoader` 与隔离 `ContextImpl`。
   - 步骤 5：初始化 `engine:xposed`（**LSPlant**），加载命中目标包名作用域的 **`libxposed API 102`（`102.0.0`）** 模块（宿主机已装 + 本地导入），按 API 102 拦截器链（`Chain`）契约注册 Hook 并触发模块加载入口。
   - 步骤 6：回调客体 `Application.attachBaseContext()` → 安装客体 `ContentProvider` → `Application.onCreate()` → 替换 `LaunchActivityItem` 启动真实客体 `Activity`。

---

## 4. `engine:native-io` 的 `PltHookBackend` 后端解耦架构

为兼顾一期快速稳定落地与二期强反检测需求（避免 `/proc/self/maps` 暴露 `libbytehook.so` / `libshadowhook.so`），`engine:native-io` 在 C++20 层强制设立 `PltHookBackend` 边界（`engine/native-io/src/main/cpp/plt_hook_backend.h`）：

```text
POSIX IO 回调 & 路径 Trie（上层业务逻辑，禁止 include bytehook.h / lsplt.hpp）
          │
          ▼ 仅依赖 plt_hook_backend.h (PltHookBackend / PltCallScope / CallOriginal)
┌─────────────────────────┴─────────────────────────┐
│ MODLAB_PLT_BACKEND=BYTEHOOK (默认)                │ MODLAB_PLT_BACKEND=LSPLT (二期预留)
│ bytehook_backend.cpp                              │ lsplt_backend.cpp
│ • ByteHook >= 1.1.2 AUTOMATIC 模式                │ • LSPlt 静态链入 libmodlab_io.so（零外露 .so）
│ • 自动跟踪 dlopen / android_dlopen_ext            │ • 自建 linker dlopen 线程安全刷新监听
└───────────────────────────────────────────────────┘
```

- 切换后端仅需更改 CMake 缓存参数 `-DMODLAB_PLT_BACKEND=LSPLT` 并补全 `lsplt_backend.cpp`，上层路径重定向 Trie、POSIX 回调与 Kotlin 桥接零改动。

---

## 5. `build-logic` 约定插件体系

所有 Gradle 配置收敛在 `build-logic/convention`（基于 AGP 9 Built-in Kotlin + Gradle 9）：
- `modlab.android.application` / `modlab.android.library`：统一 `minSdk=35`、`compileSdk=37`、`targetSdk=35`、`arm64-v8a`、JDK 21、JUnit 5。
- `modlab.android.compose`：Compose Compiler + BOM (`2026.12.00`) + Material 3 (`1.5.0` Expressive)。
- `modlab.android.hilt`：KSP 2 + Hilt。
- `modlab.android.feature`：一键组合 Library + Compose + Hilt + Serialization + 标准 Feature 依赖。
- `modlab.jvm.library`：纯 JVM Kotlin 模块配置。
- `modlab.quality.gate`：绑定 `Spotless (ktlint)` 与 `Detekt 2 (dev.detekt)`。
- `modlab.stub.manifest`：在构建期自动生成 16 个进程槽的 Stub Manifest 片段，消除手写 XML 膨胀。
