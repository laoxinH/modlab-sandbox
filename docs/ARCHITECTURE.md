# 系统架构说明（ARCHITECTURE）

## 1. 架构目标与原则

ModLab Sandbox 是面向 **Android 15–17+ (`arm64-v8a`)** 的无 Root 应用虚拟容器与 Xposed 运行时，以现代 **`libxposed API 101–102`（`102.0.0`）** 为一等公民与推荐开发标准，同时提供基于同一 **LSPlant `6.4-afa9007` + ShadowHook + `XposedChainDispatcher`** 引擎的受控、隔离式旧版 Xposed API 82–93 兼容层。设计遵循四大原则：

1. **单向依赖与契约隔离**：UI/Domain 只面向 `engine:api`，底层引擎变更不波及业务页面。
2. **引擎内部解耦**：`binder`、`native-io`、`xposed`、`stealth` 平级独立，仅由 `engine:sandbox` 编排；其中 `native-io` 内部进一步通过 `PltHookBackend` 隔离具体 PLT Hook 后端（默认静态 `LSPLT`，保留 `BYTEHOOK` 回退），`stealth` 保持纯 Kotlin/Android 零 `.so` 并默认受用户开关控制。
3. **版本前瞻性**：不做历史 Android 5–14 兼容（`minSdk = 35`、`compileSdk = 37`、`targetSdk = 35`），所有反射与 Binder 拦截围绕 Android 15+ 设计并按参数类型匹配。
4. **多 Agent 并行友好**：每个模块拥有清晰的文件边界、独立单测和稳定接口。

---

## 2. 进程模型与占坑组件

宿主 APK 运行时包含三类进程：

| 进程名 | 角色 | 职责 |
| :--- | :--- | :--- |
| `com.modlab.sandbox`（主进程） | Host UI Process | 运行 Compose Material 3 Expressive 界面、SplashScreen、Room/DataStore、宿主已安装应用扫描克隆、SAF APK 导入、IPC 控制桥 (`SandboxIpcProvider`) 与诊断聚合 |
| `com.modlab.sandbox:core` | Sandbox Core Server | 承载虚拟 `SandboxPackageService`、`SandboxActivityService`、`ProcessSlotPool`（管理 16 个槽位生命周期） |
| `com.modlab.sandbox:p0` .. `:p15` | Guest Slot Processes | 16 个由 `StubManifestGeneratorPlugin` 自动声明的占坑进程槽，支持按 `(packageName, processName, userId)` 动态分配（单应用上限 4 槽）；每槽包含独立 `taskAffinity` 与日夜自适应主题 `Theme.ModLab.StubLaunch` 的 `StubActivity$PN`、`StubTranslucentActivity$PN`、`StubService$PN`、`StubContentProvider$PN` |

---

## 3. 客体 App 启动与 Hook 注入时序

1. **宿主触发启动**：`feature:apps` 调用 `SandboxAppController.launchApp(packageName, userId)`；宿主通过 `SandboxHostIpcBridge` 汇总该 `(packageName, userId)` 命中的 Xposed 模块、显式作用域、公共存储共享前缀（`exemptIoPrefixes`）以及当前 `StealthPolicy`（开启时一并附带缓存的原包签名 `PackageSignatureSnapshot` 与待隐藏的可疑包名列表），发布启动快照并重置槽位熔断计数器。
2. **槽位分配与 Intent 封装**：
   - `SandboxCoreCoordinator` 从 `ProcessSlotPool` 分配空闲槽位 `:pN`。
   - `StubIntentRewriter` + `AndroidIntentCarrierBridge` 将客体目标 `Intent` 改写为 `StubActivity$PN` 或 `StubTranslucentActivity$PN`（依据 `ApkPackageParser` 通过 `Resources.Theme` 解析的 `windowIsTranslucent`/`windowIsFloating`/`windowShowWallpaper`）；所有目标元信息以扁平原始类型 + `Parcel.marshall()` 字节数组封装（不嵌套 `Intent` extra），完全兼容 Android 17 `[IntentRedirect Hardening]`。
3. **客体进程早挂载与熔断保护（`GuestSlotRuntimeCoordinator`）**：
   - 在 `ModLabApplication.attachBaseContext()` 尽早执行 `HiddenApiBypass`，`onCreate()` 安装进程内唯一共享的 `ActivityThreadHandlerProxy`、`StubRuntimeHooks.lifecycleHook` 与 `VirtualActiveServices`（`StubServiceDispatcher`）。
   - `CrashLoopCircuitBreaker` 按 `slotIndex + packageName` 持久化冷启动时间戳：若 10 秒内连续异常重启 ≥ 3 次，主动触发熔断（`ENG_PROC_CRASH_LOOP`），在 `StubActivity.onCreate()` 先执行 `finishAndRemoveTask()`，随后经 IPC 通知宿主释放槽位并提示用户，杜绝加固壳导致的无限黑屏循环。
