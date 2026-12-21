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
