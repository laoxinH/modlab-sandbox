package com.modlab.sandbox.engine.sandbox.bootstrap

import com.modlab.sandbox.core.common.logging.ModLabLogger
import com.modlab.sandbox.core.common.logging.NoOpModLabLogger
import com.modlab.sandbox.engine.sandbox.path.SandboxPathLayout
import com.modlab.sandbox.engine.xposed.XposedRuntimeEngine
import io.github.libxposed.api.XposedInterface
import java.io.File
import java.lang.reflect.Executable
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Rewrites guest-visible classloader paths before ART builds a linker namespace for a plugin.
 *
 * Downloaded SDK plugins (Pangle and friends) ship their own classloader subclass and pass
 * `/data/user/0/<pkg>/files/...` paths to it. ART then hands those paths to the linker, which
 * opens them with plain libc calls inside libc itself (invisible to the sandbox IO redirect) and
 * stores the resulting directory descriptors. Every later `DT_NEEDED` lookup runs against those
 * descriptors, so a guest path makes `libbytehook.so` / `libttffmpeg.so` look "missing".
 *
 * Both the dex path (namespace library_path is derived from it) and the explicit
 * `librarySearchPath` therefore have to be translated to real sandbox paths.
 *
 * Only classloaders created after guest bootstrap are touched; the main guest classloader is
 * built before the hook is installed.
 */
object GuestDexClassLoaderPathHook {
    private val installed = AtomicBoolean(false)

    fun install(
        engine: XposedRuntimeEngine,
        sandboxRoot: String,
        packageName: String,
        userId: Int,
        logger: ModLabLogger = NoOpModLabLogger,
    ): Int {
        if (!engine.isInitialized()) return 0
        if (!installed.compareAndSet(false, true)) return 0
        val translator = GuestLinkerLibraryPathTranslator(
            packageName = packageName,
            userId = userId,
            pathLayout = SandboxPathLayout(sandboxRoot),
        )
        var hooked = 0
        resolveTargets().forEach { target ->
            runCatching {
                engine.installFrameworkHook(
                    target = target,
                    id = "linker-path:${target.declaringClass.name}#${target.name}",
                    hooker = LibraryPathHooker(translator, logger),
                )
            }.onSuccess {
                hooked++
            }.onFailure { cause ->
                logger.w(
                    TAG,
                    "Failed to hook linker library path",
                    mapOf("target" to "${target.declaringClass.name}#${target.name}"),
                    cause,
                )
            }
        }
        logger.i(
            TAG,
            "Installed linker library path hooks",
            mapOf("packageName" to packageName, "count" to hooked.toString()),
        )
        return hooked
    }

    /**
     * True when the guest already downloaded SDK plugin libraries into its writable data dirs.
     * Used to override lazy-Xposed skip: without LSPlant the plugin classloader namespace keeps
     * guest-visible paths and cannot resolve `DT_NEEDED` libraries.
     */
    fun hasExternalLibraries(sandboxRoot: String, packageName: String, userId: Int): Boolean {
        val layout = SandboxPathLayout(sandboxRoot)
        return hasExternalLibraries(
            listOf(
                File(layout.dataDir(userId, packageName)),
                File(layout.deDataDir(userId, packageName)),
                File(layout.cacheDir(userId, packageName)),
            ),
        )
    }

    internal fun hasExternalLibraries(roots: List<File>): Boolean {
        var visited = 0
        roots.forEach { root ->
            if (!root.isDirectory) return@forEach
            for (file in root.walkTopDown().onEnter { dir -> !shouldSkipDirectory(dir) }) {
                if (visited++ >= MAX_EXTERNAL_LIBRARY_SCAN) return false
                if (file.isFile && file.name.endsWith(".so")) return true
            }
        }
        return false
    }

    private fun shouldSkipDirectory(dir: File): Boolean =
        dir.name.startsWith(".") || dir.name.equals("oat", ignoreCase = true)

    internal fun resolveTargets(): List<Executable> {
        val targets = mutableListOf<Executable>()
        addConstructor(
            targets,
            "dalvik.system.DexClassLoader",
            String::class.java,
            String::class.java,
            String::class.java,
            ClassLoader::class.java,
        )
        addConstructor(
            targets,
            "dalvik.system.PathClassLoader",
            String::class.java,
            String::class.java,
            ClassLoader::class.java,
        )
        addConstructor(
            targets,
            "dalvik.system.InMemoryDexClassLoader",
            ByteBuffer::class.java,
            String::class.java,
            ClassLoader::class.java,
        )
        addConstructor(
            targets,
            "dalvik.system.InMemoryDexClassLoader",
            Array<ByteBuffer>::class.java,
            String::class.java,
            ClassLoader::class.java,
        )
        targets.addAll(resolveBaseDexClassLoaderConstructors())
        return targets
    }

