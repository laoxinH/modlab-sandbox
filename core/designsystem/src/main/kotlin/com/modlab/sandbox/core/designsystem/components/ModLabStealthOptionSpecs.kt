package com.modlab.sandbox.core.designsystem.components

/**
 * Unified plain-language copy and technical info specs for Stealth & Anti-Detection options,
 * shared between Settings and per-app Stealth configuration sheets so terminology stays 100% consistent.
 */
object ModLabStealthOptionSpecs {
    val globalStealth = ModLabOptionInfoSpec(
        title = "隐身与防检测",
        summary = "默认已开启推荐防护，可自动隐藏沙盒环境和模块痕迹，减少应用误判当前处于双开或虚拟环境。",
        recommendation = "推荐开启（默认）",
        impact = "修改后需重启对应沙盒应用才会生效；如个别应用兼容性异常，可在「沙盒应用」页为其单独调整。",
        technicalDetails = "按子策略启用 /proc 虚拟化、原包签名还原、包列表过滤、代码路径对齐与 Binder Stub 回环。",
        recommendationTone = ModLabIconTone.PRIMARY,
    )

    val lazyLoadXposed = ModLabOptionInfoSpec(
        title = "无模块时跳过 Xposed 加载",
        summary = "当某个沙盒应用没有启用任何 Xposed 模块时，完全跳过加载 Xposed 框架，让该应用像纯净容器一样运行。",
        recommendation = "推荐开启",
        impact = "显著提升无模块应用的启动速度，并彻底避免不必要的框架内存痕迹；不影响已勾选模块的正常生效。",
        technicalDetails = "未命中任何模块作用域时跳过初始化 libmodlab_xposed.so、LSPlant 与 ShadowHook。",
        recommendationTone = ModLabIconTone.PRIMARY,
    )

    val hideProcMaps = ModLabOptionInfoSpec(
        title = "隐藏内存与挂载痕迹",
        summary = "过滤沙盒应用读取系统内存列表和磁盘挂载信息时暴露出的沙盒目录与框架痕迹。",
        recommendation = "推荐开启",
        impact = "需重启沙盒应用生效；绝大多数场景稳定且几乎无性能损耗。",
        technicalDetails = "通过虚拟化 /proc/self/maps、smaps、mounts、mountinfo 与 fd/map_files 链接脱敏路径。",
        recommendationTone = ModLabIconTone.PRIMARY,
    )

    val spoofSignature = ModLabOptionInfoSpec(
        title = "还原原包应用签名",
        summary = "当沙盒应用校验自身安装签名时，返回它原本的正版安装包签名，防止触发签名不一致报错。",
        recommendation = "推荐开启",
        impact = "需重启沙盒应用生效；对登录、支付与第三方 SDK 校验兼容性有明显帮助。",
        technicalDetails = "在 PackageManager 代理层返回缓存的原 APK SigningInfo，并接管 hasSigningCertificate 校验。",
        recommendationTone = ModLabIconTone.PRIMARY,
    )

    val hideHostAndModules = ModLabOptionInfoSpec(
        title = "隐藏 ModLab 与模块列表",
        summary = "在沙盒应用查询本机已安装应用列表时，隐藏 ModLab 本体与 Xposed 模块，并伪装常规应用商店来源。",
        recommendation = "推荐开启",
        impact = "需重启沙盒应用生效；已生效的模块本身仍可正常访问自身配置。",
        technicalDetails = "过滤 PackageManager 已安装应用查询结果，并伪装 InstallSourceInfo 安装来源。",
        recommendationTone = ModLabIconTone.PRIMARY,
    )

    val spoofProcessAndCodePath = ModLabOptionInfoSpec(
        title = "伪装进程名与安装路径",
        summary = "让沙盒应用看到的自身进程名与安装包目录与正常系统安装保持一致，降低路径特征暴露。",
        recommendation = "谨慎 · 建议按需开启",
        impact = "需重启沙盒应用生效；极少数依赖特定本地库路径的加固应用如出现异常，建议在单应用设置中关闭此项。",
        technicalDetails = "对齐 prctl(PR_SET_NAME)、/proc/self/cmdline 与统一 /data/app 虚拟代码路径视图。",
        recommendationTone = ModLabIconTone.TERTIARY,
    )

    val interceptRawSyscall = ModLabOptionInfoSpec(
        title = "拦截底层系统调用",
        summary = "针对会绕过常规接口直接向系统底层发起探测的高强度加固或检测应用，补充最底层的路径与信息保护。",
        recommendation = "实验性 · 建议单应用开启",
        impact = "需重启沙盒应用生效；会略微增加文件读写开销，不建议全局常开，推荐仅在「沙盒应用」页为特定应用单独开启。",
        technicalDetails = "通过 ARM64 seccomp-bpf + SIGSYS 捕获裸 svc #0 文件与 /proc 系统调用，非自有调用安全交棒。",
        recommendationTone = ModLabIconTone.ERROR,
    )

