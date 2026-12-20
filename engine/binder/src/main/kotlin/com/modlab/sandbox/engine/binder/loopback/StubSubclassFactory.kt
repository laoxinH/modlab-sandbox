package com.modlab.sandbox.engine.binder.loopback

import android.os.Binder
import android.os.Build
import android.os.IInterface
import com.modlab.sandbox.core.common.reflection.HiddenApiBypassAccessor
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.engine.binder.BinderErrorCodes
import dalvik.system.InMemoryDexClassLoader
import dalvik.system.PathClassLoader
import java.io.File
import java.lang.reflect.Field
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap

/**
 * Generates and caches concrete subclasses of Android AIDL `IXxx$Stub` classes in memory
 * via [DexBytecodeWriter] + [InMemoryDexClassLoader] — with zero ART hooking.
 *
 * Instantiation uses `sun.misc.Unsafe.allocateInstance` to avoid running `Binder()` native
 * registration and Android 14+ `Stub(PermissionEnforcer)` constructor side effects.
 */
internal object StubSubclassFactory {
    // Neutral package/class naming without sandbox/loopback tokens.
    private const val GENERATED_PKG = "androidx/os/internal/b"
    private const val CLASS_HASH_LENGTH = 8
    private const val ENFORCE_PERMISSION_SUFFIX = "_enforcePermission"
    private const val PERMISSION_ENFORCER_CLASS = "android.os.PermissionEnforcer"

    @Volatile
    private var dexCacheDir: File? = null
    private val cache = ConcurrentHashMap<Class<*>, GeneratedStubTemplate>()

    fun configureDexCacheDir(cacheDir: File?) {
        dexCacheDir = cacheDir
    }

    internal data class GeneratedStubTemplate(
        val generatedClass: Class<*>,
        val methods: List<Method>,
        val bridgeField: Field,
    )

    /**
     * Builds the [StubClassSpec] + ordered [Method] table for [stubClass] without loading DEX.
     * Exposed internally so pure JVM unit tests can validate DEX structure and sorting.
     */
    internal fun buildSpec(stubClass: Class<*>): Pair<StubClassSpec, List<Method>> {
        val methods = collectInterfaceMethods(stubClass)
        val enforceMethods = collectEnforcePermissionMethods(stubClass)
        val classId = StubDexCacheStore.sha256Hex(stubClass.name.toByteArray(Charsets.UTF_8)).take(CLASS_HASH_LENGTH)
        val classDescriptor = "L$GENERATED_PKG/S$classId;"
        val superDescriptor = toTypeDescriptor(stubClass)
        val superInitParam = resolveSuperInitParam(stubClass)

        val methodSpecs = methods.map { method ->
            StubMethodSpec(
                name = method.name,
                paramDescriptors = method.parameterTypes.map(::toTypeDescriptor),
                returnDescriptor = toTypeDescriptor(method.returnType),
            )
        }
        val spec = StubClassSpec(
            classDescriptor = classDescriptor,
            superDescriptor = superDescriptor,
            superInitParamDescriptor = superInitParam,
            methods = methodSpecs,
            enforcePermissionMethods = enforceMethods,
        )
        return spec to methods
    }

    /**
     * Instantiates a local [Binder] subclass of [stubClass] whose AIDL methods route to [handler].
     */
    @Suppress("TooGenericExceptionCaught")
    fun instantiate(
        serviceName: String,
        stubClass: Class<*>,
        handler: InvocationHandler,
        onInterceptorEntered: () -> Unit,
    ): AppResult<Binder> = try {
        val template = cache.computeIfAbsent(stubClass) { compileAndLoad(it) }
        val instance = allocateInstance(template.generatedClass) as Binder
        val bridge = MethodTableBridge(instance, template.methods, handler, onInterceptorEntered)
        template.bridgeField.set(instance, bridge)
        AppResult.Success(instance)
    } catch (ex: Throwable) {
        AppResult.Failure(
            EngineError.Binder(
                serviceName = serviceName,
                methodName = "StubSubclassFactory.instantiate",
                code = BinderErrorCodes.PROXY_CREATION_FAILED,
                message = "Failed creating local Stub subclass for ${stubClass.name}: ${ex.message}",
                cause = ex,
            ),
        )
    }

