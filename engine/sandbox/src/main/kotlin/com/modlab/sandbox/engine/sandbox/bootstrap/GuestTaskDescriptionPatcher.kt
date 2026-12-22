package com.modlab.sandbox.engine.sandbox.bootstrap

import android.app.Activity
import android.app.ActivityManager
import android.app.Application
import android.graphics.Bitmap
import android.graphics.drawable.Icon
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.ViewTreeObserver
import com.modlab.sandbox.core.common.icon.SandboxIconBadgeRenderer
import com.modlab.sandbox.core.common.icon.SandboxIconMemoryCache
import com.modlab.sandbox.core.common.reflection.HiddenApiReflector
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.model.IconBadgePolicy
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.engine.binder.proxies.TaskDescriptionProtector
import java.lang.ref.WeakReference
import java.util.Collections
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Injects per-slot guest app label and badged app icon into Android Recents cards via
 * [Activity.setTaskDescription] on every guest activity lifecycle transition.
 *
 * Disk/libhwui icon decoding is strictly performed off the main thread via a single one-shot
 * background daemon task to avoid racing with guest native library initialization (`dlopen`).
 */
object GuestTaskDescriptionPatcher {
    const val TASK_ICON_SIZE_PX = SandboxIconBadgeRenderer.DEFAULT_OUTPUT_SIZE_PX
    internal const val LAST_ACTIVITY_EXIT_DEBOUNCE_MS = 500L
    private const val ICON_DECODE_THREAD_NAME = "task-icon-worker"
    private val reflector = HiddenApiReflector()

    @Volatile
    private var protectedLabel: String? = null

    @Volatile
    private var protectedIcon: Bitmap? = null

    fun createProtector(): TaskDescriptionProtector = TaskDescriptionProtector { incoming ->
        val label = protectedLabel ?: return@TaskDescriptionProtector null
        val icon = protectedIcon?.takeUnless(::isBitmapRecycled)
        buildProtectedTaskDescription(incoming, label, icon)
    }

    fun formatTaskLabel(appLabel: String, displayAlias: String?, userId: Int, fallbackPackage: String): String {
        val alias = displayAlias?.trim()?.takeIf { it.isNotEmpty() }
        if (alias != null) return alias
        val base = appLabel.trim().ifBlank { fallbackPackage }
        return if (userId > VirtualApp.DEFAULT_USER_ID) "$base (分身 $userId)" else base
    }

    fun installTaskDescriptionPatcher(
        application: Application,
        label: String,
        iconPath: String?,
        badgePolicy: IconBadgePolicy,
        onLastActivityFinished: (() -> Unit)? = null,
        onFirstFrameRendered: (() -> Unit)? = null,
        backgroundExecutor: Executor = defaultBackgroundExecutor(),
        cachedIconLookup: (String, IconBadgePolicy, Int) -> Bitmap? = SandboxIconMemoryCache.shared::get,
        asyncIconLoader: (String, IconBadgePolicy, Int) -> Bitmap? = SandboxIconMemoryCache.shared::getOrLoad,
        mainThreadPoster: (Runnable) -> Unit = { Handler(Looper.getMainLooper()).post(it) },
        delayedMainThreadPoster: (Long, Runnable) -> Unit = { delayMs, runnable ->
            Handler(Looper.getMainLooper()).postDelayed(runnable, delayMs)
        },
        taskDescriptionApplier: (Activity, String, Bitmap?) -> Unit = ::applyTaskDescription,
    ) {
        protectedLabel = label
        val hooks = TaskDescriptionAsyncHooks(
            backgroundExecutor,
            cachedIconLookup,
            asyncIconLoader,
            mainThreadPoster,
            taskDescriptionApplier,
        )
        val iconState = AsyncTaskIconState(label, iconPath, badgePolicy, hooks).apply { scheduleAsyncDecodeIfNeeded() }
        val activeActivities = Collections.synchronizedSet(mutableSetOf<Int>())
        val activityGeneration = AtomicLong(0L)
        val firstFrameNotified = AtomicBoolean(false)
        application.registerActivityLifecycleCallbacks(
            createLifecycleCallbacks(
                iconState = iconState,
                activeActivities = activeActivities,
                activityGeneration = activityGeneration,
                onLastActivityFinished = onLastActivityFinished,
                onFirstFrameRendered = onFirstFrameRendered,
                firstFrameNotified = firstFrameNotified,
                delayedMainThreadPoster = delayedMainThreadPoster,
            ),
        )
    }

