# ModLab Sandbox

面向 **Android 15–17+ (`arm64-v8a`)** 的无 Root 应用虚拟容器与现代 Xposed（**LSPlant + ShadowHook + `libxposed API 102` + `libxposed-service`**）运行时引擎。

> **设计目标**：零历史 Android 5–14 兼容包袱、严格单向分层架构、100% 16KB 页对齐、高可维护性与多 Coding Agents 并行友好。

---

## 核心特性与技术栈

| 维度 | 当前实现（`v0.7.0-beta1`） |
| :--- | :--- |
| **系统基线** | `minSdk = 35`、`compileSdk = 37`、`targetSdk = 35`、纯 `arm64-v8a`、**全部 `.so` 100% 16KB (`0x4000`) 页对齐** |
| **Native IO 隔离** | C++20 `PltHookBackend` 抽象，默认静态自研 **`LSPLT`**（**0 `libbytehook.so`**，33 POSIX 符号，ARM64 PAC `xpaclri` 适配，保留 `-Pmodlab.pltBackend=BYTEHOOK` 回退） |
| **ART Hook / Xposed** | **`lsplant-standalone:6.4-afa9007`** + **`ShadowHook`** + `.gnu_debugdata` MiniDebugInfo 符号索引 + **`libxposed API 102`**；支持无命中模块按需懒跳过（零 Hook 库内存痕迹） |
| **模块生态桥接** | 原生 **`libxposed-service` (`IXposedService` API 102)** 自动握手、跨进程原子 `RemotePreferences`、实时模块日志回流、本地/宿主模块一键入盒 |
| **Binder 代理层** | 23 个核心 SystemService Proxy（按参数类型匹配，零硬编码下标）+ `ServiceManagerFallbackHook` 次级服务兜底 + 通知 `PendingIntent`/图标位图化 + 跨槽 `ContentProvider`/静态广播路由 |
| **沙盒日常能力** | 16 槽多进程池（两段式无黑屏预热启动）、独立系统后台卡片与划卡终止、多开分身（`userId` 隔离）、公共存储按目录共享、SAF 数据备份恢复、应用存储统计与清理缓存/数据 |
| **UI 架构** | 100% Jetpack Compose + **Material 3 Expressive (`1.5.0+`)**、Dynamic Color、离线真图标 + 可定制沙盒角标、R8 混淆瘦身（`releaseVerify` ~5.37 MB） |

---

## 模块结构

```text
modlab-sandbox/
├── app/                   # 宿主壳工程、Navigation、Hilt 装配、Splash/Shortcut/IPC 入口
├── build-logic/           # Gradle 9 / AGP 9 Convention Plugins 与 StubManifestGeneratorPlugin
├── core/
│   ├── model/             # 纯 JVM 领域模型（VirtualApp / XposedModule / StealthPolicy / StorageStats）
│   ├── error/             # 统一结构化错误（ModLabError / AppResult）
│   ├── common/            # HiddenApiBypass 反射封装、Dispatcher、角标渲染与缓存
│   ├── data/              # Room 数据库（含 MIGRATION_1_2）与 DataStore 偏好设置
│   ├── designsystem/      # M3 Expressive 主题、动效、ModLabIcons、共享组件
│   └── testing/           # 共享测试调度器与 engine:api 全套 Fake 实现
├── engine/
│   ├── api/               # 引擎对上层暴露的稳定契约（UI 层严禁穿透此边界）
│   ├── binder/            # 23 个核心 SystemService Proxy、通知净化、广播权限剥离与兜底代理
│   ├── native-io/         # C++20 PltHookBackend (LSPLT/ByteHook)、路径快照与 /proc 虚拟化
│   ├── xposed/            # LSPlant + ShadowHook + .gnu_debugdata + libxposed 102 / IXposedService
│   ├── stealth/           # 可插拔反检测策略层（纯 Kotlin 零 .so，默认关闭受开关控制）
│   └── sandbox/           # 6 步冷启动编排、16 槽进程池、虚拟 Service/Provider、备份与存储管理
├── feature/               # 独立页面模块（apps / modules / diagnostics / settings）
├── sdk/hook-dsl/          # 面向模块开发者的轻量 libxposed 102 Hook & RemotePreferences DSL
└── samples/               # 端到端自检样本（guest-demo & xposed-demo-module）
```

