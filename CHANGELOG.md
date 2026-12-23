# Changelog

All notable changes to **ModLab Sandbox** are documented in this file.

The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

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
