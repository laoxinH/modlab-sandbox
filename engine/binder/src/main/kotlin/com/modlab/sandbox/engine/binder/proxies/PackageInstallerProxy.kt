package com.modlab.sandbox.engine.binder.proxies

import android.content.IntentSender
import android.content.pm.PackageInstaller
import android.os.Binder
import android.os.ParcelFileDescriptor
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.engine.binder.BinderContext
import com.modlab.sandbox.engine.binder.BinderErrorCodes
import com.modlab.sandbox.engine.binder.BinderReflection
import com.modlab.sandbox.engine.binder.TypeBasedArgRewriter
import com.modlab.sandbox.engine.binder.loopback.BinderLoopbackDispatcher
import com.modlab.sandbox.engine.binder.loopback.LocalInterfaceBinder
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Method
import java.lang.reflect.Proxy

/**
 * Optional delegate plugged by `engine:sandbox` into [PackageInstallerProxy] so modern guest
 * apps using `PackageInstaller.Session` (`createSession` -> `openWrite` -> `commit`) stage and
 * install/update APKs inside ModLab Sandbox instead of invoking Android's system PackageInstaller.
 */
interface VirtualPackageInstallerDelegate {
    fun createSession(params: PackageInstaller.SessionParams?, installerPackageName: String?, userId: Int): Int?

    fun isVirtualSession(sessionId: Int): Boolean

    fun openWrite(sessionId: Int, name: String, offsetBytes: Long, lengthBytes: Long): ParcelFileDescriptor?

    fun openRead(sessionId: Int, name: String): ParcelFileDescriptor?

    fun getNames(sessionId: Int): Array<String>

    fun removeSplit(sessionId: Int, splitName: String)

    fun commitSession(sessionId: Int, statusReceiver: IntentSender?)

    fun abandonSession(sessionId: Int)

    fun getSessionInfo(sessionId: Int): PackageInstaller.SessionInfo? = null
}

/**
 * Dynamic proxy wrapper for `android.content.pm.IPackageInstaller` and virtual
 * `android.content.pm.IPackageInstallerSession` instances returned by `IPackageManager.getPackageInstaller()`.
 */
