# Contributing to ModLab Sandbox

感谢你对 **ModLab Sandbox** 的关注！本项目遵循严格的现代 Android（Android 15–17+、`arm64-v8a`、16KB Page Size）单向分层架构与工程质量门禁。

## 架构与编码红线

提交代码前请先阅读以下规范文档：

1. [AGENTS.md](AGENTS.md) — 模块边界、错误封装、依赖方向与文件行数约束总纲；
2. [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) — 运行时 6 步冷启动管线与引擎分层设计；
3. [docs/CODING_STANDARDS.md](docs/CODING_STANDARDS.md) — Kotlin / C++20 规范与 Material 3 Expressive UI 红线；
4. [docs/ERROR_HANDLING.md](docs/ERROR_HANDLING.md) & [docs/TESTING.md](docs/TESTING.md) — 结构化 `ModLabError` 与测试策略。

核心约束速览：
- **系统基线**：`minSdk = 35`、`arm64-v8a`、全部原生 `.so` 必须满足 **16KB (`0x4000`) 页对齐**，禁止引入 Android 5–14 历史分支或 32 位兼容包袱。
- **100% 通用容器实现**：禁止针对特定第三方 App、商业加固壳或闭源模块编写包名/类名硬编码特判。
- **单向依赖**：`feature/*` 禁止互相依赖、禁止穿透 `engine:api`；跨层 API 统一返回 `AppResult<T>` / `Flow<AppResult<T>>`。
- **代码体积**：Kotlin 单文件推荐 ≤ 300 行（硬上限 450 行）、单函数 ≤ 50 行、单个 `@Composable` ≤ 80 行；C++ 单文件 ≤ 400 行。

## 本地验证门禁（PR 必过）

请按**顺序**运行以下 Gradle 命令（避免并发触发 KSP / Lint 锁竞争）：

```bash
# 1. 代码格式化、Spotless、Detekt、Android Lint 与全部 JVM 单元测试
./gradlew spotlessApply verifyAll --no-daemon

# 2. 构建带 R8 混淆与资源压缩的验证包
./gradlew :app:assembleReleaseVerify --no-daemon

# 3. 校验全部 .so 的 16KB 页对齐（Windows PowerShell）
powershell -ExecutionPolicy Bypass -File ./scripts/verify_16kb_and_smoke.ps1 \
  -ApkPath ./app/build/outputs/apk/releaseVerify/app-releaseVerify.apk
```

## 提交规范

请遵循 [Conventional Commits](https://www.conventionalcommits.org/)（例如 `feat(engine-binder): ...`、`fix(native-io): ...`、`docs: ...`），每个 PR 请附带对应的 JVM 单元测试或真机验证日志。
