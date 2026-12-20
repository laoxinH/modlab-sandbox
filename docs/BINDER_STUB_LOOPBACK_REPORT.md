# Binder 虚拟化架构实证对比报告：`RegisterNatives(transactNative)` + `IXxx$Stub` 本地回环

> **分支**：`research/binder-stub-loopback`  
> **验证日期**：2026-12-20  
> **真机环境**：Pixel 10 Pro XL（Android 17 / API 37，KernelSU）+ Xiaomi 2410DPN6CC（Android 16 / API 36，HyperOS，`framework.jar` 字节码校验）  
> **构建门禁**：`./gradlew spotlessApply verifyAll :app:assembleDebug :app:assembleReleaseVerify`（1,350 tasks 全绿）+ 16KB ELF 页对齐 & 零 `libbytehook.so` 校验通过

---

## 1. 架构原理与设计目标

在经典 Java 动态代理方案（`main`）中，沙盒向 `ServiceManager.sCache`、`sServiceManager` 及各系统 Manager 单例写入 JDK `Proxy`，导致反作弊/风控工具（如 Hunter）通过检查 `ServiceManager.getService(name)` 返回值类型即可直接触发高危项 `find system server hook ($ProxyN)`。

而 `research/binder-plan2-full-kb` 采用在 Native 层手写每个 AIDL 方法的 Parcel 字节偏移知识库（KB）进行覆盖，虽然避开了 JDK 代理，但带来了约 21,600+ 行与 Android 版本及 OEM ROM 强耦合的 Parcel 字节布局维护负担。

**本分支（`research/binder-stub-loopback`）采用「`RegisterNatives(BinderProxy.transactNative)` + 系统 `IXxx$Stub` 本地回环反序列化」架构**：

1. **零 `ServiceManager` JDK 代理**：完全保留原版 `android.os.BinderProxy` 与 `IXxx$Stub$Proxy`，不再篡改 `ServiceManager.sCache`、`sServiceManager`、`ActivityManager.IActivityManagerSingleton`、`ActivityClient.INTERFACE_SINGLETON`、`WindowManagerGlobal.sWindowManagerService` 等系统服务缓存；
2. **无锁 C++ 热路径拦截**：通过 `JNIEnv->RegisterNatives` 替换 `android.os.BinderProxy#transactNative`（严禁使用 LSPlant Hook 框架类），采用原子不可变描述符过滤快照 + `"TSYS"` Parcel 头快速读取 + `thread_local` 重入深度守卫，未命中的高频图形/音频/HAL/应用内 Binder 零锁零 Kotlin 回调直通原函数；
3. **零手写 Parcel KB（跨 Android 15–17 / OEM 自适应）**：使用纯 Kotlin 零依赖 DEX 035 子类生成器（`InMemoryDexClassLoader` + `Unsafe.allocateInstance`）动态派生当前设备 `framework.jar` 自带的 `IXxx$Stub` 子类（自动跳过 `PermissionEnforcer` 构造并覆写 `*_enforcePermission` 为空操作），100% 复用现有 `engine:binder` 的 21 个核心系统服务代理、`GenericPackageRewriteProxy` 与 `TypeBasedArgRewriter`；
4. **完整 Xposed 模块协同与防递归**：`engine:xposed`（LSPlant + `libxposed API 102` + 逻辑摘除）100% 保留给用户模块；无模块进程仍保持 `lazyLoadXposedRuntime` 零 LSPlant 痕迹；回环内部转发真实 `Stub$Proxy` 时同步包裹 `XposedInternalBypass` 与 `BinderTransactHookBridge.runPassthrough`，杜绝用户模块 Hook `Stub$Proxy` 时发生二次触发或无限递归。

---

## 2. 实测过程中发现并根治的 4 个深层系统边界问题

