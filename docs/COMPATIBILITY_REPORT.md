# ModLab Sandbox Android 17 真机兼容性与量化验证报告

## 1. 测试环境与工程基线

| 项目                           | 实测配置（Phase 6C / `v0.7.1-beta2` 最新基线）                                                                                                                                                                      |
| :----------------------------- | :-------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| **真机型号**             | Google Pixel 10 Pro XL（`mustang`）                                                                                                                                                                                 |
| **操作系统**             | Android 17 / API 37（`CP3A.261005.005`）                                                                                                                                                                            |
| **CPU ABI / 内核页大小** | `arm64-v8a`（ARM64 PAC `pac_enabled_keys=0x0f`） / `4096 bytes`（宿主 APK 全部 **8/8 `.so` 100% 16KB `0x4000` 对齐，0 个 `libbytehook.so`**）                                                       |
| **Native IO 引擎**       | `PltHookBackend`（默认静态 **`LSPLT`**，33 POSIX 符号含 `close`；`ProcMapsProtector` 精确恢复段权限；`DlopenPltMonitor` 仅监听 `libnativeloader.so` + 客体库 + ARM64 `xpaclri` 去 PAC）           |
| **Xposed 引擎**          | `lsplant-standalone:6.4-afa9007` + `ShadowHook` + `.gnu_debugdata` MiniDebugInfo + `libxposed API 102` + `libxposed-service` (`IXposedService` API 102) 桥接与 `RemotePreferences` 跨进程同步           |
| **反检测扩展层**         | `:engine:stealth`（纯 Kotlin 零 `.so`，DataStore 总开关默认关闭 + 5 子开关）+ `proc_virtualizer` 双保险虚拟 `memfd`                                                                                           |
| **Binder 代理层**        | 23 个核心 SystemService Proxy（含通知 `PendingIntent` `Intent[]` / 图标位图化、跨槽 Provider `call()`、广播权限剥离与 `getSentFromPackage` 保真、`GET_META_DATA` 语义保真）+ `ServiceManagerFallbackHook` |
| **质量门禁**             | `./gradlew spotlessApply verifyAll` + `:app:assembleReleaseVerify`（R8 混淆与资源压缩）+ `scripts/verify_16kb_and_smoke.ps1` 零 `[4KB WARN]`、零 `libbytehook.so`                                           |

---

## 2. 分级真机实测结果总览

| 梯队               | 目标应用（包名）                                                                    | 版本                               | 实测结论                                  | 核心验证点与观测记录                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                               |
| :----------------- | :---------------------------------------------------------------------------------- | :--------------------------------- | :---------------------------------------- | :----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| **自检基线** | `com.modlab.sample.guest` + `com.modlab.sample.xposed`                          | Debug                              | **PASS**                            | `:p0` 冷启动正常、POSIX IO 隔离通过；LSPlant + `libxposed 102` 真机成功将 `GuestProbe.getStatusBanner()` 改写为 `HOOKED_BY_MODLAB_LSPLANT_102`                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                             |
| **Tier 1**   | KeyAttestation (`io.github.vvb2060.keyattestation`)                               | `1.8.3`                          | **PASS**                            | 完整渲染证书链校验页；验证了跨 IPC 传递 `theme`/`flags`/`uid`/`metaData` 后 AppCompat 主题与资源正常                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                       |
| **Tier 1**   | ZArchiver Pro (`ru.zdevs.zarchiver.pro`)                                          | `1.0.10`                         | **PASS**                            | 自带 Native `.so` 加载正常，目录浏览、文件操作及 `UriGrantsManagerProxy` / 虚拟组件状态查询通过                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                |
| **Tier 2**   | Clash Meta (`com.github.metacubex.clash.meta`)                                    | —                                 | **PASS**                            | Go Native `.so`、Service 及 `ShortcutManagerProxy` 均稳定运行无异常                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                            |
| **Tier 2**   | 酷安 (`com.coolapk.market`)                                                       | `16.5.0`                         | **预期熔断（二期反检测基线）**      | 网易易盾加固壳 `libnesec.so` 启动 70ms 后主动调用 `_exit(28)` 静默退出；`CrashLoopCircuitBreaker` 在 1.4 秒内单次触发 `ENG_PROC_CRASH_LOOP`，干净关闭 `StubActivity`、释放槽位并弹出错误提示，彻底消除无限黑屏死循环                                                                                                                                                                                                                                                                                                                                                                                                                                     |
| **Tier 3**   | Applist Detector / Native Test++ (`icu.nullptr.applistdetector` / `nativetest`) | —                                 | **PASS（白盒基线）**                | 稳定运行不闪退，完成白盒检测基线记录（`/proc/self/maps` 可见 `libbytehook.so`/`libshadowhook.so`，作为二期 `LspltBackend` 切换基准）                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                       |
| **Tier 4**   | Telegram (`org.telegram.messenger`)                                               | `13.4.6`                         | **PASS**                            | 多 Split APK 完整导入、无黑屏/闪退；`ManifestIntentFilterParser` 正确解析 `<activity-alias>`，`:pN` 稳定进入 `org.telegram.ui.LaunchActivity`（`"Your phone number"` 登录页）                                                                                                                                                                                                                                                                                                                                                                                                                                                                            |
| **Tier 4**   | 哔哩哔哩 (`tv.danmaku.bili`)                                                      | `9.3.0`                          | **PASS（深度场景全通）**            | 1. 首页信息流（`MainActivityV2`）与视频详情页（`StoryVideoActivity` / `UnitedBizDetailsActivity`）稳定流畅；2. **视频与音频播放**：硬件 HEVC 解码 + `AudioFlinger` 活跃音轨（44.1/48kHz，`Underruns=0`，累计播音 >90s）；3. **透明登录弹窗与输入法**：`TranslucentVertexActivity` 自动命中 `StubTranslucentActivity$P0` 保持透明背景，点击手机号框 `mInputShown=true` 瞬时拉起 Gboard 数字键盘，零 5 秒 ANR、零 `IClipboard`/`InputMethod` 拒绝；4. **外部缓存 IO 隔离**：`CreateDirectoryException` 降至 0，沙盒 `external/Android/data/tv.danmaku.bili/cache/` 实时生成 `ImagePipeLine/`、`default/`、`okretro/` |
| **Tier 4**   | 微信 (`com.tencent.mm`)                                                           | 6 Split APKs                       | **PASS**                            | 6 Split APK 完整导入，`:p0` / `:p1` / `:p2` 三进程槽位同步冷启零崩溃；跨虚拟 Activity 类自动剥离外层 `FLAG_ACTIVITY_SINGLE_TOP` 消除 AMS `START_DELIVERED_TO_TOP` 死循环，稳定渲染 `手机号登录` 页面                                                                                                                                                                                                                                                                                                                                                                                                                                                   |
| **Tier 4**   | QQ (`com.tencent.mobileqq`)                                                       | —                                 | **PASS**                            | 首次导入即直达 `:p0` 完整渲染登录页（`手机号登录` / `账密登录` / `注册账号`），零 Java/Native 崩溃                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                         |
| **Tier 3**   | AlipayHK (`hk.alipay.wallet`)                                                     | —                                 | **PASS**                            | `:p0` 冷启零崩溃，正常加载资源并渲染 `AlipayHK · 點指支付 咁簡單` 主欢迎页                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                    |
| **加固边界** | 网易云音乐 (`com.netease.cloudmusic`)                                             | —                                 | **预期边界（加固壳）**              | 网易易盾壳 `com.netease.nis.wrapper.MyApplication.onCreate` 发生递归 `StackOverflowError`（与酷安 `libnesec.so` 同属）                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                       |
| **加固边界** | MT 管理器 (`bin.mt.plus.canary`)                                                  | Canary                             | **预期边界（原生 DEX 混淆壳）**     | 已补齐 AOSP API 29+ `AppComponentFactory.instantiateClassLoader`，其自定义原生壳 `l.ᩳܺ` / `l.ۙۖ.<clinit>()` 在校验环境后拒绝注册 JNI（`UnsatisfiedLinkError`）                                                                                                                                                                                                                                                                                                                                                                                                                                                                                         |
| **加固边界** | 迅雷 (`com.xunlei.downloadprovider`)                                              | `25.1.50.136` (`targetSdk=30`) | **部分就绪（SecNeo 壳内状态缺口）** | 经 Phase 6C 修复后已彻底消除 `BadParcelableException`、`.so` 可写告警、`Duplicate finish request` 与 Android 14+ `RECEIVER_EXPORTED` `SecurityException`；`libDexHelper.so`（SecNeo/Bangcle 壳）与 `BrothersApplication` 均可运行，但在 `LaunchActivity2 → MainTabActivity` 时仍因壳内私有 `XPanSpf` 初始化依赖（`q40.a.getUserId()` 为 `null`）退出                                                                                                                                                                                                                                                                                        |

