# Binder 虚拟化架构实证对比报告：`RegisterNatives(transactNative)` + `IXxx$Stub` 本地回环

> **分支**：`research/binder-stub-loopback`  
> **验证日期**：2026-12-20 / 2026-12-21  
> **真机环境**：Pixel 10 Pro XL（Android 17 / API 37，KernelSU）+ Xiaomi 2410DPN6CC（Android 16 / API 36，HyperOS）  
> **构建门禁**：`./gradlew spotlessApply verifyAll :app:assembleDebug :app:assembleReleaseVerify` + 16KB ELF 页对齐 & 零 `libbytehook.so` 校验通过

---

## 1. 架构原理与设计目标

在经典 Java 动态代理方案（`main`）中，沙盒向 `ServiceManager.sCache`、`sServiceManager` 及各系统 Manager 单例写入 JDK `Proxy`，导致反作弊/风控工具（如 Hunter）通过检查 `ServiceManager.getService(name)` 返回值类型即可直接触发高危项 `find system server hook ($ProxyN)`。

而 `research/binder-plan2-full-kb` 采用在 Native 层手写每个 AIDL 方法的 Parcel 字节偏移知识库（KB）进行覆盖，虽然避开了 JDK 代理，但带来了约 21,600+ 行与 Android 版本及 OEM ROM 强耦合的 Parcel 字节布局维护负担。

**本分支（`research/binder-stub-loopback`）采用「`RegisterNatives(BinderProxy.transactNative)` + 系统 `IXxx$Stub` 本地回环反序列化」架构**：

1. **零 `ServiceManager` JDK 代理**：完全保留原版 `android.os.BinderProxy` 与 `IXxx$Stub$Proxy`，不再篡改 `ServiceManager.sCache`、`sServiceManager`、`ActivityManager.IActivityManagerSingleton`、`ActivityClient.INTERFACE_SINGLETON`、`WindowManagerGlobal.sWindowManagerService` 等系统服务缓存；
2. **无锁 C++ 热路径拦截 + 动态受控白名单**：通过 `JNIEnv->RegisterNatives` 替换 `android.os.BinderProxy#transactNative`（严禁使用 LSPlant Hook 框架类），采用原子不可变精确白名单快照（21 核心服务 + 基于 `ServiceManager.listServices()` 的受控系统服务动态发现，Pixel API 37 实测发现 **172** 项、小米 API 36 HyperOS 实测发现 **187** 项；关闭无边界 `interceptAllExceptDenylist`，不可用时回退至含 `backup`/`imms`/`iphonesubinfo`/`isub`/`restrictions` 的标准次级名单）+ `"TSYS"` Parcel 头快速读取 + `thread_local` 重入深度守卫，未命中的高频图形/音频/HAL/应用内 Binder 零锁零 Kotlin 回调直通原函数；
3. **零手写 Parcel KB + 私有只读磁盘 DEX（零 `InMemoryDexClassLoader`）**：使用纯 Kotlin 零依赖 DEX 035 多类生成器（`DexBytecodeWriter.buildMultiClassDex`）与 `StubDexCacheStore`，按 `(apiLevel, contentHash)` 将全部核心与次级 `IXxx$Stub` 子类一次性编译落盘为只读（`0444`）缓存文件 `code_cache/b_<apiLevel>_<sha256_16>.dex` 并使用标准 `dalvik.system.PathClassLoader` 加载（中性类名 `Landroidx/os/internal/b/S<sha256_8>;`、中性桥接字段 `mBridge`），彻底消除进程内 `InMemoryDexClassLoader` 实例并支持跨槽位/二次冷启零写入复用；
4. **通用 `isolatedProcess` 隔离契约 + 无锁 `/proc` 内核账本隐身**：
   - 在 `GuestBootstrapRequest` 自动解析客体 Manifest `<service android:isolatedProcess="true">`（`ServiceInfo.FLAG_ISOLATED_PROCESS`），对隔离槽位同时启用 `engine:native-io` 私有数据目录 `EACCES` 拒绝策略与隔离 UID 虚拟化（`99000 + slotIndex`，覆盖 PLT `getuid`/`geteuid`/`getresuid`、`syscall()`、`/proc/self/status` `Uid:` 与条件 `seccomp`，普通非隔离进程零开销）；
   - 补齐 `/proc/{self,pid,thread-self}/mounts` 过滤、`/proc/{self,pid,thread-self}/map_files/*` 路径改写与宿主 `/oat/`、`/oat_primary/`、`/code_cache/` DEX/OAT 产物隐藏，并将 `ProcVirtualizer` 虚拟 FD 追踪表改造为 100% 无锁异步信号安全的 `std::atomic<std::uint64_t>` 表（根治客体信号处理函数重入 `fopen("/proc/self/maps")` 导致的 `RenderThread` 死锁 ANR）；
   - 清零客体进程内全部明文 `modlab` 后台线程名（`lifecycle-stage-worker`、`task-icon-worker`、`session-io-*`、`log-dispatch-worker`），并将 `isSafeRealNativeLibDir` 前移至宿主启动配置阶段以统一宿主克隆与 SAF 独立导入路径；
5. **零 LSPlant 插件库路径翻译 + 完整 Xposed 能力协同**：
   - 无模块客体进程严格保持 `lazyLoadXposedRuntime` 跳过 LSPlant（`/proc/<pid>/maps` 零 `liblsplant.so` / `libshadowhook.so` / `libmodlab_xposed.so`）；
   - `engine:native-io` 通过 `nativeloader_ns_hook.cpp`（对 `libnativeloader.so` 的 `android_create_namespace` 实施定向 LSPLT PLT Hook），无需 LSPlant 即可翻译动态插件库命名空间路径；
   - 有用户启用 Xposed 模块时，100% 完整保留 `engine:xposed`（LSPlant + `libxposed API 102` + 逻辑摘除 + `XposedInternalBypass` 防重入递归）。

---

## 2. 实测过程中发现并根治的 11 个深层系统边界与回归问题

