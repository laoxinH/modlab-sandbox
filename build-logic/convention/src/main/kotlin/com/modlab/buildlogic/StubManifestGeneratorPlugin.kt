package com.modlab.buildlogic

import com.android.build.api.dsl.LibraryExtension
import org.gradle.api.DefaultTask
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.TaskAction
import org.gradle.kotlin.dsl.configure
import org.gradle.kotlin.dsl.register

abstract class GenerateStubManifestTask : DefaultTask() {
    @get:Input
    abstract val slotCount: Property<Int>

    @get:OutputFile
    abstract val outputManifest: RegularFileProperty

    @TaskAction
    fun generate() {
        val slots = slotCount.get()
        val xml = buildString {
            appendLine("""<?xml version="1.0" encoding="utf-8"?>""")
            appendLine("""<manifest xmlns:android="http://schemas.android.com/apk/res/android">""")
            appendLine("    <application>")
            appendLine("        <!-- Auto-generated 16 process slots (P0..P${slots - 1}) by StubManifestGeneratorPlugin -->")
            val configChanges =
                "mcc|mnc|locale|touchscreen|keyboard|keyboardHidden|navigation|orientation|" +
                    "screenLayout|uiMode|screenSize|smallestScreenSize|fontScale|layoutDirection|density|colorMode"
            for (slot in 0 until slots) {
                val proc = ":p$slot"
                val slotLabel = "ModLab #${slot + 1}"
                val taskAffinity = "${'$'}{applicationId}.sandbox.slot$slot"
                appendLine(
                    """        <activity android:name="com.modlab.sandbox.engine.sandbox.stub.StubActivity${'$'}P$slot" """ +
                        """android:exported="false" android:process="$proc" """ +
                        """android:label="$slotLabel" """ +
                        """android:taskAffinity="$taskAffinity" """ +
                        """android:theme="@style/Theme.ModLab.StubLaunch" """ +
                        """android:hardwareAccelerated="true" """ +
                        """android:excludeFromRecents="false" android:autoRemoveFromRecents="true" """ +
                        """android:configChanges="$configChanges" />""",
                )
                appendLine(
                    """        <activity android:name="com.modlab.sandbox.engine.sandbox.stub.StubLandscapeActivity${'$'}P$slot" """ +
                        """android:exported="false" android:process="$proc" """ +
                        """android:label="$slotLabel" """ +
                        """android:taskAffinity="$taskAffinity" """ +
                        """android:theme="@style/Theme.ModLab.StubLaunch" """ +
                        """android:screenOrientation="sensorLandscape" """ +
                        """android:hardwareAccelerated="true" """ +
                        """android:excludeFromRecents="false" android:autoRemoveFromRecents="true" """ +
                        """android:configChanges="$configChanges" />""",
                )
                appendLine(
                    """        <activity android:name="com.modlab.sandbox.engine.sandbox.stub.StubTranslucentActivity${'$'}P$slot" """ +
                        """android:exported="false" android:process="$proc" """ +
                        """android:label="$slotLabel" """ +
                        """android:taskAffinity="$taskAffinity" """ +
                        """android:hardwareAccelerated="true" """ +
                        """android:excludeFromRecents="false" android:autoRemoveFromRecents="true" """ +
                        """android:theme="@android:style/Theme.Translucent.NoTitleBar" """ +
                        """android:configChanges="$configChanges" />""",
                )
                appendLine(
                    """        <service android:name="com.modlab.sandbox.engine.sandbox.stub.StubService${'$'}P$slot" """ +
                        """android:exported="false" android:process="$proc" """ +
                        """android:foregroundServiceType="specialUse">""" +
                        """<property android:name="android.app.PROPERTY_SPECIAL_USE_FGS_SUBTYPE" """ +
                        """android:value="ModLab virtual guest service" />""" +
                        """</service>""",
                )
                appendLine(
                    """        <service android:name="com.modlab.sandbox.engine.sandbox.stub.StubJobService${'$'}P$slot" """ +
                        """android:permission="android.permission.BIND_JOB_SERVICE" """ +
                        """android:exported="false" android:process="$proc" />""",
                )
                appendLine(
                    """        <provider android:name="com.modlab.sandbox.engine.sandbox.stub.StubContentProvider${'$'}P$slot" """ +
                        """android:authorities="${'$'}{applicationId}.sandbox.stub.p$slot" """ +
                        """android:exported="false" android:process="$proc" />""",
                )
            }
            appendLine("    </application>")
            appendLine("</manifest>")
        }
        val file = outputManifest.get().asFile
        file.parentFile.mkdirs()
        file.writeText(xml, Charsets.UTF_8)
    }
}

class StubManifestGeneratorPlugin : Plugin<Project> {
    override fun apply(target: Project) {
        with(target) {
            val generatedFile = layout.buildDirectory.file("generated/stub-manifest/AndroidManifest.xml")
            val genTask = tasks.register<GenerateStubManifestTask>("generateStubManifest") {
                slotCount.set(ProjectConfig.STUB_SLOT_COUNT)
                outputManifest.set(generatedFile)
            }

            extensions.configure<LibraryExtension> {
                sourceSets.named("main") {
                    manifest.srcFile(generatedFile.get().asFile)
                }
            }

            tasks.matching { it.name == "preBuild" }.configureEach {
                dependsOn(genTask)
            }
        }
    }
}