4. **6 步客体进程初始化（`GuestProcessBootstrapper`）**：
   - **步骤 1**：调用 `HiddenApiBypass.addHiddenApiExemptions("")` 解除 Android 15+ 非 SDK 接口限制。
   - **步骤 2**：预创建沙盒内部、外部私有目录（`external/Android/data/<pkg>/{files,cache}`、`external/Android/obb/<pkg>`）及已启用共享公共目录的空挂载点（如 `users/<userId>/external/Download`），向 `engine:native-io` 推送包含 User 0 与 `userId` 双路径映射、`exemptIoPrefixes` 与虚拟 `/data/app` 路径规则（开启 `spoofProcessAndCodePath` 时）的路径快照；当 `StealthPolicy` 启用时下发 `ProcStealthConfig` 并调用 `prctl(PR_SET_NAME)` 伪装短进程名（否则显式 `clearProcStealth()`），通过 `PltHookBackend`（默认静态 `LSPLT`）激活 33 个 POSIX IO PLT/GOT 钩子（含 `close`）。
   - **步骤 3**：将客体所有 `ContentProvider` authority 注册至 `:pN` 的 `StubIntentRewriter`，安装 `engine:binder` 的 **23 个核心 SystemService Proxy**（含 `PackageManagerProxy` 原包签名注入/可疑包过滤、`AutofillManagerProxy`、`InputMethodManagerProxy`、`AppWidgetManagerProxy`、`AlarmManagerProxy`、`ContentServiceProxy` 等）及 `ServiceManagerFallbackHook` + `GenericPackageRewriteProxy`（同时清扫 `ServiceManager.sCache` 中预缓存的次级 Java AIDL 服务，如 `clipboard`）。`SandboxVirtualPackageDelegate` 严格按参数类型提取查询 `flags` 判断 `PackageManager.GET_META_DATA`（与 AOSP 语义保持一致）。
   - **步骤 4**：构建客体 `LoadedApk`（`ApplicationInfo.metaData = null` 对齐 AOSP 默认行为）、`PathClassLoader` 与隔离 `ContextImpl`（补齐 `ApplicationInfo.credentialProtectedDataDir = dataDir`），调用 `GuestContextIdentityPatcher` 将 `ContextImpl.mOpPackageName` 与 `mAttributionSource` 对齐宿主身份（保留 `mBasePackageName` 为客体包名），并将当前主线程 `Thread.currentThread().contextClassLoader` 切换为客体 `ClassLoader`（确保后续 `ServiceLoader` 与子线程均命中客体 APK）。
   - **步骤 5**：若开启 `lazyLoadXposedRuntime` 且 `XposedRuntimeEngine.hasMatchingModules()` 判定当前 `(packageName, userId)` 命中 0 个启用模块（无论现代 API 101–102 还是旧版 API 82–93），则**直接懒跳过** `libmodlab_xposed.so` / `LSPlant` 加载并上报 `xposedLazySkipped = true`（零 Hook 库内存痕迹）；否则初始化 `engine:xposed`（16KB 对齐 **`lsplant-standalone:6.4-afa9007`** + **`ShadowHook`** + `.gnu_debugdata` MiniDebugInfo `libart.so` 符号索引），通过 `DefaultModuleClassLoaderFactory` + `ModuleApiFilterClassLoader`（白名单隔离宿主混淆类）构建含 `librarySearchPath` 的三参 `PathClassLoader`：对现代 `libxposed API 101–102` 模块派发 `onModuleLoaded` / `onPackageLoaded` 并共享宿主 `ModuleRemoteStorage`；对无 `META-INF/xposed/module.prop` 且含非空 `assets/xposed_init` 的旧版 API 82–93 模块经 `LegacyXposedModuleLoader` 与 `LegacyXposedRuntime` 挂载至同一 `XposedChainDispatcher`（同样受 `XposedInternalBypass` 保护），并通过标准 `XmlPullParser` 驱动的 `XSharedPreferences` 支持 `SANDBOX_SAME_UID` 托管配置读取。
   - **步骤 6**：严格遵循 AOSP 生命周期时序：清空早期 `mInitialApplication` → 实例化客体 `Application` 并调用 `Application.attach(guestContext)`（覆盖 `attachBaseContext`）→ `ActivityThreadStateBinder.bindApplicationState` 绑定 `mInitialApplication` → 按 `targetProcessName` 安装客体 `ContentProvider`（并执行 `XposedServiceHandshakeInjector` 自动向声明了 `XposedProvider` / `.XposedService` 的沙盒模块注入 `IXposedService` API 102 Binder）→ `StaticReceiverRegistrar` 动态注册 Manifest 静态 `<receiver>` → 派发模块 `onPackageReady(PackageReadyParam)` → `Instrumentation.callApplicationOnCreate` → 注册 `GuestContextIdentityPatcher.installActivityContextPatcher` → 放行 `LaunchActivityItem` 启动真实客体 `Activity`。