| # | 实测现象 | 根因定位 | 通用修复方案 |
|---|---|---|---|
| 1 | 回环成功返回后调用方读取 `PackageInfo` 为 `null` / EOF | 内核 `transactNative` 返回时 `reply.dataPosition() == 0`，而 `Stub.onTransact` 写完后游标停在末尾 | `BinderLoopbackDispatcher` 在 `onTransact` 与 `writeException` 后统一执行 `reply?.setDataPosition(0)` |
| 2 | 含 `AttributionSource` 参数的服务（如 `IGrammaticalInflectionManager`）在反序列化阶段抛 `SecurityException: AttributionSource should be unparceled during a binder transaction` | Android 15–17 `AttributionSource.<init>(Parcel)` 校验 `Binder.isDirectlyHandlingTransaction()`（原生调 `Binder.isDirectlyHandlingTransactionNative()`） | 在 `binder_runtime_lookup.cpp` 对 `Binder#isDirectlyHandlingTransactionNative()Z` 安装线程局部 `RegisterNatives` 守卫，仅当 `g_loopback_depth > 0 && g_passthrough_depth == 0` 返回 `true` |
| 3 | `IActivityManager.getContentProvider`、`IPackageManager.getPackageInstaller`、`IWindowManager.openSession` 返回的包装代理在跨回环 Parcel 后失效（导致 `ToastPresenter` 报 `Package not in UID`） | `Stub.onTransact` 通过 `reply.writeStrongInterface()` / `writeStrongBinder()` 序列化返回代理的 `asBinder()`，若返回原始远程 `BinderProxy`，客户端 `asInterface()` 会解包回原始未包装对象 | 新增 `LocalInterfaceBinder`，在回环启用时由 `asBinder()` 返回本地 `Binder`，通过 `queryLocalInterface()` 在同进程 Parcel 往返中无损还原包装代理；并清理 `WindowManagerGlobal.sWindowSession` 预缓存 |
| 4 | `releaseVerify` 下酷安广告插件调用 `ITelephonyRegistry.listenWithEventList` 触发 `AbstractMethodError` | 客体第三方 SDK 覆盖了 `VMRuntime.setHiddenApiExemptions`，导致后续按需自动生成的次级 Stub 调用 `Class.getMethods()` 时漏掉 `hiddenapi: BLOCKED` 接口方法 | `StubSubclassFactory` 切换为通过 `HiddenApiBypassAccessor.getDeclaredMethods` 递归遍历接口及其父接口与 `*_enforcePermission` |

---

## 3. 三方案综合实证对比

| 维度 | `main`（经典 Java 动态代理） | `research/binder-plan2-full-kb`（手写 Parcel 布局 KB） | `research/binder-stub-loopback`（本分支 `IXxx$Stub` 本地回环） |
|---|---|---|---|
| **核心增量代码规模**（相对 `88e19ed`） | 基线 | 145 文件，**+23,431 / -185 行**（含约 21,600 行手写 Parcel 布局表） | Phase 0 通用修复 35 文件 +1,823 行；回环引擎 **~30 文件、+2,860 生产行**（总计约 **1/8** 复杂度） |
| **手写 Parcel 字节布局维护量** | 无 | 极高（每个 AIDL 方法/字段随 Android 版本与 OEM 变更） | **0 行**（直接复用设备当前 `framework.jar` 的 `Stub.onTransact`） |
| **Hunter 实测：`find system server hook`** | **触发高危**（同机 `off` 对照 3 分钟内检出 `😠 find system server hook ($Proxy3)`） | 仅对已写入 KB 的单个/部分服务消除 | **彻底消除**：连续运行 10 分钟（249 项）`system server` 搜索 **`0 / 237`**，`Service List` 全绿笑脸 |
| **Hunter 实测：ART / Hook / Proxy / Xposed 回归** | 基线 | 零增量 | **零新增高危项**：`hook`（8/249）、`proxy`（7/249）、`xposed`（4/249）全部笑脸正常；Hunter 进程 `loadedModules=0`（零 LSPlant） |
| **核心 + 次级服务覆盖率** | 23 核心 + `ServiceManagerFallbackHook` | 依赖逐服务逐方法手写 KB | **21/23 核心服务直绑回环 + 全量次级 Java AIDL 自动按需回环**（保留 `ActivityThread$H` 与 `ContentProviderProxy` 边界） |
| **跨 Android 15–17 / OEM 自适应性** | 高（基于 Java 反射接口） | 低（依赖版本特征与字节偏移表） | **极高**（运行时基于本机 `framework.jar` 动态派生 `Stub`） |
| **Xposed 模块协同** | 正常 | 正常 | **100% 兼容 + 防重入递归**（`XposedInternalBypass` 经单测与酷安 `酷安净化` / `SampleGuest` API 102 真机实测验证） |
| **可控回退开关** | — | Room DB v6 + 单服务字段 | **无需 DB 迁移**：默认 `FULL_SYSTEM_SERVICES`，支持 `debug.modlab.binder_loopback=off\|phase1\|stealth\|full` 即时切换，Native Hook 不可用时自动降级 |

---

## 4. Pixel Android 17 真机回归实测矩阵

测试设备：Pixel 10 Pro XL（`58071FDCQ00542`，Android 17 / API 37），默认 `FULL_SYSTEM_SERVICES`（21 核心服务 + `Binder.isDirectlyHandlingTransactionNative` 守卫）。