---

## 3. Phase 1 攻克的通用底层问题清单

| 编号 | 真机暴露问题                                                                                          | 根因定位                                                                                                                                                                                 | 通用架构级解决方案                                                                                                                                                                                                     |
| :--- | :---------------------------------------------------------------------------------------------------- | :--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- | :--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| 1    | 诊断页 `extractNativeLibs=false` 误报 4KB 未对齐                                                    | `nativeLibraryDir` 为空导致探针误回退内核页大小                                                                                                                                        | `NativeLibExtractor.inspectApkArchiveAlignment` 直接流式校验 APK 内 ELF64 `PT_LOAD` 对齐                                                                                                                           |
| 2    | 冷启动诊断页误报红色 `DEGRADED`                                                                     | 0 槽位待机时客体指标尚未上报                                                                                                                                                             | `feature:diagnostics` 升级三态模型（`HEALTHY` / `STANDBY` / `DEGRADED`）                                                                                                                                       |
| 3    | AppCompat 客体闪退 / `VivoPush` 报 `No data directory`                                            | IPC 未透传 `theme`/`flags`/`uid` 且缺少 `credentialProtectedDataDir`                                                                                                             | 完整透传组件元数据并在 `SandboxVirtualPackageDelegate` 补齐 `credentialProtectedDataDir`                                                                                                                           |
| 4    | Bilibili `IAppWidgetService` / `IAlarmManager` / `IClipboard` 跨包 `SecurityException`        | 缺少对应 Proxy 且预缓存 `ServiceManager.sCache` 未清扫                                                                                                                                 | 新增 `AppWidgetManagerProxy`、`AlarmManagerProxy`，并以 `ServiceManagerFallbackHook` + `sCache` 清扫 + `GenericPackageRewriteProxy` 兜底全部次级 Java AIDL 服务                                              |
| 5    | 大厂客体自带 `libshadowhook.so`/`libbytehook.so` 触发 `SIGTRAP`                                 | 同进程双份 Hook 库重复修改 `linker64`                                                                                                                                                  | `NativeLibExtractor` 在解压与 `hydrate` 时隔离清理冲突 Hook 库                                                                                                                                                     |
| 6    | 加固壳（如易盾 `libnesec.so`）秒退导致 AMS 无限黑屏死循环                                           | AMS 持续重启 `StubActivity$PN`                                                                                                                                                         | 落地持久化 `CrashLoopCircuitBreaker`（10s/3次），先 `finishAndRemoveTask()` 再释放槽位并提示                                                                                                                       |
| 7    | 登录弹窗黑屏、5 秒主线程 ANR、输入法被拒                                                              | 透明弹窗走不透明 Stub；`Autofill` oneway 失败致 `SyncResultReceiver` 死等 5s；`EditorInfo.packageName` 为客体包名                                                                  | 新增 `StubTranslucentActivity$P0..P15`、`AutofillManagerProxy`（立即完成 `IResultReceiver`）、`InputMethodManagerProxy`（按类型改写 `EditorInfo` 并刷新 `IInputMethodManagerGlobalInvoker.sServiceCache`） |
| 8    | 视频无法播放（`VideoDownloadClientV2` 超时、`AudioTrack` 未初始化、`IntentRedirect Hardening`） | `StubService` 空壳；嵌套 `Intent` extra 触碰 Android 17 拦截；`ContextImpl.mOpPackageName`/`mAttributionSource` 为客体包名被 `IAudioFlinger`/`AudioService` 拒收             | 落地 `VirtualActiveServices`（唯一 Service `action` 隔离）、扁平 `AndroidIntentCarrierBridge`、`GuestContextIdentityPatcher`（含 `ActivityLifecycleCallbacks.onActivityPreCreated`）                         |
| 9    | Android 17 上 `DiskStorageCache` 外部缓存 `mkdirs()` 失败                                         | `libjavacore.so` 导入 `stat64`/`lstat64`/`statvfs`/`mkdir`，且 Android 17 `linker64` 将 `do_dlopen` 签名由 `Pv` 改为 `PKv` 导致 ByteHook 1.1.2 `dl_monitor` 静默失效 | 扩展 32 个 POSIX IO 钩子并内置页大小自适应的 `elf_got_fallback`（`dl_iterate_phdr`），同时预建外部 `files`/`cache`/`obb` 目录                                                                                |
| 10   | 客体 `ServiceLoader` 误命中宿主 `PathClassLoader`                                                 | 主线程 `contextClassLoader` 未切换为客体 `ClassLoader`                                                                                                                               | 在 `GuestProcessBootstrapper` Step 4 完成后立即切换 `Thread.currentThread().contextClassLoader`                                                                                                                    |