---

## 4. 关键运行时子系统说明

### 4.1 虚拟 Service 分派（`VirtualActiveServices`）
- `StubService$P0..P15` 将 `onStartCommand` / `onBind` / `onRebind` / `onUnbind` / `onDestroy` 全部委托给 `VirtualActiveServices`。
- `AndroidIntentCarrierBridge` 为每个目标客体 Service 生成唯一 `action`（`com.modlab.sandbox.stub.SERVICE:<pkg>/<class>`），保证 Android AMS `Intent.filterEquals()` 为同一槽位上的不同客体 Service 独立维护 `IntentBindRecord` 与 `IBinder`。
- `VirtualActiveServices` 在客体 `ClassLoader` 下实例化目标 `Service`，通过反射执行 `Service.attach()` 与 `GuestContextIdentityPatcher`，精准调度生命周期并向绑定方返回真实客体 `IBinder`；`stopService` 仅停止目标虚拟服务而不误杀共享 `StubService$PN`。

### 4.2 冲突 Native Hook 库隔离（`NativeLibExtractor`）
- 宿主进程已加载 16KB 对齐的 `libshadowhook.so` 与 `libbytehook.so`。若大型客体 APK（如 Bilibili）内自带同名库，解压后会在同一进程内产生双份实例并重复 Inline Hook `linker64`，直接引发 `SIGTRAP`。
- `NativeLibExtractor` 在解压与启动 `hydrateInstalledPackage()` 阶段主动跳过并清理 `CONFLICTING_HOST_HOOK_LIBS`（`libshadowhook.so`、`libshadowhook_nothing.so`、`libbytehook.so`），同时完整保留全部客体业务 `.so`。

### 4.3 `engine:native-io` 的 `PltHookBackend` 后端解耦（默认静态 `LSPLT`）
为彻底消除默认 APK 与 `/proc/self/maps` 中的 `libbytehook.so` 特征并原生兼容 Android 15–17+，`engine:native-io` 在 C++20 层通过 `PltHookBackend`（`engine/native-io/src/main/cpp/plt_hook_backend.h`）隔离底层 PLT Hook 后端：

```text
POSIX IO 回调（33 符号含 close）& 不可变路径快照 & /proc 虚拟化（proc_virtualizer.cpp）
          │  严禁 include bytehook.h / lsplt.hpp
          ▼ 仅依赖 plt_hook_backend.h (PltHookBackend / PltCallScope / CallOriginal)
┌──────────────────────────────────┴──────────────────────────────────┐
│ MODLAB_PLT_BACKEND=LSPLT (默认，0 libbytehook.so)                   │ MODLAB_PLT_BACKEND=BYTEHOOK (-Pmodlab.pltBackend=BYTEHOOK 回退)
│ lsplt_backend.cpp + elf_got_patcher.cpp + proc_maps_protector.cpp   │ bytehook_backend.cpp + elf_got_fallback.cpp
│ + dlopen_plt_monitor.cpp                                            │ • Android 15-16：ByteHook >= 1.1.2 AUTOMATIC 模式
│ • dl_iterate_phdr 扫描 ELF64 GOT/PLT，4KB/16KB 页自适应             │ • Android 17+：自动回退 elf_got_fallback
│ • ProcMapsProtector 读取原段权限精确恢复（不降级 rw-）              │
│ • DlopenPltMonitor 仅监听 libnativeloader.so + 非系统/客体库        │
│   公开 C ABI dlopen/android_dlopen_ext，并用 ARM64 xpaclri 去 PAC   │
└─────────────────────────────────────────────────────────────────────┘
```

- 切换后端仅需通过 Gradle 参数 `-Pmodlab.pltBackend=BYTEHOOK` 或 `LSPLT`，上层 33 个 POSIX 回调、`/proc` 虚拟化与 Kotlin 桥接零改动。

