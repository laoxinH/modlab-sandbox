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

当前 Hunter 基线：86–87 项（可选项偶发跳过）/ 高风险 6 / 未评估 3 / 不可用 0 / 超时 0。

## 2. 未完成 / 阻塞事项

### 2.1 find system server hook（架构级，暂不修）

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

**结论**：本轮不做代码修改，记录待排期。若要做，先做方案 1 的可行性验证（单测 + 六应用回归）。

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

### 2.4 Check Root For SideChannel（设备环境）

`Side-Channel Detected: KernelSU Installed (High Latency) ratio0:13.27 ratio1:14.13`。
这是设备 root（KernelSU）时序特征，不是沙盒差异；干净设备复测会自然变化。

### 2.5 Kernel Runtime Consistency Incomplete ×2（部分修复，剩余为设备级限制）

已抓到详情：此前 `Seccomp/NoNewPrivs/Dumpable` 的 raw 视图 value 正确但 `errno=2(ENOENT)`，
`kill/ptrace` 成功路径同样带 `errno=2`。根因是钩子内部探测（mountinfo/stat 对齐/虚拟 fd）
在成功返回前污染了线程 errno，已由 `9c788f5` 通用修复。

修复后复测：raw 视图 `errno` 全部归零（`Seccomp/NoNewPrivs/Dumpable/self kill/ptrace` 均为 `errno=0`）。
该项仍报 `Incomplete`，剩余唯一不可用字段是：
`uname ... proc=<unavailable>`（uname 的 procfs 来源，即 `/proc/sys/kernel/osrelease` 一类节点）。
该节点在未受信任应用上下文本来就常被 SELinux 拒绝，预计干净设备同样不可读，因此不再为它构造宽松 proc 源。
待办：干净设备对照确认；若干净设备也 Incomplete，则关闭该项。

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