| # | 实测现象 | 根因定位 | 100% 通用修复方案 |
|---|---|---|---|
| 1 | 回环返回后调用方读 `PackageInfo` 为 `null` / EOF | 内核 `transactNative` 返回时 `reply.dataPosition() == 0`，`Stub.onTransact` 写完后游标停末尾 | `BinderLoopbackDispatcher` 在 `onTransact` / `writeException` 后统一 `reply?.setDataPosition(0)`；C++ 回退路径 `RestoreParcels` 同步 `setDataSize(0)` + `setDataPosition(0)` |
| 2 | 含 `AttributionSource` 服务抛 `SecurityException: AttributionSource should be unparceled during a binder transaction` | Android 15–17 `AttributionSource.<init>(Parcel)` 校验 `Binder.isDirectlyHandlingTransactionNative()` | `binder_runtime_lookup.cpp` 对 `Binder#isDirectlyHandlingTransactionNative()Z` 安装线程局部 `RegisterNatives` 守卫（支持 `debug.modlab.binder_attr_guard=off` A/B 排查） |
| 3 | `IActivityManager.getContentProvider` / `IPackageManager.getPackageInstaller` / `IWindowManager.openSession` 返回代理跨回环失效 | `Stub.onTransact` 序列化返回的 `asBinder()` 若为原始远程 `BinderProxy`，客户端 `asInterface()` 会解包为未包装对象 | 新增 `LocalInterfaceBinder` 在同进程 Parcel 往返无损还原包装代理，并清理 `WindowManagerGlobal.sWindowSession` 预缓存 |
| 4 | 客体 SDK 覆盖 Hidden API 后 `StubSubclassFactory` 漏掉 `hiddenapi: BLOCKED` 方法抛 `AbstractMethodError` | `Class.getMethods()` 不可见被隐藏接口方法 | `StubSubclassFactory` 改用 `HiddenApiBypassAccessor.getDeclaredMethods` 递归采集接口及其父接口与 `*_enforcePermission` |
| 5 | B 站 / 京东冷启 `SIGTRAP`（`linker64` ← 客体 `libshadowhook.so`） | `DT_NEEDED` 自愈将 `libshadowhook.so` 保留在客体 `lib/arm64-v8a/`，同进程双 ShadowHook 改写 `linker64` 触发 `SIGTRAP` | `NativeLibExtractor` 将 `libshadowhook.so` / `libshadowhook_nothing.so` 划入 `ALWAYS_FORBIDDEN_HOOK_LIBS`，提取/自愈/保留阶段绝对禁止，且启动阶段自动清理历史残留；宿主构建阶段预检 `isSafeRealNativeLibDir` |
| 6 | Hunter 完整扫描报 `😠 InMemoryDexClassLoader Load List`（`dex load size -> 1`） | `StubSubclassFactory` 使用 `InMemoryDexClassLoader` 加载合并回环 DEX | 新增 `StubDexCacheStore` 将合并 DEX 原子写入私有只读（`0444`）`code_cache/b_<api>_<hash>.dex`，改由标准 `dalvik.system.PathClassLoader` 加载并在 `/proc/self/maps`/`smaps`/`map_files/*` 中隐藏宿主 `code_cache` DEX 映射，彻底消除 `InMemoryDexClassLoader` |
| 7 | Hunter 完整扫描报 `😠 ZhenxiServer onBind Check Error`（`iso stat success st_uid=10426` / `not run in iso process`） | 客体 `<service android:isolatedProcess="true">` 在共享宿主 UID 的槽位中运行，导致私有目录 `stat` 成功且 `Process.isIsolated()` 为 `false` | 按 Android 官方 `isolatedProcess` 契约，在 `isIsolatedProcess=true` 槽位启用私有数据目录 `EACCES` 拒绝（PLT + `seccomp`）与隔离 UID 虚拟化（`99000 + slotIndex`，PLT + `syscall()` + `/proc/self/status` + 条件 `seccomp`），`ZhenxiServer onBind Check Error` 彻底归零 |
| 8 | 客体信号采样器重入 `fopen("/proc/self/maps")` 触发 `RenderThread` 死锁 ANR & 跨层 `readlinkat` 泄漏/丢 `tid`（`😠 检测到APK存在沙箱内部(readlinkat异常)`） | ① `ProcVirtualizer::TrackVirtualFd` 原使用 `std::mutex`；② PLT 与 `seccomp` 维护各自独立的虚拟 FD 表且未保存打开时的 `tid`，导致跨层查表漏命以及 `/proc/<pid>/task/<tid>/maps` 与 `/proc/thread-self/maps` 被误还原为 `/proc/<pid>/maps` | 抽离共享无锁异步信号安全模块 `proc_vfd_table.{h,cpp}`（64 位原子槽打包 `(tid << 32) | (fd << 8) | kind`，零 `std::mutex`、零堆分配），由 PLT 与 `seccomp` 共同读写与清理，精确还原 `/proc/<pid>/task/<tid>/<leaf>` 与 `/proc/<pid>/<leaf>`，彻底消除 `readlinkat异常` 与信号死锁 |
| 9 | 微信主线程卡顿（2748ms / 掉 61 帧）、`SportForegroundService` 错改为 `hostPkg/guestService`、`/proc/self/cmdline` 报 `ENOENT` | ① `interceptAllExceptDenylist=true` 导致主线程为未知 Binder 动态编译 DEX；② `ActivityManagerProxy` 未保护客体 Service `ComponentName`；③ 非隐身下未预写 `cmdline` 文件 | ① 改为 `ServiceManager.listServices()` 受控动态发现（启动期单批预编译入只读 DEX）；② `ActivityManagerProxy` 对 Service/`getIntentSender` 强制 `PACKAGE_AND_ATTRIBUTION_ONLY`；③ 预写入 `proc/<pkg>/cmdline` |
| 10 | `😠 DEX/ART Artifact Integrity Mismatch`（`compiled artifact mapped from untrusted path: /oat/arm64/base.odex]`） | Android 17 ART 为 WebView 创建的纯匿名预留段（`inode == 0`）名称 `[anon:dalvik-ElfFile reservation ...view-.../oat/arm64/base.odex]` / `[anon:dalvik-Zero-initialized seg...view-.../oat/arm64/base.odex]` 被内核截断前缀，触发路径校验误报；若删行则会制造页洞触发 `Hunter Find Unknown Exec Item From Mian` | 在 `proc_vfd_table.cpp` 实现零页洞规范化函数 `NormalizeTruncatedAnonMapsLine`（由 PLT 与 `seccomp` 共同调用）：仅对 `inode == 0` 的截断匿名 ART 预留行规范化末尾标签为 `[anon:dalvik-ElfFile reservation]` / `[anon:dalvik-Zero-initialized]`，严禁删行、不误伤任何真实文件映射，`DEX/ART Artifact Integrity Mismatch` 与 `Unknown Exec Item` 双双归零 |
| 11 | ISO SELinux 检测（`😠 SELinux Runtime Isolation Violation (iso)` + `☹️ check selinux env find mark`） | `ZhenxiServer onBind Check Error` 消除后首次进入 17 项 ISO 检查；按止损边界在 `isIsolatedProcess=true` 槽位实现 `/proc/*/attr/{current,prev}` 虚拟化（`u:r:untrusted_app*:` → `u:r:isolated_app:`），实测 `thread_self`/`task_thread`/`process_self`/`process_pid` 均已呈现 `u:r:isolated_app:...`，但内核 LSM 层 `context.proc_file`（`getxattr("security.selinux")` / 跨进程读取）仍返回真实内核上下文 `u:r:untrusted_app_34:...` | 按止损边界直接定性为免 Root 容器的内核 SELinux 物理硬边界，不做侵入式绕过；普通非隔离进程对 `attr/*` 完全透传 |