---

## 4. Phase 2B 量化验证报告（`LSPLT` 默认后端 & `engine:stealth` 前后对比）

### 4.1 默认 `LSPLT` 后端回归与真实 `/proc/<pid>/maps` 零痕迹抽检

| 目标应用 / 场景                                                   | 配置                                                    | 结果                             | 关键观测证据                                                                                                                                                                                                                                                           |
| :---------------------------------------------------------------- | :------------------------------------------------------ | :------------------------------- | :--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| **`guest-demo` (user 0, 0 模块)**                         | Stealth OFF & ON (`LSPLT`)                            | **PASS**                   | `banner=UNHOOKED_GUEST_OK`，IO 隔离通过；Stealth ON 时 `/proc/5396/comm=ab.sample.guest`；诊断页显示 `HEALTHY (4/4)`、`Native IO (LSPLT)`、`LSPlant/Xposed: 按需跳过 (零痕迹)`                                                                               |
| **`:p0` `/proc/5396/maps` 抽检**                        | 0 活跃 Xposed 模块（`3,344` 行）                      | **PASS（零 Hook 库痕迹）** | `libbytehook.so=0`、`liblsplant.so=0`、`libshadowhook.so=0`、`libxdl.so=0`、`libmodlab_xposed.so=0`                                                                                                                                                          |
| **`guest-demo` 分身 (user 1, 挂 `xposed-demo-module`)** | 默认 `LSPLT` + LSPlant 102                            | **PASS**                   | `ModLabXposed: LSPlant initialized successfully`，UI 显示 `HOOKED_BY_MODLAB_LSPLANT_102`                                                                                                                                                                           |
| **`Bilibili` (`tv.danmaku.bili` v9.3.0)**               | Stealth OFF & ON（含 `spoofProcessAndCodePath=true`） | **PASS**                   | `DlopenPltMonitor` 收敛至 `1 slot / 4 scoped libs`（排除 `libhwui.so`）+ `xpaclri` 去 PAC；Stealth OFF（>55s）与 ON（>40s，`comm=tv.danmaku.bili`）下无障碍 dump 与视频播放全程 0 崩溃、0 `AssetManager`/`DexPathList`/`CreateDirectoryException` 异常 |

### 4.2 白盒检测前后对比（`Applist Detector` / `Native Test++` / 酷安）

| 目标应用                                        | 检测维度                                                                              | Stealth OFF（BEFORE）                                                      | Stealth ON（AFTER，全 5 子开关 ON）                                                                                                             |
| :---------------------------------------------- | :------------------------------------------------------------------------------------ | :------------------------------------------------------------------------- | :---------------------------------------------------------------------------------------------------------------------------------------------- |
| **Applist Detector v2.4**                 | Abnormal Env / PM / Conventional / Sundry / Intent / Libc / Syscall / Xposed / Magisk | 9/9 `Not found`                                                          | 9/9 `Not found`                                                                                                                               |
| **Applist Detector v2.4**                 | `/proc/<pid>/comm`                                                                  | `dlab.sandbox:p0`                                                        | `applistdetector`（PID `22325`）                                                                                                            |
| **Native Test++ (Mean Minotaur)**         | `NativeActivity` 启动与 `AdSplash`                                                | 已通过 AOSP `GET_META_DATA` 语义保真修复，与宿主机一致进入原生校验       | 同左，`/proc/2094/comm=lptr.nativetest`                                                                                                       |
| **Native Test++ (Mean Minotaur)**         | `CompareTextSection` 代码段 CRC（`libnullptr`/`libart`/`libc`）               | **3/3 完全一致**（`0xefe54441` / `0xc95f0a81` / `0xbf8e6a17`） | **3/3 完全一致**（证明静态 LSPLT + 懒加载 Xposed 零 Inline Hook 污染）                                                                    |
| **Native Test++ (Mean Minotaur)**         | `AntiDebug()` `/proc/self/maps`                                                   | `failed to verify` → 自触发 `SIGSEGV`                                 | 同左（`libnullptr.so` 仅 1 个 PLT 槽位，经裸 ARM64 `svc #0` 读取 maps）                                                                     |
| **酷安 (`com.coolapk.market` v16.5.0)** | 网易易盾 `libnesec.so`                                                              | 70ms `_exit(28)`，熔断器拦截                                             | `comm=.coolapk.market`，增量修补全部 6 个 PLT 槽位，仍于 35–72ms 经裸 `svc #0` 路径 `_exit(28)`，熔断器 `ENG_PROC_CRASH_LOOP` 干净退出 |

> **架构决策结论**：实测已客观界定纯用户态 PLT Hook 对裸 ARM64 `svc #0` 系统调用的理论边界。现阶段优先保障主容器稳定性与长期可维护性，**不引入高风险的 `seccomp-bpf + SIGSYS`**。

---

## 5. Phase 3（3A / 3B / 3C）R8 混淆包与体验闭环真机验收（`v0.4.0-phase3`）

- **验收产物**：`app-releaseVerify.apk`（**5.20 MB / 5,453,020 B**，较 Phase 2B 74.8 MB 瘦身 **-93.0%**，单 DEX，**8/8 `.so` 16KB `0x4000` 对齐**，**0 `libbytehook.so`**）；全量 `verifyAll`（1,310 tasks）全绿。
- **R8 混淆全回归**：
  - `guest-demo` 克隆 + `xposed-demo-module`：`HOOKED_BY_MODLAB_LSPLANT_102`（`+534ms`），验证 R8 完整保留 `HookSlot.onNativeCallback` 与 `libxposed API 102`；模块页「查看日志」直达诊断页「模块日志」并实时展示模块日志。
  - 多进程与冷启动跨槽 `ContentProvider`：首次冷启动 **643ms** 即返回 `REMOTE_CP_OK pid=5217 mainPid=5196 proc=com.modlab.sample.guest:remote`（根治 Android 12–17 `getContentProvider` 20s 超时与 `handleBindApplication` 1ms 竞态）；强停/划卡同步释放全部子槽。
- **Bilibili 两段式预热与 5 轮连测**：
  - 连续 5 轮「预热冷启动 → 进入 `MainActivityV2` → 后台划掉卡片 → 立即重启」**5/5 全部通过**（`GuestLaunchSplashActivity` 全程覆盖 ~7.5s 后台预热，零长时间黑屏；每轮划卡后残留客体进程数均为 **0**；热启动快通 **< 600ms** 跳过预热直切首页）。
