# Changelog

All notable changes to **ModLab Sandbox** are documented in this file.

The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

---

## [1.6.1] - 2027-01-02

> [!TIP]
> **问题修复更新**：本版本修复了沙盒内应用通过 `FileProvider` 分享文件时的 `SecurityException` 闪退问题，以及 Android 15–17 三键导航栏遮挡旧版目标版本（`targetSdk <= 34`）沙盒应用底部界面的问题。直接覆盖安装即可无缝升级。

### 缺陷修复与安全加固
- **修复沙盒内应用分享 `FileProvider` 文件闪退（[#1](https://github.com/laoxinH/modlab-sandbox/issues/1)，感谢 `@lijun318567741` 反馈与思路）**：
  - 为宿主 `StubContentProvider$P0..P15` 开启 `android:grantUriPermissions="true"`（保持 `android:exported="false"`）；
  - 递归重写外部启动 Intent（`ACTION_SEND` / `ACTION_SEND_MULTIPLE` / `ACTION_CHOOSER` / `ACTION_VIEW` / `MediaStore.EXTRA_OUTPUT` 及嵌套 `EXTRA_INTENT` / `EXTRA_INITIAL_INTENTS`）与 `grantUriPermission` / `revokeUriPermission` / `checkUriPermission(s)` 中的虚拟 Provider URI（兼容 `userId@` 前缀规范化）；
  - 新增 `ExternalProviderAccessGuard` 跨 UID 访问隔离，禁止外部 UID 调用 `call()`（含内部预热方法）、`applyBatch()`、裸非编码 URI 及私有 Provider；
  - 在 `startActivity` 增加二线防闪退兜底：仅当仍抛出 URI 授权相关 `SecurityException` 时剥离 grant flags 重试一次并记录诊断事件。
- **修复 Android 15–17 三键导航栏遮挡 `targetSdk <= 34` 沙盒应用底部页面**：
  - 新增 `GuestCompatChangesPatcher`，在客体环境初始化阶段按客体自身 `targetSdkVersion` 对齐进程级 `AppCompatCallbacks` 的 `ENFORCE_EDGE_TO_EDGE`（`309578419`）与 `DISABLE_OPT_OUT_EDGE_TO_EDGE`（`377864165`）；
  - 消除微信等 `targetSdk <= 34` 沙盒应用在三键导航下底部按钮/Tab 被导航栏遮挡的问题（手势导航无多余留白），同时完整保留 `targetSdk >= 35` 现代应用与宿主机自身的 Edge-to-Edge 体验。

### 版本与文档同步
- 同步更新全仓版本号至 `1.6.1`（`versionCode = 161`），涵盖 `ModLabVersion`、`app` 构建配置、`com.modlab.sandbox:hook-dsl:1.6.1`、`README.md`、`docs/MODULE_DEV_GUIDE.md` 与 `samples/module-template`。

---

## [1.6.0] - 2027-01-02

> [!TIP]
> **体验焕新亮点**：本版本全面升级了沙盒角标视觉、桌面快捷方式兼容性与 Xposed 模块管理体验，并让「检查更新」弹窗原生支持 Markdown 美观排版。直接覆盖安装即可无缝升级，完整保留已有沙盒应用与模块配置。

### 视觉与桌面快捷方式
- **全新 Material 3 Expressive 沙盒角标（A / B / E 三套可切换）**：重绘「六角 M」「花瓣盾」「轻色叠影」三套高保真矢量角标，设置页实时预览 1:1 同步；切换角标样式或位置后，自动联动刷新已固定桌面快捷方式图标。
- **桌面快捷方式适配修复（小米 HyperOS / MIUI 等机型）**：补齐 `INSTALL_SHORTCUT` 权限声明，新增 OEM 桌面快捷方式权限预检、真实固定回执确认、已存在快捷方式自动刷新与一键跳转权限设置引导，修复部分机型“提示已请求但桌面无图标”的问题。

### Xposed 模块管理与防误操作
- **Xposed 模块管理体验全面升级**：
  - 新增本地导入模块二次确认移除（事务级联清理作用域、本地 APK 与沙盒托管副本；若本机仍有原版模块，移除后自动恢复为本机直连）；
  - 状态筛选改为可取消勾选的「已启用 / 未启用」Chip（默认全选展示全部模块、原位拨动开关零跳动）；
  - 作用域抽屉支持默认半屏并可自由上滑拖动至全屏，底部「取消 / 保存作用域」始终贴底可见，弹起键盘时自动展开不挤压内容区。
- **双入口防误操作与友好中文提示**：
  - 模块页导入非 Xposed APK 改为通俗中文引导弹窗，并统一中文化错误提示条；
  - 重复导入已有模块时，按「本机直连 / 已开启同 UID 托管 / 本地升级或降级」精准提示，确认后自动同步更新托管副本，并保护用户显式导入的本地覆盖版本不被后台刷新覆盖回本机旧版；
  - 应用页误导 Xposed 模块 APK（含纯离线模块与已有托管副本的模块）统一拦截并引导前往「模块」页处理，杜绝版本分裂。

### 更新弹窗与版本同步
- **更新检测弹窗支持原生 Markdown 渲染**：自动美观排版标题、提示卡片、列表、粗体、行内代码与安全链接（内置 `http://` / `https://` 安全白名单）。
- **版本与文档同步**：同步更新全仓版本号至 `1.6.0`（`versionCode = 160`），涵盖 `ModLabVersion`、`app` 构建配置、`com.modlab.sandbox:hook-dsl:1.6.0`、`README.md`、`docs/MODULE_DEV_GUIDE.md` 与 `samples/module-template`。

---

## [1.5.1] - 2027-01-01

### 修复与核心改进
- **Xposed API 区间校验与加载守卫**：现代 `libxposed` 模块改为按 `[minApiVersion, targetApiVersion]` 与 `[101, 102]` 的交集进行校验——兼容声明了 `minApiVersion=100` 且 `targetApiVersion >= 101` 的现代 ABI 模块（例如白果助手等），同时继续严格拒绝纯 API 100 模块，并在加载期精准拦截缺少无参构造器的 API 100 入口返回 `ENG_XP_UNSUPPORTED_API`。

### 界面与交互体验优化
- **应用更新弹窗体验优化**：手动更新确认弹窗默认展示目标沙盒应用的真实图标与角标，清晰标注「升级 / 同版本覆盖 / 降级」语义标签与版本对比；新增默认收起的「查看详细信息」折叠面板（包名、来源、当前/目标版本与构建号、签名校验与更新范围），动效统一接入 `ModLabMotion`。
- **模块页双层分类、即时同步与跨状态搜索**：在来源筛选栏下方新增「已启用 / 未启用」状态筛选胶囊（默认进入「已启用」，空态提供一键跳转）；列表统一按名称稳定排序，拨动开关后卡片平滑即时移出当前分类并同步顶部计数；输入搜索词时跨「已启用 + 未启用」统一匹配，避免漏搜未启用模块，清空后恢复当前状态筛选。
- **作用域配置弹窗半屏重构与视觉统一**：默认以约 60% 半屏高度打开并将「取消 / 保存作用域」常驻钉底（弹起键盘亦不遮挡）；「推荐应用」与「其他沙盒应用」统一采用分组列表卡片、真实图标与未导入占位图标并严格去重；通俗化固定/默认作用域提示文案，并在固定作用域模块中隐藏冗余的「全选 / 清空」与「一键应用推荐」按钮。

### 应用内文案与版本同步
- 同步更新用户条款、诊断中心、设置页及关于页的 Xposed 兼容说明，统一体现现代 `libxposed API 101–102` 与旧版 `API 82–93` 隔离兼容能力。
- 同步更新全仓版本号至 `1.5.1`（`versionCode = 151`），涵盖 `ModLabVersion`、`app` 构建配置、`com.modlab.sandbox:hook-dsl:1.5.1`、`README.md`、`docs/MODULE_DEV_GUIDE.md` 与 `samples/module-template`。

---

## [1.5.0] - 2027-01-01

> [!NOTE]
> **平台与模块说明**：
> 1. **Android 14（API 34）** 已完成 x86_64 API 34 模拟器框架冒烟、R8 DEX 字节码 API 34 审计、ARM64 ELF / 16KB 页对齐校验及 Android 16/17 真机回归验证；欢迎 Android 14 真机用户反馈实际运行情况。
> 2. 依赖传统 `XSharedPreferences` 读取本地 XML 配置的旧版 Xposed API 82–93 模块，如遇配置未同步，可在模块卡片开启「沙盒托管 · 同 UID」。

### 新特性与平台扩展
- **正式支持 Android 14（API 34）**：最低系统基线由 Android 15（API 35）下调至 Android 14（API 34），继续保持纯 `arm64-v8a` 与 100% 16KB 页对齐；为全部 API 35 专属系统接口补充运行时守卫（`SigningInfo` 构造器、`deviceId` 透传），新增 `BinderReflection` 缺失字段负缓存并加固 `binder_runtime_lookup` 边界安全校验。
- **受控隔离的旧版 Xposed API 82–93 兼容层**（感谢 [@sufa3317](https://github.com/sufa3317) 在 [#3](https://github.com/laoxinH/modlab-sandbox/pull/3) 中的贡献）：在保持 `libxposed API 101–102` 为一等公民的前提下，复用 LSPlant 与 `XposedChainDispatcher` 支持 `assets/xposed_init` 旧版模块，完整实现模块化 `XposedBridge`、`XposedHelpers`、`XResources`、`XModuleResources` 与 `XSharedPreferences` 兼容，并保持无命中模块零 Hook 痕迹懒加载。

### 兼容性与稳定性修复
- **Android 17 反射段错误修复与 LSPlant Backup 元数据同步**（感谢 [@sufa3317](https://github.com/sufa3317) 在 [#3](https://github.com/laoxinH/modlab-sandbox/pull/3) 中的定位与贡献）：移除 `ReflectionAccessor` 对 `HiddenApiBypass` 合成成员遍历，消除 Android 17 下 `art::ArtField::ResolveNameString` 原生段错误；同步 LSPlant backup mirror 元数据以增强钩子原方法调用稳定性。
- **补齐常用可选 AOSP 系统共享库**：在宿主声明并合并 `android.test.base`、`android.test.mock`、`android.test.runner`、`androidx.window.extensions`、`androidx.window.sidecar`（均 `required="false"`）并增加只读系统分区守卫，修复微软 365 等应用启动时 `NoClassDefFoundError: junit.framework.Assert` 崩溃。
- **还原 AOSP `<activity-alias>` 语义与批量组件状态拦截**：在 Manifest 解析与组件路由中分离 `<activity-alias>` 独立标识与 `targetActivity`/元数据、过滤禁用组件并拦截 Android 13–17 批量 `setComponentEnabledSettings`，修复红果短剧等应用 `RpcService.init` 初始化闪退。

### 致谢与社区贡献
- 特别感谢社区贡献者 **[@sufa3317](https://github.com/sufa3317)**（[PR #3](https://github.com/laoxinH/modlab-sandbox/pull/3)）提出并推动旧版 Xposed API 82–93 兼容层、Android 17 `ReflectionAccessor` 原生崩溃修复及 LSPlant backup 元数据同步方案，相关核心贡献已按仓库架构规范重构并随本版本正式发布（并通过 `Co-authored-by` 完整保留提交署名）。

### 版本与文档同步
- 同步更新全仓版本号至 `1.5.0`（`versionCode = 150`），涵盖 `ModLabVersion`、`app` 构建配置、`com.modlab.sandbox:hook-dsl:1.5.0`、`README.md`、`docs/MODULE_DEV_GUIDE.md` 与 `samples/module-template`。

---

## [1.4.0] - 2026-12-30

> [!IMPORTANT]
> **升级与排障建议**：本版本包含原生库兼容垫片、旧版存储权限桥接、间接重定位补丁与 Xposed 模块路径自动对账等多项底层修复。**如果此前某个沙盒应用在旧版本中出现过闪退、加载卡死或权限异常，强烈建议在更新后先清除该沙盒应用的数据（或在沙盒中移除后重新导入），再重新打开体验。**

### 兼容性与稳定性核心修复
- **ARM64 间接函数重定位通用修复**：支持带非零偏移的 `R_AARCH64_ABS64` 间接函数重定位补丁，显著提升复杂商业 SDK 与应用的兼容性（如 TapTap 等可稳定进入首页并流畅使用）。
- **按需 16KB 无害 `libshadowhook.so` 兼容垫片**：新增独立 16KB 页对齐无害空壳垫片与 SHA-256 自校验机制，仅在沙盒应用存在 `libshadowhook.so` 依赖时按需部署，根治部分应用引发的 `UnsatisfiedLinkError` 或双份 ShadowHook `SIGTRAP` 崩溃，且对无此依赖的应用零侵入。
- **`StubService` 消息隔离与主线程回调链保护**：隔离宿主 `StubService` 生命周期消息并保留被覆盖的客体 `ActivityThread.mH` 回调链，修复第三方 ANR/生命周期拦截框架引起的主线程死循环与 200s ANR；同步修复虚拟 Intent 查询与 `activity-alias` 目标映射。
- **槽位预热与模块握手解耦防级联终止**：宿主槽位预热与 Xposed 服务握手升级为 Unstable `ContentProviderClient`，避免子槽位意外退出时误触发宿主被系统级联终止。
- **`seccomp` `SIGSYS` 栈帧瘦身**：将 `SIGSYS` 信号处理路径的栈帧占用压缩至 `< 3 KB`，防止第三方线程在 16KB 备用信号栈（`sigaltstack`）上发生栈溢出。

### 权限与 Xposed 模块体验增强
- **旧版存储权限自动桥接与按需运行时权限补齐**：新增面向旧版目标版本（`targetSdk <= 32`）沙盒应用的存储权限自动桥接，解决 Android 15–17 系统静默拒绝旧版存储权限请求的问题；同步补齐多项按需运行时权限声明。
- **本机 Xposed 模块路径实时对账与自动同步**：启动沙盒应用前自动校验本机模块最新 `apkPath` 与版本号，重装或升级本机模块后无需手动点刷新即可直接生效；新增动态包变更监听与模块页回前台静默同步。
- **模块防误删、孤儿作用域清理与 BOM 兼容**：严格区分“本机已卸载”与“瞬时扫描/解析失败”，解析异常时保留模块记录及用户的启用/兼容配置；删除模块时通过数据库事务级联清理跨用户孤儿作用域；兼容带 UTF-8 BOM 的 `module.prop` / `java_init.list` / `scope.list` 配置文件。
- **作用域一致性对齐与三态状态展示**：统一宿主与沙盒运行时的作用域匹配规则（无命中模块的应用不再携带无关模块候选）；模块卡片新增清晰的三态作用域徽章（`作用域 N` / `默认作用域 N` / `无作用域 · 未生效`）并支持直接查看解析失败原因。

### 诊断与异常退出可观测性
- **宿主侧精准异常退出归档（`GUEST_ABNORMAL_EXIT`）**：基于 Android 15+ 原生 `ApplicationExitInfo` 精准记录客体异常退出原因、信号编号与进程上下文，在崩溃日志查看页中以通俗中文直观区分静默信号终止、系统低内存回收（LMK）与后台冻结终止。
- **模块加载失败摘要透出**：在启动完成日志（`BOOTSTRAP_DONE`）与诊断报告中明确暴露模块加载失败数量及首条原因，排障更高效。

### 版本与文档同步
- 同步更新全仓版本号至 `1.4.0`（`versionCode = 140`），涵盖 `ModLabVersion`、`app` 构建配置、`com.modlab.sandbox:hook-dsl:1.4.0` 发布配置、`README.md`、`docs/MODULE_DEV_GUIDE.md` 与 `samples/module-template`。

---

## [1.3.1] - 2026-12-23

### Changed
- **Permanent Unified Release Signing (v2/v3) & Seamless In-Place Upgrades**:
  - Enabled permanent RSA-4096 PKCS12 release signing (`CN=ModLab Sandbox`) for GitHub Releases (`modlab-sandbox-v1.3.1-arm64-v8a-release.apk`) and unified local `debug` / `releaseVerify` / `release` build signing when `local.properties` signing credentials are configured (preserving zero-config `debug` fallback for external contributors and PR CI).
  - Updated `.github/workflows/release.yml` to publish a single formally signed `-release.apk` (and clean up stale `-releaseVerify.apk` assets when updating an existing release) once signing secrets are configured.
  - Note for users upgrading from earlier `v1.2.x` / `v1.3.0` ephemeral debug-signed builds: because this release switches to the permanent release signing certificate, a one-time clean reinstall is required (use ModLab's built-in backup/restore to preserve sandbox app data); all subsequent releases (`v1.3.1+`) will upgrade in-place seamlessly.
- **Bumped Release Metadata**: Updated `ModLabVersion` (`1.3.1` / `versionCode = 131`), `app` `versionName`, `sdk:hook-dsl` Maven publication (`com.modlab.sandbox:hook-dsl:1.3.1`), `samples/module-template`, `README.md`, and `docs/MODULE_DEV_GUIDE.md`.

### Fixed
- **Updater Asset Selection Priority**: Updated `GitHubReleaseUpdateChecker` to strictly prefer formally signed `*-release.apk` assets over `*releaseVerify.apk` / `*debug.apk` regardless of GitHub API asset ordering.

---

## [1.3.0] - 2026-12-23

### Added
- **Pixel Android 17 Material 3 Expressive Four-Tab UI Overhaul & Unified Terminology**:
  - Upgraded all four tabs (`Apps`, `Modules`, `Diagnostics`, `Settings`) to Material 3 Expressive (`surfaceContainer` canvas + `surfaceContainerLowest` grouped rounded cards, `MediumTopAppBar` collapsing headers, auto-shrinking `ExtendedFloatingActionButton`, `PullToRefreshBox`, `PrimaryTabRow` + `HorizontalPager`, `ModLabExpressiveSwitch`, `ModLabSingleChoiceSegmentedRow`, and `ModLabTonalIconBadge`).
  - Standardized plain-language user copy across the entire app (沙盒应用 / 本机 / 隐身与防检测 / 沙盒角标 / 公共文件夹共享 / 运行进程) and added structured `?` explanation dialogs (`作用说明 / 使用建议 / 生效与影响 / 技术细节`) for advanced stealth, engine, and module compatibility options.
  - Restructured Settings into 5 progressive-disclosure groups (Appearance + real-time icon badge preview, Storage & Public Folder Sharing sheet, Stealth & Anti-Detection sheet, Engine & collapsible Developer Debug options, Diagnostics & About).
- **Global Unified Motion System (`ModLabMotion`) & Formal UI/Motion Specification**:
  - Added `core/designsystem/motion/ModLabMotion.kt` built strictly on `MaterialTheme.motionScheme` Spatial/Effects specs (zero hardcoded millisecond `tween` curves), powering directional `NavHost` tab transitions, list/grid swaps, collapsible section animations, `animateItem` list choreography, and automatic `ANIMATOR_DURATION_SCALE == 0f` reduced-motion degradation.
  - Documented the complete Pixel Android 17 M3 Expressive & `ModLabMotion` guidelines in `docs/UI_AND_MOTION_SPEC.md`, `AGENTS.md`, and `docs/CODING_STANDARDS.md`.
- **Two-Step First-Run Onboarding & Recommended Defaults**:
  - Added two-step M3 Expressive onboarding (`OnboardingScreen`): Step 1 Terms & Privacy Disclaimer (checkbox-gated, shared with Settings → `用户条款与隐私说明`) and Step 2 optional permission cards (`POST_NOTIFICATIONS` & `MANAGE_EXTERNAL_STORAGE`, skippable; granting storage auto-enables Download/DCIM/Pictures/Documents sharing). Preserved onboarding/terms flags across `resetToDefaults()`.
  - Enabled recommended `StealthPolicy.enabled = true` by default (4 stable stealth mitigations + `lazyLoadXposedRuntime = true`; keeping `StealthPolicy.DISABLED` for hosted module managers and `interceptRawSyscall = false`).
- **GitHub Releases Update Checker & Repository Link**:
  - Added zero-dependency GitHub Releases updater (`SemVer` + `AppUpdateChecker` using `HttpURLConnection` & `kotlinx.serialization.json`) preferring `arm64-v8a` APK assets, integrated into Settings alongside clickable/copyable GitHub repository link (`https://github.com/laoxinH/modlab-sandbox`) and M3 update dialog.
- **Multi-Instance Update Support (Manual Import & In-Sandbox Self-Update)**:
  - Upgraded `listHostInstalledApps`, SAF APK import, and `ManualUpdateSheet` to inspect all `userId` clones (including `u1`-only), letting users selectively or collectively update clones while preserving each instance's isolated private data.
  - Upgraded `SandboxPackageInstallActivity` to display target instance badges (`主应用 (u0)` / `分身 N (uN)`) and an opt-in checkbox to sync sibling clones atomically in the same update flow.
- **On-Demand Host Runtime Permissions & Generic System Settings Intent Rewriting**:
  - Declared 17 standard runtime permissions (`CAMERA`, `RECORD_AUDIO`, location, `READ_MEDIA_*`, contacts, calendar, Bluetooth, phone state, overlay) with `<uses-feature ... android:required="false" />` in host `AndroidManifest.xml` (requested only on-demand by guests, never during onboarding).
  - Added `GuestSystemSettingsIntentRewriter` in `GuestSlotProcessRouter` to rewrite external system Settings Intents (`ACTION_APPLICATION_DETAILS_SETTINGS`, `ACTION_MANAGE_OVERLAY_PERMISSION`, `ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION`, `ACTION_MANAGE_WRITE_SETTINGS`, `ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`, `ACTION_APP_NOTIFICATION_SETTINGS`, `ACTION_CHANNEL_NOTIFICATION_SETTINGS`, `ACTION_APP_LOCALE_SETTINGS`) from `<guestPkg>` to `<hostPkg>` strictly when targeting the active guest itself, leaving third-party packages untouched.

### Fixed
- **AOSP `LoadedApk` `sharedLibraryInfos` Propagation (`org.apache.http.legacy`)**: Added `SharedLibraryInfoAccessor` in `GuestEnvironmentBuilder` to merge host `ApplicationInfo.sharedLibraryInfos` into guest `ApplicationInfo`, resolving `NoClassDefFoundError` (e.g., `org.apache.http.params.BasicHttpParams` in QQ `v9.3.25`) on Android 15–17 AOSP `LoadedApk` classloader creation.
- **Guest `ActivityInfo` `StealthPolicy` Propagation**: Forwarded active `GuestBootstrapReport.stealthPolicy` into `GuestSlotRuntimeCoordinator.resolveTargetActivityInfo` so `SandboxVirtualPackageDelegate` consistently reflects each process's effective stealth configuration.

### Changed
- Bumped `ModLabVersion` (`1.3.0` / `versionCode = 130`), `app` `versionName`, `sdk:hook-dsl` Maven publication (`com.modlab.sandbox:hook-dsl:1.3.0`), `samples/module-template`, `README.md`, and `docs/MODULE_DEV_GUIDE.md`.

---

## [1.2.1] - 2026-12-22

### Fixed
- **Prevent `START_STICKY` Zombie `StubService` WebView Lock Crashes (`crbug.com/558377`)**:
  - Clamped `VirtualActiveServices.onStartCommand` return value to `Service.START_NOT_STICKY` for pooled `StubService$PN` slots (after invoking guest `onStartCommand` normally) so Android `AMS` never silently auto-resurrects killed/stopped/reassigned slots as orphan processes holding WebView/SQLite locks (such as Coolapk `XGVipPushService` holding `webview_data.lock`).
  - Explicitly called `context.stopService(StubService$PN)` before `Process.killProcess` in `AndroidGuestProcessLauncher.terminateSlotProcess` to clear active/pending `ServiceRecord` entries cleanly.
  - Added short process-exit polling (≤ 300 ms) in `GuestLaunchOrchestrator.terminateStaleCachedSlotIfNeeded` before prewarming the same slot, eliminating false `DEAD_SLOT` retry races.
  - Added `ProcessSlotPool.adoptOrMarkRunning` so heartbeats from surviving slots after a host restart are adopted into `RUNNING` state instead of allocating a conflicting duplicate slot.
- **Reused-Slot Self-Healing Recovery & Splash Timeout (`ENG_PROC_TIMEOUT`)**:
  - Added `FLAG_ACTIVITY_NEW_TASK | FLAG_ACTIVITY_CLEAR_TASK` (stripping `FLAG_ACTIVITY_SINGLE_TOP` / `FLAG_ACTIVITY_REORDER_TO_FRONT`) in `StubActivityRecoveryHelper` so re-seated `mH.mCallback` retries never collapse into a no-op `START_TASK_TO_FRONT` on OEM ROMs (e.g. HyperOS / Android 16).
  - Reset `firstFrameNotified` in `GuestTaskDescriptionPatcher` when all guest activities destroy and re-seated `mH.mCallback` in `GuestSlotRuntimeCoordinator.onStubActivityFinished`.

### Changed
- Bumped `ModLabVersion` (`1.2.1` / `versionCode = 121`), `app` `versionName`, `sdk:hook-dsl` Maven publication (`com.modlab.sandbox:hook-dsl:1.2.1`), `samples/module-template`, `README.md`, and `docs/MODULE_DEV_GUIDE.md`.

---

## [1.2.0] - 2026-12-22

### Added
- **Native `RegisterNatives(BinderProxy.transactNative)` + Dynamic `IXxx$Stub` Loopback Engine**: Eliminates JDK dynamic proxies on `ServiceManager.sCache` / `sServiceManager` while preserving authentic `BinderProxy` instances, dynamically discovering system Java AIDL services via `ServiceManager.listServices()`, precompiling stubs into a single read-only cached DEX loaded via `PathClassLoader` (zero `InMemoryDexClassLoader`), and keeping full `engine:binder` rewrite logic and Xposed `XposedInternalBypass` recursion safety.
- **Genuine Kernel `android:isolatedProcess="true"` Stub Service Slots (`StubIsolatedService$I0..I3`)**: Auto-generates 4 real isolated service processes (`:iso0`..`:iso3`) running under authentic kernel `isolated_app` SELinux domain and `99000+` UID with minimal Hidden API exemption and transparent fallback to `isolated_deny_policy` for SAF-imported packages without world-readable host APK paths.
- **Unified Visible Code Paths & Non-Owned `SIGSYS` Handoff**: Added `StealthVirtualCodePath.resolveVisiblePaths` so `PackageManager`, `LoadedApk`, `/proc/self/maps`, `readlink`, and Native IO share a single canonical path view across real-install and synthetic layouts (preserving `realNativeLibDirSafe` guards); added `IsOwnedTrapSyscall` handoff in `seccomp_syscall_hook.cpp` so non-ModLab syscalls forward cleanly to guest `SIGSYS` handlers.
- **Per-Module Same-UID Sandbox Hosting, `PROP_CAP_SYSTEM` Compat & Static Local Routing**:
  - Added Room `MIGRATION_5_6` persisting per-module `hostingMode` (`HOST_DIRECT` default / `SANDBOX_SAME_UID` opt-in), `advertiseSystemCapCompat` (default `false`), and static Manifest `hasCustomContentProvider` detection.
  - Decoupled host-installed Xposed module managers from ordinary sandbox guests (default zero sandbox clone, transparent host `ContentProvider`/Broadcast/Activity pass-through, excluded from homepage/import picker/scope editor) while allowing opt-in single-module same-UID hosting with automatic sandbox copy cleanup upon reverting to `HOST_DIRECT` and zero impact on target guest `StealthPolicy`.
  - Added `ModuleCompatBottomSheet` M3 Expressive UI, Manifest-based static routing for `LOCAL_IMPORTED` modules, and stale uninstalled host-module pruning in `refreshHostModules()`.

### Fixed
- **Guest `ModLabXposedInterface.getFrameworkProperties()` Parity & Android 15–17 Freezer Keep-Alive**: Aligned guest-side `getFrameworkProperties()` with `ModLabXposedServiceHandler` (`PROP_CAP_REMOTE` default, per-module `PROP_CAP_SYSTEM` opt-in), filtered non-sandbox system packages (`android`/`system`) in `requestScope`, and retained an active `ContentProviderClient` to `SandboxIpcProvider` inside sandboxed module manager processes to prevent Android 15–17 Cached Apps Freezer `BR_FROZEN_REPLY` / `DeadObjectException` on `RemotePreferences` commits.
- **In-Sandbox App Update Hardening**: Added version/size/split verification (`matchesRealInstall`) so upgraded in-sandbox APKs are never shadowed by older host APKs; propagated `resolvedType` and `content://` MIME inspection in `GuestPackageInstallInterceptor`; implemented local `IBinder` interface recovery for `PackageInstallerProxy` virtual sessions; invalidated launch snapshots after upgrades.
- **Lock-Free `/proc` Virtualization & Stealth Hardening**: Extracted unified lock-free `proc_vfd_table` retaining `(fd, kind, tid)` across PLT and `seccomp`, normalized truncated anonymous ART reservation labels in `maps`/`smaps` without creating page holes, rewrote host `user_de` paths, masked `mounts` / `map_files/*`, preserved caller `errno`, aligned `stat`/`mountinfo` identities, hid host main process from guest `getRunningAppProcesses`, and replaced native Xposed unhook with crash-free logical detachment.
- **Background Service & Native Library Safety**: Gracefully degraded `BackgroundServiceStartNotAllowedException` in `ActivityManagerProxy.startService`, enforced strict exclusion of conflicting guest `libshadowhook*.so` in `NativeLibExtractor`, and preserved zero-LSPlant lazy loading when no modules target a guest app.

### Changed
- Bumped `ModLabVersion` (`1.2.0` / `versionCode = 120`), `app` `versionName`, `sdk:hook-dsl` Maven publication (`com.modlab.sandbox:hook-dsl:1.2.0`), `samples/module-template`, `README.md`, and `docs/MODULE_DEV_GUIDE.md`.

---

## [1.1.0] - 2026-12-13

### Added
- **Read-Only `android.os.SharedMemory` Large IPC Transport (`SandboxIpcPayloadCodec`)**: Transparently switches `SandboxIpcProvider` / `AndroidGuestIpcClient` responses above 128 KB from inline Binder strings to `PROT_READ`-locked `SharedMemory` file descriptors with bounded server-side reaper and strict client `unmap`/`close`, plus positive and 10 s negative-TTL caching on `fetchVirtualPackage`, eliminating Binder `DeadObjectException` on large multi-component apps (> 500 KB manifests such as WeChat, Coolapk, and Arknights).
- **`JobScheduler` / `WorkManager` Virtualization (`StubJobService$P0..P15`)**: Added `StubJobService` (`BIND_JOB_SERVICE`) manifest generation, Parcel-cloned `GuestJobInfoRewriter` (reversible 31-bit per-slot `jobId` bijection, non-persisted virtual jobs, `unwrapPendingJob`), `VirtualJobDispatcher` forwarding `onStartJob`/`onStopJob` to guest `JobService` instances, and `JobSchedulerProxy` integration.
- **Standard Android Framework Shared Library Support**: Declared optional `<uses-library android:name="org.apache.http.legacy" android:required="false" />` in host `AndroidManifest.xml` and appended available framework compatibility JARs (`/system/framework/org.apache.http.legacy.jar`) to guest `ApplicationInfo.sharedLibraryFiles` and `PathClassLoader` `dexPath` in `DefaultGuestEnvironmentBuilder`, resolving `NoClassDefFoundError` for legacy HTTP clients (such as Meituan).
- **Linux `PR_SET_DUMPABLE` Alignment for Debuggable Guests & `/proc` Thread Consistency**: Synchronized `prctl(PR_SET_DUMPABLE, 1)` during `DefaultNativeIoBootstrapStep` strictly when a guest APK's own manifest declares `ApplicationInfo.FLAG_DEBUGGABLE` (matching Android Zygote `/proc/self/mem` permissions without affecting release apps); unified `/proc/thread-self/*` and `/proc/{self,<pid>}/task/<tid>/*` filtering across PLT and `seccomp`, bridged cross-layer virtual FD masking in `readlink`, and added relative `dirfd` resolution to `seccomp` `readlinkat`.

### Fixed
- **Cold-Start First-Screen Exit (`START_TASK_TO_FRONT` / Splash→Main Transitions)**: Assigned per-target outer `action` (`buildActivityFilterAction`) for `StubComponentType.ACTIVITY`, stripped `FLAG_ACTIVITY_NEW_TASK` on outer stub intents for in-slot Activity-to-Activity launches without `CLEAR_TASK`/`MULTIPLE_TASK` (preserving original guest `EXTRA_TARGET_FLAGS`), and debounced `GuestTaskDescriptionPatcher.onLastActivityFinished` by 500 ms with generation checks, resolving cold-start first-screen exits on Quark Browser and Splash→Main router apps.
- **Android 15–17 Legacy Read-Only `Settings` Degradation**: Quietly returns an empty `Bundle()` in `ContentProviderProxy` when Android 15–17 rejects restricted legacy `GET_secure`/`GET_global`/`GET_system` keys on `settings` provider calls.
- **Host Package Hiding Exemption for Framework Provider Loader**: Exempted `ActivityThread.installProvider`/`installContentProviders` call frames in `SandboxStealthPackageHelper` so `StubContentProvider$PN` loads cleanly with zero `Unable to get context for package` warnings when package hiding is enabled.

### Changed
- Bumped `ModLabVersion` (`1.1.0` / `versionCode = 110`), `app` `versionName`, `sdk:hook-dsl` Maven publication (`com.modlab.sandbox:hook-dsl:1.1.0`), `samples/module-template`, `README.md`, `docs/MODULE_DEV_GUIDE.md`, and `docs/COMPATIBILITY_REPORT.md`.

---

## [1.0.1] - 2026-12-13

### Added
- **Dual-Layer Generic Guest Screen-Orientation Support**:
  - Generated frame-0 landscape stubs (`StubLandscapeActivity$P0..P15`, `android:screenOrientation="sensorLandscape"`, `android:hardwareAccelerated="true"`, `colorMode` in `configChanges`, and `windowLayoutInDisplayCutoutMode=shortEdges`) in `StubManifestGeneratorPlugin` and `engine:sandbox`.
  - Updated `StubIntentRewriter`, `GuestLaunchOrchestrator`, and `GuestSlotProcessRouter` to route guest Activities by priority (`translucent > landscape > standard`), eliminating portrait startup flashes and Unity/UE surface recreations.
  - Added `GuestActivityOrientationPatcher` (`onActivityPreCreated`) to synchronize exact Manifest `screenOrientation` values at runtime (skipping `UNSPECIFIED`, catching API 26–37 translucent `IllegalStateException`, and leaving guest `setRequestedOrientation()` unobstructed).
- **Explicit `Android/obb/<pkg>` Redirection**: Wired `guestExternalObbDir` through `SandboxPathLayout`, `SandboxIoRuleBuilder`, and `StealthProcRuleBuilder` reverse-`readlink` mappings for large-asset games.

### Fixed
- **POSIX `remove()` PLT Hook (`SharedPreferences` Persistence under Virtual `dataDir`)**: Added `HookRemove` (`"remove"`, expanding core POSIX hooks from 33 to 34) in `engine:native-io` (`posix_io_callbacks.cpp`). Previously, `java.io.File.delete()` / `Os.remove()` called libc `remove()` directly when `SharedPreferencesImpl.writeToFile()` cleaned up `*.xml.bak`, leaving stale backups that rolled back saved preferences (such as accepted privacy agreements in Coolapk) on every cold launch.
- **Concurrent `dlopen` RELRO TOCTOU `SIGSEGV` in `ElfGotPatcher`**: Lazily snapshots `/proc/self/maps` inside `OnLoadedElf` while `dl_iterate_phdr` holds `linker64`'s `g_dl_mutex` and confirms page writeability via `mprotect` in `WriteSlotWithExactProtRestore` before atomic GOT writes, eliminating write-permission faults during parallel native library loading.

### Changed
- Bumped `ModLabVersion` (`1.0.1` / `versionCode = 101`), `app` `versionName`, `sdk:hook-dsl` Maven version (`com.modlab.sandbox:hook-dsl:1.0.1`), and updated `docs/COMPATIBILITY_REPORT.md` with Arknights `v2.8.01` auto-landscape verification and Coolapk persistence regression results.

---

## [1.0.0] - 2026-12-13

### Added
- **Android `DT_ANDROID_RELA` (`APS2` SLEB128) + `R_AARCH64_ABS64` GOT Decoder**: Decodes packed Android relocations in `ElfGotPatcher` (`elf_android_rela.{h,cpp}`), covering `/system/lib64/libsqlite.so`'s `.data.rel.ro` (`aSyscall[]`) function-pointer table and eliminating `SQLITE_IOERR_FSTAT (1802)` under virtual `dataDir`.
- **Opt-In PLT `dl_iterate_phdr` & `dladdr` Path Virtualization**: Added `dl_stealth_hooks.{h,cpp}` (gated behind `ProcVirtualizer::IsEnabled()`, default OFF, scoped strictly to non-system guest `.so` libraries) with a process-lifetime stable string intern pool and native ARM64 C++20 unit test (`dl_stealth_hooks_test.cpp`).
- **Self-Healing `ActivityThread.mH.mCallback` Protection**: Automatically re-seats `ActivityThreadHandlerProxy` when guest SDKs overwrite `mH.mCallback` during `Application.onCreate()`, with fallback recovery in `StubActivityRecoveryHelper`.
- **Generic `dlopen` / `android_dlopen_ext` Virtual Path Redirection**: Routes absolute virtual paths through `PathRedirector` in `dlopen_plt_monitor.cpp` before forwarding to `linker64`, fixing `System.load()` / Facebook `SoLoader` (`lib-main/*.so`) under virtual `dataDir`.
- **Async-Signal-Safe Relative `dirfd` Resolution in `seccomp-bpf`**: Resolves non-`AT_FDCWD` relative paths via `/proc/self/fd/<dirfd>` in `seccomp_syscall_hook.cpp` and normalizes `Seccomp_filters:\t1` in `/proc/self/status`.

### Fixed
- **Cleartext HTTP Support for Guest Apps**: Added `android:usesCleartextTraffic="true"` to host `AndroidManifest.xml` so guest apps relying on cleartext HTTP image/media CDNs or local HTTP streams are not blocked by Android 15–17 default host policy.
- **Runtime `Process.setArgV0` / `sProcessName` Alignment**: Synchronizes `android.os.Process.setArgV0` and `sProcessName` alongside `mBoundApplication.processName` in `ActivityThreadStateBinder`, fixing Android 13–17 `Process.myProcessName()` returning the host stub slot name.
- **Local In-Process `ContentProviderHolder` Fast Path**: Skips remote cold-start polling in `ContentProviderColdStartHelper` when Android returns a local in-process holder (`provider == null`, `connection == null`, `noReleaseNeeded == true`), eliminating 5s `ENG_BINDER_PROVIDER_TIMEOUT` stalls.
- **Virtual `PathClassLoader` `dexPath`, Virtual `dataDir` & `HookRealpath` Bounds**: Passes canonical virtual `sourceDir`/`splitSourceDirs` to `PathClassLoader` and virtual `dataDir` when `spoofProcessAndCodePath` is active (opt-in); bounded `HookRealpath` reverse-rewriting when `resolved_path == nullptr` to prevent heap overflow; wired Settings `Native IO 调试日志` toggle into `SandboxHostIpcBridge`.

### Changed
- Finalized `ModLabVersion` (`1.0.0` / `versionCode = 100`), `app` `versionName`, `sdk:hook-dsl` Maven publication (`com.modlab.sandbox:hook-dsl:1.0.0`), `samples/module-template`, and release documentation for general availability.

---

## [1.0.0-rc1] - 2026-12-13

### Added
- **Unified Version & Framework Identity (`ModLabVersion`)**: Single source of truth (`1.0.0-rc1` / `versionCode = 100`) synchronized across `app`, `sdk:hook-dsl`, `ModLabXposedInterface`, `XposedServiceHostRegistry`, diagnostic JSON exports (`frameworkName` / `frameworkVersion` / `frameworkVersionCode`), and `samples/module-template`.
- **Settings About & Open-Source Attribution Section**: Added `AboutModLabSection` in `feature:settings` displaying release version, core engine stack (`LSPLT` / `LSPlant` / `ShadowHook` / `libxposed API 102`), third-party license acknowledgments, and non-root capability boundaries.
- **Open-Source Release Standard Files**: Added `LICENSE` (Apache-2.0), `NOTICE` (including LGPL-3.0 dynamic-linking compliance disclosure for `LSPlant`), `CHANGELOG.md`, `CONTRIBUTING.md`, and GitHub issue templates (`.github/ISSUE_TEMPLATE/bug_report.yml`, `app_compatibility.yml`).

### Fixed
- Guarded freshly allocated process slots against stale cached Linux processes (`GuestLaunchOrchestrator.terminateStaleCachedSlotIfNeeded`) and rejected cross-package prewarm/bootstrap inside occupied slots (`GuestSlotRuntimeCoordinator`), eliminating multi-app slot contamination (`Shared library already opened by ClassLoader`).
- Synchronized `feature:settings` engine health summary with the 3-state standby model (`引擎待命中 · 活跃进程槽 0/16`).

### Changed
- Refactored `feature:diagnostics` `ProcessSlotsTabContent.kt` by extracting `ProcessSlotRows.kt` so UI files adhere strictly to the 300-line soft target.
- Verified Clean Install (`adb uninstall` -> fresh Room v5 schema creation) end-to-end regression on Pixel 10 Pro XL (Android 17 / SDK 37) with `releaseVerify` R8 APK and 100% 16KB ELF alignment.

---

## [0.9.0-phase7b] - 2026-12-13

### Added
- **Opt-In Per-App ARM64 `seccomp-bpf + SIGSYS` Raw Syscall Interceptor**: Strictly disabled by default; when explicitly enabled per-app (`StealthPolicy.interceptRawSyscall`), installs a 56-instruction ARM64 BPF filter with fixed-PC trampoline and `libc.so` / `linker64` / `[vdso]` allowlist to intercept bare `svc #0` path & `/proc` syscalls (`openat`, `faccessat`, `faccessat2`, `newfstatat`, `readlinkat`, `statx`) via a 100% async-signal-safe handler and lock-free telemetry ring buffer.
- **Route C `sdk:hook-dsl` Maven Publishing & External Module Template**: Configured `maven-publish` (`com.modlab.sandbox:hook-dsl` with `sourcesJar` & POM) and added `samples/module-template` showcasing `libxposed API 102` + `libxposed-service` + `HookChainDsl` + `RemotePreferencesDsl`.

### Fixed
- Added `/data/data/` kernel `d_path()` bind-mount aliases in `StealthProcRuleBuilder` so guest APK and `.so` mappings in `/proc/self/maps` are rewritten cleanly rather than dropped by `hideTokens`.
- Zeroed stale trailing bytes on shortened `readlink` / `readlinkat` rewrites in `seccomp_proc_filter.cpp` and `proc_virtualizer.cpp`.
- Normalized `NoNewPrivs:\t0` in virtualized `/proc/self/status`.

---

## [0.8.0-phase7a] - 2026-12-13

### Added
- **Per-App Stealth Policy**: Room `MIGRATION_4_5` (`app_stealth_policies` table) + `AppStealthPolicySheet` allowing each `(packageName, userId)` instance to inherit global stealth settings or apply independent overrides.
- **Live Process Slot Manager**: Real-time 16-slot (`:p0..:p15`) snapshot stream in `feature:diagnostics` with per-slot PID/status display, single-slot termination, and one-tap stop-all.

### Fixed
- Aligned `VirtualComponentResolver`, `ActivityThreadStateBinder`, and `DefaultGuestApplicationLauncher` with AOSP component `enabled` filtering and `WrapperApplication` deferred `ContentProvider` installation semantics.

---

## [0.7.1-beta2] - 2026-12-13

### Fixed
- Bound guest `ClassLoader` onto `Intent` extras before inspection in `VirtualBroadcastReceiverWrapper`, `NewIntentTransactionUnwrapper`, `ActivityThreadHandlerProxy`, and `VirtualActiveServices` (preventing `BadParcelableException`).
- Hardened extracted/cached guest & module `.so` files as read-only for Android 17–18+ compliance (`Attempt to load writable file` eliminated).
- Rewrote `ActivityManagerProxy.getRunningAppProcesses()`, ensured `RECEIVER_EXPORTED` compatibility for `targetSdk < 34`, and added `IdempotentFinishGuard` in `GuestLaunchSplashActivity`.

---

## [0.7.0-beta1] - 2026-12-13

### Added
- SAF diagnostic JSON export & share (`DiagnosticsExportFormatter`), `RemotePreferencesDsl` in `sdk:hook-dsl`, `docs/MODULE_DEV_GUIDE.md`, root `README.md`, safe Release signing configuration, and GitHub Actions CI workflow.
- Mainstream Android 17 compatibility verified across WeChat, QQ, AlipayHK, Bilibili, Telegram, Clash Meta, MT Manager, and ZArchiver Pro.

### Fixed
- Added `NewIntentTransactionUnwrapper` for `singleTop` Activity `onNewIntent()` delivery and cross-activity `FLAG_ACTIVITY_SINGLE_TOP` stripping when sharing `StubActivity$PN`.
- Added `AppComponentFactory.instantiateClassLoader` support and pre-reinstall active slot termination.

---

## [0.6.0-phase6a] - 2026-12-12

### Added
- Per-instance sandbox storage statistics (`dataBytes` / `cacheBytes`), cache cleanup, and data reset in `feature:apps`.
- Hardened `NotificationManagerProxy` (`PendingIntent` rewriting + bitmap icon sanitization) and cross-container SAF picker / browser routing.
- Upgraded `samples/xposed-demo-module` with `XposedProvider` settings UI for full `libxposed-service` E2E regression.

---

## [0.5.0-phase5] - 2026-12-12

### Added
- Full `libxposed-service` (`IXposedService` API 102) automatic handshake inside sandboxed module processes, shared atomic `ModuleRemotePreferences` (inode + mtime + size reload), and one-tap host module import into sandbox.
- Two-phase `libxposed 102` lifecycle (`onModuleLoaded` -> `onPackageLoaded` -> `Application` bind -> `onPackageReady` -> `Application.onCreate`).
- Virtual broadcast custom-permission stripping, Android 14+ `getSentFromPackage()` fidelity, and static `<receiver>` cross-slot delivery.

---

## [0.4.0-phase3] - 2026-12-12

### Added
- R8 Release shrinking (`releaseVerify` build type), `ModLabIcons` replacement for `material-icons-extended`, offline real app icon caching with customizable sandbox badges, independent per-slot Recents cards (`taskAffinity`) with swipe-to-kill, and two-stage prewarmed launch (`METHOD_PREWARM_GUEST`).
- Multi-process guest isolation (up to 4 slots per app instance), cross-slot `ContentProvider` routing, and real-time Xposed module log streaming.

---

## [0.3.0-phase2b] - 2026-12-12

### Added
- Static C++20 `LSPLT` backend (`elf_got_patcher` + `dlopen_plt_monitor` + ARM64 `xpaclri` PAC support) as default `PltHookBackend`, removing `libbytehook.so` from default APKs.
- Pluggable `engine:stealth` module (`/proc` virtualization, original APK signature caching, package visibility filtering, virtual `/data/app` code path, and lazy Xposed runtime loading).

---

## [0.2.0-phase2a] - 2026-12-12

### Added
- Per-directory public storage sharing (`exemptPrefixes`), multi-instance app cloning (`userId > 0`, Room `MIGRATION_1_2`), and Zip-Slip-safe SAF sandbox data backup & restore (`SandboxDataBackupManager`).

---

## [0.1.0-phase1] - 2026-12-11

### Added
- Clean-room Android 15–17+ (`minSdk = 35`, `arm64-v8a`, 16KB Page Size) virtual container and Xposed engine baseline: 16-slot process pool, 23 type-based Binder proxies + `ServiceManagerFallbackHook`, `LSPlant` + `ShadowHook` + `.gnu_debugdata` ELF symbol resolver, `VirtualActiveServices`, `StubTranslucentActivity`, and Jetpack Compose Material 3 Expressive (`1.5.0+`) UI.