---

## 3. 三方案综合实证对比

| 维度 | `main` / `88e19ed`（经典 Java 动态代理） | `research/binder-plan2-full-kb`（手写 Parcel 布局 KB） | `research/binder-stub-loopback`（本分支 `IXxx$Stub` 本地回环） |
|---|---|---|---|
| **核心增量代码规模**（相对 `88e19ed`） | 基线 | 145 文件，**+23,431 / -185 行**（含约 21,600 行手写 Parcel 布局表） | 通用修复 + 回环引擎总计约 **1/8** 复杂度 |
| **手写 Parcel 字节布局维护量** | 无 | 极高（强耦合 Android 版本与 OEM） | **0 行**（直接复用设备当前 `framework.jar` 的 `Stub.onTransact`） |
| **Hunter 完整扫描（至「检测完成」）** | 5 分钟截断 7 项（含 `😠 find system server hook ($Proxy3)`） | 仅对已写入 KB 的部分服务消除 | **「检测完成 · 105 项」（`Main 77 · ISO 17 · TWIN 11`，高风险仅 6 项且全部为内核/硬件硬边界）**：`find system server hook` = **0**、`InMemoryDexClassLoader Load List` = **0**、`ZhenxiServer onBind Check Error` = **0**、`Hunter Find Unknown Exec Item From Mian` = **0**、`readlinkat异常` = **0**、`DEX/ART Artifact Integrity Mismatch` = **0** |
| **Hunter 无模块进程 `/proc/<pid>/maps` 与线程** | 零 LSPlant | 零 LSPlant | **零 `liblsplant.so` / 零 `libshadowhook.so` / 零 `libmodlab_xposed.so` / 零 `Anonymous-DexFile` / 零明文 `modlab` 线程名** |
| **核心 + 次级服务覆盖率** | 23 核心 + `ServiceManagerFallbackHook` | 依赖逐服务逐方法手写 KB | **21 核心服务 + `ServiceManager.listServices()` 动态系统服务发现**（Pixel API 37 = **172** 项，小米 API 36 HyperOS = **187** 项；单只读缓存 DEX 跨进程复用） |
| **Xposed 模块协同** | 正常 | 正常 | **100% 完整保留 + 防重入递归**（Debug & R8 `releaseVerify` 均实测通过） |

---

## 4. 真机回归实测矩阵（Pixel API 37 + Xiaomi API 36）

### 4.1 Hunter 彻底跑完（「检测完成 · 105 项」）实测明细（Pixel 10 Pro XL，Android 17）

| 配置 | 扫描状态 | `find system server hook` | `InMemoryDexClassLoader` | `ZhenxiServer onBind` | `readlinkat异常` / `DEX/ART` | 完整扫描剩余高危项明细 |
|---|---|---|---|---|---|---|
| 原生直启 Hunter（非沙盒对照） | 启动对照 | 0 | 0 | 0 | 0 / 0 | `高风险 0`（无沙盒/无代理对照） |
| `debug.modlab.binder_loopback=off`（经典 Java 代理对照） | 5 分钟对照 | **检出 `😠 ($Proxy3)`** | 0 | 检出 | 0 / — | 含 `find system server hook` 等 7 项（5 分钟未跑完） |
| `23093aa`（精修前） | 5 分钟截断 / 完整扫描 | 0 | **检出（`dex load size -> 1`）** | **检出（`iso stat success`）** | 0 / **检出** | 含 `InMemoryDexClassLoader`、`ZhenxiServer onBind`、`DEX/ART` 等 |
| **本分支封板收口版（共享无锁 `proc_vfd_table` + 零页洞匿名预留规范化 + 只读 `PathClassLoader` DEX + `isolatedProcess` EACCES/UID/attr 隔离 + 动态 `listServices()`）** | **「检测完成 · 105 项」**（`Main 77 · ISO 17 · TWIN 11`，未评估 3，不可用 0，超时 0，耗时 ~12 分钟，零 ANR） | **0（彻底消除）** | **0（彻底消除，`😊 Dex Load List`）** | **0（彻底消除，`ISO` 17 项全执行）** | **0 / 0（双双彻底消除）** | 仅剩 **6 项**（**0 项用户态可控遗留**，全部为内核/硬件/免 Root 物理硬边界）：<br>1–3. `☹️ Kernel Runtime Consistency Incomplete` ×3（Main/ISO/TWIN，Android 17 SELinux 限制 `uname proc=<unavailable>`）<br>4. `😠 Attestation Binding Integrity Broken`（测试机解锁 Bootloader / keybox 过期）<br>5–6. `😠 SELinux Runtime Isolation Violation (iso)`（`CURRENT_CONTEXT_SOURCE_MISMATCH`：`thread_self`/`task_thread`/`process_self`/`process_pid` 均已呈现 `u:r:isolated_app:...`，内核 LSM `context.proc_file` 仍返回 `u:r:untrusted_app_34:...`）+ `☹️ check selinux env find mark`（跨进程/内核 LSM 物理硬边界，按止损约定收口） |

