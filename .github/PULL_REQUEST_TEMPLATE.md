## 变更摘要

<!-- 简明说明本次 PR 解决的问题或新增的能力 -->

## 变更类型

- [ ] `feat`: 新功能
- [ ] `fix`: 缺陷 / 兼容性修复
- [ ] `refactor`: 重构（无功能行为变更）
- [ ] `perf`: 性能优化
- [ ] `docs`: 文档与规范更新
- [ ] `test` / `build` / `ci` / `chore`: 测试与工程维护

## 架构与规范自检（必选）

- [ ] 严格遵守 [AGENTS.md](../AGENTS.md) 与 [CONTRIBUTING.md](../CONTRIBUTING.md)（`minSdk = 35`、`arm64-v8a`、单向模块依赖、100% 通用容器实现，无第三方包名硬编码特判）
- [ ] 单文件行数、函数行数、圈复杂度与 M3 Expressive 规范符合门禁要求（Kotlin ≤ 450 行、C++ ≤ 400 行）
- [ ] 若涉及 JNI / 反射 / 序列化，已检查并补齐 R8 `consumer-rules.pro` / `proguard-rules.pro` 规则
- [ ] 未包含任何签名密钥、`local.properties`、临时日志或未声明的三方二进制文件

## 验证记录

- [ ] `./gradlew spotlessCheck verifyAll --no-daemon` 通过
- [ ] `./gradlew :app:assembleReleaseVerify --no-daemon` 通过
- [ ] 16KB (`0x4000`) ELF 页对齐校验通过，且默认 `LSPLT` 构建不含 `libbytehook.so`
- [ ] Android 15–17 (`arm64-v8a`) 真机验证通过（如涉及引擎/UI 改动，请补充机型、系统版本及验证日志或截图）

<!-- 在此粘贴关键测试结果、真机型号或截图 -->