### 4.4 Phase 2A 数据层与多开/备份架构
- **Room v1 → v2 无损迁移（`ModLabDatabase.MIGRATION_1_2`）**：移除破坏性迁移配置，显式执行 `ALTER TABLE virtual_apps ADD COLUMN display_alias TEXT DEFAULT NULL`，完整保留老用户数据；`virtual_apps` 与 `module_scopes` 均以 `(package_name, user_id)` 复合主键支撑多开实例。
- **公共存储共享（`SharedPublicDirectory` / `exemptPrefixes`）**：`app` 层通过 `SharedPublicDirectoriesProvider` 倒置桥接 DataStore 与 `SandboxHostIpcBridge`，将勾选的 `Download` / `DCIM` / `Pictures` / `Documents` 豁免前缀透传进客体，并在沙盒 `external/` 下自动建空挂载点供文件管理器 `readdir` 发现，同时严守私有目录隔离红线。
- **多开分身与 `(packageName, userId)` 作用域隔离**：`SandboxPackageInstaller.cloneInstalledPackage` 优先硬链接（SELinux/`fs.protected_hardlinks` 受限时平滑回退只读复制）复用 APK/Split/`.so` 并独立配置 `users/<userId>/data/`；`SandboxHostIpcBridge` 在模块存在显式作用域时严格按 `(targetPackageName, userId)` 过滤下发，避免未勾选实例误命中 `scope.list` 默认作用域；作用域保存采用 `replaceAllScopesForModule` 跨用户原子替换。
- **安全数据备份与恢复（`SandboxDataBackupManager`）**：导出/恢复前强制强停对应 `(packageName, userId)` 槽位；采用纯 JDK 流式 ZIP 打包 `data/`、`data_de/`、`external/`（跳过 `code_cache/` 与 `.lock`）并写入 `modlab_backup_manifest.json`；恢复时先解压至隔离 staging 目录，严格校验 `schemaVersion`、`packageName` 一致性与 Zip Slip 路径白名单后再原子替换目标目录。

### 4.5 Phase 2B 可插拔反检测扩展框架（`engine:stealth` + `proc_virtualizer`）
- **策略持久化与依赖倒置**：`StealthPolicy`（总开关默认关闭 + 5 项子开关）持久化于 `core:data` DataStore（不改动 Room Schema）；`app` 层通过 `StealthPolicyProvider` 桥接至 `SandboxHostIpcBridge`。
- **`/proc` 虚拟化与防 fd 复用双保险**：`proc_virtualizer.cpp` 拦截 `/proc/self/maps`、`smaps`、`mountinfo`、`cmdline`、`status`、`exe` 及 `/proc/self/fd/<n>`，使用 `memfd_create`（失败回退沙盒临时匿名文件）返回过滤后视图；`maps`/`smaps` 先执行路径改写再剔除宿主与 Hook 库敏感行；通过第 33 个 POSIX Hook `close` 实时回收映射表，并在 `readlink`/`readlinkat` 中先调用原始系统调用验证目标以 `/memfd:` 或临时目录开头，杜绝整数 fd 复用误伤。
- **签名与包列表一致性**：`OriginalSignatureExtractor` 与 `PackageSignatureCache` 缓存原 APK 证书摘要，由 `SigningInfoBuilder` 与 `PackageManagerProxy`（含 `hasSigningCertificate`、`getInstallSourceInfo`、`getPackagesForUid`、`ParceledListSliceFilter`）在客体侧提供原包签名与隐藏可疑包视图；`SandboxVirtualPackageDelegate` 严格遵循 AOSP `PackageManager.GET_META_DATA` 标志语义。
- **按需懒加载 Xposed 与诊断适配**：当客体无命中模块时完全跳过 `libmodlab_xposed.so` 加载，实测 `:pN` 真实 `/proc/<pid>/maps` 零 Hook 库痕迹且 `libart.so`/`libc.so` 代码段 CRC 100% 原始一致；诊断页将其映射为 `DiagnosticStatus.HEALTHY`（`"按需跳过 (零痕迹)"`）。
- **明确技术边界**：纯用户态 PLT Hook 对通过裸 ARM64 `svc #0` 内联系统调用读取 `/proc/self/maps` 的强加固壳（如易盾 `libnesec.so`、`Native Test++` `AntiDebug()`）存在理论边界；为保障主容器稳定性与长期可维护性，现阶段不引入 `seccomp-bpf + SIGSYS`。