| 应用 / 场景 | 构建类型 | Xposed 模块 | 核心服务绑定 | 启动 / 运行状态 | 崩溃 / `AttributionSource` 异常 / 回退 |
|---|---|---|---|---|---|
| **Hunter (`com.zhenxi.hunter`) — `full` 模式（10 分钟）** | Debug | 0（懒加载跳过 LSPlant） | 21/21 + 自动兜底 | 4 进程全程存活（249 项），**`system server = 0/237`**，`Service List` 笑脸 | 0 / 0 / 0 |
| **Hunter (`com.zhenxi.hunter`) — `off` 基线对照（3 分钟）** | Debug | 0 | 关闭（经典 Java 代理） | 3 分钟内检出 **`😠 find system server hook ($Proxy3)`** | 0 / — / — |
| **酷安 (`com.coolapk.market`) + `酷安净化`** | **Debug & R8 `releaseVerify`** | **1（`io.github.yylsping.coolapkpurifier`）** | 21/21 | 主 Feed 完整渲染、净化吐司正常弹出、25s 后台与推送进程双存活 | **0 / 0 / 0** |
| **ModLab Sample Guest (`com.modlab.sample.guest`)** | Debug | **1（`ModLab Module Template`, API 102）** | 21/21 | `banner=HOOKED_BY_TEMPLATE_SDK_102`、`remote=REMOTE_CP_OK`、`io=OK`、`canInstall=true` | 0 / 0 / 0 |
| **微信 (`com.tencent.mm`)** | Debug | 0 | 21/21 | 冷启直达登录主页（`StubLaneActivityP0L3: +5s588ms`） | 0 / 0 / 0 |
| **QQ (`com.tencent.mobileqq`)** | Debug | 0 | 21/21 | 冷启直达登录主页（`StubLaneActivityP0L3: +213ms`） | 0 / 0 / 0 |
| **网易云音乐 (`com.netease.cloudmusic`)** | Debug | 0 | 21/21 | 冷启直达推荐主页与播放条（`StubLaneActivityP0L1: +4s658ms`） | 0 / 0 / 0 |
| **明日方舟 (`com.hypergryph.arknights`)** | Debug | 0 | 21/21 | 横屏闪屏与资源初始化正常（`StubLaneLandscapeActivityP0L3: +871ms`） | 0 / 0 / 0 |
| **迅雷 (`com.xunlei.downloadprovider`)** | Debug | 0 | 21/21 | 冷启直达 `MainTabActivity` 主下载页（`+1s414ms` / `+381ms`） | 0 / 0 / 0 |
| **京东 (`com.jingdong.app.mall`) + 隐身** | Debug | 0 | 21/21 | 进入 `MainFrameActivity`（`+8s918ms`），Aura 插件 `DexClassLoader` 路径翻译成功；无崩溃（应用自身风控随后关闭窗口） | 0 / 0 / 0 |

---

## 5. 代码红线与质量门禁核验

- **C++ 单文件 ≤ 400 行**：
  - `engine/native-io/src/main/cpp/binder_transact_hook.cpp`：395 行
  - `engine/native-io/src/main/cpp/binder_runtime_lookup.cpp`：189 行
  - `engine/native-io/src/main/cpp/binder_transact_hook.h`：44 行
  - `engine/native-io/src/main/cpp/binder_runtime_lookup.h`：29 行
- **Kotlin 单文件 ≤ 450 行**：
  - `DexBytecodeWriter.kt`（374 行）、`BinderLoopbackDispatcher.kt`（337 行）、`DexMethodCodeEmitter.kt`（287 行）、`StubSubclassFactory.kt`（230 行）、`DexConstantPool.kt`（170 行）、`BinderLoopbackInstaller.kt`（133 行）、`BinderLoopbackBootstrapper.kt`（120 行）、`BinderLoopbackTargetBinder.kt`（120 行）、`BinderLoopbackContracts.kt`（72 行）、`LocalInterfaceBinder.kt`（51 行）、`XposedInternalBypass.kt`（41 行）
- **16KB ELF 页对齐 & 零 `libbytehook.so`**：`app-debug.apk` 与 `app-releaseVerify.apk` 内全部 8 个 `arm64-v8a/*.so` 均为 `compress=0`、`PT_LOAD p_align = 16384`，无 `libbytehook.so`。
- **模块隔离**：`engine:binder`、`engine:native-io`、`engine:xposed`、`engine:stealth` 彼此零直接依赖，统一由 `engine:sandbox` 装配。
- **100% 通用容器原则**：生产代码中零硬编码特定包名或检测工具名称。