    /**
     * Pre-compiles a batch of `IXxx$Stub` classes into a single deterministic merged DEX 035
     * image, persisted read-only and loaded via standard [PathClassLoader] when a cache directory
     * is configured (eliminating `InMemoryDexClassLoader` presence and per-process recompilation).
     */
    @Suppress("TooGenericExceptionCaught")
    fun precompileBatch(stubClasses: List<Class<*>>) {
        val pending = stubClasses.distinct().filter { !cache.containsKey(it) }.sortedBy { it.name }
        if (pending.isEmpty()) return
        val built = pending.map { clazz -> clazz to buildSpec(clazz) }
        val dexBytes = runCatching {
            DexBytecodeWriter.buildMultiClassDex(built.map { it.second.first })
        }.getOrNull() ?: return
        val parentLoader = StubMethodBridge::class.java.classLoader
        val loader = runCatching {
            createDexClassLoader(dexBytes, parentLoader)
        }.getOrNull() ?: return
        built.forEach { (stubClass, pair) ->
            val (spec, methods) = pair
            runCatching {
                val binaryName = spec.classDescriptor.removePrefix("L").removeSuffix(";").replace('/', '.')
                val generatedClass = loader.loadClass(binaryName)
                val bridgeField = generatedClass.getDeclaredField(spec.bridgeFieldName).apply { isAccessible = true }
                cache.putIfAbsent(stubClass, GeneratedStubTemplate(generatedClass, methods, bridgeField))
            }
        }
    }

    private fun compileAndLoad(stubClass: Class<*>): GeneratedStubTemplate {
        val (spec, methods) = buildSpec(stubClass)
        val dexBytes = DexBytecodeWriter.buildDex(spec)
        val parentLoader = resolveParentClassLoader(stubClass)
        val loader = createDexClassLoader(dexBytes, parentLoader)
        val binaryName = spec.classDescriptor.removePrefix("L").removeSuffix(";").replace('/', '.')
        val generatedClass = loader.loadClass(binaryName)
        val bridgeField = generatedClass.getDeclaredField(spec.bridgeFieldName).apply { isAccessible = true }
        return GeneratedStubTemplate(generatedClass, methods, bridgeField)
    }

    private fun createDexClassLoader(dexBytes: ByteArray, parentLoader: ClassLoader?): ClassLoader {
        val cacheDir = dexCacheDir
        if (cacheDir != null) {
            val persisted = runCatching {
                StubDexCacheStore.persistReadOnlyDex(cacheDir, resolveApiLevel(), dexBytes)
            }.getOrNull()
            if (persisted != null) {
                return PathClassLoader(persisted.absolutePath, parentLoader)
            }
        }
        return InMemoryDexClassLoader(ByteBuffer.wrap(dexBytes), parentLoader)
    }

    private fun resolveApiLevel(): Int = runCatching { Build.VERSION.SDK_INT }.getOrDefault(0)

    private fun resolveParentClassLoader(stubClass: Class<*>): ClassLoader? {
        val bridgeLoader = StubMethodBridge::class.java.classLoader
        val stubLoader = stubClass.classLoader
        if (stubLoader == null || stubLoader === bridgeLoader || isAncestorClassLoader(stubLoader, bridgeLoader)) {
            return bridgeLoader
        }
        return CompositeParentClassLoader(primary = stubLoader, secondary = bridgeLoader)
    }

    private fun isAncestorClassLoader(candidate: ClassLoader, child: ClassLoader?): Boolean {
        var cur = child?.parent
        while (cur != null) {
            if (cur === candidate) return true
            cur = cur.parent
        }
        return false
    }

    private fun collectInterfaceMethods(stubClass: Class<*>): List<Method> {
        val signatures = LinkedHashMap<String, Method>()
        val aidlInterfaces = stubClass.interfaces.filter { IInterface::class.java.isAssignableFrom(it) }
        val targets = aidlInterfaces.ifEmpty { stubClass.interfaces.toList() }
        val visited = LinkedHashSet<Class<*>>()
        val queue = ArrayDeque<Class<*>>(targets)
        while (queue.isNotEmpty()) {
            val iface = queue.removeFirst()
            if (!visited.add(iface)) continue
            val allMethods = HiddenApiBypassAccessor.getDeclaredMethods(iface) +
                runCatching { iface.methods.toList() }.getOrDefault(emptyList())
            allMethods.forEach { method ->
                if (!Modifier.isStatic(method.modifiers) &&
                    !Modifier.isPrivate(method.modifiers) &&
                    method.declaringClass != Any::class.java &&
                    method.name != "asBinder"
                ) {
                    val key = "${method.name}(${method.parameterTypes.joinToString(",") { it.name }})"
                    signatures.putIfAbsent(key, method)
                }
            }
            iface.interfaces.forEach { queue.addLast(it) }
        }
        return signatures.entries.sortedBy { it.key }.map { it.value }
    }