---

## 环境要求与常用命令

- **JDK**: 21（推荐 Temurin 21）
- **Android SDK / NDK**: `compileSdk = 37`（或本地最新 API 35+）、Android NDK r26+ / r29（支持 16KB 页对齐链接）
- **测试设备**: Android 15–17 (`arm64-v8a`) 真机或模拟器

```bash
# 1. 代码格式化 + 全量质量门禁（Spotless + Detekt + Lint + 全部 JVM 单元测试）
./gradlew spotlessApply verifyAll --no-daemon

# 2. 构建带 R8 混淆与资源压缩的本地真机验证包（debug 签名，无需额外密钥）
./gradlew :app:assembleReleaseVerify --no-daemon

# 3. 构建端到端自检样本 APK（guest-demo 与 xposed-demo-module）
./gradlew :samples:guest-demo:assembleDebug :samples:xposed-demo-module:assembleDebug --no-daemon

# 4. 校验产物 APK 全部 .so 的 16KB (0x4000) 页对齐与零 libbytehook.so（Windows PowerShell）
powershell -ExecutionPolicy Bypass -File ./scripts/verify_16kb_and_smoke.ps1 \
  -ApkPath ./app/build/outputs/apk/releaseVerify/app-releaseVerify.apk
```

### Release 正式签名配置（安全无泄漏）

`app/build.gradle.kts` 支持从本地 `local.properties`（已被 `.gitignore` 忽略）或 CI 环境变量读取正式签名参数；未配置时自动跳过且不影响 `releaseVerify` 构建：

```properties
# 写入本地 local.properties 或配置为同名环境变量（严禁提交至仓库）
MODLAB_SIGNING_STORE_FILE=/path/to/release.jks
MODLAB_SIGNING_STORE_PASSWORD=your_store_password
MODLAB_SIGNING_KEY_ALIAS=your_key_alias
MODLAB_SIGNING_KEY_PASSWORD=your_key_password
```

---

## 文档导航

- 架构设计与运行时管线：[docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)
- Android 17 真机兼容性与量化验证报告：[docs/COMPATIBILITY_REPORT.md](docs/COMPATIBILITY_REPORT.md)
- 现代 `libxposed 102` 模块开发指南：[docs/MODULE_DEV_GUIDE.md](docs/MODULE_DEV_GUIDE.md)
- 编码规范与 M3 Expressive 红线：[docs/CODING_STANDARDS.md](docs/CODING_STANDARDS.md)
- 错误处理边界规范：[docs/ERROR_HANDLING.md](docs/ERROR_HANDLING.md)
- 测试策略与门禁规范：[docs/TESTING.md](docs/TESTING.md)
- Agent 协作约束总纲：[AGENTS.md](AGENTS.md)

---

## 已知能力边界（无 Root 用户态容器）

1. **裸 ARM64 `svc #0` 系统调用检测**：纯用户态 PLT/GOT Hook 无法拦截直接通过内联汇编 `svc #0` 读取 `/proc/self/maps` 的强商业加固壳（如易盾 `libnesec.so`）；为保障主容器长期稳定与可维护性，目前不引入高风险的 `seccomp-bpf + SIGSYS`，并在连续闪退时由 `CrashLoopCircuitBreaker` 安全熔断退出。
2. **硬件级密钥与强身份校验**：受 Android 硬件 Keystore/TEE 绑定保护的登录态在备份恢复后可能需要重新登录；依赖系统特权签名或 GMS 硬件完整性证明（Play Integrity Strong）的场景受无 Root 沙盒模型天然限制。
3. **仅支持 64 位 Android 15+**：不支持 32 位（`armeabi-v7a`）纯原生 APK 与 Android 14 及以下系统。
