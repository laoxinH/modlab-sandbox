package com.modlab.sample.guest

import java.io.File
import java.io.IOException

/**
 * Minimal runtime probe inspected by E2E verification and hooked by `samples:xposed-demo-module`.
 */
object GuestProbe {
    const val DEFAULT_BANNER = "UNHOOKED_GUEST_OK"
    private const val PROBE_FILE_NAME = "modlab_io_probe.txt"
    private const val PROBE_PAYLOAD = "MODLAB_GUEST_IO_OK"

    @JvmStatic
    fun getStatusBanner(): String = DEFAULT_BANNER

    fun runFilesDirSelfTest(filesDir: File): String = try {
        val probeFile = File(filesDir, PROBE_FILE_NAME)
        probeFile.writeText(PROBE_PAYLOAD)
        val readBack = probeFile.readText()
        if (readBack == PROBE_PAYLOAD) {
            "OK (${probeFile.absolutePath})"
        } else {
            "MISMATCH ($readBack)"
        }
    } catch (ex: IOException) {
        "IO_ERROR (${ex.message})"
    }
}
