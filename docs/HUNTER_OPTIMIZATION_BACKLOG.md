# Hunter 优化剩余事项与阻塞项

> 分支：`feat/virtual-hunter-optimize`（`main` 保持 `705ff2d` 不变）
> 设备：Pixel 10 Pro XL / Android 17 / KernelSU（root）
> 本文记录当前未能完成或需要额外前置条件的事项，避免重复试错。

## 1. 本轮已完成（参考）

| 项 | 结论 | 提交 |
| --- | --- | --- |
| 宿主引擎 APK fd 被冒充成 guest APK，导致 `HunterCheckApkSignError / open fd cache error` | 修复：maps 仍改写宿主安装路径，`/proc/*/fd` readlink 不再改写宿主安装 APK/lib | `8871bf8` |
| 成功调用后 `errno` 被内部探测污染（ENOENT），Kernel Runtime 交叉视图报错 | 通用修复：PLT/syscall/SIGSYS 钩子在成功返回时恢复调用前 errno | `9c788f5` |
| `partition_stat_consistency_check` data_de 分区 dev 不一致 | 修复：按进程自身 mountinfo 动态取 dev | `8a32645` |
| seccomp SIGSYS readlink / NoNewPrivs 不一致 | 修复 | `3f6e27a` |
| maps 改写后 inode 与 guest APK 不一致 | 修复 | `3150fdb` |
| 标准 root/Xposed 路径探测直接命中 KernelSU/Magisk 路径钩子 | 通用修复：`/data/adb`、`/sbin/.magisk`、su、XposedBridge.jar、libxposed_art.so 统一重定向到永不创建的 `<sandbox>/deny` 命名空间 | `8f4c9e6` |

当前 Hunter 基线（8f4c9e6）：86–87 项（可选项偶发跳过）/ 高风险 6 / 未评估 3 / 不可用 0 / 超时 0。
本轮方案 1 实验已验证失败并回退，基线未改变。

## 2. 未完成 / 阻塞事项

### 2.1 find system server hook（架构级；方案 1 已实测关闭）

**现象**：Hunter 主进程该项为高风险（angry）。

**已定位判定点**（静态分析 `libhunter.so`）：

- `sub_37BD58` 中依次引用字符串：
  - `android/os/BinderProxy`
  - `android/os/ServiceManager`
  - `getService`
  - `(Ljava/lang/String;)Landroid/os/IBinder;`
- 调用链：`ServiceManager.getService(name)` → 对返回值做 `instanceof android.os.BinderProxy` 类型判定 → 不符即命中。
- 上层 `sub_78CEF0` 以 `find system server hook` 作为检查名上报，`sub_37C9C4` 生成证据文本。

**根因**：MODLAB 的 `ServiceManagerFallbackHook` / `AbstractBinderProxy.wrapBinder` 使用
`java.lang.reflect.Proxy` 生成实现 `IBinder` 的动态代理，替换 `ServiceManager.sCache` 与
`getService/checkService` 返回值。任何 `getClass()/instanceof BinderProxy` 检查必然命中。

**为什么不能“小修”**：
- `android.os.BinderProxy` 是 `final`，无法子类化；
- 动态代理类名、`instanceof` 结果都无法伪装；
- 只要 `getService` 返回代理对象，该检查就必过不去。

**可选方案（按风险排序）**：

1. **低风险半程（待验证）**：`getService/checkService` 返回真实 `BinderProxy`，把改写下沉到
   AIDL 接口层（`Stub.asInterface` / `queryLocalInterface`），由挂载在 `IInterface` 上的代理完成
   package/AttributionSource 重写。需要验证 LSPlant 能否稳定 hook `BinderProxy.queryLocalInterface`
   这一 native 方法，并对六应用回归。
2. **彻底方案（大改）**：原生层 hook `android_os_BinderProxy_transact`，在 Parcel 级别按
   transaction code 重写参数/回包，全程保留真实 BinderProxy 对象。需要建立 AIDL 布局知识库，
   工作量和回归风险都显著高于当前路径。
3. 不做：维持现状，接受该项高风险。