### 4.6 Phase 3 工程交付、多进程跨槽与无黑屏启动架构
- **R8 混淆瘦身与 `releaseVerify` 闭环**：全仓移除 `material-icons-extended`，统一由 `core:designsystem` 的 `ModLabIcons`（`material-icons-core` + 56 份轻量向量 XML）提供；按模块自治补齐 `consumer-rules.pro` 与 `app/proguard-rules.pro`（明确保护 JNI 方法、`XposedChainDispatcher$HookSlot.onNativeCallback`、完整 `io.github.libxposed.api.**`、`Stub*`、`SandboxIpcProvider`、`SandboxTaskWatcherService`、`GuestLaunchSplashActivity`、`SandboxShortcutLaunchActivity` 与 `@Serializable` IPC DTO）；`app-releaseVerify.apk` 体积由 74.8 MB 压缩至 **5.20 MB（-93.0%，单 DEX）**。
- **两段式无黑屏预热启动与死槽自愈**：`GuestLaunchSplashActivity`（`excludeFromRecents="true"`）调用 `launchAppWithProgress` 驱动 `GuestLaunchOrchestrator`：对冷启动先经 `StubContentProvider$PN` 触发 `METHOD_PREWARM_GUEST`，在 `:pN` 主线程后台完整执行 6 步初始化（过渡动画全程覆盖，告别长时间黑屏），就绪后立即 `startActivity(StubActivity$PN)` 秒切客体首帧；热运行存活槽位直通跳过预热；若预热遇 `DeadObjectException`/僵尸槽，自动释放旧槽并换干净槽重试一次；手动强停与划卡终止均重置 `CrashLoopCircuitBreaker`。
- **多进程槽位与无损跨槽 `ContentProvider`**：`ProcessSlotPool` 以 `(packageName, processName, userId)` 为键控（单实例默认上限 4 槽）；`DefaultGuestApplicationLauncher` 按 `targetProcessName` 严格过滤安装 Provider；`StubProviderUriCodec` + `VirtualContentProviderDispatcher` + `ActivityManagerProxy`（含 `ContentProviderColdStartHelper` 25ms 退避重试）+ `StubRuntimeHooks.awaitProviderDispatcher()`（`CountDownLatch` 消除 1ms `handleBindApplication` 竞态）打通跨槽 `ContentProvider` 冷启动读写。
- **Xposed 运行时日志实时回流**：`ModuleAwareXposedLogSink` + `GuestXposedLogForwarder`（有界队列 256，300ms/20 条/64KB 批量上报）→ `SandboxIpcProvider` → 宿主 `XposedLogRingBuffer`（500 条），在 `feature:diagnostics` 顶部双分段页实时展示并支持 `feature:modules` 一键直达过滤。
- **离线真图标、角标、独立后台卡片与划卡终止**：`SandboxAppIconExtractor` 缓存 `icon.png` 并由 `core:common` 的 `SandboxIconBadgeRenderer` + `SandboxIconMemoryCache` 统一渲染于应用列表、作用域弹窗、`GuestTaskDescriptionPatcher`（后台异步解码避免主线程 `libhwui` 锁竞争）及 `ShortcutManagerCompat` 桌面快捷方式；`SandboxTaskWatcherService` + `SlotDeathMonitor`（`IBinder.DeathRecipient`）+ `StubService.onTaskRemoved` 槽位校验实现划卡 < 550ms 终止主槽及全部兄弟子槽且零误杀其他应用。

### 4.7 Phase 4 / 5 / 6A：`libxposed-service` 生态、跨槽通信、通知直达与存储管理
- **通用 `libxposed-service` (`IXposedService` API 102) 桥接**：
  - `ModLabXposedServiceStub` + `XposedServiceHostRegistry` 在宿主进程提供标准 `io.github.libxposed.service.IXposedService`（API 102）Binder 实现，与客体 `XposedRuntimeEngine` 共享同一份 `ModuleRemoteStorage`（原子落盘 + `BasicFileAttributes.fileKey()` inode 与纳秒级 `lastModifiedTime()` 精确跨进程重载），实时同步作用域、远程配置与远程文件。
  - `XposedServiceHandshakeInjector` 在沙盒内任意应用 Step 6 安装完 `ContentProvider` 后，通用探测 `io.github.libxposed.service.XposedProvider` 或 `.XposedService` authority，自动经 `provider.call("SendBinder", ...)` 完成握手激活；本地导入含管理页或 `XposedProvider` 的模块 APK 时自动部署入盒，「应用」页默认隐藏已入盒模块（可通过顶栏菜单切换）。