- **5 项 UX 与模块页验证**：
  - 离线真图标水合 + 设置页角标开关与 `右下角`/`左下角` 切换即时生效；
  - 独立系统后台卡片（`dumpsys activity recents` 确认宿主 / `ModLab Guest Demo` / `哔哩哔哩` 独立任务与带角标 `TaskDescription` 图标），划卡零误杀其他运行中应用；
  - 应用页、模块页与作用域弹窗实时搜索（`ModLabSearchBar`）及模块页真实图标（宿主 + 本地 APK）全部验证通过；
  - 桌面快捷方式（`ShortcutManagerCompat` + `SandboxShortcutLaunchActivity`）冷启直达目标应用且后台卡片零残留。

---

## 6. Phase 4 / 5 / 6A：`libxposed-service` 生态、跨槽通信与日常体验真机验收

### 6.1 Phase 4 & Phase 5（`v0.5.0-phase5`）

- **Bilibili 评论区与现代权限修复**：补齐 `DETECT_SCREEN_CAPTURE` / `DETECT_SCREEN_RECORDING` 并在 `ActivityTaskManagerProxy` / `WindowManagerProxy` 增加 `SecurityException` 降级，彻底消除 `CommentV3FragmentImpl` 进入评论区闪退；修复 Android 17 `ContentProvider.validateIncomingAuthority` 报错，跨进程共享偏好与评论区多页滑动稳定零崩溃。
- **现代 `libxposed 102` 模块与 `IXposedService` 自动激活**：
  - 模块 `PathClassLoader` 补齐三参 `librarySearchPath`（含原生 `.so` 路径与 APK 内 `arm64-v8a`）；`XposedServiceHandshakeInjector` 自动向沙盒内模块的 `XposedProvider` 注入 `IXposedService` API 102 Binder，实测模块管理页即时识别 `ModLab Sandbox · API 102 · Remote Preferences 可用`；
  - 对齐 AOSP Step 6 生命周期（`attach` → `bindApplicationState` → `installGuestProviders` → `StaticReceiverRegistrar` → `onPackageReady` → `callApplicationOnCreate`），`ActivityThread.currentApplication()` 与静态 `<receiver>` 跨槽 1ms 直达全通；
  - 完成广播自定义权限剥离、`getSentFromPackage()` 保真、`WindowManagerProxy` `sWindowSession` 清理、多进程 `WebView.setDataDirectorySuffix`、`ModuleRemotePreferences` inode + 纳秒级 mtime 重载、`PackageManagerProxy` `getPackageUid` 与 `firstInstallTime`/`lastUpdateTime` 补全；
  - 升级三层全宽模块卡片（`ModuleListItem`）与应用列表默认隐藏已入盒模块（顶栏菜单可切换）。

### 6.2 Phase 6A（`v0.6.0-phase6a`）

- **构建产物与门禁**：`./gradlew spotlessApply verifyAll`（938 tasks 全绿）+ `:app:assembleReleaseVerify`（**5.37 MB / 5,633,616 B**，R8 混淆与资源压缩全通，**8/8 `.so` 16KB `0x4000` 对齐**，**0 `libbytehook.so`**）。
- **应用存储空间管理（实机通过）**：新增 `SandboxAppStorageManager` 与应用页「存储与清理」M3 Expressive 弹窗。在 Pixel 10 Pro XL 实测 B 站主实例统计占用 `1041.87 MB`（私有与外部数据 `893.88 MB` / 可清理缓存 `147.99 MB` / 外部隔离目录 `55.60 MB`），一键「清理缓存」后缓存归零（释放 **147.99 MB**）、私有数据 `893.88 MB` 完好保留，且重启动 B 站至 `:p3` 零崩溃；同时支持二次确认「清除数据」（先强停再清空并重建基础目录）。
- **通知点击直达与跨容器系统选择器加固**：`ActivityManagerProxy` 补齐 `getIntentSender*` `Intent[]` 改写至 `StubActivity$PN`；`NotificationManagerProxy` + `NotificationSanitizer` + `GuestNotificationIconConverter` 将客体通知图标位图化并做策略异常安全降级；`GuestSlotProcessRouter` 显式放行 `ACTION_GET_CONTENT` / `ACTION_OPEN_DOCUMENT` / `ACTION_PICK` / `PICK_IMAGES` / 外部 `http`/`https` 链接（全部补齐 JVM 单元测试）。
- **黄金示范模块闭环（实机通过）**：升级 `samples:xposed-demo-module` v1.1.0（新增 `DemoXposedProvider` 与 `DemoSettingsActivity`），在「模块」页手动本地导入 `xposed-demo-module-v1.1.apk` 后自动部署入盒并展示「沙盒内」+「管理页」；点击「管理页」在 `:p0` 沙盒内即时收到 `IXposedService`（`ModLab Sandbox (API 102) · 已激活`），开启「启用自定义 Banner 文案」写入 `RemotePreferences` 后启动 `guest-demo`，页面与 logcat 同步确认 `Hook Status Banner = HOOKED_WITH_REMOTE_PREFS_102`、`FilesDir IO Probe = OK`、`Remote Provider Probe = REMOTE_CP_OK`。
- **UI 细节打磨（实机通过）**：统一 `ModLabSearchBar` 占位符单行省略截断，并将诊断页「模块日志」搜索栏替换为 `ModLabSearchBar`（`搜索日志 / Tag / 包名`），实机确认单行齐平、无换行撑高。

### 6.3 Phase 6B（`v0.7.0-beta1`）

- **构建产物与门禁**：`./gradlew spotlessApply verifyAll --no-daemon`（938 tasks 全绿）+ `./gradlew :app:assembleReleaseVerify --no-daemon`（`versionName = 0.7.0-beta1` / `versionCode = 7`，**5.37 MB**，R8 混淆与资源压缩全通，**8/8 `.so` 16KB `0x4000` 对齐**，**0 `libbytehook.so`**）；同步落地 `.github/workflows/ci.yml`（含便携式 Python ELF64 16KB + 零 `libbytehook.so` 断言）与可选 `MODLAB_SIGNING_*` Release 签名模板。
- **主流应用矩阵拓展（Android 17 / `releaseVerify` 实机验收）**：
  - **微信 (`com.tencent.mm`)**：实测发现共享 `StubActivity$PN` 时跨不同虚拟 Activity 类保留 `FLAG_ACTIVITY_SINGLE_TOP` 会触发 AMS `START_DELIVERED_TO_TOP` 循环；落地通用跨类 `FLAG_ACTIVITY_SINGLE_TOP` 自动剥离后，微信 6 Split APKs + 三进程槽位（`:p0`/`:p1`/`:p2`）零崩溃直达 `手机号登录` 页。
  - **QQ (`com.tencent.mobileqq`)** 与 **AlipayHK (`hk.alipay.wallet`)**：均一次通过冷启动与首屏渲染，零 Java/Native 崩溃。
  - **加固壳客观边界**：网易云音乐（易盾 `com.netease.nis.wrapper.MyApplication`）与 MT 管理器（原生混淆壳 `l.ᩳܺ` / `l.ۙۖ.<clinit>()`）（同时顺手补齐了标准 AOSP API 29+ `AppComponentFactory.instantiateClassLoader` 与重装覆盖 APK 自动停槽防护）。