**结论（2026-12-18 更新）：方案 1 已实测关闭。**

本轮按“先做纯直通可行性验证”的方式实现并上机：Step 3 引导阶段提前调用
`XposedNativeBridge.initialize()`，用 LSPlant 挂钩
`android.os.BinderProxy#queryLocalInterface`，回调只返回 stock `null`（不改任何行为），
用于单独测量“LSPlant 提前初始化 + 一个系统方法 hook”本身的检测面。结果：

| 指标 | 基线（33f5bd6） | 本次纯直通 hook |
| --- | --- | --- |
| Hunter 总项 | 86–87 | **165** |
| 高风险 | 6 | **84** |
| Main / ISO / TWIN | 76 / 0 / 10 | 93 / 0 / 72 |
| 不可用 / 超时 | 0 / 0 | 0 / 0 |

扫描到 32 项时已出现 20 项高风险，Hunter 一旦检出 ART hook 就会展开大量
hook/ART/TWIN 检查项。证据：

- `tmp/hunter/overlay_stage1_scan1.png`（32 项 / 高风险 20）
- `tmp/hunter/overlay_stage1_hooklist.png`（62 项 / 高风险 37）
- `tmp/hunter/overlay_stage1_scan2.png`（165 项 / 高风险 84）
- `tmp/hunter/overlay_stage1_boot.txt`：
  `12-18 17:00:19.503 ... I ModLab:BinderBootstrap: BinderProxy interface overlay hook active`

因此：**任何依赖 LSPlant / ART 方法 hook 的 BinderProxy 伪装路线都会触发 Hunter 的 hook
检测扩展，方案 1 不可行。** 相关实验代码已完整回退，未提交到分支；`main` 仍未修改。

补充：从 `libhunter.so` 的 `0x84c7c8` 服务表（34 项、0x18 步长）解析出的探测名单为：

```text
window statusbar audio device_policy phone graphicsstats power search content user
media_session restrictions vibrator backup telephony.registry isub appwidget wifi
activity imms connectivity alarm isms usagestats mount jobscheduler appops location
dropbox package iphonesubinfo clipboard account bluetooth_manager
```

其中 `activity/package/window/appwidget/wifi/connectivity/alarm/jobscheduler/appops/
user/content/mount/imms` 都是当前必须在 binder 层代理的核心服务，说明“只放开个别
服务”也无法通过该检查。剩余可行路径只有方案 2（原生层
`android_os_BinderProxy_transact` 的 Parcel 级重写 + AIDL 布局知识库），属于架构重写，
需单独立项。

### 2.2 DEX/ART Artifact Integrity Mismatch（Deadly，需干净设备对照）

**现象**：`STRONG HIT (1) compiled artifact mapped from untrusted path: /oat/arm64/base.odex`。

**已定位**：
- `mappedArtifacts` 出现裸路径 `/oat/arm64/base.odex`；
- 主进程 raw maps 中 WebView odex 的 anon 标签被内核截断为
  `[anon:dalvik-ElfFile reservation ...view-zulHewvLOn-sgJr2urXKRA==/oat/arm64/base.odex]`；
- Hunter 的解析把截断前缀丢弃后得到 `/oat/arm64/base.odex`，判为 untrusted；
- Hunter 自身 APK 的 odex/vdex `exists=true`、ELF 合法、inode/uid/gid 正常。

**待办**：用同版本 Hunter 在**干净设备**（无 root、无沙盒）跑同项。
- 若干净设备同样命中 → Hunter 自身误报（WebView 截断标签），不修；
- 若干净设备通过 → 再评估 maps anon label 过滤/规范化，并做六应用回归。

### 2.3 Attestation Binding Integrity Broken（Deadly，独立轨道）

硬件密钥证明/Play Integrity 绑定校验，涉及 keybox、设备证书链、GMS 交互。
不属于路径/stat/proc 修复范围，需单独立项，且必须先确定目标设备的 keybox 状态。

### 2.4 Check Root For SideChannel（设备环境，neutral 警告）