- **跨槽 `ContentProvider` 与跨虚拟应用广播路由**：
  - `GuestSlotProcessRouter` + `SandboxIpcProvider` 支持按 authority 跨槽发现并冷启动目标兄弟虚拟应用 Provider；`ContentProviderProxy` 与 `VirtualContentProviderDispatcher` 统一改写 `call()` authority 避免 Android 17 `validateIncomingAuthority` 拒绝。
  - `BroadcastPermissionSanitizer` 剥离虚拟应用自定义权限防止 AMS 静默丢弃；`VirtualBroadcastReceiverSupport` 还原 Android 14+ `BroadcastReceiver.getSentFromPackage()` 真实虚拟发送方；`StaticReceiverRegistrar` 将 Manifest 静态 `<receiver>` 动态注册至进程内，支持 1ms 级跨槽直达；`PackageManagerProxy` 补齐 `getPackageUid` / `getPackageUidAsUser` 与真实 `firstInstallTime` / `lastUpdateTime` 及 v2/v3 APK 签名回退。
- **通知点击直达与跨容器系统选择器 / 外部链接加固**：
  - `ActivityManagerProxy.interceptIntentDispatch` 支持重写 `getIntentSender` / `getIntentSenderWithFeature` 中的 `Intent[]` 数组（按 `IntentSender` 类型自动路由虚拟 Activity/Service/Broadcast 至对应 Stub），实现通知点击直达客体页面。
  - `NotificationManagerProxy` + `NotificationSanitizer` + `GuestNotificationIconConverter` 将客体私有包资源的 `Notification.mSmallIcon`/`mLargeIcon` 转为位图 `Icon`（失败回退通用 `"android"` 系统图标）并对策略异常做安全降级，避免 Android 15–17 SystemUI 抛出 `SecurityException` / `BadParcelableException`。
  - `GuestSlotProcessRouter.isExternalSystemIntent` 确保 `ACTION_GET_CONTENT`、`ACTION_OPEN_DOCUMENT`、`ACTION_PICK`、`MediaStore.ACTION_PICK_IMAGES`、`ACTION_CHOOSER` 与隐式 `http`/`https` 浏览器链接始终直通宿主机系统选择器/浏览器，不被虚拟组件通配符误拦截。
- **实例级存储空间管理（`SandboxAppStorageManager`）**：
  - 按 `(packageName, userId)` 安全遍历（不跟随符号链接）计算内部私有数据、缓存与外部隔离目录字节占用；支持一键「清理缓存」（清空内部 `cache`/`code_cache`、沙盒 `cache/<pkg>` 与外部 `cache`）及二次确认「清除数据」（先强停对应运行槽位，清空隔离数据目录并重建基础目录，保留已安装 APK、Native 库与分身记录）。
- **Android 15–17 现代系统兼容性细节**：
  - 宿主 Manifest 补齐 `DETECT_SCREEN_CAPTURE` / `DETECT_SCREEN_RECORDING` / `MODIFY_AUDIO_SETTINGS`，`ActivityTaskManagerProxy` / `WindowManagerProxy` 对屏幕捕获/录屏回调做通用 `SecurityException` 安全降级；`WindowManagerProxy` 清空 `sWindowSession` 防止旧会话复用触发 Toast/窗口崩溃；多进程客体子进程自动调用 `WebView.setDataDirectorySuffix`。

### 4.8 Phase 6B 主流兼容性加固、诊断 SAF 导出与发布工程化（`v0.7.0-beta1`）
- **通用生命周期与 Stub 复用加固**：
  - `NewIntentTransactionUnwrapper`：在 `ActivityThreadHandlerProxy` 中拦截 `EXECUTE_TRANSACTION` 内的 `NewIntentItem` / `ReferrerIntent`，自动将 Stub 包装的 `Intent` 还原为真实客体 `Intent` 与 extras，确保 `singleTop` Activity 的 `onNewIntent()`（含通知点击 `PendingIntent`）完整收到原始参数。
  - 跨虚拟 Activity 类 `FLAG_ACTIVITY_SINGLE_TOP` 自动剥离：`GuestContextIdentityPatcher` 追踪进程内当前活跃客体 Activity 类名，当客体从 Activity A 携带 `FLAG_ACTIVITY_SINGLE_TOP` 跳转至不同的 Activity B（共用 `StubActivity$PN`）时，`GuestSlotProcessRouter` + `StubIntentRewriter` 自动剥离外层 `FLAG_ACTIVITY_SINGLE_TOP`，彻底消除 AMS 误判 `START_DELIVERED_TO_TOP` 导致的循环重投。
  - AOSP API 29+ `AppComponentFactory.instantiateClassLoader`：`DefaultGuestEnvironmentBuilder` 在构建 `LoadedApk` 前调用客体 `AppComponentFactory.instantiateClassLoader(baseClassLoader, appInfo)`；`ModLabSandboxAppController.installStagedPackage` 在覆盖重装已有包前主动强停活跃槽位，防止进程继续持有已被 unlink 的旧 `base.apk` fd。
