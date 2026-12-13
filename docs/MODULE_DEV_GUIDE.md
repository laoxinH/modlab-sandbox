# ModLab Sandbox 现代 Xposed 模块开发指南（`libxposed API 102` + `libxposed-service`）

本指南面向希望编写**无需 Root 即可在 ModLab Sandbox 沙盒内运行、自动激活管理页并跨进程同步配置**的现代 Xposed 模块开发者。

- 可直接复制启动的最小外部脚手架：[`samples/module-template`](../samples/module-template)
- 完整端到端示范模块：[`samples/xposed-demo-module`](../samples/xposed-demo-module)

---

## 1. 协议与依赖基线

ModLab Sandbox 原生支持 **`libxposed API 102`** 与 **`libxposed-service` (`IXposedService` API 102)**，不支持历史 Xposed API 82。

在模块的 `build.gradle.kts` 中引入依赖（支持本地 `./gradlew :sdk:hook-dsl:publishToMavenLocal` 或 JitPack）：

```kotlin
repositories {
    mavenLocal() // 本地发布：./gradlew :sdk:hook-dsl:publishToMavenLocal
    maven("https://jitpack.io")
    mavenCentral()
}

dependencies {
    // 1. libxposed API 102（仅编译期依赖，运行时由 ModLab 沙盒注入）
    compileOnly("io.github.libxposed:api:102.0.0")

    // 2. 可选：ModLab 轻量 Hook & RemotePreferences Kotlin DSL（零三方依赖）
    implementation("com.modlab.sandbox:hook-dsl:1.0.0-rc1")
    // 仓库内多模块开发也可直接写：implementation(projects.sdk.hookDsl)

    // 3. 可选：若模块包含配置管理页并需要与框架通信，引入 libxposed-service AIDL 接口
    implementation("io.github.libxposed:interface:102.0.0")
}
```

---

## 2. 声明 `META-INF/xposed/` 元数据

在 `src/main/resources/META-INF/xposed/` 下提供 3 个标准文件：

1. **`module.prop`**（必填，声明 API 102）：
   ```properties
   minApiVersion=102
   targetApiVersion=102
   staticScope=false
   ```
2. **`java_init.list`**（必填，每行一个 `XposedModule` 入口类全名）：
   ```text
   com.example.mymodule.MyHookModule
   ```
3. **`scope.list`**（可选，推荐目标包名，用户可在 ModLab 作用域弹窗一键应用）：
   ```text
   com.modlab.sample.guest
   ```

---

## 3. 编写 Hook 入口与 `RemotePreferences` 读取（`sdk:hook-dsl`）

继承 `io.github.libxposed.api.XposedModule`，按场景区分两个标准生命周期回调：

- **`onPackageLoaded(param)`**：在客体 `Application` 实例化**之前**触发，适合 Hook `Application.attach` 或早期初始化逻辑。
- **`onPackageReady(param)`**：在客体 `Application.attach`、核心 `ContentProvider` 与静态 `<receiver>` 安装完成、且 `ActivityThread.currentApplication()` 已就绪后（`Application.onCreate` 之前）触发，适合绝大多数业务 Hook。

搭配 `sdk:hook-dsl`（`intercept` / `beforeCall` / `afterCall` / `returnConstant` / `remoteBoolean` / `remoteString`）：