- **高频跨容器场景实机闭环（`samples:guest-demo` v1.1 + Android 17 系统交互）**：
  - **沙盒通知弹出与点击直达**：`NotificationSanitizer` + `GuestNotificationIconConverter` 成功将客体矢量小图标位图化（`Icon(typ=BITMAP size=59x59)`）无异常展示在系统通知栏；新增 `NewIntentTransactionUnwrapper` 解包 `ClientTransaction` 中的 `NewIntentItem` 后，点击系统通知栏卡片直接唤起客体并完整透传 extras，页面与 logcat 实证 **`NOTIFICATION_CLICKED_OK (from_notification=true)`**。
  - **系统文件选择器（SAF）**：触发 `ACTION_OPEN_DOCUMENT` 拉起 Android 17 系统 Files 选择器并成功回传可读 `content://` URI（`PICKER_OK uri=content://com.android.providers.downloads.documents/document/msf%3A920 bytes=33434108`）。
  - **外部浏览器跳转**：触发 `ACTION_VIEW https://example.com` 成功放行至宿主机 Chrome（`BROWSER_LAUNCHED_OK`）。
- **诊断报告 SAF 导出与 SDK 开发者体验**：
  - 诊断页新增「保存 JSON 文件 (SAF)」并支持附带当前过滤后的 Xposed 模块日志，实机成功写入 `/sdcard/Download/modlab-diagnostics-*.json`（`4,134 B`）；
  - `sdk:hook-dsl` 新增零依赖 `RemotePreferencesDsl` 并于 `samples/xposed-demo-module` 复用，同步沉淀根目录 `README.md` 与 `docs/MODULE_DEV_GUIDE.md`。

### 6.4 Phase 6C（`v0.7.1-beta2` 稳定性与 Android 17+ 前瞻加固）

- **构建产物与门禁**：`./gradlew spotlessApply verifyAll --no-daemon`（938 tasks 全绿）+ `./gradlew :app:assembleReleaseVerify --no-daemon`（`versionName = 0.7.1-beta2` / `versionCode = 8`，**8/8 `.so` 16KB `0x4000` 对齐**，**0 `libbytehook.so`**）。
- **广播与 Intent 客体 `ClassLoader` 全链路绑定**：
  - `VirtualBroadcastReceiverSupport.VirtualBroadcastReceiverWrapper.onReceive` 在读取/剥离内部 extra 之前优先绑定客体 `ClassLoader`（严格排除宿主/系统 `ClassLoader`），并保持 `mPendingResult` / `goAsync()` 完整透传；
  - 同步在 `ActivityThreadHandlerProxy`、`NewIntentTransactionUnwrapper`、`DefaultBinderProxyBootstrapStep`、`GuestSlotRuntimeCoordinator` 与 `VirtualActiveServices`（覆盖 `onStartCommand`/`onBind`/`onRebind`/`onUnbind`）全链路绑定客体 `extrasClassLoader`，根治自定义 `Serializable`/`Parcelable` extra 触发的 `BadParcelableException`。
- **客体 `.so` 只读权限加固（Android 17–18+ 前瞻红线）**：
  - `NativeLibExtractor` 解压与覆写 `.so` 时先 `setWritable(true)` 写盘后立即加固为只读可执行（`r-x` / `!canWrite()`），并在 `SandboxPackageInstaller.hydrateInstalledPackage`、`defaultHardLinkOrCopy` 与 `ModuleRuntimeAssetPreparer` 命中缓存时自动补齐历史可写 `.so` 只读权限；实机回归微信、QQ、B 站与迅雷 `Attempt to load writable file` 告警全部降至 **0**。
- **跨进程进程名、AOSP `mInitialApplication` 替换与 Android 14+ 广播导出标志兜底**：
  - `ActivityManagerProxy.getRunningAppProcesses()` 对当前进程 `RunningAppProcessInfo` 改写 `processName = guestProcessName` 与 `pkgList = [guestPackageName]`；
  - `DefaultGuestApplicationLauncher` 对齐 AOSP `handleBindApplication`，在 `installGuestProviders()` 后读取最新 `ActivityThread.mInitialApplication` 并向其派发 `onCreate()`；
  - `BroadcastPermissionSanitizer.ensureReceiverExportFlag()` 按参数类型自动为 `targetSdk <= 33` 客体缺失导出标志的 `registerReceiver*` 调用补齐 `Context.RECEIVER_EXPORTED`，消除宿主 `targetSdk = 35` 下的 `SecurityException`；
  - `GuestLaunchSplashActivity` 引入 `AtomicBoolean` 驱动的 `IdempotentFinishGuard`，实机回归 `Duplicate finish request` 告警降至 **0**。
- **微信 `JavaBinder` 异常取证结论**：
  - 实机捕获完整堆栈为 `za6.e0: lateinit property udrCallback has not been initialized`（`hk5.l.onCallBackFailAsync ← com.tencent.mm.udr.y0.invoke ← com.tencent.mm.ipcinvoker.d0.c ← jp0.e.onTransact`，Client PID `:p0` → Server PID `:p1`），证实该异常为微信自身跨进程 `IPCInvoker` 在未登录态 UDR 检查失败回调中的内部未初始化字段异常，并非容器 Binder/Service 代理缺陷（也侧面印证 `:p0 ↔ :p1` 跨进程 Binder 通道正常）。
- **四应用 Android 17 真机最终回归**：微信（`:p0`/`:p1` 渲染 Earth 欢迎页）、QQ（`:p0` 登录页）、B 站（`:p0`/`:p1`/`:p2` 首页）均为 `writableWarnings = 0`、`duplicateFinish = 0`、`fatalLines = 0`。

### 6.5 Phase 7A（`v0.8.0-phase7a` 按应用隐身策略、实时进程槽管理与通用壳生命周期对齐）

