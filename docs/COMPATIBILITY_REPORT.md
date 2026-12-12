# ModLab Sandbox Phase 1 兼容性测试报告

## 1. 测试环境与工程基线

| 项目 | 实测配置 |
| :--- | :--- |
| **真机型号** | Google Pixel 10 Pro XL（`mustang`） |
| **操作系统** | Android 17 / API 37（`CP3A.261005.005`） |
| **CPU ABI / 内核页大小** | `arm64-v8a` / `4096 bytes`（宿主 APK 全部 9/9 `.so` 均为 **16KB `0x4000` 对齐**） |
| **Native IO 引擎** | `PltHookBackend` (`BYTEHOOK+GOT`, 32 POSIX 符号，Android 17 自动触发 `ModLabGotFallback` 修补 124 个已加载库 / 521 个 GOT 槽位) |
| **Xposed 引擎** | `lsplant-standalone:6.4-afa9007` + `ShadowHook` + `.gnu_debugdata` MiniDebugInfo（成功索引 `libart.so` 18,454 个符号）+ `libxposed API 102` |
| **Binder 代理层** | 23 个核心 SystemService Proxy + `ServiceManagerFallbackHook`（含 `sCache` 清扫与次级服务兜底） |
| **质量门禁** | `./gradlew spotlessApply verifyAll :app:assembleDebug`（921 tasks 全绿）+ `scripts/verify_16kb_and_smoke.ps1` 零 `[4KB WARN]` |

---

## 2. 分级真机实测结果总览

| 梯队 | 目标应用（包名） | 版本 | 实测结论 | 核心验证点与观测记录 |
| :--- | :--- | :--- | :--- | :--- |
| **自检基线** | `com.modlab.sample.guest` + `com.modlab.sample.xposed` | Debug | **PASS** | `:p0` 冷启动正常、POSIX IO 隔离通过；LSPlant + `libxposed 102` 真机成功将 `GuestProbe.getStatusBanner()` 改写为 `HOOKED_BY_MODLAB_LSPLANT_102` |
| **Tier 1** | KeyAttestation (`io.github.vvb2060.keyattestation`) | `1.8.3` | **PASS** | 完整渲染证书链校验页；验证了跨 IPC 传递 `theme`/`flags`/`uid`/`metaData` 后 AppCompat 主题与资源正常 |
| **Tier 1** | ZArchiver Pro (`ru.zdevs.zarchiver.pro`) | `1.0.10` | **PASS** | 自带 Native `.so` 加载正常，目录浏览、文件操作及 `UriGrantsManagerProxy` / 虚拟组件状态查询通过 |
| **Tier 2** | Clash Meta (`com.github.metacubex.clash.meta`) | — | **PASS** | Go Native `.so`、Service 及 `ShortcutManagerProxy` 均稳定运行无异常 |
| **Tier 2** | 酷安 (`com.coolapk.market`) | `16.5.0` | **预期熔断（二期反检测基线）** | 网易易盾加固壳 `libnesec.so` 启动 70ms 后主动调用 `_exit(28)` 静默退出；`CrashLoopCircuitBreaker` 在 1.4 秒内单次触发 `ENG_PROC_CRASH_LOOP`，干净关闭 `StubActivity`、释放槽位并弹出错误提示，彻底消除无限黑屏死循环 |
| **Tier 3** | Applist Detector / Native Test++ (`icu.nullptr.applistdetector` / `nativetest`) | — | **PASS（白盒基线）** | 稳定运行不闪退，完成白盒检测基线记录（`/proc/self/maps` 可见 `libbytehook.so`/`libshadowhook.so`，作为二期 `LspltBackend` 切换基准） |
| **Tier 4** | Telegram (`org.telegram.messenger`) | `13.4.6` | **PASS** | 多 Split APK 完整导入、无黑屏/闪退；`ManifestIntentFilterParser` 正确解析 `<activity-alias>`，`:pN` 稳定进入 `org.telegram.ui.LaunchActivity`（`"Your phone number"` 登录页） |
| **Tier 4** | 哔哩哔哩 (`tv.danmaku.bili`) | `9.3.0` | **PASS（深度场景全通）** | 1. 首页信息流（`MainActivityV2`）与视频详情页（`StoryVideoActivity` / `UnitedBizDetailsActivity`）稳定流畅；<br>2. **视频与音频播放**：硬件 HEVC 解码 + `AudioFlinger` 活跃音轨（44.1/48kHz，`Underruns=0`，累计播音 >90s）；<br>3. **透明登录弹窗与输入法**：`TranslucentVertexActivity` 自动命中 `StubTranslucentActivity$P0` 保持透明背景，点击手机号框 `mInputShown=true` 瞬时拉起 Gboard 数字键盘，零 5 秒 ANR、零 `IClipboard`/`InputMethod` 拒绝；<br>4. **外部缓存 IO 隔离**：`CreateDirectoryException` 降至 0，沙盒 `external/Android/data/tv.danmaku.bili/cache/` 实时生成 `ImagePipeLine/`、`default/`、`okretro/` |

---

## 3. Phase 1 攻克的通用底层问题清单