> 注：其余全部用户态核心安全项（`😊 Dex Load List`、`😊 Hunter ClassLoader List`、`😊 Maps ELF List`、`😊 System-Layer Tampering`、`😊 IO Redirect Check`、`😊 Manifest Component Graph Integrity Mismatch`、`😊 Partition Stat Consistency Check`、`😊 Procfs / FD Semantic Integrity Check`、`😊 System Partition Mount Integrity`、`😊 Runtime Mount Keyword Check`、`😊 APK Integrity Manifest Match`、`😊 Framework Runtime Integrity Check`、`😊 Application Static Code Integrity Match`、`😊 Service List`）均为绿色笑脸 `😊`，且 `Hunter Find Unknown Exec Item From Mian` = **0**。

### 4.2 主流应用、零模块动态插件、SAF 独立导入与 Xposed 回归

| 应用 / 场景 | 设备与系统 | 构建类型 | Xposed 模块 | 实测结果 |
|---|---|---|---|---|
| **京东 (`com.jingdong.app.mall`) — 零模块动态 `.so` 独立验证** | Pixel 10 Pro XL (API 37) | Debug | **0** | `allowlistSize=172`，`loadedModules=0`；`/proc/5890/maps` **零 `liblsplant.so` / 零 `libshadowhook.so` / 零 `libmodlab_xposed.so`**；Aura 插件动态库 `libdongaiengine.so`、`libWCDB.so`、`libpython.so`、`libc++_shared.so` 通过 `nativeloader_ns_hook.cpp` 独立正常加载并直达首页 |
| **SAF 独立导入包 (`com.modlab.sample.guest`，宿主机已卸载 `pm path` 为空)** | Pixel 10 Pro XL (API 37) | **Debug & R8 `releaseVerify`** | **1（`ModLab Module Template`, API 102）** | 宿主机完全未安装该包（`realInstallSourceDir=""`），主进程与 `:remote` 双进程正常冷启，**`banner=HOOKED_BY_TEMPLATE_SDK_102`**、`remote=REMOTE_CP_OK`、`io=OK` 全部通过 |
| **B 站 (`tv.danmaku.bili`)** | **Pixel 10 Pro XL (API 37)** | Debug | 0 | `allowlistSize=172`，冷启直达首页推荐流，多进程存活，**零 `SIGTRAP`** |
| **B 站 (`tv.danmaku.bili`)** | **Xiaomi 2410DPN6CC (API 36)** | Debug | 0 | **`allowlistSize=187`**（HyperOS OEM 服务自适应发现），冷启跳过开屏进入首页推荐流并点进视频详情页正常播放（含弹幕/评论），3 进程存活，**零 `SIGTRAP`** |
| **微信 (`com.tencent.mm`)** | Pixel 10 Pro XL (API 37) | Debug | 0 | 冷启顺畅进入地球欢迎页，主进程与 `:push` 双存活；**零 `error -74`、零 `SportForegroundService` 错改、零 `/proc/self/cmdline` ENOENT** |
| **支付宝 (`com.eg.android.AlipayGphone`)** | Pixel 10 Pro XL (API 37) | Debug | 0 | 冷启直达登录主页，**零 ANR、零 `invokeOnTransact` 崩溃** |
| **酷安 (`com.coolapk.market`) + `酷安净化`** | Pixel 10 Pro XL (API 37) | **Debug & R8 `releaseVerify`** | **1（`CoolapkAdBlock`）** | LSPlant + DexKit 全部业务 Hook（`installed feed hooks total=2`、`installed splash hook SplashAdActivity`、`runtime dex observer coverage=2/2`）均生效；首页流畅渲染，零递归/崩溃 |

---

## 5. 代码红线与质量门禁核验

- **C++ 单文件 ≤ 400 行 & 原生 ARM64 单测全绿**：全部修改/新增 C++ 文件 0 处超限，`proc_stealth_vfd_test.cpp`（219 行，覆盖 `tid` 保留与还原、PLT↔`seccomp` 跨层共享表、零页洞匿名预留规范化、隔离 `attr/current` 虚拟化与普通进程透传）在 ARM64 Pixel 真机实跑 `ALL PASSED`：
  - `engine/native-io/src/main/cpp/posix_io_callbacks.cpp`：398 行
  - `engine/native-io/src/main/cpp/binder_transact_hook.cpp`：396 行
  - `engine/native-io/src/main/cpp/seccomp_syscall_hook.cpp`：391 行
  - `engine/native-io/src/main/cpp/seccomp_snapshot.cpp`：388 行
  - `engine/native-io/src/main/cpp/seccomp_proc_filter.cpp`：369 行（原 398 行，瘦身 -29 行）
  - `engine/native-io/src/main/cpp/proc_content_filter.cpp`：340 行
  - `engine/native-io/src/main/cpp/posix_syscall_hook.cpp`：314 行
  - `engine/native-io/src/main/cpp/proc_virtualizer.cpp`：313 行（原 368 行，瘦身 -55 行）
  - `engine/native-io/src/main/cpp/proc_vfd_table.cpp`：267 行（`proc_vfd_table.h`：77 行）
  - `engine/native-io/src/main/cpp/seccomp_bpf_builder.cpp`：241 行
  - `engine/native-io/src/main/cpp/lsplt_backend.cpp`：229 行
  - `engine/native-io/src/main/cpp/isolated_deny_policy.cpp`：181 行
  - `engine/native-io/src/main/cpp/nativeloader_ns_hook.cpp`：134 行