    val xposedEngine = ModLabOptionInfoSpec(
        title = "Xposed 模块引擎",
        summary = "控制沙盒是否启用 Xposed 模块扩展能力。关闭后所有沙盒应用均不会加载任何 Xposed 模块。",
        recommendation = "推荐开启",
        impact = "修改后需重启沙盒应用生效；搭配「无模块时跳过 Xposed 加载」可在兼容与隐身之间取得平衡。",
        technicalDetails = "基于 LSPlant ART Hook 与 libxposed API 101–102（内置隔离的旧版 API 82–93 兼容层），提供模块异常隔离与作用域按需加载。",
        recommendationTone = ModLabIconTone.PRIMARY,
    )

    val nativeIoEngine = ModLabOptionInfoSpec(
        title = "文件隔离引擎",
        summary = "负责把每个沙盒应用的数据、缓存和文件读写隔离到独立空间，互不串号、互不污染本机数据。",
        recommendation = "推荐开启",
        impact = "这是沙盒多开与数据隔离的基础能力；关闭后沙盒应用可能无法正常读写自身数据目录，仅用于高级排错。",
        technicalDetails = "通过静态 LSPLT（PltHookBackend）重定向 POSIX 文件与目录系统接口。",
        recommendationTone = ModLabIconTone.PRIMARY,
    )

    val publicStorageSharing = ModLabOptionInfoSpec(
        title = "公共文件夹共享",
        summary = "允许沙盒应用直接读取或保存文件到本机的下载、相册、图片或文档文件夹，方便传图、存文件与导入导出。",
        recommendation = "按需开启",
        impact = "开启后重启对应沙盒应用生效；只会放行你勾选的公共文件夹，沙盒应用的账号与私有数据始终严格隔离。",
        technicalDetails = "将勾选的 /sdcard/<目录> 加入 Native IO 豁免前缀表，依赖系统的「所有文件访问」权限。",
        recommendationTone = ModLabIconTone.SECONDARY,
    )

    val moduleSameUidHosting = ModLabOptionInfoSpec(
        title = "沙盒同 UID 托管",
        summary = "把该模块的管理界面也放进沙盒内运行，让模块和目标沙盒应用拥有相同的系统身份，解决部分模块提示未授权、旧版模块读不到配置或同步失败的问题。",
        recommendation = "按需开启",
        impact = "开启后此模块在沙盒内的配置与本机桌面原版相互独立，请直接从模块卡片点击「管理页」修改配置；关闭后会自动清理沙盒副本并恢复本机直连。",
        technicalDetails = "将模块以轻量非隐身配置宿主模式部署在同 UID 槽位，" +
            "使跨进程 ContentProvider、Binder 与旧版 XSharedPreferences 读取均可直接命中同 UID 沙盒目录。",
        recommendationTone = ModLabIconTone.SECONDARY,
    )

    val moduleLegacyApiCompat = ModLabOptionInfoSpec(
        title = "旧版 Xposed 模块兼容（API 82–93）",
        summary = "该模块基于早期 Xposed 接口编写，现已通过隔离兼容层运行在沙盒的 LSPlant 引擎之上，未命中作用域时仍会保持零加载无痕迹。",
        recommendation = "需手动勾选作用域",
        impact = "旧版模块不包含自动推荐作用域，请先在「作用域」中手动勾选目标沙盒应用；" +
            "若模块带有独立配置页，可按需开启「沙盒同 UID 托管」并从卡片进入「管理页」保存设置。",
        technicalDetails = "兼容层解析 assets/xposed_init，桥接 de.robv.android.xposed.* 与 " +
            "XSharedPreferences（XmlPullParser）；暂不支持全局 XResources 资源替换。",
        recommendationTone = ModLabIconTone.TERTIARY,
    )

    val moduleSystemCapCompat = ModLabOptionInfoSpec(
        title = "完整框架能力兼容",
        summary = "部分新版模块会误把无 Root 沙盒识别成受限环境而拒绝同步设置，开启后可解除该限制让模块正常工作。",
        recommendation = "仅模块报错时开启",
        impact = "仅对当前模块生效，不影响其他模块与沙盒应用的隐身与隔离策略；修改后需重启目标沙盒应用。",
        technicalDetails = "对该模块的 IXposedService 与 XposedInterface 额外声明 PROP_CAP_SYSTEM 能力位（默认仅返回 PROP_CAP_REMOTE）。",
        recommendationTone = ModLabIconTone.TERTIARY,
    )
}
