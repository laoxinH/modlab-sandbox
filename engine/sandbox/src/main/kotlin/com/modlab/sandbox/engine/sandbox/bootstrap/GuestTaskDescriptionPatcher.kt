package com.modlab.sandbox.engine.sandbox.bootstrap

import android.app.Activity
import android.app.ActivityManager
import android.app.Application
import android.graphics.Bitmap
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import com.modlab.sandbox.core.common.icon.SandboxIconBadgeRenderer
import com.modlab.sandbox.core.common.icon.SandboxIconMemoryCache
import com.modlab.sandbox.core.model.IconBadgePolicy
import com.modlab.sandbox.core.model.VirtualApp
import java.lang.ref.WeakReference
import java.util.Collections
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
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
    private const val ICON_DECODE_THREAD_NAME = "modlab-task-icon-decode"

    fun formatTaskLabel(appLabel: String, displayAlias: String?, userId: Int, fallbackPackage: String): String {
        val base = appLabel.trim().ifBlank { fallbackPackage }
        val alias = displayAlias?.trim()
        return when {
            !alias.isNullOrBlank() -> "$base ($alias)"
            userId > VirtualApp.DEFAULT_USER_ID -> "$base (分身 $userId)"
            else -> base
        }
    }

    fun installTaskDescriptionPatcher(
        application: Application,
        label: String,
        iconPath: String?,
        badgePolicy: IconBadgePolicy,
        onLastActivityFinished: (() -> Unit)? = null,
        backgroundExecutor: Executor = defaultBackgroundExecutor(),
        cachedIconLookup: (String, IconBadgePolicy, Int) -> Bitmap? = SandboxIconMemoryCache.shared::get,
        asyncIconLoader: (String, IconBadgePolicy, Int) -> Bitmap? = SandboxIconMemoryCache.shared::getOrLoad,
        mainThreadPoster: (Runnable) -> Unit = { Handler(Looper.getMainLooper()).post(it) },
        taskDescriptionApplier: (Activity, String, Bitmap?) -> Unit = ::applyTaskDescription,
    ) {
        val hooks = TaskDescriptionAsyncHooks(
            backgroundExecutor,
            cachedIconLookup,
            asyncIconLoader,
            mainThreadPoster,
            taskDescriptionApplier,
        )
        val iconState = AsyncTaskIconState(label, iconPath, badgePolicy, hooks).apply { scheduleAsyncDecodeIfNeeded() }
        val activeActivities = Collections.synchronizedSet(mutableSetOf<Int>())
        application.registerActivityLifecycleCallbacks(
            createLifecycleCallbacks(iconState, activeActivities, onLastActivityFinished),
        )
    }

    private fun createLifecycleCallbacks(
        iconState: AsyncTaskIconState,
        activeActivities: MutableSet<Int>,
        onLastActivityFinished: (() -> Unit)?,
    ): Application.ActivityLifecycleCallbacks = object : Application.ActivityLifecycleCallbacks {
        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
            activeActivities.add(System.identityHashCode(activity))
            iconState.applyToActivity(activity)
        }

        override fun onActivityStarted(activity: Activity) = Unit

        override fun onActivityResumed(activity: Activity) {
            iconState.applyToActivity(activity)
        }

        override fun onActivityPaused(activity: Activity) = Unit

        override fun onActivityStopped(activity: Activity) = Unit

        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit

        override fun onActivityDestroyed(activity: Activity) {
            activeActivities.remove(System.identityHashCode(activity))
            if (onLastActivityFinished != null && shouldNotifyLastActivityExit(activity, activeActivities)) {
                onLastActivityFinished()
            }
        }
    }

    private fun shouldNotifyLastActivityExit(activity: Activity, activeActivities: Set<Int>): Boolean =
        activeActivities.isEmpty() &&
            activity.isFinishing &&
            !activity.isChangingConfigurations &&
            activity.isTaskRoot

    private fun applyTaskDescription(activity: Activity, label: String, icon: Bitmap?) {
        @Suppress("DEPRECATION")
        val description = if (icon != null) {
            ActivityManager.TaskDescription(label, icon)
        } else {
            ActivityManager.TaskDescription(label)
        }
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
