package com.modlab.sandbox.engine.binder

import com.modlab.sandbox.engine.binder.proxies.ActivityClientLifecycleListener
import com.modlab.sandbox.engine.binder.proxies.ActivityClientProxy
import com.modlab.sandbox.engine.binder.proxies.ActivityManagerProxy
import com.modlab.sandbox.engine.binder.proxies.ActivityServiceIntentDelegate
import com.modlab.sandbox.engine.binder.proxies.ActivityStartIntentDelegate
import com.modlab.sandbox.engine.binder.proxies.ActivityTaskManagerProxy
import com.modlab.sandbox.engine.binder.proxies.ActivityThreadHandlerProxy
import com.modlab.sandbox.engine.binder.proxies.AlarmManagerProxy
import com.modlab.sandbox.engine.binder.proxies.AppOpsManagerProxy
import com.modlab.sandbox.engine.binder.proxies.AppWidgetManagerProxy
import com.modlab.sandbox.engine.binder.proxies.AutofillManagerProxy
import com.modlab.sandbox.engine.binder.proxies.ConnectivityManagerProxy
import com.modlab.sandbox.engine.binder.proxies.ContentProviderProxy
import com.modlab.sandbox.engine.binder.proxies.ContentProviderResolutionDelegate
import com.modlab.sandbox.engine.binder.proxies.ContentProviderUriTransformer
import com.modlab.sandbox.engine.binder.proxies.ContentServiceProxy
import com.modlab.sandbox.engine.binder.proxies.InputMethodManagerProxy
import com.modlab.sandbox.engine.binder.proxies.JobInfoDelegate
import com.modlab.sandbox.engine.binder.proxies.JobSchedulerProxy
import com.modlab.sandbox.engine.binder.proxies.LegacyStoragePermissionBridge
import com.modlab.sandbox.engine.binder.proxies.LocaleManagerProxy
import com.modlab.sandbox.engine.binder.proxies.NewIntentUnwrapper
import com.modlab.sandbox.engine.binder.proxies.NotificationIconConverter
import com.modlab.sandbox.engine.binder.proxies.NotificationManagerProxy
import com.modlab.sandbox.engine.binder.proxies.PackageInstallerProxy
import com.modlab.sandbox.engine.binder.proxies.PackageManagerProxy
import com.modlab.sandbox.engine.binder.proxies.PermissionManagerProxy
import com.modlab.sandbox.engine.binder.proxies.PermissionResultTransactionRewriter
import com.modlab.sandbox.engine.binder.proxies.ShortcutManagerProxy
import com.modlab.sandbox.engine.binder.proxies.StorageManagerProxy
import com.modlab.sandbox.engine.binder.proxies.StorageVolumeDelegate
import com.modlab.sandbox.engine.binder.proxies.TaskDescriptionProtector
import com.modlab.sandbox.engine.binder.proxies.UriGrantsManagerProxy
import com.modlab.sandbox.engine.binder.proxies.UserManagerProxy
import com.modlab.sandbox.engine.binder.proxies.VirtualPackageDelegate
import com.modlab.sandbox.engine.binder.proxies.VirtualPackageInstallerDelegate
import com.modlab.sandbox.engine.binder.proxies.WifiManagerProxy
import com.modlab.sandbox.engine.binder.proxies.WindowManagerProxy
import java.util.concurrent.ConcurrentHashMap

/**
 * Optional delegates supplied by `engine:sandbox` when wiring the default 15 core Binder proxies.
 */
data class BinderProxyDelegates(
    val activityLaunchCallback: ActivityLaunchCallback = ActivityLaunchCallback.PASS_THROUGH,
    val newIntentUnwrapper: NewIntentUnwrapper? = null,
    val sharedActivityThreadHandlerProxy: ActivityThreadHandlerProxy? = null,
    val activityServiceIntentDelegate: ActivityServiceIntentDelegate? = null,
    val activityStartIntentDelegate: ActivityStartIntentDelegate? = null,
    val activityClientLifecycleListener: ActivityClientLifecycleListener? = null,
    val virtualPackageDelegate: VirtualPackageDelegate? = null,
    val storageVolumeDelegate: StorageVolumeDelegate? = null,
    val jobInfoDelegate: JobInfoDelegate? = null,
    val contentProviderResolutionDelegate: ContentProviderResolutionDelegate? = null,
    val contentProviderUriTransformer: ContentProviderUriTransformer? = null,
    val taskDescriptionProtector: TaskDescriptionProtector? = null,
    val notificationIconConverter: NotificationIconConverter? = null,
    val packageInstallerDelegate: VirtualPackageInstallerDelegate? = null,
    val visualUserSelectedGrantedProvider: () -> Boolean = { false },
)

/**
 * Central registry managing installation, lookup, invocation counters, and health snapshots
 * for all registered [AbstractBinderProxy] instances.
 */