    private fun createLifecycleCallbacks(
        iconState: AsyncTaskIconState,
        activeActivities: MutableSet<Int>,
        activityGeneration: AtomicLong,
        onLastActivityFinished: (() -> Unit)?,
        onFirstFrameRendered: (() -> Unit)?,
        firstFrameNotified: AtomicBoolean,
        delayedMainThreadPoster: (Long, Runnable) -> Unit,
    ): Application.ActivityLifecycleCallbacks = object : Application.ActivityLifecycleCallbacks {
        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
            activityGeneration.incrementAndGet()
            activeActivities.add(System.identityHashCode(activity))
            iconState.applyToActivity(activity)
        }

        override fun onActivityStarted(activity: Activity) = Unit

        override fun onActivityResumed(activity: Activity) {
            iconState.applyToActivity(activity)
            if (onFirstFrameRendered != null && firstFrameNotified.compareAndSet(false, true)) {
                observeFirstFrame(activity, onFirstFrameRendered)
            }
        }

        override fun onActivityPaused(activity: Activity) = Unit

        override fun onActivityStopped(activity: Activity) = Unit

        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit

        override fun onActivityDestroyed(activity: Activity) {
            activeActivities.remove(System.identityHashCode(activity))
            if (activeActivities.isEmpty()) {
                // Allow a subsequent Activity relaunch in a reused slot process to report
                // FIRST_FRAME_RENDERED again instead of stalling GuestLaunchSplashActivity.
                firstFrameNotified.set(false)
            }
            if (onLastActivityFinished != null && shouldNotifyLastActivityExit(activity, activeActivities)) {
                val destroyedGen = activityGeneration.get()
                delayedMainThreadPoster(
                    LAST_ACTIVITY_EXIT_DEBOUNCE_MS,
                    Runnable {
                        if (activeActivities.isEmpty() && activityGeneration.get() == destroyedGen) {
                            onLastActivityFinished()
                        }
                    },
                )
            }
        }
    }

    private fun observeFirstFrame(activity: Activity, callback: () -> Unit) {
        val decorView = runCatching { activity.window?.decorView }.getOrNull()
        if (decorView == null) {
            runCatching { callback() }
            return
        }
        val dispatched = AtomicBoolean(false)
        val fireOnce = {
            if (dispatched.compareAndSet(false, true)) {
                runCatching { callback() }
            }
        }
        val listener = object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                runCatching { decorView.viewTreeObserver.removeOnPreDrawListener(this) }
                decorView.post { fireOnce() }
                return true
            }
        }
        runCatching { decorView.viewTreeObserver.addOnPreDrawListener(listener) }
            .onFailure { fireOnce() }
    }

    private fun shouldNotifyLastActivityExit(activity: Activity, activeActivities: Set<Int>): Boolean =
        activeActivities.isEmpty() &&
            activity.isFinishing &&
            !activity.isChangingConfigurations &&
            activity.isTaskRoot

    internal fun buildTaskDescription(label: String, icon: Bitmap?): ActivityManager.TaskDescription {
        val builderResult = runCatching {
            val builder = ActivityManager.TaskDescription.Builder().setLabel(label)
            val td = builder.build()
            if (icon != null) {
                applyBitmapIconViaReflection(td, icon)
            }
            td
        }
        val built = builderResult.getOrNull()
        if (built != null && (icon == null || hasTaskDescriptionIcon(built))) {
            return built
        }
        @Suppress("DEPRECATION")
        return if (icon != null) {
            ActivityManager.TaskDescription(label, icon)
        } else {
            ActivityManager.TaskDescription.Builder().setLabel(label).build()
        }
    }

    private fun buildProtectedTaskDescription(
        incoming: ActivityManager.TaskDescription,
        label: String,
        icon: Bitmap?,
    ): ActivityManager.TaskDescription = runCatching {
        val copy = ActivityManager.TaskDescription(incoming)
        val setLabel = (
            reflector.findMethod(
                ActivityManager.TaskDescription::class.java,
                "setLabel",
                String::class.java,
            ) as? AppResult.Success
            )?.data
        if (setLabel != null) {
            reflector.invokeMethod(setLabel, copy, label)
        }
        if (icon != null) {
            applyBitmapIconViaReflection(copy, icon)
        }
        copy
    }.getOrElse { buildTaskDescription(label, icon) }

    private fun applyBitmapIconViaReflection(td: ActivityManager.TaskDescription, icon: Bitmap) {
        val iconObj = Icon.createWithBitmap(icon)
        val setIconMethod = (
            reflector.findMethod(
                ActivityManager.TaskDescription::class.java,
                "setIcon",
                Icon::class.java,
            ) as? AppResult.Success
            )?.data
        if (setIconMethod != null && reflector.invokeMethod(setIconMethod, td, iconObj) is AppResult.Success) {
            return
        }
        val iconField = (
            reflector.findField(
                ActivityManager.TaskDescription::class.java,
                "mIcon",
            ) as? AppResult.Success
            )?.data ?: return
        reflector.setFieldValue(iconField, td, iconObj)
    }

    private fun hasTaskDescriptionIcon(td: ActivityManager.TaskDescription): Boolean {
        val iconField = (
            reflector.findField(
                ActivityManager.TaskDescription::class.java,
                "mIcon",
            ) as? AppResult.Success
            )?.data ?: return false
        return (reflector.getFieldValue(iconField, td) as? AppResult.Success)?.data != null
    }

    private fun applyTaskDescription(activity: Activity, label: String, icon: Bitmap?) {
        protectedLabel = label
        if (icon != null && !isBitmapRecycled(icon)) {
            protectedIcon = icon
        }
        val description = buildTaskDescription(label, icon)
        runCatching { activity.setTaskDescription(description) }
    }

    private fun defaultBackgroundExecutor(): Executor = Executor { runnable ->
        Thread(runnable, ICON_DECODE_THREAD_NAME).apply { isDaemon = true }.start()
    }

    private fun isBitmapRecycled(bitmap: Bitmap): Boolean = runCatching { bitmap.isRecycled }.getOrDefault(false)

    private data class TaskDescriptionAsyncHooks(
        val backgroundExecutor: Executor,
        val cachedIconLookup: (String, IconBadgePolicy, Int) -> Bitmap?,
        val asyncIconLoader: (String, IconBadgePolicy, Int) -> Bitmap?,
        val mainThreadPoster: (Runnable) -> Unit,
        val taskDescriptionApplier: (Activity, String, Bitmap?) -> Unit,
    )

    private class AsyncTaskIconState(
        private val label: String,
        private val iconPath: String?,
        private val badgePolicy: IconBadgePolicy,
        private val hooks: TaskDescriptionAsyncHooks,
    ) {
        @Volatile
        private var cachedBitmap: Bitmap? = lookupMemoryCache()

        private val decodeScheduled = AtomicBoolean(false)
        private val trackedActivityRef = AtomicReference<WeakReference<Activity>?>(null)

        fun applyToActivity(activity: Activity) {
            trackedActivityRef.set(WeakReference(activity))
            val icon = currentUsableBitmap()
            hooks.taskDescriptionApplier(activity, label, icon)
            if (icon == null) {
                scheduleAsyncDecodeIfNeeded()
            }
        }

        fun scheduleAsyncDecodeIfNeeded() {
            val path = iconPath?.takeIf { it.isNotBlank() } ?: return
            if (currentUsableBitmap() != null) return
            if (!decodeScheduled.compareAndSet(false, true)) return
            hooks.backgroundExecutor.execute {
                val decoded = runCatching {
                    hooks.asyncIconLoader(path, badgePolicy, TASK_ICON_SIZE_PX)
                }.getOrNull()?.takeUnless(::isBitmapRecycled) ?: return@execute
                cachedBitmap = decoded
                hooks.mainThreadPoster(
                    Runnable {
                        val active = trackedActivityRef.get()?.get()
                        if (active != null && !active.isFinishing && !active.isDestroyed) {
                            hooks.taskDescriptionApplier(active, label, decoded)
                        }
                    },
                )
            }
        }

        private fun currentUsableBitmap(): Bitmap? =
            cachedBitmap?.takeUnless(::isBitmapRecycled) ?: lookupMemoryCache()?.also { cachedBitmap = it }

        private fun lookupMemoryCache(): Bitmap? {
            val path = iconPath?.takeIf { it.isNotBlank() } ?: return null
            return runCatching {
                hooks.cachedIconLookup(path, badgePolicy, TASK_ICON_SIZE_PX)
            }.getOrNull()?.takeUnless(::isBitmapRecycled)
        }
    }
}