    /**
     * SDK plugin frameworks (`com.bytedance.pangle` and friends) subclass
     * `dalvik.system.BaseDexClassLoader` directly instead of using `DexClassLoader`. Hooking the
     * base constructors catches every subclass, and the argument rewriting keeps both the dex
     * location and the plugin `librarySearchPath` on real sandbox paths.
     */
    internal fun resolveBaseDexClassLoaderConstructors(): List<Executable> = runCatching {
        Class.forName(BASE_DEX_CLASS_LOADER).declaredConstructors.toList()
    }.getOrDefault(emptyList())

    /**
     * ART derives the linker namespace `library_path` from the classloader dex path when the
     * caller passes a null library search path, so the dex path needs translating as well.
     */
    internal fun resolveDexPathIndex(types: Array<Class<*>>): Int = if (
        types.size >= MIN_CLASSLOADER_PARAM_COUNT &&
        types[0] == String::class.java &&
        types.last() == ClassLoader::class.java &&
        types[types.lastIndex - 1] == String::class.java
    ) {
        0
    } else {
        -1
    }

    internal fun resolveLibrarySearchPathIndex(types: Array<Class<*>>): Int = if (
        types.size >= MIN_CLASSLOADER_PARAM_COUNT &&
        types.last() == ClassLoader::class.java &&
        types[types.lastIndex - 1] == String::class.java
    ) {
        types.lastIndex - 1
    } else {
        -1
    }

    private fun addConstructor(targets: MutableList<Executable>, className: String, vararg parameterTypes: Class<*>) {
        runCatching {
            Class.forName(className).getDeclaredConstructor(*parameterTypes)
        }.onSuccess { targets.add(it) }
    }

    private class LibraryPathHooker(
        private val translator: GuestLinkerLibraryPathTranslator,
        private val logger: ModLabLogger,
    ) : XposedInterface.Hooker {
        override fun intercept(chain: XposedInterface.Chain): Any? {
            val args = chain.args.toMutableList()
            val types = chain.executable.parameterTypes
            val dexIndex = resolveDexPathIndex(types)
            val dexBefore = args.getOrNull(dexIndex) as? String
            val dexAfter = if (dexIndex >= 0) translator.translate(dexBefore) else null
            if (dexIndex >= 0 && dexAfter != null && dexAfter != dexBefore) {
                args[dexIndex] = dexAfter
            }
            val index = resolveLibrarySearchPathIndex(types)
            val pathBefore = args.getOrNull(index) as? String
            val pathAfter = if (index >= 0) translator.translate(pathBefore) else null
            if (index >= 0 && pathAfter != pathBefore) {
                args[index] = pathAfter
            }
            if (dexAfter != dexBefore || pathAfter != pathBefore) {
                logger.i(
                    TAG,
                    "Classloader path translated",
                    mapOf(
                        "class" to chain.executable.declaringClass.name,
                        "dexBefore" to dexBefore.orEmpty(),
                        "dexAfter" to dexAfter.orEmpty(),
                        "libraryBefore" to pathBefore.orEmpty(),
                        "libraryAfter" to pathAfter.orEmpty(),
                    ),
                )
            }
            return chain.proceed(args.toTypedArray())
        }
    }

    private const val TAG = "GuestDexClassLoaderPath"
    private const val BASE_DEX_CLASS_LOADER = "dalvik.system.BaseDexClassLoader"
    private const val MIN_CLASSLOADER_PARAM_COUNT = 3
    private const val MAX_EXTERNAL_LIBRARY_SCAN = 4096
}

internal class GuestLinkerLibraryPathTranslator(packageName: String, userId: Int, pathLayout: SandboxPathLayout) {
    private val realDataDir = pathLayout.dataDir(userId, packageName)
    private val realDeDataDir = pathLayout.deDataDir(userId, packageName)
    private val realCacheDir = pathLayout.cacheDir(userId, packageName)
    private val realExternalDataDir = pathLayout.externalDataDir(userId, packageName)
    private val cachePrefixes = listOf(
        "/data/user/0/$packageName/cache",
        "/data/data/$packageName/cache",
    )
    private val pathMappings = listOf(
        "/data/user/0/$packageName" to realDataDir,
        "/data/data/$packageName" to realDataDir,
        "/data/user_de/0/$packageName" to realDeDataDir,
        "/storage/emulated/0/Android/data/$packageName" to realExternalDataDir,
        "/sdcard/Android/data/$packageName" to realExternalDataDir,
        "/storage/self/primary/Android/data/$packageName" to realExternalDataDir,
    )

    fun translate(librarySearchPath: String?): String? {
        if (librarySearchPath.isNullOrEmpty()) return librarySearchPath
        return librarySearchPath.split(':').joinToString(separator = ":") { translatePath(it) }
    }

    internal fun translatePath(path: String): String {
        cachePrefixes.firstOrNull { prefix -> path == prefix || path.startsWith("$prefix/") }?.let { prefix ->
            return realCacheDir + path.removePrefix(prefix)
        }
        pathMappings.firstOrNull { (virtual, _) ->
            path == virtual || path.startsWith("$virtual/")
        }?.let { (virtual, real) ->
            return real + path.removePrefix(virtual)
        }
        return path
    }
}
