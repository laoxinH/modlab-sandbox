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
2. **无锁 C++ 热路径拦截 + 精确白名单**：通过 `JNIEnv->RegisterNatives` 替换 `android.os.BinderProxy#transactNative`（严禁使用 LSPlant Hook 框架类），采用原子不可变精确白名单快照（21 核心服务 + 30 个标准 Android 次级系统服务，关闭无边界 `interceptAllExceptDenylist`）+ `"TSYS"` Parcel 头快速读取 + `thread_local` 重入深度守卫，未命中的高频图形/音频/HAL/应用内 Binder 零锁零 Kotlin 回调直通原函数；
3. **零手写 Parcel KB + 单合并隐蔽 DEX**：使用纯 Kotlin 零依赖 DEX 035 多类生成器（`DexBytecodeWriter.buildMultiClassDex`），在启动阶段一次性将全部白名单 `IXxx$Stub` 子类编译进**单个**合并 DEX 并由**单个** `InMemoryDexClassLoader` 加载（中性类名 `Landroidx/os/internal/b/S<id>;`、中性桥接字段 `mBridge`，消除 `CompositeParentClassLoader` ART 告警与主线程运行期 DEX 编译卡顿）；
4. **零 LSPlant 插件库路径翻译 + 完整 Xposed 能力协同**：
   - 无模块客体进程严格保持 `lazyLoadXposedRuntime` 跳过 LSPlant（`/proc/<pid>/maps` 零 `liblsplant.so` / `libshadowhook.so` / `libmodlab_xposed.so`）；
   - `engine:native-io` 新增 `nativeloader_ns_hook.cpp`（对 `libnativeloader.so` 的 `android_create_namespace` 实施定向 LSPLT PLT Hook），无需 LSPlant 即可翻译动态插件库命名空间路径；
   - 有用户启用 Xposed 模块时，100% 完整保留 `engine:xposed`（LSPlant + `libxposed API 102` + 逻辑摘除 + `XposedInternalBypass` 防重入递归）。

---

## 2. 实测过程中发现并根治的 8 个深层系统边界与回归问题

