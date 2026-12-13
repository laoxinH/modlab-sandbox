package com.modlab.sandbox.engine.sandbox.bootstrap

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import com.modlab.sandbox.core.model.IconBadgePolicy
import com.modlab.sandbox.core.model.IconBadgePosition
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.engine.sandbox.ipc.GuestLaunchBundle
import com.modlab.sandbox.engine.sandbox.ipc.toDto
import com.modlab.sandbox.engine.sandbox.pkg.VirtualPackageRecord
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import java.util.concurrent.Executor

class GuestTaskDescriptionPatcherTest {
    @Test
    fun `formatTaskLabel returns plain label for primary instance without alias`() {
        val label = GuestTaskDescriptionPatcher.formatTaskLabel(
            appLabel = "Bilibili",
            displayAlias = null,
            userId = VirtualApp.DEFAULT_USER_ID,
            fallbackPackage = "tv.danmaku.bili",
        )
        assertEquals("Bilibili", label)
    }

    @Test
    fun `formatTaskLabel prefers direct displayAlias without redundant parentheses`() {
        val cloneWithAlias = GuestTaskDescriptionPatcher.formatTaskLabel(
            appLabel = "Bilibili",
            displayAlias = " 小号 ",
            userId = 1,
            fallbackPackage = "tv.danmaku.bili",
        )
        assertEquals("小号", cloneWithAlias)

        val primaryWithAlias = GuestTaskDescriptionPatcher.formatTaskLabel(
            appLabel = "Bilibili",
            displayAlias = "主号",
            userId = VirtualApp.DEFAULT_USER_ID,
            fallbackPackage = "tv.danmaku.bili",
        )
        assertEquals("主号", primaryWithAlias)
    }

    @Test
    fun `formatTaskLabel appends clone userId suffix when alias is missing or blank`() {
        val cloneNoAlias = GuestTaskDescriptionPatcher.formatTaskLabel(
            appLabel = "Bilibili",
            displayAlias = null,
            userId = 2,
            fallbackPackage = "tv.danmaku.bili",
        )
        assertEquals("Bilibili (分身 2)", cloneNoAlias)

        val cloneBlankAlias = GuestTaskDescriptionPatcher.formatTaskLabel(
            appLabel = "Bilibili",
            displayAlias = "   ",
            userId = 3,
            fallbackPackage = "tv.danmaku.bili",
        )
        assertEquals("Bilibili (分身 3)", cloneBlankAlias)
    }

    @Test
    fun `formatTaskLabel falls back to package name when appLabel is blank`() {
        val primary = GuestTaskDescriptionPatcher.formatTaskLabel(
            appLabel = "  ",
            displayAlias = null,
            userId = VirtualApp.DEFAULT_USER_ID,
            fallbackPackage = "com.example.guest",
        )
        assertEquals("com.example.guest", primary)

        val clone = GuestTaskDescriptionPatcher.formatTaskLabel(
            appLabel = "",
            displayAlias = null,
            userId = 1,
            fallbackPackage = "com.example.guest",
        )
        assertEquals("com.example.guest (分身 1)", clone)
    }

    @Test
    fun `GuestBootstrapBundleConverter preserves task label alias iconPath and badge policy`() {
        val record = VirtualPackageRecord(
            packageName = "com.example.guest",
            label = "Guest Demo",
            versionName = "1.0",
            versionCode = 1L,
            userId = 1,
            baseApkPath = "/sandbox/users/1/app/com.example.guest/base.apk",
            nativeLibDir = "/sandbox/users/1/lib/arm64-v8a/com.example.guest",
        )
        val bundle = GuestLaunchBundle(
            slotIndex = 4,
            sandboxRoot = "/sandbox",
            hostPackageName = "com.modlab.sandbox",
            hostUid = 10200,
            packageRecord = record.toDto(),
            appLabel = "Guest Demo",
            displayAlias = "Work",
            iconPath = "/sandbox/users/1/app/com.example.guest/icon.png",
            iconBadgeEnabled = false,
            iconBadgePosition = IconBadgePosition.BOTTOM_START.name,
        )

        val request = GuestBootstrapBundleConverter.toBootstrapRequest(bundle, record)
        assertEquals("Guest Demo", request.appLabel)
        assertEquals("Work", request.displayAlias)
        assertEquals("/sandbox/users/1/app/com.example.guest/icon.png", request.iconPath)
        assertEquals(
            IconBadgePolicy(enabled = false, position = IconBadgePosition.BOTTOM_START),
            request.resolvedIconBadgePolicy(),
        )
    }

