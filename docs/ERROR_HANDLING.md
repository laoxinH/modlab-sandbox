# 统一错误处理规范（ERROR_HANDLING）

## 1. 核心原则

1. **禁止吞异常**：严禁出现空 `catch (_: Exception) {}` 或仅打 `Log.e` 却返回伪成功状态。
2. **禁止跨层裸抛 `RuntimeException`**：模块公开契约方法必须返回 `AppResult<T>` 或发射携带错误的状态。
3. **边界转换**：系统/第三方/JNI 异常必须在产生的边界处（如 Binder 代理、JNI Wrapper、Room DAO、SAF 流读取）立即映射为结构化的 `ModLabError`，附带错误码与诊断上下文 `context: Map<String, String>`。

---

## 2. 密封错误层级（`core:error`）

`ModLabError` 分为两大分支：

### A. 引擎错误（`EngineError`）
| 子类 | 错误码前缀 | 典型场景 |
| :--- | :--- | :--- |
| `EngineError.Binder` | `ENG_BINDER_*` | Binder 服务获取失败、目标方法签名缺失、参数改写异常 |
| `EngineError.NativeIo` | `ENG_IO_*` | `libmodlab_io.so` 加载失败、ByteHook 初始化/挂载失败、规则冲突 |
| `EngineError.Xposed` | `ENG_XP_*` | LSPlant 初始化失败、模块 `module.prop` 解析失败、目标 Hook 抛出异常 |
| `EngineError.Package` | `ENG_PKG_*` | APK 损坏、非 `arm64-v8a` 兼容、清单解析失败、安装目录写入失败 |
| `EngineError.Process` | `ENG_PROC_*` | 16 个进程槽全部耗尽、客体进程启动超时或异常崩溃 |

### B. 应用层错误（`AppError`）
| 子类 | 错误码前缀 | 典型场景 |
| :--- | :--- | :--- |
| `AppError.Permission` | `APP_PERM_*` | 缺少必要通知/存储授权 |
| `AppError.Storage` | `APP_STORE_*` | SAF `Uri` 不可读、磁盘空间不足、Room/DataStore IO 失败 |
| `AppError.Validation` | `APP_VALID_*` | 非法包名、空输入、重复作用域绑定 |
| `AppError.Unexpected` | `APP_UNEXP_*` | 兜底未预期异常（必须保留原始 `cause` 与堆栈） |

---

## 3. Native ↔ Kotlin 边界转换约定

- JNI 导出函数禁止直接向 Java 抛未受控 C++ 异常（必须 `noexcept` 或在边界 `try/catch`）。
- 统一返回结构化整型状态码（`0` 表示成功，负数对应固定错误码），Kotlin 侧在 `NativeIoBridge` / `XposedNativeBridge` 立即映射为 `EngineError.NativeIo` 或 `EngineError.Xposed`。

---

## 4. UI 层统一呈现策略

- **可恢复操作失败**（如导入单个损坏 APK、临时网络/IO 失败）：在页面底部通过 MD3 `Snackbar` 展示简明中文提示，并附带“查看详情”跳转诊断页。
- **引擎级降级/严重故障**（如 ByteHook 或 LSPlant 初始化失败）：在顶部展示持久 MD3 `ErrorBanner`，显示结构化 `error.code`，提供一键导出 JSON 诊断报告入口（`feature:diagnostics`）。