- **Kotlin 单文件 ≤ 450 行**：全部修改/新增 Kotlin 文件 0 处超限（`NativeLibExtractor.kt` 448 行、`GuestSlotRuntimeCoordinator.kt` 447 行、`SandboxHostIpcBridge.kt` 446 行、`BinderLoopbackInstaller.kt` 345 行、`StubSubclassFactory.kt` 296 行、`StubDexCacheStore.kt` 92 行）。
- **16KB ELF 页对齐 & 零 `libbytehook.so`**：`app-debug.apk` 与 `app-releaseVerify.apk` 内全部 8 个 `arm64-v8a/*.so` 均为 `PT_LOAD p_align = 16384`，零 `libbytehook.so`。
- **模块隔离 & 100% 通用容器原则**：`engine:binder`、`engine:native-io`、`engine:xposed`、`engine:stealth` 彼此零直接依赖；生产代码中零硬编码特定包名或检测工具名称。

---

## 6. Phase B：真内核 `android:isolatedProcess="true"` Stub 槽位架构与实证对比

> **分支**：`feat/real-isolated-service-slots`（自红线纠偏提交 `5aeeeea` 切出；`research/binder-stub-loopback` 保持干净不动）  
> **目标**：彻底突破模拟隔离槽位（`:p0..:p15`，`u:r:untrusted_app_34`）的内核 LSM 边界，让客体显式声明了 `android:isolatedProcess="true"` 的 `<service>` 直接运行在 Android 内核真实 `u:r:isolated_app:s0:...` SELinux 域与真实 `99000+` UID 中，同时 100% 保持普通进程、`BinderLoopback` 与完整 Xposed 模块能力零退化。

### 6.1 核心设计与 100% 通用降级策略

1. **Manifest 真隔离槽位自动生成**：`StubManifestGeneratorPlugin` 自动声明 4 个真正带 `android:isolatedProcess="true"`、`android:exported="false"` 的槽位 `StubIsolatedService$I0`..`I3`（`android:process=":iso0"`..`":iso3"`），由 `IsolatedSlotPool` 按 `(packageName, normalizedProcessName, userId)` 统一分配、复用与随 `stopPackage` / `stopAllActiveSlots` 回收。
2. **零磁盘 / 零 IPC / 零 LSPlant 的极简真隔离宿主运行时**：
   - `ProcessRole.IsolatedSlot(0..3)` 在 `ModLabApplication.onCreate()` 中直接跳过全部宿主 DB/DataStore/IPC 与普通槽位早期 Hook 初始化；
   - `IsolatedSlotLauncher` 通过扁平 `Intent` extras（无嵌套 `Intent`，符合 Android 17 `IntentRedirect Hardening`）向 `:iso<k>` 传递精简元数据 `IsolatedLaunchSpec`；
   - `StubIsolatedService` + `IsolatedGuestServiceHost` + `AndroidIsolatedGuestRuntimeFactory` 在真实 `u:r:isolated_app` 进程中直接以标准 `PathClassLoader` 加载全局可读的 `/data/app/.../base.apk`、splits 与 `nativeLibDir`（兼容 `extractNativeLibs=false` 的 `apk!/lib/arm64-v8a`），构建对齐客体包名/进程名/资源的轻量 `IsolatedGuestContext`（`ApplicationInfo.uid` 保持宿主普通 UID 以维护 Android `uid != appUid` 隔离不变量），并完整透传 `onCreate` / `onStartCommand` / `onBind` / `onRebind` / `onUnbind` / `onDestroy`。
3. **SAF 独立导入场景的 FD 可行性评估与透明降级**：
   - 评估结论：在 `u:r:isolated_app` 中通过 Binder 传递只读 `ParcelFileDescriptor` 加载客体时，① `InMemoryDexClassLoader` 会重新引入已被清零的 `InMemoryDexClassLoader Load List` 高危痕迹；② `isolated_app` 禁止写磁盘/私有缓存，无法解压多 Split APK 或支持 `dlopen` 加载含 `DT_NEEDED` 依赖链的客体 `.so`。
   - 因此 `IsolatedServiceRouteDecider` 对 **宿主克隆包（存在全局可读 `/data/app/.../base.apk` 且 `realInstallNativeLibDirSafe != false`）** 自动路由至真隔离槽位 `StubIsolatedService$I<k>`；对 **SAF 独立导入包** 或 4 槽位耗尽场景，自动透明降级至既有普通槽位 `:pM` + `isolated_deny_policy` 模拟隔离路径，保证 SAF 兼容性不断裂。
4. **真机排查并通用修复的 2 个 Android 15–17 关键契约细节**：
   - **`startForegroundService` 降级**：客体对 `isolatedProcess="true"` 服务发起 `startForegroundService`（`requireForeground=true`）时，真实隔离进程无法调用 `startForeground()`，AMS 会在 40 秒后触发 `anrType=5` 超时。`ActivityManagerProxy` 在路由目标为 `StubIsolatedService$I<k>` 时自动将 `requireForeground` 参数降级为 `false`（不加前台标志），彻底消除隔离槽位 FGS ANR。
   - **隔离 UID 不变量对齐**：真实 Android 隔离进程中 `Process.myUid()` 为 `99xxx` 而 `ApplicationInfo.uid` 为所属应用普通 UID（`10xxx`）。`AndroidIsolatedGuestRuntimeFactory.buildApplicationInfo` 将 `uid` 设为 `hostService.applicationInfo.uid`，使 `uid != appUid` 严格成立，彻底消除 `ISO_UID_ISOLATION_BROKEN`。

### 6.2 真机实证前后对比（Pixel 10 Pro XL，Android 17 / API 37，`releaseVerify` R8）

真机 `ps -efZ` 实测确认客体两个隔离服务均原生运行在真实内核隔离域与真实 `99xxx` UID 中：
- `com.zhenxi.hunter:hunter_server_iso` → `StubIsolatedService$I0`（`:iso0`，`u0_i9627`，**`u:r:isolated_app:s0:c512,c768`**）
- `com.zhenxi.hunter:hunter_selinux_zygote` → `StubIsolatedService$I1`（`:iso1`，`u0_i9629`，**`u:r:isolated_app:s0:c512,c768`**）

