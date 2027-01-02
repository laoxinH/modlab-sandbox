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

    @get:Input
    abstract val laneCount: Property<Int>

    @get:Input
    abstract val isolatedSlotCount: Property<Int>

    @get:OutputFile
    abstract val outputManifest: RegularFileProperty

    @get:OutputFile
    abstract val outputSources: RegularFileProperty

    @TaskAction
    fun generate() {
        val slots = slotCount.get()
        val lanes = laneCount.get().coerceAtLeast(1)
        val isolatedSlots = isolatedSlotCount.get().coerceAtLeast(0)
        val configChanges =
            "mcc|mnc|locale|touchscreen|keyboard|keyboardHidden|navigation|orientation|" +
                "screenLayout|uiMode|screenSize|smallestScreenSize|fontScale|layoutDirection|density|colorMode"
        val manifestFile = outputManifest.get().asFile
        manifestFile.parentFile.mkdirs()
        manifestFile.writeText(buildManifest(slots, lanes, isolatedSlots, configChanges), Charsets.UTF_8)
        val sourceFile = outputSources.get().asFile
        sourceFile.parentFile.mkdirs()
        sourceFile.writeText(buildLaneSources(slots, lanes), Charsets.UTF_8)
    }

    private fun buildManifest(slots: Int, lanes: Int, isolatedSlots: Int, configChanges: String): String = buildString {
        appendLine("""<?xml version="1.0" encoding="utf-8"?>""")
        appendLine("""<manifest xmlns:android="http://schemas.android.com/apk/res/android">""")
        appendLine("    <application>")
        appendLine(
            "        <!-- Auto-generated ${slots} process slots (P0..P${slots - 1}) " +
                "and ${lanes - 1} extra component lanes per slot by StubManifestGeneratorPlugin -->",
        )
        for (slot in 0 until slots) {
            val proc = ":p$slot"
            val slotLabel = "ModLab #${slot + 1}"
            val taskAffinity = "${'$'}{applicationId}.sandbox.slot$slot"
            appendLine(activityEntry("StubActivity${'$'}P$slot", proc, slotLabel, taskAffinity, configChanges))
            appendLine(
                activityEntry(
                    "StubLandscapeActivity${'$'}P$slot",
                    proc,
                    slotLabel,
                    taskAffinity,
                    configChanges,
                    extra = """android:screenOrientation="sensorLandscape" """,
                ),
            )
            appendLine(
                activityEntry(
                    "StubTranslucentActivity${'$'}P$slot",
                    proc,
                    slotLabel,
                    taskAffinity,
                    configChanges,
                    theme = "@android:style/Theme.Translucent.NoTitleBar",
                ),
            )
            for (lane in 1 until lanes) {
                appendLine(
                    activityEntry(
                        "StubLaneActivityP${slot}L$lane",
                        proc,
                        slotLabel,
                        taskAffinity,
                        configChanges,
                    ),
                )
                appendLine(
                    activityEntry(
                        "StubLaneLandscapeActivityP${slot}L$lane",
                        proc,
                        slotLabel,
                        taskAffinity,
                        configChanges,
                        extra = """android:screenOrientation="sensorLandscape" """,
                    ),
                )
                appendLine(
                    activityEntry(
                        "StubLaneTranslucentActivityP${slot}L$lane",
                        proc,
                        slotLabel,
                        taskAffinity,
                        configChanges,
                        theme = "@android:style/Theme.Translucent.NoTitleBar",
                    ),
                )
            }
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
                    """android:exported="false" android:grantUriPermissions="true" android:process="$proc" />""",
            )
        }
        if (isolatedSlots > 0) {
            appendLine(
                "        <!-- Auto-generated $isolatedSlots real isolatedProcess slots (I0..I${isolatedSlots - 1}) " +
                    "by StubManifestGeneratorPlugin -->",
            )
            for (isoSlot in 0 until isolatedSlots) {
                appendLine(
                    """        <service android:name="com.modlab.sandbox.engine.sandbox.stub.StubIsolatedService${'$'}I$isoSlot" """ +
                        """android:exported="false" android:isolatedProcess="true" """ +
                        """android:process=":iso$isoSlot" />""",
                )
            }
        }
        appendLine("    </application>")
        appendLine("</manifest>")
    }

    private fun activityEntry(
        suffix: String,
        proc: String,
        slotLabel: String,
        taskAffinity: String,
        configChanges: String,
        extra: String = "",
        theme: String = "@style/Theme.ModLab.StubLaunch",
    ): String =
        """        <activity android:name="com.modlab.sandbox.engine.sandbox.stub.$suffix" """ +
            """android:exported="false" android:process="$proc" """ +
            """android:label="$slotLabel" """ +
            """android:taskAffinity="$taskAffinity" """ +
            """android:theme="$theme" """ +
            """android:hardwareAccelerated="true" """ +
            """android:excludeFromRecents="false" android:autoRemoveFromRecents="true" """ +
            extra +
            """android:configChanges="$configChanges" />"""

    private fun buildLaneSources(slots: Int, lanes: Int): String = buildString {
        appendLine("// Generated by StubManifestGeneratorPlugin. Do not edit.")
        appendLine("package com.modlab.sandbox.engine.sandbox.stub")
        appendLine()
        for (slot in 0 until slots) {
            for (lane in 1 until lanes) {
                appendLine("class StubLaneActivityP${slot}L$lane : StubActivity() {")
                appendLine("    override val slotIndex: Int = $slot")
                appendLine("    override val laneIndex: Int = $lane")
                appendLine("}")
                appendLine()
                appendLine("class StubLaneLandscapeActivityP${slot}L$lane : StubLandscapeActivity() {")
                appendLine("    override val slotIndex: Int = $slot")
                appendLine("    override val laneIndex: Int = $lane")
                appendLine("}")
                appendLine()
                appendLine("class StubLaneTranslucentActivityP${slot}L$lane : StubTranslucentActivity() {")
                appendLine("    override val slotIndex: Int = $slot")
                appendLine("    override val laneIndex: Int = $lane")
                appendLine("}")
                appendLine()
            }
        }
    }
}

class StubManifestGeneratorPlugin : Plugin<Project> {
    override fun apply(target: Project) {
        with(target) {
            val generatedFile = layout.buildDirectory.file("generated/stub-manifest/AndroidManifest.xml")
            val generatedSources = layout.buildDirectory.file("generated/stub-components/StubLaneComponents.kt")
            val genTask = tasks.register<GenerateStubManifestTask>("generateStubManifest") {
                slotCount.set(ProjectConfig.STUB_SLOT_COUNT)
                laneCount.set(ProjectConfig.STUB_LANE_COUNT)
                isolatedSlotCount.set(ProjectConfig.ISOLATED_SLOT_COUNT)
                outputManifest.set(generatedFile)
                outputSources.set(generatedSources)
            }

            extensions.configure<LibraryExtension> {
                sourceSets.named("main") {
                    manifest.srcFile(generatedFile.get().asFile)
                    java.srcDir(generatedSources.get().asFile.parentFile)
                    kotlin.srcDir(generatedSources.get().asFile.parentFile)
                }
            }

            tasks.matching {
                it.name == "preBuild" ||
                    it.name.contains("Kotlin") ||
                    it.name.startsWith("ksp")
            }.configureEach {
                dependsOn(genTask)
            }
        }
    }
}
