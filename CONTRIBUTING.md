# ModLab Sandbox 开发规范与提交合并规范（CONTRIBUTING）

感谢你参与 **ModLab Sandbox** 的开发与共建！本文档定义了项目的**开发规范、分支策略、Commit 提交规范、PR 合并规范与必过质量门禁**，适用于所有人类贡献者与 AI Coding Agents。

> 架构总纲与模块地图请先阅读 [AGENTS.md](AGENTS.md)，深度技术文档见 [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)、[docs/CODING_STANDARDS.md](docs/CODING_STANDARDS.md)、[docs/ERROR_HANDLING.md](docs/ERROR_HANDLING.md) 与 [docs/TESTING.md](docs/TESTING.md)。

---

## 一、核心开发规范

### 1. 平台基线与架构红线

- **系统与 ABI**：仅面向 **Android 15–17+**（`minSdk = 35`、`compileSdk = 37`、`targetSdk = 35`）与 **`arm64-v8a`**。严禁引入 `Build.VERSION.SDK_INT < 35` 历史兼容分支或 32 位兼容包袱。
- **16KB 页对齐**：所有 Native `.so` 必须启用 `-Wl,-z,max-page-size=16384` 与 `-fvisibility=hidden`，严禁引入 4KB 未对齐预编译库；默认 `LSPLT` 构建产物中严禁出现 `libbytehook.so`。
- **100% 通用容器原则**：严禁针对特定第三方 App、加固壳或闭源模块编写包名/类名硬编码特判。所有适配必须沉淀为通用机制。
- **现代 Hook 技术栈**：
  - ART Hook 统一基于 **LSPlant + ShadowHook + `libxposed API 102`（`Chain` 拦截器签名）**，严禁引入旧版 Xposed API 82 / API 100 签名、Pine 或 SandHook。
  - Native IO 统一通过 `plt_hook_backend.h` 抽象，严禁在 POSIX 回调与规则代码中直接耦合特定 Hook 库头文件。
- **单向模块依赖**：
  - `feature/*` 之间禁止互相依赖；
  - `feature/*` 与 `core/*` 严禁依赖 `engine:sandbox`、`engine:binder`、`engine:native-io`、`engine:xposed`、`engine:stealth`，只能依赖 `engine:api`；
  - `core:model` 与 `core:error` 保持纯 JVM Kotlin，禁止依赖 Android SDK。
- **结构化错误处理**：跨模块公开 API 必须返回 `AppResult<T>` 或 `Flow<AppResult<T>>`，禁止跨层裸抛 `RuntimeException` 或空 `catch {}` 吞异常。
- **JNI 与 R8 安全**：新增 JNI `external` 桥接类时，必须在对应模块的 `consumer-rules.pro` 中补充 `-keep,includedescriptorclasses` 规则，确保 R8 混淆构建（`releaseVerify` / `release`）下符号可正常解析。

### 2. 代码规模与风格门禁

由 `Spotless (ktlint)`、`Detekt 2`、`Android Lint` 与 `clang-format` 强制校验：

| 维度                                      | 推荐值             | 硬性上限（门禁阻断） |
| :---------------------------------------- | :----------------- | :------------------- |
| Kotlin 单文件行数                         | ≤ 300 行          | **450 行**     |
| 普通函数行数                              | ≤ 35 行           | **50 行**      |
| 单个 `@Composable` 行数                 | ≤ 60 行           | **80 行**      |
| 函数参数个数 / 圈复杂度 / 嵌套深度        | ≤ 4 / ≤ 8 / ≤ 3 | **6 / 12 / 4** |
| Return 语句数（Detekt `ReturnCount`）   | ≤ 2               | **3**          |
| 单类方法数（Detekt `TooManyFunctions`） | ≤ 12              | **15**         |
| C / C++ 单文件行数                        | ≤ 300 行          | **400 行**     |
| 单行最大列宽                              | ≤ 100             | **120**        |

### 3. UI 与动效规范（Material 3 Expressive）