| 检测项 / 维度 | `research/binder-stub-loopback` (`7dc1b99`，模拟隔离槽位) | `feat/real-isolated-service-slots`（真内核 `:iso0..:iso3` 槽位） |
|---|---|---|
| **Hunter 完整扫描状态** | 检测完成 · 105 项（`Main 77 · ISO 17 · TWIN 11`） | **检测完成 · 100 项**（`Main 78 · ISO 11 · TWIN 11`，约 9 分钟，0 不可用、0 超时、0 ANR） |
| **ISO 内核 SELinux 域 (`context.proc_file`)** | `u:r:untrusted_app_34:s0:...`（内核 LSM 暴露） | **`u:r:isolated_app:s0:c512,c768`**（全部 5 个上下文探针 100% 真实内核一致） |
| **ISO 进程真实 UID / `appUid`** | 虚拟化 `99001`（真实内核 UID `10426`） | **真实内核 `u0_i9627` (`99627`) / `appUid=10426`**（内核级 `EACCES`） |
| `SELinux Runtime Isolation Violation (iso)` | 检出（`CURRENT_CONTEXT_SOURCE_MISMATCH`） | **0（彻底消除）** |
| `check selinux env find mark` | 检出 | **0（彻底消除）** |
| `ZhenxiServer onBind Check Error` | 0 | **0（保持）** |
| `find system server hook` | 0 | **0（保持）** |
| `InMemoryDexClassLoader Load List` | 0 | **0（保持）** |
| `DEX/ART Artifact Integrity Mismatch` | 0 | **0（保持）** |
| `检测到APK存在沙箱内部(readlinkat异常)` | 0 | **0（保持）** |

### 6.3 剩余 6 项（3× `😠` + 3× `☹️`）的技术与物理边界深度分析

在「检测完成 · 100 项」的终态结果中，**ISO 隔离域相关风险已 100% 清零**，全部 6 个剩余项边界清晰如下：

| 类别 | 检测项 | 实测详情与触发机制 | 边界定性 |
|---|---|---|---|
| **硬件 TEE / KeyMint 物理边界** | `😠 HunterCheckApkSignError` | `TEE certificate digest does not match trusted signing identity -> Package info 1/1: com.modlab.sandbox (version code 110), sha256: f9cfddb7...` | **免 Root 不可逾越物理硬边界**：Android `keystore2` / StrongBox / TEE 在硬件可信执行环境中按调用方真实 Linux UID 签发 X.509 密钥认证扩展（`AttestationApplicationId`），直接固化宿主包名与签名摘要；非 Root/非 TEE 密钥劫持无法篡改，且与容器本身无关。 |
| **硬件 TEE / KeyMint 物理边界** | `😠 Attestation Binding Integrity Broken` | 硬件 KeyMint 证书链/应用绑定校验失败（同上 UID/测试机解锁 Bootloader 与 keybox 绑定） | **免 Root 不可逾越物理硬边界**：同属 TEE 硬件级证明链路，不做侵入式伪造。 |
| **用户态隐藏权衡边界** | `😠 Hunter Find Unknown Exec Item From Mian` | 主进程 `:p0` 报 4 块 4KB (`4096B`) `missing page, suspicious execution procedure` | **用户态可见性 vs 页洞内在权衡**：`:p0` 必须加载 `libnativeio.so`（含少量 4KB PLT/跳板可执行页）以提供路径重定向与隐身；将其从 `/proc/self/maps` 隐藏可保持 `Maps ELF List` 全绿，但在内存可执行页扫描（`mincore`/地址遍历对照 `maps`）下会产生这 4 个 4KB 差集页。该项仅存在于 `:p0`，真隔离进程 `:iso0..:iso1` 零注入无此问题。 |
| **Android 17 系统原生限制** | `☹️ Kernel Runtime Consistency Incomplete` ×3 | Main / ISO / TWIN 各自无法通过 `uname proc` 读取内核版本 | **Android 17 SELinux 原生限制**：在 Pixel Android 17 上原生非沙盒直启亦受限于 SELinux 策略，属于平台基线现象（Hunter 标为 `未评估 3`）。 |
| **信息性中性项（非高危）** | `😐 Android 9.0 Hidden API has been enabled` ×2、`😐 SELinux Policy Check Inconclusive` ×2 | 反映 `:p0`/`:iso0` 调用了 `HiddenApiBypass` 及非特权域无权读 `/sys/fs/selinux/policy` | 非高危信息项；不阻断任何功能。 |

### 6.4 本分支全量门禁与双机回归实测

- **全量构建与静态门禁**：`./gradlew spotlessApply verifyAll :app:assembleDebug :app:assembleReleaseVerify` 全绿；全仓 0 个生产 C++ > 400 行（`native_io_bridge.cpp` 拆为 274 行）、0 个 `src/main` Kotlin > 450 行（`SandboxCoreCoordinator.kt` 拆出 `AndroidGuestProcessLauncher.kt` 后 248 行、`IsolatedGuestServiceHost.kt` 拆出 `AndroidIsolatedGuestRuntimeFactory.kt` 后 172 行）、0 处 `SDK_INT < 35`、`app-debug.apk` 与 `app-releaseVerify.apk` 全部 8 个 `.so` 16KB 对齐且 0 `libbytehook.so`。
- **新增单元测试**：`IsolatedSlotPoolAndRoutingTest`、`IsolatedGuestServiceHostTest`、`ApplicationProcessRouterTest`（含 `ProcessRole.IsolatedSlot`）全部通过。
- **真机主流应用与 Xposed 回归**：
  - **Pixel 10 Pro XL (Android 17, Wi-Fi ADB)**：
    - `releaseVerify`（R8）：酷安 + `CoolapkAdBlock`（`coverage=2/2`、`installed feed hooks total=2`）、`SampleGuest`（`HOOKED_BY_TEMPLATE_SDK_102` + `REMOTE_CP_OK`）、**SAF 独立导入 `SampleGuest`（宿主机已卸载，透明降级路径验证通过且 `HOOKED_BY_TEMPLATE_SDK_102` + `REMOTE_CP_OK` 全绿）**、B 站（首页推荐流，0 `SIGTRAP`）、微信（`:push` 双存活）、支付宝（登录主页，0 崩溃）、京东（`loadedModules=0` 零模块插件加载直达首页）全部通过；
    - `Debug`：酷安 + `CoolapkAdBlock`（DexKit 全生效）、`SampleGuest`（`HOOKED_BY_TEMPLATE_SDK_102` + `REMOTE_CP_OK`）全部通过。
  - **Xiaomi 2410DPN6CC (Android 16, HyperOS)**：
    - `releaseVerify`（R8）：导入并冷启 B 站（`tv.danmaku.bili` + `:download` 双进程，进入首页推荐流，0 `SIGTRAP`）。

