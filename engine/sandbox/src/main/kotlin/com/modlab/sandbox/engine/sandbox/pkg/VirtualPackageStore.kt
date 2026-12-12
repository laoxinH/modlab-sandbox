package com.modlab.sandbox.engine.sandbox.pkg

import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.EngineError
import com.modlab.sandbox.core.model.VirtualApp
import com.modlab.sandbox.engine.sandbox.path.SandboxPathLayout
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Thread- and coroutine-safe runtime store for installed guest packages and their component manifests.
 */
@Singleton
class VirtualPackageStore @Inject constructor() {
    private val mutex = Mutex()
    private val packages = ConcurrentHashMap<PackageKey, VirtualPackageRecord>()
    private val snapshotFlow = MutableStateFlow<List<VirtualPackageRecord>>(emptyList())

    fun observeAll(): StateFlow<List<VirtualPackageRecord>> = snapshotFlow.asStateFlow()

    fun observeByUser(userId: Int = VirtualApp.DEFAULT_USER_ID): Flow<List<VirtualPackageRecord>> =
        snapshotFlow.map { list -> list.filter { it.userId == userId } }

    suspend fun put(record: VirtualPackageRecord): AppResult<VirtualPackageRecord> {
        val validationError = SandboxPathLayout.validatePackageName(record.packageName)
            ?: SandboxPathLayout.validateUserId(record.userId)
        if (validationError != null) {
            return AppResult.Failure(validationError)
        }
        return mutex.withLock {
            packages[PackageKey(record.userId, record.packageName)] = record
            publishSnapshot()
            AppResult.Success(record)
        }
    }

    suspend fun remove(
        packageName: String,
        userId: Int = VirtualApp.DEFAULT_USER_ID,
    ): AppResult<VirtualPackageRecord?> = mutex.withLock {
        val removed = packages.remove(PackageKey(userId, packageName))
        if (removed != null) {
            publishSnapshot()
        }
        AppResult.Success(removed)
    }

    fun get(packageName: String, userId: Int = VirtualApp.DEFAULT_USER_ID): VirtualPackageRecord? =
        packages[PackageKey(userId, packageName)]

    fun requirePackage(packageName: String, userId: Int = VirtualApp.DEFAULT_USER_ID): AppResult<VirtualPackageRecord> {
        val record = packages[PackageKey(userId, packageName)]
        return if (record != null) {
            AppResult.Success(record)
        } else {
            AppResult.Failure(
                EngineError.Package(
                    packageName = packageName,
                    code = CODE_PACKAGE_NOT_INSTALLED,
                    message = "Virtual package '$packageName' is not installed for user $userId",
                    context = mapOf("userId" to userId.toString()),
                ),
            )
        }
    }

    fun listPackages(userId: Int = VirtualApp.DEFAULT_USER_ID): List<VirtualPackageRecord> =
        packages.values.filter { it.userId == userId }.sortedBy { it.packageName }

    fun contains(packageName: String, userId: Int = VirtualApp.DEFAULT_USER_ID): Boolean =
        packages.containsKey(PackageKey(userId, packageName))

    suspend fun clear() {
        mutex.withLock {
            packages.clear()
            publishSnapshot()
        }
    }

    private fun publishSnapshot() {
        snapshotFlow.value = packages.values.sortedWith(
            compareBy<VirtualPackageRecord> { it.userId }.thenBy { it.packageName },
        )
    }

    private data class PackageKey(val userId: Int, val packageName: String)

    companion object {
        const val CODE_PACKAGE_NOT_INSTALLED = "ENG_PKG_NOT_INSTALLED"
    }
}