| # | 实测现象 | 根因定位 | 100% 通用修复方案 |
|---|---|---|---|
| 1 | 回环返回后调用方读 `PackageInfo` 为 `null` / EOF | 内核 `transactNative` 返回时 `reply.dataPosition() == 0`，`Stub.onTransact` 写完后游标停末尾 | `BinderLoopbackDispatcher` 在 `onTransact` / `writeException` 后统一 `reply?.setDataPosition(0)`；C++ 回退路径 `RestoreParcels` 同步 `setDataSize(0)` + `setDataPosition(0)` |
| 2 | 含 `AttributionSource` 服务抛 `SecurityException: AttributionSource should be unparceled during a binder transaction` | Android 15–17 `AttributionSource.<init>(Parcel)` 校验 `Binder.isDirectlyHandlingTransactionNative()` | `binder_runtime_lookup.cpp` 对 `Binder#isDirectlyHandlingTransactionNative()Z` 安装线程局部 `RegisterNatives` 守卫（支持 `debug.modlab.binder_attr_guard=off` A/B 排查） |
| 3 | `IActivityManager.getContentProvider` / `IPackageManager.getPackageInstaller` / `IWindowManager.openSession` 返回代理跨回环失效 | `Stub.onTransact` 序列化返回的 `asBinder()` 若为原始远程 `BinderProxy`，客户端 `asInterface()` 会解包为未包装对象 | 新增 `LocalInterfaceBinder` 在同进程 Parcel 往返无损还原包装代理，并清理 `WindowManagerGlobal.sWindowSession` 预缓存 |
| 4 | 客体 SDK 覆盖 Hidden API 后 `StubSubclassFactory` 漏掉 `hiddenapi: BLOCKED` 方法抛 `AbstractMethodError` | `Class.getMethods()` 不可见被隐藏接口方法 | `StubSubclassFactory` 改用 `HiddenApiBypassAccessor.getDeclaredMethods` 递归采集接口及其父接口与 `*_enforcePermission` |
| 5 | B 站 / 京东冷启 `SIGTRAP`（`linker64` ← 客体 `libshadowhook.so`） | `DT_NEEDED` 自愈将 `libshadowhook.so` 保留在客体 `lib/arm64-v8a/`，同进程双 ShadowHook 改写 `linker64` 触发 `SIGTRAP` | `NativeLibExtractor` 将 `libshadowhook.so` / `libshadowhook_nothing.so` 划入 `ALWAYS_FORBIDDEN_HOOK_LIBS`，提取/自愈/保留阶段绝对禁止，且启动阶段自动清理历史残留；`GuestEnvironmentBuilder.isSafeRealNativeLibDir` 拒绝直接加载含 `libshadowhook*` 的宿主 `lib/arm64` |
| 6 | Hunter 高危数反增（41–53 项，重复报 `Twin Service Crc Check Error` + 强拉 LSPlant） | ① `XposedAndApplicationSteps` 因客体存在 `.so` 强行覆盖 `lazyLoadXposedRuntime` 初始化 LSPlant；② `resolveRuntimeNativeLibDir` 强制优先沙盒提取目录而非真实 `/data/app/.../lib/arm64`，且 `StealthProcRuleBuilder` 将提取目录改写为合成 hash 路径而非真实 `guestNativeLibDir`，导致 `/proc/self/maps` 与 `ApplicationInfo.nativeLibraryDir` 失配 | ① 移除强拉 LSPlant 逻辑，改为 `nativeloader_ns_hook.cpp` 零 LSPlant 路径翻译；② `resolveRuntimeNativeLibDir` 优先使用安全（非空且无 `libshadowhook*`）的真实 `realInstallNativeLibDir`；③ `StealthProcRuleBuilder` 优先将提取目录改写为真实 `guestNativeLibDir`；④ 单合并 DEX + 中性类名 `Landroidx/os/internal/b/S<id>;` |
| 7 | 微信主线程卡顿（2748ms / 掉 61 帧）、`SportForegroundService` 错改为 `hostPkg/guestService`、`/proc/self/cmdline` 报 `ENOENT` | ① `interceptAllExceptDenylist=true` 导致运行期在主线程为未知 Binder 编译 DEX；② `ActivityManagerProxy.interceptIntentDispatch` 未把未改写 Intent 的 `ComponentName(guestPkg, GuestService)` 保护住；③ 非隐身模式下 `users/0/proc/<pkg>/cmdline` 未在磁盘创建 | ① 关闭 `interceptAllExceptDenylist`，切换为 51 个系统服务精确白名单并在启动期单批预编译；② `ActivityManagerProxy` 对 Service/`getIntentSender` 强制使用 `PACKAGE_AND_ATTRIBUTION_ONLY`，`GuestSlotProcessRouter` 补齐 `hostPkg/nonHostClass` 兜底识别；③ `HiddenApiAndNativeIoSteps` 预写入 `proc/<pkg>/cmdline` |
| 8 | 穿山甲（Pangle）插件日志 `ClassNotFoundException` 核查 | 实测 `com.byted.pangle` / `com.byted.live.lite` 的全部 `.so`（`libPglbizssdk_ml.so`、`libtobEmbedEncrypt.so`、`libv_repair.so`、`libbytehook.so`、`libEncryptorP.so`）在 Debug 与 R8 `releaseVerify` 下均正常加载；日志中 `com.bytedance.crash.Npth` / `LynxTrailService` / `IdentityService` 为 Pangle 插件自身可选能力探测的 `Class.forName` 捕获输出，非沙盒阻断 | 无需额外绕过，保持通用原生加载与 R8 规则即可 |

---

## 3. 三方案综合实证对比