- 100% Jetpack Compose + `ModLabTheme`（`MaterialExpressiveTheme` + `MotionScheme.expressive()`）。
- `feature/*` 中禁止硬编码颜色、字号与魔法间距，一律复用 `MaterialTheme.colorScheme`、`MaterialTheme.typography`（含 `*Emphasized`）与 `ModLabSpacing`。
- 动效一律使用 `MaterialTheme.motionScheme`（Spatial / Effects 弹簧），禁止硬编码 `tween(300)` 等魔法时长。
- `feature/*` 页面严格按 `*Route.kt`、`*Screen.kt`、`*UiState.kt`、`*ViewModel.kt`、`components/*.kt` 分层拆分。

### 4. 安全与合规红线

- 严禁提交任何签名密钥（`*.jks` / `*.keystore`）、`local.properties`、个人 Token、测试 APK 或临时日志产物。
- **固定签名配置（本地开发与 GitHub Release 统一）**：
  - 维护者可在仓库外生成固定 PKCS12 正式签名文件（例如 `~/.android/modlab-release.jks`），并在被 `.gitignore` 忽略的 `local.properties` 中配置 `MODLAB_SIGNING_STORE_FILE`、`MODLAB_SIGNING_STORE_PASSWORD`、`MODLAB_SIGNING_KEY_ALIAS`、`MODLAB_SIGNING_KEY_PASSWORD`；同时在 GitHub Repository Secrets 配置对应的 `MODLAB_SIGNING_KEYSTORE_BASE64` 与其余 3 项密码/别名。
  - 配置后，本地 `debug` / `releaseVerify` / `release`（可通过 `MODLAB_SIGN_DEBUG_WITH_RELEASE=false` 关闭 `debug` 复用）与 GitHub Release 正式包均使用同一签名证书，可跨版本无缝覆盖升级；未配置密钥的外部贡献者与 PR CI 自动回退至默认 `debug` 签名，零配置即可编译。
- 引入第三方依赖必须核对开源许可证与 16KB 页对齐情况，并在 [NOTICE](NOTICE) 中同步更新归属声明。

---

## 二、Git 分支管理规范

- **`main` 主分支**：始终保持可编译、全门禁全绿、可随时打出 `releaseVerify` 验证包的状态。**严禁直接在 `main` 上开发或 `git push --force` 覆写 `main` 历史。**
- **所有变更必须从最新 `main` 拉出独立工作分支**，按以下前缀命名（全小写、连字符 `-` 分隔）：

| 分支前缀      | 适用场景                                       | 命名示例                                                              |
| :------------ | :--------------------------------------------- | :-------------------------------------------------------------------- |
| `feat/`     | 新功能开发                                     | `feat/native-crash-signal-recorder`、`feat/in-sandbox-app-update` |
| `fix/`      | Bug 修复与兼容性问题修复                       | `fix/hot-slot-instant-resume`、`fix/crash-log-viewer-search`      |
| `refactor/` | 不改变外部行为的架构/代码重构                  | `refactor/binder-arg-rewriter`                                      |
| `perf/`     | 启动耗时、内存、IO/Hook 性能优化               | `perf/lazy-xposed-bootstrap`                                        |
| `docs/`     | 规范、架构文档、README、CHANGELOG              | `docs/dev-and-git-guidelines`                                       |
| `test/`     | 补齐单元测试、真机自检样本                     | `test/slot-pool-concurrency`                                        |
| `chore/`    | 构建脚本、依赖升级、CI 配置                    | `chore/bump-agp-and-detekt`                                         |
| `exp/`      | 探索性技术预研（不可直接合入主干，需清洗重构） | `exp/seccomp-signal-prototype`                                      |

---

## 三、Commit 提交规范

