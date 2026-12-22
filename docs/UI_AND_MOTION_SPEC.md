# ModLab Sandbox UI 与全局动效规范（Pixel Android 17 M3 Expressive）

本规范以 **Pixel Android 17 原生 Material 3 Expressive** 为标杆，定义全 App 的色阶层级、组件选型、通俗文案体系、高阶选项说明弹窗与全局动效分层。所有 `feature/*` 与 `app/` UI 开发均须严格遵守。

---

## 1. Surface 色阶与视觉层次

| 层级 | Material 3 Token | 适用范围 |
| :--- | :--- | :--- |
| 页面画布底色 | `MaterialTheme.colorScheme.surfaceContainer` | 四大主 Tab `Scaffold` 与首次引导页画布 |
| 分组圆角卡片 | `MaterialTheme.colorScheme.surfaceContainerLowest` | `ModLabSegmentedListItem`、独立设置卡片、诊断指标卡片、应用/模块卡片 |
| 滚动吸顶顶栏 | `surfaceContainer` → `surfaceContainerHigh` | `ModLabCollapsingTopAppBar`（`MediumTopAppBar`） |
| 左侧图标底托 | `ModLabTonalIconBadge`（40dp 圆形底托） | 按功能域区分语义色（`PRIMARY` 外观、`SECONDARY` 存储、`TERTIARY` 隐身与防检测、`NEUTRAL` 引擎/诊断、`ERROR` 实验性/告警） |

---

## 2. 控件选型与交互红线

1. **顶栏与刷新**：
   - 四大主 Tab 统一使用 `ModLabCollapsingTopAppBar`（`MediumTopAppBar` + `exitUntilCollapsedScrollBehavior()`），滚动时副标题平滑渐隐并收折为紧凑顶栏。
   - 模块页使用 M3 `PullToRefreshBox` 下拉刷新 + 顶栏单刷新入口，不再在底部悬浮栏堆叠重复按钮。
2. **主操作与导航**：
   - 应用页、模块页主操作统一使用右下角 M3 **`ExtendedFloatingActionButton`**（随列表滚动自动收缩/展开），彻底移除与底栏冲突的“双底栏”悬浮工具条。
   - 诊断中心多子页统一使用 M3 **`PrimaryTabRow` + `HorizontalPager`**，支持点击与左右滑动双向同步。
   - 全局导航统一基于 `ModLabAdaptiveNavigationScaffold`（`NavigationSuiteScaffold`），完整适配 Edge-to-Edge `WindowInsets`。
3. **布尔开关与分段控件 100% 统一**：
   - 全站布尔开关一律使用 `ModLabExpressiveSwitch`（带 Check 图标的 M3 `Switch`），**严禁**使用宽大的 `FilledTonalToggleButton("已开启/已关闭")`。
   - 全站单选分段控件一律使用 `ModLabSingleChoiceSegmentedRow`（`SingleChoiceSegmentedButtonRow`）。
4. **渐进披露与防误触**：
   - 复杂配置（公共文件夹共享、5 项隐身细项、运行环境与开源致谢、单应用隐身、模块兼容选项）一律收口至 M3 `ModalBottomSheet` 或默认折叠区块；
   - **严禁**给不可点击的纯展示行设置 `onClick = {}` 假水波纹；
   - 高危/破坏性操作（恢复默认设置、清空应用数据、卸载沙盒应用）必须提供 M3 `AlertDialog` 二次确认。

---

## 3. 全 App 统一通俗术语与 `?` 说明弹窗

### 3.1 面向用户的统一术语表

| 统一术语 | 替代旧词 | 说明 |
| :--- | :--- | :--- |
| **沙盒应用** | 客体、虚拟应用、Guest | 所有面向普通用户的一级列表与弹窗文案 |
| **本机** | 宿主机 | 如「从本机应用导入」「本机直连」（仅技术细节/诊断 JSON 允许保留专业词） |
| **隐身与防检测** | 隐蔽与反检测、隐身策略 | 设置页、单应用弹窗与模块提示统一 |
| **沙盒角标** | 虚拟图标角标 | 应用图标与快捷方式标识 |
| **公共文件夹共享** | 公共存储目录豁免 | 下载 / 相册 / 图片 / 文档互通 |
| **运行进程** | 客体槽位 | 诊断页进程列表内可附带槽位号（`:p0`–`:p15`） |

一级标题与副标题必须采用**结果导向大白话（1–2 行）**，不得堆砌 `PltHookBackend`、`POSIX`、`LSPLT`、`svc #0`、`prctl`、`SigningInfo` 等生僻词。

### 3.2 高阶选项 `?` 说明弹窗模板

所有涉及专业机制、兼容性权衡或需重启生效的选项，统一附加 `ModLabInfoIconButton` 并弹出 `ModLabOptionInfoDialog`（数据源沉淀在 `ModLabStealthOptionSpecs`），固定包含四段结构：
1. **作用说明**：大白话说明解决什么问题；
2. **使用建议**：语义胶囊标注（如 `推荐开启` / `按需开启` / `谨慎 · 建议按需开启` / `实验性 · 建议单应用开启`）；
3. **生效与影响**：是否需要重启沙盒应用、对性能或兼容性的影响；
4. **技术细节（弱化卡片展示）**：保留真实底层实现（如 LSPLT、LSPlant、seccomp、`PROP_CAP_SYSTEM`）。

---

## 4. 全局统一动效体系（`ModLabMotion`）

所有动效统一通过 `core/designsystem/motion/ModLabMotion.kt` 获取，100% 基于 `MaterialTheme.motionScheme`（`MotionScheme.expressive()`），**严禁硬编码 `tween(300)` 或散落毫秒数/弹簧参数**。

| 场景 | `ModLabMotion` API | 底层 Token |
| :--- | :--- | :--- |
| 顶层 Tab 切换（`NavHost`） | `tabEnterTransition` / `tabExitTransition` | `fastEffectsSpec()` 淡入淡出 + 方向感知微位移（`fastSpatialSpec()`） |
| 视图/状态切换（列表↔网格、安装态、角标预览） | `contentSwapTransform` | `fastEffectsSpec()` + 98%→100% `fastSpatialSpec()` 微缩放 |
| 多步骤引导切换（首次引导） | `stepSlideTransform` | `defaultEffectsSpec()` + 方向感知 `defaultSpatialSpec()` 滑入/滑出 |
| 折叠区块展开/收起（开发者选项、角标预览、错误横幅） | `expandSection` / `collapseSection` | `expandVertically(defaultSpatialSpec)` + `fadeIn(defaultEffectsSpec)` |
| 列表与网格项重排 | `Modifier.animateItem(fadeInSpec, placementSpec, fadeOutSpec)` | `listItemFadeSpec()` + `listItemPlacementSpec()` |
| 展开箭头旋转与微交互 | `animateChevronRotationAsState` / `spatialFloatSpec` / `effectsFloatSpec` | `fastSpatialSpec()` / `defaultEffectsSpec()` |

### 无障碍降级（Reduced Motion）
- `ModLabTheme` 自动读取系统 `Settings.Global.ANIMATOR_DURATION_SCALE`，当值为 `0f`（「移除动画」开启）时，通过 `LocalModLabReducedMotion` 向下透传 `true`；
- `ModLabMotion` 在 `reducedMotion == true` 时自动降级所有过渡为 `EnterTransition.None` / `ExitTransition.None` / `snap()`，确保无位移、零眩晕、即时响应。
