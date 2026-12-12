package com.modlab.sandbox.engine.sandbox.persistence

import com.modlab.sandbox.core.model.SharedPublicDirectory

/**
 * Inverted preferences contract allowing `engine:sandbox` to query host-enabled shared public
 * directories without depending on `core:data`.
 */
fun interface SharedPublicDirectoriesProvider {
    suspend fun getSharedDirectories(): Set<SharedPublicDirectory>
}