- **构建产物与门禁**：`./gradlew spotlessApply verifyAll --no-daemon`（938 tasks 全绿）+ `./gradlew :app:assembleReleaseVerify --no-daemon`（`versionName = 0.8.0-phase7a` / `versionCode = 9`，**5.44 MB**，**8/8 `.so` 16KB `0x4000` 对齐**，**0 `libbytehook.so`**）。
- **Room `MIGRATION_4_5` 无损升级（实机通过）**：覆盖安装到已含 18 个沙盒应用与分身的 Pixel 10 Pro XL（Android 17 / SDK 37），宿主 202ms 冷启动成功，零 SQLite/迁移异常，全部 18 个应用与分身数据完整保留。
- **按应用粒度的隐身策略（实机通过）**：应用页溢出菜单「隐身策略」底部表单（`跟随全局 / 独立配置` 分段切换 + 5 项独立开关）保存即生效并持久化至 Room `app_stealth_policies`；实测全局隐身开启时为 `com.netease.cloudmusic` 单独关闭 `伪装进程名与代码路径`，客体启动配置即刻隔离生效。
- **实时进程槽管理器（实机通过）**：诊断页新增「进程槽 (N)」分段视图，实机多进程拉起哔哩哔哩（`:p0` 主进程、`:p2` `:ijkservice`、`:p3` `:pushservice`、`:p4` `:download`）与沙盒模块 `:p1` 共 5 个活跃槽位，全部精准展示进程名、PID 与启动时间；点击 `:p4` 单槽「终止」立即释放 PID 9455（`5/16 → 4/16`），点击「停止全部运行中应用」后全部槽位归零（`0/16`、`空闲槽位 (16)`、`ps -A` 仅剩宿主进程）。
- **网易云音乐（`com.netease.cloudmusic`）根因取证与通用修复**：
  - 修复了 3 项通用 AOSP 缺陷：① 优选 `enabled = true` 的 `MAIN`/`LAUNCHER` Activity（不再误启禁用组件 `DisplayLeakActivity` / `:leakcanary`）；② 在 `attachBaseContext()` 前将 `ActivityThread.mBoundApplication.providers` 同步为当前客体已启用 Provider 列表（消除 `StubContentProvider$P0` 残留告警）并尊重壳清空推迟安装的 AOSP 语义；③ 通过按应用独立策略关闭 `spoofProcessAndCodePath` 后，证实此前 `MyApplication.onCreate` `StackOverflowError` 是因虚拟 `/data/app` `sourceDir` 导致 `libnesec.so` 裸系统调用读取 APK 失败未更新 `strAppName` 所致。
  - 关闭 `spoofProcessAndCodePath` 后，`StackOverflowError` **100% 消除**，壳成功解包并推进至与酷安同源的易盾 `libnesec.so` 裸 ARM64 `svc #0` 反容器退出门控（`Process exited cleanly (28)`），客观界定为 Phase 7B 可选实验开关 `interceptRawSyscall` 的覆盖范围。
- **主流应用 Android 17 回归**：哔哩哔哩（5 槽多进程）、微信（`:p0`–`:p4` 直达前台）、QQ（`:p0`–`:p2` 直达前台）全部零 `AndroidRuntime:E`、零 `DEBUG:E`、零 `Attempt to load writable file` 告警。

---

### Phase 7B（`v0.9.0-phase7b`）可选 `seccomp-bpf + SIGSYS` 实测与 `sdk:hook-dsl` 生态验证（2026-12-13）

- **构建与安全门禁**：`spotlessApply verifyAll`（978 任务全绿）、`:app:assembleReleaseVerify`（R8 6.01 MB）、`:sdk:hook-dsl:publishToMavenLocal`（`com.modlab.sandbox:hook-dsl:0.9.0` `.aar` + `-sources.jar` + `.pom` + `.module`）、8/8 `.so` 100% 16KB (`0x4000`) 页对齐、0 `libbytehook.so`。
- **Android 17 `untrusted_app` `seccomp-bpf` 可行性实证**：
  - Pixel 10 Pro XL（Android 17 / SDK 37，内核 `6.6.127`）成功在非 Root 客体 `:pN` 进程叠加 56 指令 ARM64 `seccomp-bpf`（`TSYNC` + 4 段可执行 PC 白名单：`trampoline` / `libc.so` / `linker64` / `[vdso]`），常规经 `libc` 调用 0 次触发 `SIGSYS`。
- **三款加固/检测目标量化对比（Per-App `interceptRawSyscall = true`）**：
  - **`Native Test++`（`icu.nullptr.nativetest`）**：**裸 `svc #0` `/proc/self/maps` 与 `readlinkat` 拦截全面生效** — `CompareTextSection` 对 `libnullptr.so`（`0xefe54441`）、`libart.so`（`0xc95f0a81`）、`libc.so`（`0xbf8e6a17`）全部校验通过，`AntiDebug()` 成功解析虚拟 APK 路径 `/data/app/~~virtual==/icu.nullptr.nativetest-u0/base.apk` 并推进至 `SandHook::ElfImg` 系统库扫描阶段（修复了 `/data/data/` 内核别名漏配与 `readlinkat` 缩短重写尾部未清零两处通用底层缺陷）；最终在其自身 `CheckSelfText` 校验（`1884106794` vs `1973497045`）后触发反篡改自毁信号。
  - **网易云音乐（`com.netease.cloudmusic`）& 酷安（`com.coolapk.market`）**：`seccomp-bpf` 在 `:p0`/`:p1` 均稳定零报错挂载，但两款应用的壳易盾 `libnesec.so` 在加载后 ~76–140ms 仍主动执行 `_exit(28)`。经实测研判，加固壳除裸 `svc #0` `openat/readlinkat` 外，还结合了非 syscall 路径（如 `dl_iterate_phdr` 内存 `solist` 遍历、`nativeloader` 加载路径、`Seccomp_filters` 数量等多维特征），现阶段保持通用容器边界，不做针对特定加固壳的脆弱对抗或硬编码。
  - **`Applist Detector`（`icu.nullptr.applistdetector`）**：开启 `seccomp-bpf` 后稳定前台运行，`libc` 调用 0 捕获（0 性能损耗），「诊断」页实时显示 `Native IO (LSPLT + Seccomp)` 状态与计数器。
- **Route C 外部模块模板端到端闭环（`samples/module-template`）**：
  - 宿主机安装 `module-template-debug.apk` → ModLab「模块」页扫描发现 → 一键导入沙盒 → 自动识别 `scope.list` 推荐作用域 → 沙盒内打开 `TemplateSettingsActivity` 自动激活 `ModLab Sandbox (API 102)` → 开启 `RemotePreferences` 开关 → 拉起 `ModLab Guest Demo` 成功呈现 **`HOOKED_BY_TEMPLATE_REMOTE_PREFS_102`**。