    @Test
    fun `onActivityCreated never decodes synchronously and applies badged bitmap once async decode completes`() {
        val callbacksSlot = slot<Application.ActivityLifecycleCallbacks>()
        val application = mockk<Application>(relaxed = true)
        every { application.registerActivityLifecycleCallbacks(capture(callbacksSlot)) } returns Unit

        val activity = mockk<Activity>(relaxed = true)
        every { activity.isFinishing } returns false
        every { activity.isDestroyed } returns false

        val decodedBitmap = mockk<Bitmap>(relaxed = true)
        every { decodedBitmap.isRecycled } returns false

        val bgQueue = mutableListOf<Runnable>()
        val mainQueue = mutableListOf<Runnable>()
        val appliedCalls = mutableListOf<Pair<String, Bitmap?>>()
        var decodeCalls = 0

        GuestTaskDescriptionPatcher.installTaskDescriptionPatcher(
            application = application,
            label = "哔哩哔哩",
            iconPath = "/sandbox/users/0/app/tv.danmaku.bili/icon.png",
            badgePolicy = IconBadgePolicy(enabled = true, position = IconBadgePosition.BOTTOM_END),
            backgroundExecutor = Executor { runnable -> bgQueue.add(runnable) },
            cachedIconLookup = { _, _, _ -> null },
            asyncIconLoader = { _, _, _ ->
                decodeCalls++
                decodedBitmap
            },
            mainThreadPoster = { runnable -> mainQueue.add(runnable) },
            taskDescriptionApplier = { _, label, bitmap -> appliedCalls.add(label to bitmap) },
        )

        // Background decode scheduled off-thread, zero synchronous decode during install
        assertEquals(1, bgQueue.size)
        assertEquals(0, decodeCalls)

        // onActivityCreated applies label-only immediately without blocking on decode
        callbacksSlot.captured.onActivityCreated(activity, null)
        assertEquals(0, decodeCalls)
        assertEquals(1, appliedCalls.size)
        assertEquals("哔哩哔哩", appliedCalls[0].first)
        assertNull(appliedCalls[0].second)

        // Run background decode and main-thread post -> badged bitmap is applied
        bgQueue.removeFirst().run()
        assertEquals(1, decodeCalls)
        assertEquals(1, mainQueue.size)

        mainQueue.removeFirst().run()
        assertEquals(2, appliedCalls.size)
        assertEquals("哔哩哔哩", appliedCalls[1].first)
        assertSame(decodedBitmap, appliedCalls[1].second)

        // Subsequent onActivityResumed uses volatile cachedBitmap without re-decoding
        callbacksSlot.captured.onActivityResumed(activity)
        assertEquals(1, decodeCalls)
        assertEquals(0, bgQueue.size)
        assertEquals(3, appliedCalls.size)
        assertSame(decodedBitmap, appliedCalls[2].second)
    }

    @Test
    fun `async decode skips TaskDescription update when tracked activity is already finishing or destroyed`() {
        val callbacksSlot = slot<Application.ActivityLifecycleCallbacks>()
        val application = mockk<Application>(relaxed = true)
        every { application.registerActivityLifecycleCallbacks(capture(callbacksSlot)) } returns Unit

        val activity = mockk<Activity>(relaxed = true)
        var finishing = false
        every { activity.isFinishing } answers { finishing }
        every { activity.isDestroyed } returns false

        val decodedBitmap = mockk<Bitmap>(relaxed = true)
        every { decodedBitmap.isRecycled } returns false

        val bgQueue = mutableListOf<Runnable>()
        val mainQueue = mutableListOf<Runnable>()
        val appliedCalls = mutableListOf<Pair<String, Bitmap?>>()

        GuestTaskDescriptionPatcher.installTaskDescriptionPatcher(
            application = application,
            label = "Bilibili",
            iconPath = "/sandbox/users/0/app/tv.danmaku.bili/icon.png",
            badgePolicy = IconBadgePolicy(),
            backgroundExecutor = Executor { runnable -> bgQueue.add(runnable) },
            cachedIconLookup = { _, _, _ -> null },
            asyncIconLoader = { _, _, _ -> decodedBitmap },
            mainThreadPoster = { runnable -> mainQueue.add(runnable) },
            taskDescriptionApplier = { _, label, bitmap -> appliedCalls.add(label to bitmap) },
        )

        callbacksSlot.captured.onActivityCreated(activity, null)
        bgQueue.removeFirst().run()
        finishing = true
        mainQueue.removeFirst().run()

        // Only the initial label-only call ran; post-decode update was skipped for finishing activity
        assertEquals(1, appliedCalls.size)
        assertNull(appliedCalls[0].second)
    }