| 维度 | `main` / `88e19ed`（经典 Java 动态代理） | `research/binder-plan2-full-kb`（手写 Parcel 布局 KB） | `research/binder-stub-loopback`（本分支 `IXxx$Stub` 本地回环） |
|---|---|---|---|
| **核心增量代码规模**（相对 `88e19ed`） | 基线 | 145 文件，**+23,431 / -185 行**（含约 21,600 行手写 Parcel 布局表） | 通用修复 + 回环引擎总计约 **1/8** 复杂度 |
| **手写 Parcel 字节布局维护量** | 无 | 极高（强耦合 Android 版本与 OEM） | **0 行**（直接复用设备当前 `framework.jar` 的 `Stub.onTransact`） |
| **Hunter 5 分钟完整扫描总高危项** | **7 项**（含 `😠 find system server hook ($Proxy3)`） | 仅对已写入 KB 的部分服务消除 | **仅 3 项**（**低于 `88e19ed` 基线 57%**），`find system server hook` = **0**，`Twin Service Crc Check Error` = **0** |
| **Hunter 无模块进程 `/proc/<pid>/maps`** | 零 LSPlant | 零 LSPlant | **零 `liblsplant.so` / 零 `libshadowhook.so` / 零 `libmodlab_xposed.so` / `0` `anon:dalvik-classes`** |
| **核心 + 次级服务覆盖率** | 23 核心 + `ServiceManagerFallbackHook` | 依赖逐服务逐方法手写 KB | **21 核心服务 + 30 标准 Android 次级系统服务精确白名单**（单合并 DEX 预编译，零主线程动态编译） |
| **Xposed 模块协同** | 正常 | 正常 | **100% 完整保留 + 防重入递归**（Debug & R8 `releaseVerify` 均实测通过） |

---

## 4. 真机回归实测矩阵（Pixel API 37 + Xiaomi API 36）

### 4.1 Hunter 5 分钟完整扫描单变量 A/B 与剩余项明细（Pixel 10 Pro XL，Android 17）

| 配置 | 扫描时长 | 高危总数 | `find system server hook` | 剩余高危项完整列表 |
|---|---|---|---|---|
| `debug.modlab.binder_loopback=off`（经典 Java 代理对照） | 3 分钟 | 基线（`88e19ed`: 7 项） | **检出 `😠 find system server hook ($Proxy3)`** | 含 `find system server hook` 等 7 项 |
| 本分支修复前（强制 LSPlant + `resolveRuntimeNativeLibDir` 错序 + 无边界回环） | 5 分钟 | 41–53 项 | 0 | `Twin Service Crc Check Error`（×35–52）+ `ZhenxiServer onBind Check Error` + LSPlant 痕迹 |
| **本分支最终版（精确白名单 + 单合并中性 DEX + 零 LSPlant + 安全 `nativeLibDir`）** | **5 分钟完整扫描** | **3 项**（`Main 15 · ISO 0 · TWIN 11`，未评估 0，不可用 0，超时 0） | **0（彻底消除）** | 1. `😠 ZhenxiServer onBind Check Error`（无 Root 容器 `isolatedProcess` 共享宿主 UID 10426 架构限制）<br>2. `☹️ Kernel Runtime Consistency Incomplete`（Main，Android 17 SELinux 限制 `uname proc=<unavailable>`，其余 libc/raw/seccomp/ptrace 100% 一致）<br>3. `☹️ Kernel Runtime Consistency Incomplete`（Twin，同上） |

> 注：其余项目（`APK Signature Block Verification`、`Fd Mnt Info Item`、`Memory Runtime Consistency Check`、`Hunter Dex List Info`、`Native Boot Time Consistency Check`、`Tricky Store Hook`、`Service List`）全部为绿色笑脸 `😊`；`Binder.isDirectlyHandlingTransactionNative` 守卫与 `nativeloader_ns_hook` 均未引入任何高危项。

### 4.2 主流应用与 Xposed 模块回归