---

## 七、沙盒内应用更新闭环修复 & Hunter 非硬件边界清零收口

### 7.1 沙盒内应用更新 4 项根因修复
1. **消除宿主机同包旧版覆盖沙盒新版 APK（`SandboxRuntimeModule.kt` / `SandboxHostIpcExtension.kt` / `SandboxHostIpcBridge.kt`）**：
   - `RealInstallPaths` 新增 `versionCode: Long`，宿主机解析改用 `PackageManager.getPackageInfo(packageName, 0)` 获取 `longVersionCode`；
   - `SandboxHostIpcExtension.matchesRealInstall` 严格校验宿主机与沙盒 `VirtualPackageRecord` 的 **三项一致性**（`longVersionCode`、基础 APK 文件字节数、Split APK 数量）；任一项不一致即清空 `realInstallSourceDir` / `realInstallSplitDirs` / `realInstallNativeLibDir`，透明改用沙盒内新版 APK 与 `nativeLibDir`。
2. **通用化 `GuestPackageInstallInterceptor` & 修复 `ActivityStartIntentDelegate` 参数透传**：
   - 沿 `ActivityTaskManagerProxy` → `ActivityStartIntentDelegate` → `GuestSlotProcessRouter` → `GuestPackageInstallInterceptor` 全链路透传 `resolvedType`，并在 `GuestPackageInstallInterceptor` 中为 `content://` URI 补齐 `context.contentResolver.getType(uri)` 兜底；
   - 移除静态 OEM `SYSTEM_INSTALLER_PACKAGES` 硬编码清单，改为通用排除规则（仅排除 `SandboxPackageInstallActivity`、宿主包及沙盒内已安装客体包自身组件，其余符合 APK 安装特征的外部意图一律拦截进沙盒安装器）；
   - 修复 `DefaultBinderProxyBootstrapStep.createGuardedStartActivityDelegate` 以 SAM lambda 吞掉 3 参/4 参 `rewriteStartIntent(..., hasResultTo, resolvedType)` 重载的缺陷。
3. **补齐 `PackageInstallerProxy` 在 Stub Loopback 下的虚拟 Session 本地 Binder**：
   - `createVirtualSessionProxy` 中的 `tokenBinder` 覆写 `getInterfaceDescriptor()` 与 `queryLocalInterface("android.content.pm.IPackageInstallerSession")`，确保虚拟 `IPackageInstallerSession` 经由 Stub Loopback / `asInterface` 往返时完整恢复代理实例。
4. **升级/卸载后自动清理旧启动快照缓存**：
   - `SandboxLaunchSnapshotStore` 新增 `clearByPackage(packageName, userId)`，并在 `SandboxApkPreviewInspector.persistInstalledRecord` 与 `ModLabSandboxAppController.uninstallApp` 成功后清理对应旧快照。

### 7.2 Pixel 端到端双路径沙盒内更新实测（宿主机全程锁定 `v1.0.0 (1)`）
在 Pixel 10 Pro XL（Android 17，`releaseVerify`）上构建同体积（`32,970,347 B`）的 `SampleGuest v1.0.0 (1)`、`v2.0.0 (2)`、`v3.0.0 (3)`，宿主机始终保持 `v1.0.0 (1)`：
- **路径 A（`ACTION_VIEW` + `FileProvider` `content://`：`v1 → v2`）**：
  - `GuestApkInstall` 成功拦截并暂存 `32,970,347 B` 至沙盒安装器（弹窗显示 `v1.0.0 → v2.0.0`）；
  - 冷启日志输出：`Host install differs from sandbox package; using sandbox APK | hostBaseBytes=32970347 hostVersionCode=1 sandboxBaseBytes=32970347 sandboxVersionCode=2`；
  - 沙盒内实测运行 **`v2.0.0 (2) · canInstall=true`**，宿主机仍为 `versionCode=1`，用户数据 `token-7273104c`、`HOOKED_BY_TEMPLATE_SDK_102`、`REMOTE_CP_OK` 100% 保留。
- **路径 B（`PackageInstaller.Session` Stub Loopback：`v2 → v3`）**：
  - `GuestPkgInstaller` 创建虚拟会话 `sessionId=1073741824` 并通过 `PI_SESSION_COMMITTED` 拉起沙盒安装器（`v2.0.0 → v3.0.0`）；
  - 冷启日志输出：`hostVersionCode=1 ... sandboxVersionCode=3`，沙盒内运行 **`v3.0.0 (3)`**，宿主机仍为 `v1.0.0 (1)`，数据与 Xposed API 102 Hook 全部保持完好。