```kotlin
package com.example.mymodule

import android.util.Log
import com.modlab.sandbox.sdk.hookdsl.findClassOrNull
import com.modlab.sandbox.sdk.hookdsl.findMethodOrNull
import com.modlab.sandbox.sdk.hookdsl.remoteBoolean
import com.modlab.sandbox.sdk.hookdsl.remoteNonBlankString
import com.modlab.sandbox.sdk.hookdsl.returnConstant
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface

class MyHookModule : XposedModule() {
    override fun onPackageReady(param: XposedModuleInterface.PackageReadyParam) {
        val targetClass = param.classLoader.findClassOrNull("com.modlab.sample.guest.GuestProbe") ?: return
        val method = targetClass.findMethodOrNull("getStatusBanner") ?: return

        val enabled = remoteBoolean(group = "demo_prefs", key = "custom_banner_enabled", defaultValue = false)
        val banner = if (enabled) {
            remoteNonBlankString("demo_prefs", "custom_banner_text", "HOOKED_WITH_REMOTE_PREFS_102")
        } else {
            "HOOKED_BY_MODLAB_LSPLANT_102"
        }

        returnConstant(target = method, constantValue = banner, id = "demo-banner")
        log(Log.INFO, "MyHookModule", "Applied banner=$banner on ${param.packageName}")
    }
}
```

> **提示**：通过 `log(priority, tag, msg)` 输出的日志会自动经 IPC 实时回流至 ModLab「诊断中心 → 模块日志」，可在模块卡片点击「日志」一键按包名过滤查看。

---

## 4. 接入 `libxposed-service`（在沙盒内零 Root 激活管理页）

若模块需要图形化配置页并实时读写 `RemotePreferences`、查看/申请作用域：

### 4.1 在 `AndroidManifest.xml` 声明管理页与握手 `ContentProvider`

```xml
<activity
    android:name=".MySettingsActivity"
    android:exported="true">
    <intent-filter>
        <action android:name="android.intent.action.MAIN" />
        <category android:name="android.intent.category.LAUNCHER" />
        <category android:name="de.robv.android.xposed.category.MODULE_SETTINGS" />
    </intent-filter>
</activity>

<provider
    android:name=".MyXposedProvider"
    android:authorities="${applicationId}.XposedService"
    android:exported="true"
    android:multiprocess="false" />
```

### 4.2 在 `MyXposedProvider.call()` 接收 `IXposedService` Binder

ModLab 沙盒在启动模块管理端时会自动探测声明了 `io.github.libxposed.service.XposedProvider` 或 `.XposedService` authority 的 Provider，并在进程内调用 `call("SendBinder", null, Bundle { putBinder("binder", serviceBinder) })`：

```kotlin
class MyXposedProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        if (method == IXposedService.SEND_BINDER) {
            val binder = extras?.getBinder("binder")
            val service = binder?.let { IXposedService.Stub.asInterface(it) }
            MyServiceHolder.attach(service)
            return Bundle()
        }
        return super.call(method, arg, extras)
    }
    // 其余 CRUD 方法返回 null / 0 即可
}
```

### 4.3 读写跨进程 `RemotePreferences`

- **读取**：调用 `service.requestRemotePreferences("demo_prefs")`，从返回 `Bundle` 的 `"map"` 键读取 `Map<String, Any?>`。
- **写入**：构造 `Bundle().apply { putSerializable("put", hashMapOf("custom_banner_enabled" to true)) }` 并调用 `service.updateRemotePreferences("demo_prefs", payload)`。
- ModLab 宿主会原子落盘并在客体进程通过 `BasicFileAttributes.fileKey()`（inode）+ 纳秒级 `lastModifiedTime()` 自动感知更新，无需重启宿主即可在下一次 Hook 读取生效。

---

## 5. 本地导入与真机调试闭环

1. 构建模块 APK（`./gradlew :samples:xposed-demo-module:assembleDebug`）。
2. 在 ModLab 宿主进入「模块」页，点击右下角 **本地导入模块 APK**。
   - 凡声明了管理页或 `XposedProvider` 的本地模块，ModLab 会**自动部署至沙盒虚拟空间**（卡片展示「沙盒内」+「管理页」按钮，且默认不在「应用」页混排）。
3. 打开模块开关、点击「作用域」勾选目标应用（可点击「一键应用推荐作用域」）。
4. 点击「管理页」在沙盒内修改配置，随后启动目标客体应用，在「诊断中心 → 模块日志」查看实时回流日志与 Hook 效果。