    @Test
    fun `memory cache hit applies badged bitmap immediately without spawning background decode`() {
        val callbacksSlot = slot<Application.ActivityLifecycleCallbacks>()
        val application = mockk<Application>(relaxed = true)
        every { application.registerActivityLifecycleCallbacks(capture(callbacksSlot)) } returns Unit

        val activity = mockk<Activity>(relaxed = true)
        val cachedBitmap = mockk<Bitmap>(relaxed = true)
        every { cachedBitmap.isRecycled } returns false

        val bgQueue = mutableListOf<Runnable>()
        val appliedCalls = mutableListOf<Pair<String, Bitmap?>>()

        GuestTaskDescriptionPatcher.installTaskDescriptionPatcher(
            application = application,
            label = "Guest Demo",
            iconPath = "/sandbox/users/0/app/com.modlab.sample.guest/icon.png",
            badgePolicy = IconBadgePolicy(),
            backgroundExecutor = Executor { runnable -> bgQueue.add(runnable) },
            cachedIconLookup = { _, _, _ -> cachedBitmap },
            asyncIconLoader = { _, _, _ -> error("Async decode should not run on memory cache hit") },
            mainThreadPoster = { runnable -> runnable.run() },
            taskDescriptionApplier = { _, label, bitmap -> appliedCalls.add(label to bitmap) },
        )

        callbacksSlot.captured.onActivityCreated(activity, null)
        assertEquals(0, bgQueue.size)
        assertEquals(1, appliedCalls.size)
        assertSame(cachedBitmap, appliedCalls[0].second)
    }

    @Test
    fun `onLastActivityFinished debounces splash transition and cancels if next activity starts`() {
        val callbacksSlot = slot<Application.ActivityLifecycleCallbacks>()
        val application = mockk<Application>(relaxed = true)
        every { application.registerActivityLifecycleCallbacks(capture(callbacksSlot)) } returns Unit

        val splash = mockk<Activity>(relaxed = true)
        every { splash.isFinishing } returns true
        every { splash.isChangingConfigurations } returns false
        every { splash.isTaskRoot } returns true

        val home = mockk<Activity>(relaxed = true)
        every { home.isFinishing } returns true
        every { home.isChangingConfigurations } returns false
        every { home.isTaskRoot } returns true

        val delayedTasks = mutableListOf<Pair<Long, Runnable>>()
        var exitReports = 0

        GuestTaskDescriptionPatcher.installTaskDescriptionPatcher(
            application = application,
            label = "Guest",
            iconPath = null,
            badgePolicy = IconBadgePolicy(),
            onLastActivityFinished = { exitReports++ },
            delayedMainThreadPoster = { delayMs, runnable -> delayedTasks.add(delayMs to runnable) },
            taskDescriptionApplier = { _, _, _ -> },
        )

        callbacksSlot.captured.onActivityCreated(splash, null)
        callbacksSlot.captured.onActivityDestroyed(splash)
        assertEquals(0, exitReports)
        assertEquals(1, delayedTasks.size)
        assertEquals(GuestTaskDescriptionPatcher.LAST_ACTIVITY_EXIT_DEBOUNCE_MS, delayedTasks[0].first)

        // Next activity launches before debounce expires -> pending exit notification is cancelled
        callbacksSlot.captured.onActivityCreated(home, null)
        delayedTasks.removeFirst().second.run()
        assertEquals(0, exitReports)

        // When home truly finishes with no successor, debounce fires and reports exit once
        callbacksSlot.captured.onActivityDestroyed(home)
        assertEquals(1, delayedTasks.size)
        delayedTasks.removeFirst().second.run()
        assertEquals(1, exitReports)
    }
}