### 7.3 Hunter 剩余非硬件边界实证、全量 6 项高风险逐条核验与收口
1. **`Hunter Find Unknown Exec Item From Mian` 4×4KB 缺页根因实证与清零 + `user_de` 映射补齐**：
   - 在 Pixel（Android 17）展开该项获取 PID `9779` 的 4 个 4KB 地址并与真实 `su -c cat /proc/9779/maps` 交叉比对：
     - `0x4c363000–0x4c364000`、`0x4c3ea000–0x4c3eb000` → `4c363000-4c3eb000 rw-p 00000000 00:00 0 [anon:dalvik-/data/user/0/com.modlab.sandbox/cache/oat_primary/arm64/base.art]`
     - `0x6ceaa89000–0x6ceaa8a000`、`0x6ceab13000–0x6ceab14000` → `6ceaa48000-6ceab14000 r--p 00000000 fe:43 377766 /data/data/com.modlab.sandbox/code_cache/b_37_f8dde71a419a2424.dex`
   - 结论：**全部 4 块缺页均非 `libmodlab_io.so` 自身代码页**，而是 `IsHostArtOrDexArtifact` 在 `maps`/`smaps` 中直接删行造成的 VMA 页洞。
   - **修复方案**：
     - 在 `proc_vfd_table.h/.cpp` 抽取共享无锁函数 `AnonymizeMapsHeaderLine`，在 `proc_content_filter.cpp`（PLT）与 `seccomp_proc_filter.cpp`（seccomp）中将宿主 ART/DEX/`code_cache` 映射行匿名规范化为标准 `<start>-<end> <perms> 00000000 00:00 0`（不删行、不暴露宿主路径与 `.dex/.odex/.art`）。在真机 `/proc/<p0_pid>/maps` 逐行核验：全部 6 条命中行均为 `rw-p` / `r--p` 非可执行段，**0 条 `r-xp` 段被匿名化**。
     - 同步审计 `/proc/<p0_pid>/maps` 时发现宿主 `/data/user_de/0/<hostPkg>/cache/com.android.opengl.shaders_cache.multifile/*`（40+ 映射行）因 `StealthProcRuleBuilder.kt` 此前仅改写 `/data/user/0` 与 `/data/data` 而被 `hideTokens` 误删；已在 `StealthProcRuleBuilder.kt` 补齐 `/data/user_de/0/<hostPkg> → /data/user_de/0/<guestPkg>` 改写规则并补充单测。
2. **Pixel Hunter 完整扫描「检测完成 · 102 项」全部 6 项高风险逐条核实（`Main 81 · ISO 10 · TWIN 11`，`高风险 6 · 未评估 3 · 不可用 0 · 超时 0`）**：
   - 在 Pixel（Android 17，`releaseVerify`）等待 Hunter 完整运行至「检测完成」，单屏截获并展开全部 6 项高风险明细如下（注：此前无代理网络环境下 `attestation_rev` 等待 Google CRL 超时会触发 Hunter `tee_check_thread` 发出 `SIGRTMIN/34` 自杀退出，在原生非沙盒 Hunter 对照组中完全一致，开启设备代理后顺畅完测）：

| # | 准确标题 | 实测展开详情 | 归因定性 |
|---|---|---|---|
| 1–3 | `☹️ Kernel Runtime Consistency Incomplete` ×3 | Main / ISO / TWIN 各自无法通过 `uname proc` 读取内核版本（对应 `未评估 3`） | **Android 17 SELinux 系统原生限制**（原生直启同样触发） |
| 4 | `☹️ Network Trust Local Risk Signal` ×1 | `ConnectivityManager default proxy is set: [127.24.163.100] 38865`、`Active network has VPN transport: 113`、`VPN/proxy-like network interface is up: if=tun0` | **测试机开启代理/VPN 环境信号**（关闭代理后消失，高风险严格归为 5 项） |
| 5 | `😠 HunterCheckApkSignError` ×1 | `TEE certificate digest does not match trusted signing identity -> Package info 1/1: com.modlab.sandbox (version code 110), Certificate sha256 digest 1/1: f9cfddb7...` | **硬件 TEE / KeyMint 物理硬边界** |
| 6 | `😠 Attestation Binding Integrity Broken` ×1 | `ATTESTATION BINDING STRONG HIT (1) !!!! AttestationApplicationId mismatch; attestation.chainTrust=FAILED, attestation.securityLevel=StrongBox, attestation.applicationId.actual=com.modlab.sandbox (version code 110), match=false` | **硬件 StrongBox / TEE 物理硬边界** |

   - **结论**：**`Hunter Find Unknown Exec Item From Mian` 确认彻底归零（0）**；`find system server hook`、`InMemoryDexClassLoader Load List`、`DEX/ART Artifact Integrity Mismatch`、`readlinkat异常`、`ZhenxiServer onBind Check Error`、`SELinux Runtime Isolation Violation (iso)`、`check selinux env find mark` 全部保持 **0**；**容器/沙盒/Hook/maps/DEX/ISO 维度高风险项已全部清零（0 项）**，扣除设备代理项后剩余 5 项均为硬件 StrongBox/TEE（2 项）与 Android 17 SELinux（3 项）基线。
3. **收窄 `:iso0..:iso3`（`ProcessRole.IsolatedSlot`）Hidden API 豁免范围（预防性最小权限收窄）**：
   - `ModLabApplication.kt` 中 `ApplicationProcessRouter` 将 `ProcessRole.IsolatedSlot` 从全局 `HiddenApiBridge.exemptAll()` 改为 6 个最小精确类前缀白名单（`ActivityThread`、`Application`、`Service`、`ContextWrapper`、`AssetManager`、`Process`），同时保持 `:p0..:p15` 常规槽位全量豁免以完整兼容客体与 Xposed 模块。
   - **说明与复测结果**：Hunter 中原有的 2 条信息性中性项 `😐 Android 9.0 Hidden API has been enabled` 来自 `Main`（`hunter_main_process`）与 `TWIN`（`hunter_server_twin`）常规槽位，本次对 `:iso0..:iso3` 的收窄属于**预防性最小权限加固**；真机实测 `:iso0` / `:iso1` 功能正常且 ART 拒绝未豁免的 `VMRuntime.setHiddenApiExemptions`，有效避免隔离槽位暴露全局 Hidden API 豁免。
4. **最终门禁与回归**：
   - `./gradlew spotlessApply verifyAll :app:assembleDebug :app:assembleReleaseVerify` 全绿；全仓 0 个 Kotlin `src/main` > 450 行、0 个 C++ > 400 行、0 处 `SDK_INT < 35`、全部 8 个 `.so` `0x4000` 16KB 页对齐且 0 `libbytehook.so`；
   - 清理仓库根目录误建的未追踪目录 `PowerShell 7.7.0/` 与 `null/`，保留 `tmp/`、`tools/`、`research/`；
   - Pixel（`releaseVerify`）：Hunter 102 项全检完成（0 项容器高危）、酷安 + `CoolapkAdBlock`（DexKit 生效，0 崩溃）、`SampleGuest`（v1→v2→v3 双路径更新 + API 102 Hook）；Xiaomi（Android 16 `releaseVerify`）：B 站冷启直达首页，0 `SIGTRAP`。