- **诊断报告 SAF 导出与 `sdk:hook-dsl` 扩展**：
  - `feature:diagnostics` 新增 `DiagnosticsExportFormatter` 与 `ActivityResultContracts.CreateDocument("application/json")` 导出流，在保留一键系统分享的同时支持通过 SAF 将含引擎健康、16KB 对齐及当前过滤后 Xposed 日志的脱敏 JSON 持久化至设备存储。
  - `sdk:hook-dsl` 提供零三方依赖的 `RemotePreferencesDsl`（`remoteBoolean`/`remoteString`/`remoteInt` 等安全读取扩展），配套 `docs/MODULE_DEV_GUIDE.md` 模块开发指南与根目录 `README.md`。
- **安全 Release 签名模板与 CI 门禁**：
  - `app/build.gradle.kts` 支持从环境变量或 gitignored `local.properties` 按需读取 `MODLAB_SIGNING_*`（缺失时安全回退），仓库零硬编码密钥；`.github/workflows/ci.yml` 自动执行 `spotlessCheck verifyAll`、顺序构建 `:app:assembleReleaseVerify` 与跨平台 Python ELF64 16KB 对齐 + 零 `libbytehook.so` 断言。

### 4.9 Phase 6C 稳定性与 Android 17+ 前瞻加固（`v0.7.1-beta2`）
- **Intent / Broadcast 客体 `ClassLoader` 全链路绑定**：`VirtualBroadcastReceiverWrapper` 在触碰 extra 前优先绑定客体 `ClassLoader`（保留 `mPendingResult`/`goAsync()` 透传），`ActivityThreadHandlerProxy`、`NewIntentTransactionUnwrapper` 与 `VirtualActiveServices`（含 `onRebind`/`onUnbind`）统一绑定 `extrasClassLoader`。
- **Android 17+ 只读 `.so` 权限加固**：`NativeLibExtractor`、`SandboxPackageInstaller` 与 `ModuleRuntimeAssetPreparer` 统一将提取、克隆与历史缓存的 `.so` 加固为只读可执行（覆写/卸载前先安全恢复可写），消除 `Attempt to load writable file` 告警。
- **AOSP 兼容性补全**：`ActivityManagerProxy.getRunningAppProcesses()` 改写当前进程名与 `pkgList`；`BroadcastPermissionSanitizer.ensureReceiverExportFlag()` 为 `targetSdk < 34` 客体自动补齐 `Context.RECEIVER_EXPORTED`；`DefaultGuestApplicationLauncher` 在 `installGuestProviders()` 后对最新 `ActivityThread.mInitialApplication` 调用 `onCreate()`；`GuestLaunchSplashActivity` 通过 `IdempotentFinishGuard` 消除重复 `finish()` 竞态。

### 4.10 Phase 7A 按应用隐身策略、实时进程槽管理器与通用 AOSP 壳生命周期对齐（`v0.8.0-phase7a`）
- **按应用粒度隐身策略（Per-App Stealth Policy）**：
  - `core:model` 新增 `AppStealthMode`（`FOLLOW_GLOBAL` / `CUSTOM`）与 `AppStealthPolicyOverride`，并在 `StealthPolicy` 中预留 `interceptRawSyscall: Boolean = false`（供 Phase 7B 可选实验能力接入）；
  - `core:data` 通过无损 Room `MIGRATION_4_5` 新增 `app_stealth_policies` 表（主键 `(package_name, user_id)`）及 `AppStealthPolicyDao` / `AppStealthPolicyRepository`；
  - `SandboxHostIpcBridge.buildLaunchBundle` 经 `StealthPolicyProvider.getStealthPolicyForApp(packageName, userId)` 解析有效策略（优先自定义覆写，否则回退全局 `StealthPolicy`）；`feature:apps` 新增 `AppStealthPolicySheet` 底部表单与卡片「独立隐身」角标。
- **实时进程槽管理器（Process Slot Manager）**：
  - `core:model` 新增 `ProcessSlotStatus` / `ManagedProcessSlot`；`engine:api` 扩展 `EngineDiagnosticsProvider` 暴露 `processSlots: StateFlow<List<ManagedProcessSlot>>`、`stopSlot(slotIndex)` 与 `stopAllActiveSlots()`；
  - `SandboxCoreCoordinator` 与 `ModLabEngineDiagnosticsProvider` 实时聚合 16 槽位（`:p0..:p15`）状态、应用名/进程名、PID 与启动时间；`feature:diagnostics` 升级为「健康 / 进程槽 / 日志」三段式切换，支持单槽精准终止与一键全部停止。
