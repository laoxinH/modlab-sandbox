package com.modlab.sandbox.engine.sandbox.bootstrap

import android.annotation.SuppressLint
import android.content.pm.PackageInstaller
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.io.FileDescriptor
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Serves Android's `FileBridge` wire protocol (`CMD_WRITE`, `CMD_FSYNC`, `CMD_CLOSE`) over a
 * `ParcelFileDescriptor.createSocketPair()` whenever `PackageInstaller.ENABLE_REVOCABLE_FD` is
 * false (the default on Android 15-17+).
 */
internal object VirtualSessionFileBridge {
    internal const val CMD_WRITE = 1
    internal const val CMD_FSYNC = 2
    internal const val CMD_CLOSE = 3
    private const val MSG_LENGTH = 8
    private const val BYTE_SHIFT_24 = 24
    private const val BYTE_SHIFT_16 = 16
    private const val BYTE_SHIFT_8 = 8
    private const val STREAM_BUFFER_BYTES = 64 * 1024
    private const val FLUSH_AWAIT_TIMEOUT_MS = 5_000L

    private val revocableFdEnabled: Boolean by lazy(::readRevocableFdFlag)

    @SuppressLint("SoonBlockedPrivateApi", "DiscouragedPrivateApi")
    private fun readRevocableFdFlag(): Boolean = runCatching {
        val field = PackageInstaller::class.java.getDeclaredField("ENABLE_REVOCABLE_FD")
        field.isAccessible = true
        field.getBoolean(null)
    }.getOrDefault(false)

    fun openWriteDescriptor(
        file: File,
        offsetBytes: Long,
        lengthBytes: Long,
        onPumpStarted: (CountDownLatch) -> Unit = {},
    ): ParcelFileDescriptor {
        if (revocableFdEnabled) {
            return openDirectFileDescriptor(file, offsetBytes, lengthBytes)
        }
        val (serverPfd, clientPfd) = createStreamSocketPair()
        val finished = CountDownLatch(1)
        onPumpStarted(finished)
        Thread(
            {
                try {
                    runSocketPump(serverPfd, file, offsetBytes, lengthBytes)
                } finally {
                    runCatching { serverPfd.close() }
                    finished.countDown()
                }
            },
            "ModLab-FileBridge-${file.name}",
        ).apply {
            isDaemon = true
            start()
        }
        return clientPfd
    }

    fun awaitAll(latches: Collection<CountDownLatch>) {
        latches.forEach { latch ->
            runCatching { latch.await(FLUSH_AWAIT_TIMEOUT_MS, TimeUnit.MILLISECONDS) }
        }
    }

    internal fun pumpStreamProtocol(inputStream: InputStream, outputStream: OutputStream, target: RandomAccessFile) {
        val input = DataInputStream(inputStream)
        val buffer = ByteArray(STREAM_BUFFER_BYTES)
        var active = true
        while (active) {
            val cmd = readCommandOrNull(input)
            if (cmd == null) {
                active = false
            } else {
                active = handleFrame(cmd, input.readInt(), input, outputStream, target, buffer)
            }
        }
    }

    private fun readCommandOrNull(input: DataInputStream): Int? = try {
        input.readInt()
    } catch (_: EOFException) {
        null
    }

    private fun handleFrame(
        cmd: Int,
        arg: Int,
        input: DataInputStream,
        output: OutputStream,
        target: RandomAccessFile,
        buffer: ByteArray,
    ): Boolean = when (cmd) {
        CMD_WRITE -> {
            copyFrameToTarget(input, target, arg, buffer)
            true
        }

        CMD_FSYNC -> {
            target.fd.sync()
            writeAck(output, CMD_FSYNC)
            true
        }

        CMD_CLOSE -> {
            target.fd.sync()
            writeAck(output, CMD_CLOSE)
            false
        }

        else -> false
    }

    private fun createStreamSocketPair(): Pair<ParcelFileDescriptor, ParcelFileDescriptor> {
        val fd0 = FileDescriptor()
        val fd1 = FileDescriptor()
        Os.socketpair(OsConstants.AF_UNIX, OsConstants.SOCK_STREAM, 0, fd0, fd1)
        return try {
            ParcelFileDescriptor.dup(fd0) to ParcelFileDescriptor.dup(fd1)
        } finally {
            runCatching { Os.close(fd0) }
            runCatching { Os.close(fd1) }
        }
    }

    private fun runSocketPump(serverPfd: ParcelFileDescriptor, file: File, offsetBytes: Long, lengthBytes: Long) {
        RandomAccessFile(file, "rw").use { target ->
            prepareTargetFile(target, offsetBytes, lengthBytes)
            ParcelFileDescriptor.AutoCloseInputStream(serverPfd).use { sockIn ->
                val sockOut = ParcelFileDescriptor.AutoCloseOutputStream(serverPfd.dup())
                sockOut.use { out ->
                    runCatching { pumpStreamProtocol(sockIn, out, target) }
                }
            }
        }
    }

    private fun openDirectFileDescriptor(file: File, offsetBytes: Long, lengthBytes: Long): ParcelFileDescriptor {
        if (offsetBytes > 0L) {
            RandomAccessFile(file, "rw").use { raf -> prepareTargetFile(raf, offsetBytes, lengthBytes) }
        }
        val mode = if (offsetBytes > 0L) {
            ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_CREATE
        } else {
            ParcelFileDescriptor.MODE_READ_WRITE or
                ParcelFileDescriptor.MODE_CREATE or
                ParcelFileDescriptor.MODE_TRUNCATE
        }
        return ParcelFileDescriptor.open(file, mode).also { pfd ->
            if (offsetBytes > 0L) {
                android.system.Os.lseek(pfd.fileDescriptor, offsetBytes, android.system.OsConstants.SEEK_SET)
            }
        }
    }

    private fun prepareTargetFile(target: RandomAccessFile, offsetBytes: Long, lengthBytes: Long) {
        if (offsetBytes <= 0L) {
            target.setLength(0L)
            target.seek(0L)
        } else {
            if (lengthBytes > 0L && target.length() < offsetBytes + lengthBytes) {
                target.setLength(offsetBytes + lengthBytes)
            }
            target.seek(offsetBytes)
        }
    }

    private fun copyFrameToTarget(input: DataInputStream, target: RandomAccessFile, length: Int, buffer: ByteArray) {
        var remaining = length
        while (remaining > 0) {
            val chunk = minOf(remaining, buffer.size)
            input.readFully(buffer, 0, chunk)
            target.write(buffer, 0, chunk)
            remaining -= chunk
        }
    }

    private fun writeAck(output: OutputStream, cmd: Int) {
        val frame = ByteArray(MSG_LENGTH)
        frame[0] = (cmd ushr BYTE_SHIFT_24).toByte()
        frame[1] = (cmd ushr BYTE_SHIFT_16).toByte()
        frame[2] = (cmd ushr BYTE_SHIFT_8).toByte()
        frame[3] = cmd.toByte()
        output.write(frame)
        output.flush()
    }
}
