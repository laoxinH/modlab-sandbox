# ModLab External Xposed Module Template (`libxposed API 102`)

可直接复制的现代 `libxposed API 102` + `libxposed-service` 外部模块最小脚手架，零 Root 即可在 **ModLab Sandbox** 中自动激活管理页、同步 `RemotePreferences` 并在客体应用内生效。

## 目录结构

- `src/main/resources/META-INF/xposed/module.prop`：声明 `minApiVersion=102` / `targetApiVersion=102`
- `src/main/resources/META-INF/xposed/java_init.list`：声明 `XposedModule` 入口类全名
- `src/main/resources/META-INF/xposed/scope.list`：推荐目标应用包名（默认示例为 `com.modlab.sample.guest`）
- `TemplateHookModule.kt`：演示 `HookChainDsl`（`intercept` + `returnConstant`）与 `RemotePreferencesDsl`
- `TemplateXposedProvider.kt`：实现 `libxposed-service` `SendBinder` 握手并桥接 `IXposedService`
- `TemplateSettingsActivity.kt`：最小 Compose 管理页（展示框架激活状态并实时切换配置）

## 外部独立工程接入 `com.modlab.sandbox:hook-dsl`

1. 发布到本地 Maven（或在外部工程中配置 JitPack）：
   ```bash
   ./gradlew :sdk:hook-dsl:publishToMavenLocal
   ```
2. 在你独立项目的 `build.gradle.kts` 中引入依赖：
   ```kotlin
   repositories {
       mavenLocal()
       maven("https://jitpack.io")
       mavenCentral()
   }

   dependencies {
       compileOnly("io.github.libxposed:api:102.0.0")
       implementation("com.modlab.sandbox:hook-dsl:1.0.0-rc1")
       implementation("io.github.libxposed:interface:102.0.0")
   }
   ```
3. 构建模块 APK 并在 ModLab「模块」页导入即可体验完整零 Root 调试闭环：
   ```bash
   ./gradlew :samples:module-template:assembleDebug
   ```