class BinderProxyRegistry(private val binderContext: BinderContext) {
    private val proxies = ConcurrentHashMap<String, AbstractBinderProxy>()
    private val orderedNames = mutableListOf<String>()

    @Synchronized
    fun register(proxy: AbstractBinderProxy) {
        if (!proxies.containsKey(proxy.serviceName)) {
            orderedNames.add(proxy.serviceName)
        }
        proxies[proxy.serviceName] = proxy
    }

    fun registerAll(proxyList: Iterable<AbstractBinderProxy>) {
        for (proxy in proxyList) {
            register(proxy)
        }
    }

    fun getProxy(serviceName: String): AbstractBinderProxy? = proxies[serviceName]

    @Suppress("UNCHECKED_CAST")
    fun <T : AbstractBinderProxy> getTypedProxy(serviceName: String, clazz: Class<T>): T? {
        val proxy = proxies[serviceName]
        return if (clazz.isInstance(proxy)) clazz.cast(proxy) else null
    }

    @Synchronized
    fun registeredServiceNames(): List<String> = orderedNames.toList()

    /**
     * Installs a single registered proxy by [serviceName], converting missing registrations or
     * unexpected exceptions into [BinderHookResult.Failed] with [com.modlab.sandbox.core.error.EngineError.Binder].
     */
    fun install(serviceName: String): BinderHookResult {
        val proxy = proxies[serviceName] ?: return BinderHookResult.Failed(
            serviceName = serviceName,
            error = binderContext.reportError(
                serviceName = serviceName,
                methodName = "install",
                code = BinderErrorCodes.SERVICE_NOT_FOUND,
                message = "No Binder proxy registered for service '$serviceName'",
            ),
        )
        return installSafely(proxy)
    }

    /**
     * Installs every registered proxy in registration order, isolating individual service failures.
     *
     * Services listed in [loopbackHandledServices] are already bound to local `IXxx$Stub` loopback
     * endpoints and must skip `ServiceManager.sCache` JDK proxy replacement.
     */
    fun installAll(loopbackHandledServices: Set<String> = emptySet()): BinderInstallReport {
        val names = registeredServiceNames()
        val results = LinkedHashMap<String, BinderHookResult>(names.size)
        for (name in names) {
            val proxy = proxies[name] ?: continue
            results[name] = if (name in loopbackHandledServices && proxy.isInstalled) {
                BinderHookResult.Installed(name)
            } else {
                installSafely(proxy)
            }
        }
        return BinderInstallReport(results = results, healthSnapshot = healthSnapshot())
    }

    /**
     * Captures a point-in-time diagnostic health snapshot across all registered proxies.
     */
    fun healthSnapshot(): BinderHealthSnapshot {
        val snapshots = registeredServiceNames().mapNotNull { proxies[it]?.snapshot() }
        var installed = 0
        var degraded = 0
        var failed = 0
        var totalInvocations = 0L
        var totalErrors = 0L
        for (item in snapshots) {
            when (item.state) {
                BinderProxyState.INSTALLED -> installed++
                BinderProxyState.DEGRADED -> degraded++
                BinderProxyState.FAILED -> failed++
                BinderProxyState.PENDING -> Unit
            }
            totalInvocations += item.invocationCount
            totalErrors += item.errorCount
        }
        return BinderHealthSnapshot(
            totalCount = snapshots.size,
            installedCount = installed,
            degradedCount = degraded,
            failedCount = failed,
            totalInvocations = totalInvocations,
            totalErrors = totalErrors,
            services = snapshots,
        )
    }

    private fun installSafely(proxy: AbstractBinderProxy): BinderHookResult = try {
        proxy.install()
    } catch (ex: Exception) {
        val error = binderContext.reportError(
            serviceName = proxy.serviceName,
            methodName = "install",
            code = BinderErrorCodes.PROXY_INSTALL_FAILED,
            message = "Unexpected failure installing proxy ${proxy.serviceName}: ${ex.message}",
            cause = ex,
        )
        BinderHookResult.Failed(proxy.serviceName, error)
    }