`Side-Channel Detected: KernelSU Installed (High Latency) ratio0:13.12 ratio1:14.28`。
该项在 Hunter 汇总中显示为 **neutral（中性）**，不计入 6 项高风险。

本轮已加入标准 root/Xposed 路径的 deny 重定向（`8f4c9e6`）后复测：
`ratio0 13.277983 → 13.122249`、`ratio1 14.130381 → 14.275061`，基本不变。
说明该检查不是对 `/data/adb`、`su`、`libxposed_art.so` 等标准路径的
`access/stat` 时延采样，而是更底层的时序统计（`libhunter.so` 中对应函数
`0x3a40c0–0x3a44a0` 为大量浮点统计计算）。结论：保持设备环境项，不在沙盒内继续优化。

### 2.5 Kernel Runtime Consistency Incomplete ×2（部分修复，剩余为设备级限制）

已抓到详情：此前 `Seccomp/NoNewPrivs/Dumpable` 的 raw 视图 value 正确但 `errno=2(ENOENT)`，
`kill/ptrace` 成功路径同样带 `errno=2`。根因是钩子内部探测（mountinfo/stat 对齐/虚拟 fd）
在成功返回前污染了线程 errno，已由 `9c788f5` 通用修复。

修复后复测：raw 视图 `errno` 全部归零（`Seccomp/NoNewPrivs/Dumpable/self kill/ptrace` 均为 `errno=0`）。
该项仍报 `Incomplete`，剩余唯一不可用字段是：
`uname ... proc=<unavailable>`（uname 的 procfs 来源，即 `/proc/sys/kernel/osrelease` 一类节点）。
该节点在未受信任应用上下文本来就常被 SELinux 拒绝，预计干净设备同样不可读，因此不再为它构造宽松 proc 源。
本轮补充设备实测（2026-12-18）：

- `adb shell`（uid 2000）与 `run-as com.modlab.sandbox` 读取
  `/proc/sys/kernel/osrelease`、`/proc/version`、`/proc/sys/kernel/version`、
  `/proc/cmdline` 均返回 `Permission denied (EACCES)`；
- 同一设备 `su -c cat /proc/sys/kernel/osrelease` 可读，返回
  `6.6.127-android15-8-g91d825611104-ab16252310-4k`，与 `uname` 一致。

说明该 ROM（Android 17 / Pixel 10 Pro XL / KernelSU）对非 root 进程封禁了 kernel
identity proc 节点。**不伪造 `/proc/sys/kernel/osrelease` 内容**：在 SELinux 策略层
该文件对普通 app 本应不可读，若沙盒单独返回内容会造成“文件可读但策略应拒绝”的
不一致视图，反而是可检测信号。该项待干净设备对照后关闭。

### 2.6 ART profile 写入失败与 `Checksum mismatch for dex base.apk` 噪声（低优先，非安全）

现象：
```
W dlab.sandbox:pN: Checksum mismatch for dex base.apk
W dlab.sandbox:pN: Could not merge the profile. Clearing the profile data.
W dlab.sandbox:pN: Failed to create temp profile file for /data/misc/profiles/cur/0/<pkg>/primary.prof: No such file or directory
```
- 该 `Checksum mismatch` 来自 ART `ProfileSaver`，不是 APK 完整性检查；
- 沙盒 `profiles/cur|ref/0/<pkg>` 目录已存在且启动时会补建，但 helper 进程仍报 ENOENT；
- 初步怀疑 profile saver 线程早于 native-io redirect 安装，或 redirect 未覆盖其临时文件路径。

非安全问题，暂不投入；若后续要清理，先确认失败进程的 redirect 安装时序。

### 2.7 Xposed 复验口径

Hunter 内 `loadedModules=0` 不能判定 LSPlant 回归（作用域未授权给 Hunter）。
样本 `com.modlab.sample.guest` 已验证：
```
LSPlant initialized successfully
loadedModules=1
banner=HOOKED_BY_TEMPLATE_REMOTE_PREFS_102 remote=REMOTE_CP_OK
```
后续验收统一用该样本，不依赖 Hunter。