    private fun collectEnforcePermissionMethods(stubClass: Class<*>): List<String> =
        HiddenApiBypassAccessor.getDeclaredMethods(stubClass)
            .asSequence()
            .filter { method ->
                method.name.endsWith(ENFORCE_PERMISSION_SUFFIX) &&
                    method.parameterCount == 0 &&
                    method.returnType == Void.TYPE &&
                    !Modifier.isFinal(method.modifiers) &&
                    !Modifier.isStatic(method.modifiers) &&
                    !Modifier.isPrivate(method.modifiers)
            }
            .map { it.name }
            .distinct()
            .sorted()
            .toList()

    private fun resolveSuperInitParam(stubClass: Class<*>): String? {
        val ctors = HiddenApiBypassAccessor.getDeclaredConstructors(stubClass)
        val hasZeroArg = ctors.any { it.parameterCount == 0 }
        if (hasZeroArg) return null
        val enforcerCtor = ctors.firstOrNull { ctor ->
            ctor.parameterCount == 1 && ctor.parameterTypes[0].name == PERMISSION_ENFORCER_CLASS
        }
        return enforcerCtor?.let { toTypeDescriptor(it.parameterTypes[0]) }
    }

    private fun allocateInstance(clazz: Class<*>): Any {
        val unsafeResult = runCatching {
            val unsafeClass = Class.forName("sun.misc.Unsafe")
            val field = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }
            val unsafe = field.get(null)
            val alloc = unsafeClass.getMethod("allocateInstance", Class::class.java)
            alloc.invoke(unsafe, clazz)
        }.getOrNull()
        if (unsafeResult != null) return unsafeResult
        val ctor = clazz.getDeclaredConstructor().apply { isAccessible = true }
        return ctor.newInstance()
    }

    internal fun toTypeDescriptor(clazz: Class<*>): String = when {
        clazz == Void.TYPE -> "V"
        clazz == Boolean::class.javaPrimitiveType -> "Z"
        clazz == Byte::class.javaPrimitiveType -> "B"
        clazz == Char::class.javaPrimitiveType -> "C"
        clazz == Short::class.javaPrimitiveType -> "S"
        clazz == Int::class.javaPrimitiveType -> "I"
        clazz == Long::class.javaPrimitiveType -> "J"
        clazz == Float::class.javaPrimitiveType -> "F"
        clazz == Double::class.javaPrimitiveType -> "D"
        clazz.isArray -> clazz.name.replace('.', '/')
        else -> "L${clazz.name.replace('.', '/')};"
    }

    private class MethodTableBridge(
        private val proxyInstance: Any,
        private val methods: List<Method>,
        private val handler: InvocationHandler,
        private val onInterceptorEntered: () -> Unit,
    ) : StubMethodBridge {
        override fun dispatch(methodIndex: Int, args: Array<Any?>?): Any? {
            onInterceptorEntered()
            val method = methods[methodIndex]
            val result = handler.invoke(proxyInstance, method, args)
            if (result != null || !method.returnType.isPrimitive) {
                return result
            }
            return defaultPrimitiveValue(method.returnType)
        }

        private fun defaultPrimitiveValue(type: Class<*>): Any? = when (type) {
            Boolean::class.javaPrimitiveType -> false
            Byte::class.javaPrimitiveType -> 0.toByte()
            Char::class.javaPrimitiveType -> '\u0000'
            Short::class.javaPrimitiveType -> 0.toShort()
            Int::class.javaPrimitiveType -> 0
            Long::class.javaPrimitiveType -> 0L
            Float::class.javaPrimitiveType -> 0f
            Double::class.javaPrimitiveType -> 0.0
            else -> null
        }
    }

    /**
     * Bridges framework bootclasspath (`IXxx$Stub`) and app classloader (`StubMethodBridge`)
     * so `InMemoryDexClassLoader` resolves both cleanly regardless of classloader hierarchy.
     */
    private class CompositeParentClassLoader(primary: ClassLoader?, private val secondary: ClassLoader?) :
        ClassLoader(primary ?: getSystemClassLoader()) {
        override fun loadClass(name: String, resolve: Boolean): Class<*> = try {
            super.loadClass(name, resolve)
        } catch (ex: ClassNotFoundException) {
            secondary?.loadClass(name) ?: throw ex
        }
    }
}