    companion object {
        const val CORE_PROXY_COUNT = 23

        /**
         * Creates a [BinderProxyRegistry] pre-populated with all 15 Phase-1 core system service proxies.
         */
        fun createDefault(
            binderContext: BinderContext,
            serviceManagerHook: ServiceManagerHook = ServiceManagerHook.Default,
            delegates: BinderProxyDelegates = BinderProxyDelegates(),
        ): BinderProxyRegistry {
            val registry = BinderProxyRegistry(binderContext)
            val contentProviderProxy = ContentProviderProxy(
                binderContext = binderContext,
                serviceManagerHook = serviceManagerHook,
                uriTransformer = delegates.contentProviderUriTransformer,
            )
            val legacyStorageBridge = LegacyStoragePermissionBridge(
                binderContext = binderContext,
                isVisualUserSelectedGranted = delegates.visualUserSelectedGrantedProvider,
            )
            val permissionResultRewriter = PermissionResultTransactionRewriter(legacyStorageBridge)
            registry.register(contentProviderProxy)
            registry.registerAll(
                buildComponentProxies(
                    binderContext = binderContext,
                    serviceManagerHook = serviceManagerHook,
                    contentProviderProxy = contentProviderProxy,
                    delegates = delegates,
                    legacyStorageBridge = legacyStorageBridge,
                    permissionResultRewriter = permissionResultRewriter,
                ),
            )
            registry.registerAll(
                buildSystemProxies(binderContext, serviceManagerHook, delegates, legacyStorageBridge),
            )
            return registry
        }

        private fun buildComponentProxies(
            binderContext: BinderContext,
            serviceManagerHook: ServiceManagerHook,
            contentProviderProxy: ContentProviderProxy,
            delegates: BinderProxyDelegates,
            legacyStorageBridge: LegacyStoragePermissionBridge,
            permissionResultRewriter: PermissionResultTransactionRewriter,
        ): List<AbstractBinderProxy> = listOf(
            ActivityManagerProxy(
                binderContext = binderContext,
                serviceManagerHook = serviceManagerHook,
                contentProviderProxy = contentProviderProxy,
                intentDelegate = delegates.activityServiceIntentDelegate,
                contentProviderResolutionDelegate = delegates.contentProviderResolutionDelegate,
                legacyStorageBridge = legacyStorageBridge,
            ),
            ActivityTaskManagerProxy(
                binderContext = binderContext,
                serviceManagerHook = serviceManagerHook,
                startIntentDelegate = delegates.activityStartIntentDelegate,
                taskDescriptionProtector = delegates.taskDescriptionProtector,
                legacyStorageBridge = legacyStorageBridge,
            ),
            ActivityClientProxy(
                binderContext = binderContext,
                serviceManagerHook = serviceManagerHook,
                lifecycleListener = delegates.activityClientLifecycleListener,
                taskDescriptionProtector = delegates.taskDescriptionProtector,
            ),
            PackageManagerProxy(
                binderContext = binderContext,
                serviceManagerHook = serviceManagerHook,
                virtualPackageDelegate = delegates.virtualPackageDelegate,
                packageInstallerProxy = delegates.packageInstallerDelegate?.let { installerDelegate ->
                    PackageInstallerProxy(binderContext = binderContext, delegate = installerDelegate)
                },
                legacyStorageBridge = legacyStorageBridge,
            ),
            delegates.sharedActivityThreadHandlerProxy?.also { existing ->
                existing.launchCallback = delegates.activityLaunchCallback
                existing.newIntentUnwrapper = delegates.newIntentUnwrapper
                existing.permissionResultRewriter = permissionResultRewriter
            } ?: ActivityThreadHandlerProxy(
                binderContext = binderContext,
                serviceManagerHook = serviceManagerHook,
                initialCallback = delegates.activityLaunchCallback,
                initialNewIntentUnwrapper = delegates.newIntentUnwrapper,
                initialPermissionResultRewriter = permissionResultRewriter,
            ),
        )

        private fun buildSystemProxies(
            binderContext: BinderContext,
            serviceManagerHook: ServiceManagerHook,
            delegates: BinderProxyDelegates,
            legacyStorageBridge: LegacyStoragePermissionBridge,
        ): List<AbstractBinderProxy> = listOf(
            PermissionManagerProxy(binderContext, serviceManagerHook, legacyStorageBridge),
            AppOpsManagerProxy(binderContext, serviceManagerHook),
            StorageManagerProxy(
                binderContext = binderContext,
                serviceManagerHook = serviceManagerHook,
                volumeDelegate = delegates.storageVolumeDelegate,
            ),
            ContentServiceProxy(binderContext, serviceManagerHook),
            NotificationManagerProxy(
                binderContext = binderContext,
                serviceManagerHook = serviceManagerHook,
                iconConverter = delegates.notificationIconConverter,
            ),
            WindowManagerProxy(binderContext, serviceManagerHook),
            JobSchedulerProxy(
                binderContext = binderContext,
                serviceManagerHook = serviceManagerHook,
                jobInfoDelegate = delegates.jobInfoDelegate,
            ),
            UserManagerProxy(binderContext, serviceManagerHook),
            ConnectivityManagerProxy(binderContext, serviceManagerHook),
            UriGrantsManagerProxy(
                binderContext = binderContext,
                serviceManagerHook = serviceManagerHook,
                uriTransformer = delegates.contentProviderUriTransformer,
            ),
            ShortcutManagerProxy(binderContext, serviceManagerHook),
            LocaleManagerProxy(binderContext, serviceManagerHook),
            WifiManagerProxy(binderContext, serviceManagerHook),
            AppWidgetManagerProxy(binderContext, serviceManagerHook),
            AutofillManagerProxy(binderContext, serviceManagerHook),
            InputMethodManagerProxy(binderContext, serviceManagerHook),
            AlarmManagerProxy(binderContext, serviceManagerHook),
        )
    }
}