- **默认关闭回归（QQ / 微信 / 哔哩哔哩）**：均未安装 `ModLabSeccomp`（0 开销），6 个活跃客体槽位（`:p0`–`:p5`）稳定运行，零崩溃、零可写 `.so` 告警。

---

### Phase 8（`v1.0.0-rc1`）开源发布收口与 Android 17 全新安装（Clean Install）终极回归（2026-12-13）

- **构建与门禁全绿**：`spotlessApply verifyAll`（978 任务全绿）、`:app:assembleReleaseVerify`（R8 6.03 MB、`versionCode = 100` / `1.0.0-rc1`）、`:sdk:hook-dsl:publishToMavenLocal`（`com.modlab.sandbox:hook-dsl:1.0.0-rc1`）、8/8 `.so` 100% 16KB (`0x4000`) 页对齐、0 `libbytehook.so`。全仓 Kotlin 文件严格 ≤ 450 行、C++ 文件严格 ≤ 400 行。
- **彻底卸载重装（`adb uninstall` → Fresh Install）实测闭环**：
  - **全新 Room v5 冷启动**：零崩溃，「诊断」页展示 `STANDBY`（`引擎待命中` + `APK 16KB 对齐状态: 已对齐`），「设置」页底部展示「关于 ModLab Sandbox」（`v1.0.0-rc1` / `Apache-2.0` / 三方开源致谢 / 能力边界）与同步待机态摘要。
  - **Clean Install 捕获并根治的 P0 缺陷**：多应用交替启停时发现 AMS 缓存已释放槽位的旧 Linux 进程会导致跨包二次加载 `.so` 报错；已在 `GuestLaunchOrchestrator`（分配新槽前清理存活旧进程）与 `GuestSlotRuntimeCoordinator`（拒绝跨包二次引导）完成双保险修复并复测通过。
  - **全功能实机验证**：微信冷启直达前台登录页；哔哩哔哩同意协议 → 首页推荐 → 视频播放与弹幕 → 评论区（1413 条评论）→ 登录页软键盘 → 重命名（`BiliRC1`）→ 清理缓存（`12.52 MB → 0 B`）→ 进程槽一键强停（`4/16 → 0/16`）；`module-template` 本地导入自动入盒 → 沙盒内激活 `ModLab Sandbox (1.0.0-rc1 / API 102)` → `guest-demo` 生效 `HOOKED_BY_TEMPLATE_REMOTE_PREFS_102`；应用页默认隐藏已入盒模块且菜单勾选可见；诊断页 SAF 持久化导出 `modlab-diagnostics-*.json` 包含 `"frameworkVersion": "1.0.0-rc1"` 与 `"is16KbAligned": true`。

---

### `v1.0.0` 正式版通用加固与 Android 17 R8 `releaseVerify` 终验（2026-12-13）

- **通用加固合入范围**（100% 通用容器能力，零特定应用/壳名硬编码，实验性 `seccomp` 预退出日志/FP 回溯工具保留在 `exp/packer-research` 分支）：
  - 宿主 Manifest 允许客体明文 HTTP（`android:usesCleartextTraffic="true"`）；
  - `ActivityThread.mH.mCallback` 自愈重挂与 `StubActivityRecoveryHelper`；
  - 本地同进程 `ContentProviderHolder` 快速放行路径（消除 5s `ENG_BINDER_PROVIDER_TIMEOUT` 误判）；
  - `Process.setArgV0` / `sProcessName` 与 `mBoundApplication.processName` 全链路对齐；
  - `ElfGotPatcher` 补齐 Android `DT_ANDROID_RELA`（`APS2` SLEB128）+ `R_AARCH64_ABS64` 解码（覆盖 `libsqlite.so` `aSyscall[]`，根治 `SQLITE_IOERR_FSTAT`）；
  - `dlopen` / `android_dlopen_ext` 虚拟路径重定向（修复 `System.load` / Facebook `SoLoader`）；
  - opt-in 虚拟 `PathClassLoader` `dexPath` / 虚拟 `dataDir`、`HookRealpath` 堆缓冲边界加固、opt-in PLT 级 `dl_iterate_phdr` & `dladdr` 虚拟化与 `seccomp` 相对 `dirfd` 路径解析。
- **Android 17（Pixel 10 Pro XL / SDK 37）R8 `releaseVerify` 终验矩阵**：
  - **PASS — 哔哩哔哩（`tv.danmaku.bili`，默认隐身 OFF）**：`MainActivityV2` 首页、视频播放、评论区与 `libxposed API 102` 模块链路全绿，0 崩溃。
  - **PASS — 微信（`com.tencent.mm`，默认隐身 OFF）**：`WelcomeActivity` 稳定直达前台，0 崩溃、0 可写 `.so` 告警。
  - **PASS — 酷安（`com.coolapk.market`，单应用隐身 ON）**：彻底突破易盾 `libnesec.so` 保护并恢复 `http://image.coolapk.com` 图片加载，首页 Banner / 频道图标 / 头像 / 帖子配图与 `:xg_vip_service` 多进程子槽位全绿，0 崩溃。
  - **PASS — 迅雷（`com.xunlei.downloadprovider`，单应用隐身 ON）**：突破 SecNeo `libDexHelper.so` 与 React Native `SoLoader`，稳定进入 `MainTabActivity` / `LoginDlgActivity` 首页，0 崩溃。
  - **PASS — 示例 Demo（`samples:guest-demo` + `samples:module-template` / `samples:xposed-demo-module`）**：`libxposed API 102` + `IXposedService` 自动激活与跨进程 `RemotePreferences` 闭环全绿。
  - **已知边界 — 网易云音乐（`com.netease.cloudmusic`，单应用隐身 ON）**：已突破易盾一阶段解壳并进入 `TinkerLoader` 与 `Tinker.DefaultAppLike.onCreate()`；约 1.1s 后由 `libnesec.so` 映射的 4KB 匿名可执行 shellcode 在无新增文件/proc syscall 下触发 `exit_group(28)`。

---

### `v1.0.1` 通用屏幕方向、横屏游戏就绪与底层持久化/并发修复验收（2026-12-13）