### 2.9 干净设备对照基线（2026-12-18，已接入）

对照设备：Xiaomi 2410DPN6CC / Android 16 (SDK 36) / HyperOS `BP2A.250605.031.A3` /
`user/release-keys` / 无 `su`。同一 Hunter 6.72，**直接启动、不经过 MODLAB 沙盒**。

| 指标 | 干净 Xiaomi A16 | Pixel A17 沙盒（8f4c9e6） |
| --- | --- | --- |
| Hunter 总项 | 155 | 86–87 |
| 高风险 | 3 | 6 |
| 未评估 | 3 | 3 |
| 不可用 / 超时 | 0 / 0 | 0 / 0 |
| Main / ISO / TWIN | 105 / 30 / 20 | 76 / 0 / 10 |
| 总体判定 | **绿色（未发现风险）** | 红色 |

结论：干净设备同样会出现 3 项高风险，但集中在 ISO/TWIN 子扫描，不影响总体
绿色判定；沙盒的 6 项高风险全部落在 Main。**不同 OEM/OS 版本的绝对项数不可直接横向
比较**，后续 DEX/ART 对照应优先使用同版本 Pixel 干净机，或至少先抓取干净 Xiaomi
的 3 项高风险名称后再判断。

补充实测（两机一致的部分）：
- Pixel shell 可读 `/proc/version`；`/proc/sys/kernel/{version,osrelease}` 均 EACCES；
- Xiaomi shell 可读 `/proc/version`；`/proc/sys/kernel/{version,osrelease}` 均 EACCES；
- 两机 **app 上下文**（`run-as com.modlab.sandbox`）读 `/proc/version` 均 EACCES。

因此 Kernel Runtime 的 `proc` 字段不能简单等同于“读 `/proc/version`”，
干净 Xiaomi 的 `Kernel Runtime Consistency Check` 为绿色也不能直接证明沙盒该项是
误报；仍需同版本干净机或抓取该项原始字段后再定位。**继续不伪造 proc 内容。**

### 2.8 标准 root/Xposed 路径 deny 重定向（本轮已完成）

**实现**：`SandboxIoRuleBuilder` 新增 `addRootArtifactHidingRules`，把
`/data/adb`、`/sbin/.magisk`、`/system/bin/su`、`/system/xbin/su`、
`/system/sbin/su`、`/vendor/bin/su`、`/system/framework/XposedBridge.jar`、
`/system/framework/ZposedBridge.jar`、`/system/lib/libxposed_art.so`、
`/system/lib64/libxposed_art.so` 映射到 `<sandboxRoot>/deny/<leaf>`。该目录永不创建，
因此 guest 侧 `stat/access/open` 走正常文件系统快速 ENOENT，不再进入 KernelSU/Magisk
的路径钩子；在干净设备上这些路径同样是 ENOENT，行为一致。

**验证**：
- `:engine:native-io:testDebugUnitTest` 新增规则/边界测试；
- 六应用冒烟全部 `fatal=0`；
- `com.modlab.sample.guest` Xposed 样本文档通过（`loadedModules=1`）；
- Hunter 86 项 / 高风险 6 / 未评估 3 / 0 / 0，基线不变；
- 运行时 seccomp 规则数 `rules=29`（上限 32，仍有余量）。

**未解决**：该路径隐藏不能改善 2.4 的时序统计项（见上）。

### 2.10 `lsplant::UnHook` 触发 ART `JniIdType::kIndices` 崩溃（已修复，待长期回归）

**现象**：Android 17（Pixel 10 Pro XL，KernelSU）上，酷安加载净化模块后 20–150ms 内出现
`ucrash-core: native crash signo:11`，随后 ART `SuspendThreadByPeer timed out` /
`SuspendAll timeout`，10s 后 `FATAL Failed to abort culprit thread`。debuggerd 栈落在
`nativeSetInterceptionEnabled -> dl_iterate_phdr -> ElfGotPatcher`。A/B 对照：禁用净化模块
正常；启用模块（业务项全关）仍崩。模块 bootstrap 显示 `runtimeWatcherTotalUnhooked=8`、
`attachHookRetired reason=handoffComplete`。