| 编号 | 真机暴露问题 | 根因定位 | 通用架构级解决方案 |
| :--- | :--- | :--- | :--- |
| 1 | 诊断页 `extractNativeLibs=false` 误报 4KB 未对齐 | `nativeLibraryDir` 为空导致探针误回退内核页大小 | `NativeLibExtractor.inspectApkArchiveAlignment` 直接流式校验 APK 内 ELF64 `PT_LOAD` 对齐 |
| 2 | 冷启动诊断页误报红色 `DEGRADED` | 0 槽位待机时客体指标尚未上报 | `feature:diagnostics` 升级三态模型（`HEALTHY` / `STANDBY` / `DEGRADED`） |
| 3 | AppCompat 客体闪退 / `VivoPush` 报 `No data directory` | IPC 未透传 `theme`/`flags`/`uid` 且缺少 `credentialProtectedDataDir` | 完整透传组件元数据并在 `SandboxVirtualPackageDelegate` 补齐 `credentialProtectedDataDir` |
| 4 | Bilibili `IAppWidgetService` / `IAlarmManager` / `IClipboard` 跨包 `SecurityException` | 缺少对应 Proxy 且预缓存 `ServiceManager.sCache` 未清扫 | 新增 `AppWidgetManagerProxy`、`AlarmManagerProxy`，并以 `ServiceManagerFallbackHook` + `sCache` 清扫 + `GenericPackageRewriteProxy` 兜底全部次级 Java AIDL 服务 |
| 5 | 大厂客体自带 `libshadowhook.so`/`libbytehook.so` 触发 `SIGTRAP` | 同进程双份 Hook 库重复修改 `linker64` | `NativeLibExtractor` 在解压与 `hydrate` 时隔离清理冲突 Hook 库 |
| 6 | 加固壳（如易盾 `libnesec.so`）秒退导致 AMS 无限黑屏死循环 | AMS 持续重启 `StubActivity$PN` | 落地持久化 `CrashLoopCircuitBreaker`（10s/3次），先 `finishAndRemoveTask()` 再释放槽位并提示 |
| 7 | 登录弹窗黑屏、5 秒主线程 ANR、输入法被拒 | 透明弹窗走不透明 Stub；`Autofill` oneway 失败致 `SyncResultReceiver` 死等 5s；`EditorInfo.packageName` 为客体包名 | 新增 `StubTranslucentActivity$P0..P15`、`AutofillManagerProxy`（立即完成 `IResultReceiver`）、`InputMethodManagerProxy`（按类型改写 `EditorInfo` 并刷新 `IInputMethodManagerGlobalInvoker.sServiceCache`） |
| 8 | 视频无法播放（`VideoDownloadClientV2` 超时、`AudioTrack` 未初始化、`IntentRedirect Hardening`） | `StubService` 空壳；嵌套 `Intent` extra 触碰 Android 17 拦截；`ContextImpl.mOpPackageName`/`mAttributionSource` 为客体包名被 `IAudioFlinger`/`AudioService` 拒收 | 落地 `VirtualActiveServices`（唯一 Service `action` 隔离）、扁平 `AndroidIntentCarrierBridge`、`GuestContextIdentityPatcher`（含 `ActivityLifecycleCallbacks.onActivityPreCreated`） |
| 9 | Android 17 上 `DiskStorageCache` 外部缓存 `mkdirs()` 失败 | `libjavacore.so` 导入 `stat64`/`lstat64`/`statvfs`/`mkdir`，且 Android 17 `linker64` 将 `do_dlopen` 签名由 `Pv` 改为 `PKv` 导致 ByteHook 1.1.2 `dl_monitor` 静默失效 | 扩展 32 个 POSIX IO 钩子并内置页大小自适应的 `elf_got_fallback`（`dl_iterate_phdr`），同时预建外部 `files`/`cache`/`obb` 目录 |
| 10 | 客体 `ServiceLoader` 误命中宿主 `PathClassLoader` | 主线程 `contextClassLoader` 未切换为客体 `ClassLoader` | 在 `GuestProcessBootstrapper` Step 4 完成后立即切换 `Thread.currentThread().contextClassLoader` |

---

## 4. Phase 2 规划清单

1. **公共存储目录共享开关（`exemptPrefixes`）**：在 `feature:settings` 与单应用配置中提供可视化的公共目录共享开关（如 `/sdcard/DCIM`、`/sdcard/Download`、`/sdcard/Pictures`），允许客体 App 在隔离私有数据的同时读写用户相册与下载文件。
2. **强反检测与 `LspltBackend` 切换**：
   - 在 `engine:native-io` 实现 `MODLAB_PLT_BACKEND=LSPLT` 静态编译后端 + 自建 Android 15–17+ `linker64` `dlopen` 刷新监听，彻底消除 `/proc/self/maps` 中的 `libbytehook.so` 特征；
   - 规划可插拔的反检测/过壳扩展点（针对 `libnesec.so` 等加固壳的 maps/proc/包签名伪装），保持主容器核心洁净。
3. **沙盒数据备份与迁移（导入/导出）**：支持将单个虚拟应用的 `data/`、`data_de/`、`external/` 打包导出为归档并跨设备恢复，支持多开用户槽（`userId > 0`）管理。
4. **多进程客体与跨槽 IPC 进阶支持**：支持将客体 Manifest 中声明独立 `android:process` 的子进程（如 `:push`、`:player`）动态路由至独立进程槽位，并完善跨槽 `ContentProvider` 代理转发。