本项目严格遵循 **[Conventional Commits 1.0.0](https://www.conventionalcommits.org/)** 规范：

```text
<type>(<scope>): <subject>

[可选正文：说明修改动机、核心实现思路与兼容性影响]

[可选脚注：如 Closes #123 或 BREAKING CHANGE: ...]
```

### 1. 标准 `type` 列表

- `feat`：新增用户可见功能或引擎能力
- `fix`：缺陷修复、闪退修复、兼容性修复
- `refactor`：代码重构（既非新增功能也非修 Bug）
- `perf`：性能优化
- `docs`：仅文档与注释变更
- `test`：新增或调整测试代码
- `build`：Gradle / CMake / NDK / 依赖版本变更
- `ci`：GitHub Actions 等 CI/CD 配置变更
- `style`：纯格式整理（不影响代码逻辑）
- `chore`：杂项维护任务

### 2. 推荐 `scope` 列表

按受影响模块填写，便于检索与生成 Changelog：

- 引擎层：`sandbox`、`native-io`、`binder`、`xposed`、`stealth`、`api`、`sdk`
- 应用与页面层：`app`、`apps`、`modules`、`diagnostics`、`settings`、`ui`、`designsystem`
- 基础设施：`core`、`data`、`build`、`ci`、`docs`

### 3. 提交质量要求

- **原子化提交**：一次提交只做一件清晰的事，不要把不相关的格式化、重构与新功能混在同一个 Commit 中。
- **标题简洁明确**：不超过 72 个字符，使用祈使语气，结尾不加句号。
- **示例**：
  - 推荐：`feat(diagnostics): add C++ native crash signal recorder and viewer entry`
  - 推荐：`fix(sandbox): resume hot running guest tasks via moveToFront`
  - 推荐：`docs(contributing): define development, commit, and merge standards`
  - 避免：`update code`、`fix bug`、`wip`、`修改了一些东西`

---

## 四、合并与 PR 规范

### 1. 合并前必过门禁（本地 + CI）

任何 PR 或分支在合入 `main` 前，**必须按顺序完整通过**以下检查（避免并发运行 Gradle 触发 KSP/Lint 锁竞争）：

```bash
# 1. 自动格式化 + 全量静态检查（Spotless + Detekt 2 + Android Lint）+ 全部 JVM 单元测试
./gradlew spotlessApply verifyAll --no-daemon

# 2. 构建 R8 混淆与资源压缩验证包
./gradlew :app:assembleReleaseVerify --no-daemon

# 3. 校验 APK 内全部 .so 的 16KB (0x4000) 页对齐与零 libbytehook.so
# Windows PowerShell:
powershell -ExecutionPolicy Bypass -File ./scripts/verify_16kb_and_smoke.ps1 \
  -ApkPath ./app/build/outputs/apk/releaseVerify/app-releaseVerify.apk
```

涉及以下改动的 PR，**必须在 PR 描述中附带 Android 15–17 (`arm64-v8a`) 真机验证记录**：

- `engine:native-io`（C++ Hook / `/proc` 虚拟化 / `seccomp` / 信号处理）
- `engine:xposed`（LSPlant / ShadowHook / `libxposed 102`）
- `engine:binder` / `engine:sandbox` 启动管线与进程槽管理
- 关键 UI 交互变更（建议附实机截图）

### 2. 合并策略

- **GitHub PR 合入 `main`**：
  - 单主题细粒度提交较多（如反复修 CI / Review 修订）的 PR，优先使用 **Squash and Merge**，并在合并标题中遵循 Conventional Commits 规范。
  - 若分支内每个 Commit 都已保持原子化且通过测试，可使用 **Create a merge commit (`--no-ff`)** 保留清晰的特性边界。
- **本地主干合入（维护者）**：
  - 先同步最新 `main`，使用 `git merge --no-ff <branch>` 保留特性分支合并记录，合并完成后删除已合入的本地/远程临时分支（`git branch -d <branch>`）。
- **严禁事项**：
  - 严禁跳过 CI 检查（`verify-and-build` 必须全绿）强行合并；
  - 严禁向 `main` 执行 `git push --force`；
  - 严禁将包含未解决冲突标记、临时调试开关或硬编码测试路径的代码合入 `main`。

### 3. PR Review 检查清单

提交 PR 时请完整填写 [.github/PULL_REQUEST_TEMPLATE.md](.github/PULL_REQUEST_TEMPLATE.md)，评审人重点关注：

1. 是否违反 `AGENTS.md` 中的平台基线、16KB 对齐、单向依赖与通用容器红线；
2. 是否有新增单元测试覆盖核心路径与边界条件；
3. 错误是否结构化封装为 `ModLabError` / `AppResult`；
4. R8 混淆构建（`releaseVerify`）下反射/JNI/序列化是否完好。