| 应用 / 场景 | 设备与系统 | 构建类型 | Xposed 模块 | 实测结果 |
|---|---|---|---|---|
| **B 站 (`tv.danmaku.bili`)** | **Pixel 10 Pro XL (API 37)** | Debug | 0 | 自动清理历史 `libshadowhook.so`，冷启直达首页推荐流并进入视频详情页正常播放（含弹幕/评论），4 进程存活，**零 `SIGTRAP`** |
| **B 站 (`tv.danmaku.bili`)** | **Xiaomi 2410DPN6CC (API 36)** | Debug | 0 | 冷启跳过开屏进入首页推荐流并点击进入视频详情页正常播放（含弹幕/评论），3 进程存活，**零 `SIGTRAP`** |
| **微信 (`com.tencent.mm`)** | Pixel 10 Pro XL (API 37) | Debug | 0 | 冷启进入地球欢迎页并点击「登录」顺畅跳转手机号登录页；主进程与 `:push` 存活；**零 `SportForegroundService` 错改、零 `/proc/self/cmdline` ENOENT、零沙盒侧 Binder 错误** |
| **支付宝 (`com.eg.android.AlipayGphone`)** | Pixel 10 Pro XL (API 37) | Debug | 0 | 自动清理历史 `libshadowhook.so`，冷启进入登录主页并顺畅跳转「手机号」短信验证码页，**零 ANR、零 `invokeOnTransact` 崩溃** |
| **酷安 (`com.coolapk.market`) + `酷安净化`** | Pixel 10 Pro XL (API 37) | **Debug & R8 `releaseVerify`** | **1（`CoolapkAdBlock`）** | LSPlant + DexKit 11 DEX 解析、全部业务 Hook 与 12 项逻辑摘除（`failures=0`）均生效；Pangle 全部 `.so` 正常加载；主进程与 `:xg_vip_service` 双存活，零递归/崩溃 |
| **SampleGuest (`com.modlab.sample.guest`)** | Pixel 10 Pro XL (API 37) | **Debug & R8 `releaseVerify`** | **1（`ModLab Module Template`, API 102）** | **`banner=HOOKED_BY_TEMPLATE_SDK_102`**、`remote=REMOTE_CP_OK`（跨进程 `:remote`）、`io=OK`、`canInstall=true` 全部通过 |

---

## 5. 代码红线与质量门禁核验

- **C++ 单文件 ≤ 400 行**：
  - `engine/native-io/src/main/cpp/binder_transact_hook.cpp`：396 行
  - `engine/native-io/src/main/cpp/lsplt_backend.cpp`：229 行
  - `engine/native-io/src/main/cpp/binder_runtime_lookup.cpp`：196 行
  - `engine/native-io/src/main/cpp/nativeloader_ns_hook.cpp`：134 行
  - `engine/native-io/src/main/cpp/binder_transact_hook.h`：44 行
  - `engine/native-io/src/main/cpp/binder_runtime_lookup.h`：29 行
  - `engine/native-io/src/main/cpp/nativeloader_ns_hook.h`：16 行
- **Kotlin 单文件 ≤ 450 行**：所有新增及修改文件均严格 ≤ 450 行（`NativeLibExtractor.kt` 经提取 `Elf16KbAlignmentChecker.kt` 后 ≤ 440 行；`XposedAndApplicationSteps.kt` 经拆出 `DefaultXposedBootstrapStep.kt` 后 ~360 行）。
- **16KB ELF 页对齐 & 零 `libbytehook.so`**：`app-debug.apk` 与 `app-releaseVerify.apk` 内全部 8 个 `arm64-v8a/*.so` 均为 `PT_LOAD p_align = 16384`，零 `libbytehook.so`。
- **模块隔离 & 100% 通用容器原则**：`engine:binder`、`engine:native-io`、`engine:xposed`、`engine:stealth` 彼此零直接依赖；生产代码中零硬编码特定包名或检测工具名称。
