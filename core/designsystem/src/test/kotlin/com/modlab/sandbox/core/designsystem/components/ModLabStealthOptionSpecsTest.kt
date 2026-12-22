package com.modlab.sandbox.core.designsystem.components

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ModLabStealthOptionSpecsTest {
    private val allSpecs = listOf(
        ModLabStealthOptionSpecs.globalStealth,
        ModLabStealthOptionSpecs.lazyLoadXposed,
        ModLabStealthOptionSpecs.hideProcMaps,
        ModLabStealthOptionSpecs.spoofSignature,
        ModLabStealthOptionSpecs.hideHostAndModules,
        ModLabStealthOptionSpecs.spoofProcessAndCodePath,
        ModLabStealthOptionSpecs.interceptRawSyscall,
        ModLabStealthOptionSpecs.xposedEngine,
        ModLabStealthOptionSpecs.nativeIoEngine,
        ModLabStealthOptionSpecs.publicStorageSharing,
        ModLabStealthOptionSpecs.moduleSameUidHosting,
        ModLabStealthOptionSpecs.moduleSystemCapCompat,
    )

    @Test
    fun `every option info spec populates all four structured sections`() {
        allSpecs.forEach { spec ->
            assertTrue(spec.title.isNotBlank(), "title blank")
            assertTrue(spec.summary.isNotBlank(), "summary blank for ${spec.title}")
            assertTrue(spec.recommendation.isNotBlank(), "recommendation blank for ${spec.title}")
            assertTrue(spec.impact.isNotBlank(), "impact blank for ${spec.title}")
            assertTrue(spec.technicalDetails.isNotBlank(), "technicalDetails blank for ${spec.title}")
        }
    }

    @Test
    fun `user-facing plain summaries avoid legacy internal terms`() {
        val forbiddenInPlainCopy = listOf("客体", "宿主机", "虚拟应用", "PltHookBackend", "svc #0")
        allSpecs.forEach { spec ->
            val plainText = "${spec.title} ${spec.summary} ${spec.impact}"
            forbiddenInPlainCopy.forEach { term ->
                assertFalse(
                    plainText.contains(term),
                    "Spec '${spec.title}' leaked internal term '$term' in user-facing copy",
                )
            }
        }
    }
}