- **核心新增与通用修复**：
  - **双层通用屏幕方向与游戏就绪**：`StubManifestGeneratorPlugin` 新增 `StubLandscapeActivity$P0..P15`（`sensorLandscape` + `hardwareAccelerated="true"` + `colorMode` `configChanges`）与 `shortEdges` 刘海屏主题；`StubIntentRewriter` 按 `translucent > landscape > standard` 路由；`GuestActivityOrientationPatcher` 在 `onActivityPreCreated` 精确同步 Manifest 方向且不阻断运行时 `setRequestedOrientation()`；显式补齐 `Android/obb/<pkg>` 双向路径映射。
  - **修复酷安等虚拟 `dataDir` 应用配置重启回滚（`HookRemove`）**：在 `posix_io_callbacks.cpp` 补齐 libc `remove()` PLT Hook（核心 POSIX 钩子 33 → 34），解决 `java.io.File.delete()` 无法清理 `SharedPreferencesImpl` 的 `*.xml.bak` 备份文件导致每次冷启被回滚到初始备份的通用缺陷。
  - **修复 `ElfGotPatcher` 并发 `dlopen` RELRO TOCTOU `SIGSEGV`**：改为在 `dl_iterate_phdr` 持有 `linker64` `g_dl_mutex` 期间懒快照 `/proc/self/maps`，并在 `WriteSlotWithExactProtRestore` 写 GOT 前始终通过 `mprotect` 确认可写权限后按原始权限精确恢复。
- **Android 17（Pixel 10 Pro XL / SDK 37）R8 `releaseVerify` 实机验证**：
  - **PASS — 明日方舟（`com.hypergryph.arknights` v2.8.01）**：自动路由至 `StubLandscapeActivity$P0`（`com.u8.sdk.U8UnityContext`，`mLastOrientation=0` / `ROTATION_90`），第 0 帧自动横屏、Unity 3D 与资源加载/下载弹窗清晰全屏、刘海区无拉伸裁剪、0 崩溃。
  - **PASS — 酷安（`com.coolapk.market`，单应用隐身 ON）**：修复 `HookRemove` 后同意隐私协议并执行 `am force-stop` 重启验证，隐私协议**不再复现**，直达头条首页与图片流，0 崩溃。
  - **PASS — 哔哩哔哩（`tv.danmaku.bili`）& 迅雷（`com.xunlei.downloadprovider`）**：并发 RELRO 修复后冷启 `MainActivityV2` / `StoryVideoActivity` / `UnitedBizDetailsActivity` 与 `MainTabActivity` 全程 0 崩溃。

---

### `v1.1.0` 大载荷 `SharedMemory` IPC、`JobScheduler` 虚拟化与冷启/保真度加固验收（2026-12-13）

- **核心新增与通用加固**：
  - **`SharedMemory` 大载荷跨进程 IPC（`SandboxIpcPayloadCodec`）**：> 128 KB 载荷自动通过只读 `android.os.SharedMemory` FD 传输并严格 `unmap`/`close`，配合 `fetchVirtualPackage` 正向缓存与 10 秒负向 TTL，彻底消除大包体客体在 `SandboxIpcProvider` 的 Binder `DeadObjectException`。
  - **`JobScheduler` / `WorkManager` 虚拟化**：`StubManifestGeneratorPlugin` 新增 `StubJobService$P0..P15`（`BIND_JOB_SERVICE`），通过 `GuestJobInfoRewriter`（Parcel 克隆 + 可逆 31 位 `jobId` 双射）、`VirtualJobDispatcher` 与 `JobSchedulerProxy` 完成客体后台作业虚拟调度。
  - **Android 15–17 旧只读 `Settings` 降级与 Provider 加载豁免**：`ContentProviderProxy` 对受限只读 `settings` 查询静默降级返回空 `Bundle()`；`SandboxStealthPackageHelper` 豁免 `ActivityThread.installProvider` 帧，消除隐身开启时的宿主 Provider 上下文告警。
  - **冷启首屏防闪退 / 退出修复**：为 `StubComponentType.ACTIVITY` 外层 Stub Intent 分配按目标类区分的唯一 `action`（`buildActivityFilterAction`），同槽位 Activity→Activity 且无 `CLEAR_TASK`/`MULTIPLE_TASK` 时剥离外层 `FLAG_ACTIVITY_NEW_TASK`（消除 AMS `result code=3` `START_TASK_TO_FRONT` 吞页），并在 `GuestTaskDescriptionPatcher` 中为 `onLastActivityFinished` 增加 500 ms 代次防抖。
  - **框架共享库与调试态/proc 保真度对齐**：接入 `/system/framework/org.apache.http.legacy.jar` 至客体 `sharedLibraryFiles`/`dexPath`；仅对自身声明 `ApplicationInfo.FLAG_DEBUGGABLE` 的客体同步 `prctl(PR_SET_DUMPABLE, 1)` 还原 Zygote 语义；统一 `/proc/thread-self/*` 与 `/proc/{self,<pid>}/task/<tid>/*` 过滤、PLT/seccomp 跨层虚拟 FD 查表及 `seccomp` `readlinkat` 相对 `dirfd` 解析。
- **Android 17（Pixel 10 Pro XL / SDK 37）R8 `releaseVerify` 实测矩阵**：
  - **`SharedMemory` 大载荷实测**：微信（579 KB 载荷，28–46 ms 解码）、酷安 & 明日方舟（578 KB 载荷，29–59 ms 解码），全程 **0 `DeadObjectException`**；酷安 `WorkManager` 作业成功调度至 `StubJobService$P0` 并进入 `READY` 状态（`dumpsys jobscheduler` 实证，0 报错）。
  - **PASS — 美团（`com.sankuai.meituan`）**：接入 `org.apache.http.legacy` 共享框架库后，冷启零 `NoClassDefFoundError`，一次直达 `MainActivity` 首页并完整渲染图文信息流。
  - **PASS — 夸克浏览器（`com.quark.browser`）**：修复外层 `FLAG_ACTIVITY_NEW_TASK` 与 `filterEquals` 冲突后，消除冷启首屏 `result code=3` 退出，一次冷启直达 `com.ucpro.BrowserActivity`。
  - **PASS — Native Test ++（`icu.nullptr.nativetest` `Mean Minotaur -32-`，按应用隐身 + seccomp ON）**：同步 `FLAG_DEBUGGABLE` `PR_SET_DUMPABLE` 与 `/proc/thread-self` 一致性后，消除 `inotify_add_watch("/proc/self/mem")` `EACCES` 中止，零崩溃完整运行并渲染 **`Conventional Tests (8)`** 检测报告页。
  - **PASS — 主流回归（5/5 一次冷启全绿）**：哔哩哔哩（`tv.danmaku.bili`）、微信（`com.tencent.mm`）、QQ（`com.tencent.mobileqq`）、酷安（`com.coolapk.market`）、明日方舟（`com.hypergryph.arknights`，自动横屏 `StubLandscapeActivity$P0`）均 0 崩溃、0 首屏闪退。