class PackageInstallerProxy(
    private val binderContext: BinderContext,
    private val delegate: VirtualPackageInstallerDelegate,
) {
    @Volatile
    private var cachedWrappedInstaller: Any? = null

    fun wrap(rawInstaller: Any): Any {
        val existing = cachedWrappedInstaller
        val interfaces = if (existing == null && !Proxy.isProxyClass(rawInstaller.javaClass)) {
            BinderReflection.collectAllInterfaces(rawInstaller.javaClass)
        } else {
            emptyArray()
        }
        return when {
            existing != null -> existing
            interfaces.isEmpty() -> rawInstaller
            else -> createInstallerProxy(rawInstaller, interfaces)
        }
    }

    private fun createInstallerProxy(rawInstaller: Any, interfaces: Array<Class<*>>): Any {
        var localBinder: android.os.IBinder? = null
        val handler = InvocationHandler { proxy, method, rawArgs ->
            if (method.name == "asBinder" && BinderLoopbackDispatcher.isActive()) {
                localBinder ?: LocalInterfaceBinder.wrapOrFallback(
                    rawTarget = rawInstaller,
                    wrappedProxy = proxy,
                    descriptor = INSTALLER_INTERFACE,
                ).also { localBinder = it } ?: handleInstallerCall(rawInstaller, method, rawArgs ?: emptyArray())
            } else {
                handleInstallerCall(rawInstaller, method, rawArgs ?: emptyArray())
            }
        }
        return try {
            Proxy.newProxyInstance(rawInstaller.javaClass.classLoader ?: javaClass.classLoader, interfaces, handler)
                .also { cachedWrappedInstaller = it }
        } catch (ex: Exception) {
            binderContext.reportError(
                serviceName = SERVICE_NAME,
                methodName = "wrap",
                code = BinderErrorCodes.PROXY_CREATION_FAILED,
                message = "Failed wrapping IPackageInstaller: ${ex.message}",
                cause = ex,
            )
            rawInstaller
        }
    }

    private fun handleInstallerCall(rawInstaller: Any, method: Method, args: Array<Any?>): Any? = when (method.name) {
        "createSession" -> handleCreateSession(rawInstaller, method, args)

        "openSession" -> handleOpenSession(rawInstaller, method, args)

        "abandonSession" -> handleAbandonSession(rawInstaller, method, args)

        "getSessionInfo" -> handleGetSessionInfo(rawInstaller, method, args)

        "updateSessionAppIcon", "updateSessionAppLabel", "updateSessionAppProgress" ->
            handleVirtualSessionNoOpOrForward(rawInstaller, method, args)

        else -> forwardWithRewrite(rawInstaller, method, args)
    }

    private fun handleCreateSession(rawInstaller: Any, method: Method, args: Array<Any?>): Any? {
        val params = args.firstOrNull { it is PackageInstaller.SessionParams } as? PackageInstaller.SessionParams
        val installerPkg = args.firstOrNull { it is String } as? String ?: binderContext.guestPackageName
        val userId = binderContext.userId
        val virtualId = delegate.createSession(params, installerPkg, userId)
        return virtualId ?: forwardWithRewrite(rawInstaller, method, args)
    }

    private fun handleOpenSession(rawInstaller: Any, method: Method, args: Array<Any?>): Any? {
        val sessionId = extractFirstInt(args)
        return if (sessionId != null && delegate.isVirtualSession(sessionId)) {
            createVirtualSessionProxy(sessionId, method.returnType)
        } else {
            forwardWithRewrite(rawInstaller, method, args)
        }
    }

    private fun handleAbandonSession(rawInstaller: Any, method: Method, args: Array<Any?>): Any? {
        val sessionId = extractFirstInt(args)
        return if (sessionId != null && delegate.isVirtualSession(sessionId)) {
            delegate.abandonSession(sessionId)
            null
        } else {
            forwardWithRewrite(rawInstaller, method, args)
        }
    }

    private fun handleGetSessionInfo(rawInstaller: Any, method: Method, args: Array<Any?>): Any? {
        val sessionId = extractFirstInt(args)
        return if (sessionId != null && delegate.isVirtualSession(sessionId)) {
            delegate.getSessionInfo(sessionId)
        } else {
            forwardWithRewrite(rawInstaller, method, args)
        }
    }

    private fun handleVirtualSessionNoOpOrForward(rawInstaller: Any, method: Method, args: Array<Any?>): Any? {
        val sessionId = extractFirstInt(args)
        return if (sessionId != null && delegate.isVirtualSession(sessionId)) {
            defaultReturnFor(method.returnType)
        } else {
            forwardWithRewrite(rawInstaller, method, args)
        }
    }

    private fun createVirtualSessionProxy(sessionId: Int, returnType: Class<*>): Any? {
        val sessionInterface = if (returnType.isInterface) {
            returnType
        } else {
            (BinderReflection.findClass(SESSION_INTERFACE, SERVICE_NAME) as? AppResult.Success)?.data
                ?: return null
        }
        var sessionProxyRef: Any? = null
        val tokenBinder = object : Binder() {
            override fun getInterfaceDescriptor(): String = SESSION_INTERFACE

            override fun queryLocalInterface(descriptor: String): android.os.IInterface? =
                if (descriptor == SESSION_INTERFACE) sessionProxyRef as? android.os.IInterface else null
        }
        val handler = InvocationHandler { proxy, method, rawArgs ->
            handleSessionCall(sessionId, proxy, tokenBinder, method, rawArgs ?: emptyArray())
        }
        return Proxy.newProxyInstance(
            sessionInterface.classLoader ?: javaClass.classLoader,
            arrayOf(sessionInterface),
            handler,
        ).also { sessionProxyRef = it }
    }

    private fun handleSessionCall(
        sessionId: Int,
        proxy: Any,
        tokenBinder: Binder,
        method: Method,
        args: Array<Any?>,
    ): Any? = when (method.name) {
        "asBinder" -> tokenBinder
        "openWrite" -> handleSessionOpenWrite(sessionId, args)
        "openRead" -> handleSessionOpenRead(sessionId, args)
        "getNames" -> delegate.getNames(sessionId)
        "removeSplit", "fsync", "commit", "abandon" -> handleSessionMutation(sessionId, method.name, args)
        "toString" -> "ModLabVirtualPackageInstallerSession($sessionId)"
        "hashCode" -> System.identityHashCode(proxy)
        "equals" -> proxy === args.firstOrNull()
        else -> defaultReturnFor(method.returnType)
    }

    private fun handleSessionMutation(sessionId: Int, methodName: String, args: Array<Any?>): Any? {
        when (methodName) {
            "removeSplit" -> (args.firstOrNull { it is String } as? String)?.let {
                delegate.removeSplit(sessionId, it)
            }

            "fsync" -> (args.firstOrNull { it is ParcelFileDescriptor } as? ParcelFileDescriptor)?.let { pfd ->
                runCatching { pfd.fileDescriptor.sync() }
            }

            "commit" -> delegate.commitSession(sessionId, args.firstOrNull { it is IntentSender } as? IntentSender)

            "abandon" -> delegate.abandonSession(sessionId)
        }
        return null
    }

    private fun handleSessionOpenWrite(sessionId: Int, args: Array<Any?>): ParcelFileDescriptor? {
        val name = args.firstOrNull { it is String } as? String ?: "base.apk"
        val longs = args.filterIsInstance<Long>()
        val offsetBytes = longs.getOrNull(0) ?: 0L
        val lengthBytes = longs.getOrNull(1) ?: -1L
        return delegate.openWrite(sessionId, name, offsetBytes, lengthBytes)
    }

    private fun handleSessionOpenRead(sessionId: Int, args: Array<Any?>): ParcelFileDescriptor? {
        val name = args.firstOrNull { it is String } as? String ?: return null
        return delegate.openRead(sessionId, name)
    }

    private fun forwardWithRewrite(rawInstaller: Any, method: Method, args: Array<Any?>): Any? {
        TypeBasedArgRewriter.rewriteAll(args, binderContext)
        return try {
            method.invoke(rawInstaller, *args)
        } catch (ex: java.lang.reflect.InvocationTargetException) {
            throw ex.targetException ?: ex
        }
    }

    private fun extractFirstInt(args: Array<Any?>): Int? = args.firstOrNull { it is Int } as? Int

    private fun defaultReturnFor(returnType: Class<*>): Any? = when (returnType) {
        Boolean::class.javaPrimitiveType, Boolean::class.javaObjectType -> false
        Int::class.javaPrimitiveType, Int::class.javaObjectType -> 0
        Long::class.javaPrimitiveType, Long::class.javaObjectType -> 0L
        Float::class.javaPrimitiveType, Float::class.javaObjectType -> 0f
        Double::class.javaPrimitiveType, Double::class.javaObjectType -> 0.0
        else -> null
    }

    companion object {
        const val SERVICE_NAME = "package_installer"
        private const val INSTALLER_INTERFACE = "android.content.pm.IPackageInstaller"
        private const val SESSION_INTERFACE = "android.content.pm.IPackageInstallerSession"
    }
}