**根因**：`lsplant::UnHook` 内部 `JNI FromReflectedMethod(backup)` 在 `JniIdType::kIndices`
下会破坏 ART。模块 handoff 后频繁 retire/rearm，正好踩中该路径。

**修复**（`6b43bcb fix(xposed): logically detach hook interceptors without native unhook`）：
`ManagedHookHandle.unhook()` 只执行 `slot.removeEntry(entry)`，不调用 backend.unhook；
`HookSlot.onNativeCallback` 在 entries 为空时直接 `invokeExecutable(backup, ...)` 直通。

**验证（2026-12-18）**：
- 酷安 + 净化模块开启：`loadedModules=1`，首页信息流、帖子详情、评论区正常；
  `runtimeWatcherTotalUnhooked=16`，无 SIGSEGV / SuspendAll / culprit abort；
- 模块日志仍自报 `state=DEGRADED missingRequired=[core:splashHook, core:splashDecision]`、
  `splash decision candidates=0`，属模块自身 splash 决策覆盖不足，与崩溃修复无关；
- `com.modlab.sample.guest`：`loadedModules=1`、`banner=HOOKED_BY_TEMPLATE_SDK_102`、
  `io=OK`、`remote=REMOTE_CP_OK`；
- 六应用冷启：酷安 / QQ / 微信 / 网易云 / 明日方舟 / 迅雷 全部 `strict_fatal=0`、
  `displayed>=2`、`bootstraps>=1`（迅雷需在 `pm clear` 后重新导入 APK）；
- `:engine:xposed:testDebugUnitTest`、`spotlessCheck`、`detekt` 全绿。

**剩余风险**：
- 逻辑摘钩保留 ART HookSlot 与 backup，native 资源在进程存活期间不释放；distinct target
  数量持续增长时槽位只增不减，后续可评估上限/复用策略；
- `totalHookedTargets()` 语义改为“有活跃 entry 的 slot”，诊断页计数与 native 实际 hook
  数不再等价；
- 净化模块 splash 决策 `UNAVAILABLE` 需单独做模块侧兼容，不在本轮范围；
- 21:47 观察到一次无崩溃的 slot 重建（pid 27774→31796），未复现，暂按 slot 生命周期回收记录。

## 3. 每轮修复的固定验收动作

1. `:engine:<module>:testDebugUnitTest` + `spotlessCheck` + `detekt`
2. `:app:assembleDebug` 并安装到测试机
3. 六应用冒烟：酷安 / QQ / 微信 / 网易云 / 明日方舟 / 迅雷
   （`am force-stop` → `SandboxShortcutLaunchActivity` → 15s 截图 + `FATAL` 计数）
4. `com.modlab.sample.guest` Xposed 探针
5. Hunter 全量扫描，记录 87/86 项、高风险、未评估、不可用、超时

## 4. 证据索引

- `tmp/hunter/reg5_*.png`、`tmp/hunter/reg5_logs/*.txt`
- `tmp/hunter/fd2_scan2.png` / `fd1_scan3.png`
- `tmp/hunter/dex_detail2..6.png`
- `tmp/hunter/hook_detail*.png`
- `tmp/hunter/xp_sample1.png`、`tmp/hunter/xp_sample_log.txt`
- `tmp/hunter/hunter_call.txt`、`tmp/hunter/hookfn.txt`（`libhunter.so` 静态交叉引用导出）
- `tmp/hunter/overlay_stage1_scan2.png`、`overlay_stage1_hooklist.png`、
  `overlay_stage1_scan1.png`、`overlay_stage1_boot.txt`（方案 1 失败证据）
- `tmp/hunter/sidech_dis.txt`、`sidech_fn.txt`（`libhunter.so` Side-Channel 相关函数反汇编）
- `tmp/hunter/deny_scan2.png`（86/6 复测）、`deny_sidech_detail2.png`（deny 后时序比率）、
  `tmp/hunter/xp_after_deny.txt`（Xposed 复验）