- **通用 AOSP 启动入口与 `WrapperApplication` 生命周期对齐**：
  - `ApkPackageParser` / `ManifestIntentFilterParser` / `VirtualComponentResolver` 解析组件 `enabled` 状态，跳过 `android:enabled="false"` 的 `<activity-alias>` 并优选已启用的 `MAIN`/`LAUNCHER` Activity，避免误启动已禁用的诊断/辅助进程组件；
  - `ActivityThreadStateBinder` 同步 `LoadedApk.mAppComponentFactory`、`mDefaultClassLoader`、`mBaseClassLoader`，并在 `Application.attachBaseContext()` 前将 `ActivityThread.mBoundApplication.providers` 替换为当前客体进程已启用的 `ProviderInfo` 列表（彻底清除宿主 `StubContentProvider$P0` 残留）；
  - `DefaultGuestApplicationLauncher` 完整对齐 AOSP `LoadedApk.makeApplicationInner` / `handleBindApplication` 语义：若 `attachBaseContext()` 主动清空 `mBoundApplication.providers` 推迟安装，则交由 `wrapper.onCreate()` 接管；否则在 `attachBaseContext()` 与 `installResolvedProviders()` 后保留被替换的新 `Application` 实例并派发 `onCreate()`。

### 4.11 Phase 7B 可选 Per-App ARM64 `seccomp-bpf + SIGSYS` 拦截器与 `sdk:hook-dsl` 生态发布（`v0.9.0-phase7b`）
- **可选 Per-App ARM64 `seccomp-bpf + SIGSYS` 裸系统调用拦截（默认关闭，严格按应用按需开启）**：
  - 仅在 `StealthPolicy.isRawSyscallInterceptionActive`（`enabled && interceptRawSyscall`）为 `true` 时，于 Step 2 (`DefaultNativeIoBootstrapStep`) 在目标 `:pN` 客体进程挂载，对未开启的常规应用零开销、零干预；
  - `seccomp_raw_syscall.{h,cpp}`：固定 PC 地址区间的隐藏 ARM64 裸汇编跳板 `modlab_raw_syscall6`，避免处理器内真实系统调用二次触发 `SIGSYS`；
  - `seccomp_bpf_builder.{h,cpp}`：通过原始 `openat("/proc/self/maps")` 采集可执行段白名单（跳板、`libc.so`、`libmodlab_io.so`、`linker64`、`[vdso]`），生成 64-bit PC 区间放行的 BPF 过滤器（56 条指令），仅拦截绕过 `libc` 的 `__NR_openat` / `__NR_faccessat` / `__NR_faccessat2` / `__NR_newfstatat` / `__NR_readlinkat` / `__NR_statx`；
  - `seccomp_snapshot.{h,cpp}` & `seccomp_proc_filter.cpp`：2 槽平铺无堆快照 + 100% 异步信号安全（`async-signal-safe`，零堆分配/锁/logcat）路径重定向、`/proc/{maps,smaps,mountinfo,status,cmdline}` 虚拟化（`memfd_create` + unlinked 临时文件回退、`NoNewPrivs:\t0` 归一化）与 Double-Guard `readlinkat` 尾部清零防残留；
  - `StealthProcRuleBuilder` 补充 `/data/user/0/` -> `/data/data/` 内核 `d_path()` 挂载别名重写，确保客体 APK 与 `.so` 映射在 `/proc/self/maps` 中准确映射为 `/data/app/~~virtual==/...` 而非被 `hideTokens` 误删；
  - `seccomp_syscall_hook.{h,cpp}` & `GuestBootstrapTelemetryReporter`：通过无锁原子计数器与 32 槽事件环缓冲上报遥测至宿主「诊断」页（展示 `Native IO (LSPLT + Seccomp)` 及实时捕获/重定向/虚拟化计数）。
- **Route C：`sdk:hook-dsl` Maven 发布与外部模块模板**：
  - `sdk:hook-dsl` 接入 `maven-publish`（`com.modlab.sandbox:hook-dsl:0.9.0`，含 `sourcesJar`、POM 与 Gradle Module Metadata，兼容 Maven Local / JitPack）；
  - 新增 `samples/module-template` 最小外部 `libxposed API 102` + `libxposed-service` + `HookChainDsl` + `RemotePreferencesDsl` 脚手架并同步 `docs/MODULE_DEV_GUIDE.md`。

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
