package com.modlab.sandbox.core.data.repository

import com.modlab.sandbox.core.error.AppError
import com.modlab.sandbox.core.error.AppResult
import com.modlab.sandbox.core.error.runCatchingResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

internal suspend fun <T> safeStorageCall(
    dispatcher: CoroutineDispatcher,
    location: String,
    code: String,
    context: Map<String, String> = emptyMap(),
    block: suspend () -> T,
): AppResult<T> = withContext(dispatcher) {
    runCatchingResult(
        errorMapper = { cause ->
            AppError.Storage(
                location = location,
                code = code,
                message = cause.message ?: "Storage operation failed at $location",
                cause = cause,
                context = context,
            )
        },
    ) {
        block()
    }
}

internal fun <T, R> Flow<T>.toSafeStorageFlow(
    dispatcher: CoroutineDispatcher,
    location: String,
    code: String,
    context: Map<String, String> = emptyMap(),
    transform: (T) -> R,
): Flow<AppResult<R>> = map<T, AppResult<R>> { value ->
    AppResult.Success(transform(value))
}.catch { cause ->
    if (cause is CancellationException) throw cause
    emit(
        AppResult.Failure(
            AppError.Storage(
                location = location,
                code = code,
                message = cause.message ?: "Storage stream failed at $location",
                cause = cause,
                context = context,
            ),
        ),
    )
}.flowOn(dispatcher)

internal fun validatePackageName(packageName: String, field: String = "packageName"): AppError.Validation? =
    if (packageName.isBlank()) {
        AppError.Validation(
            field = field,
            code = "APP_VALID_PKG_001",
            message = "$field must not be blank",
        )
    } else {
        null
    }

internal fun validateUserId(userId: Int): AppError.Validation? = if (userId < 0) {
    AppError.Validation(
        field = "userId",
        code = "APP_VALID_USER_001",
        message = "userId must be non-negative (was $userId)",
        context = mapOf("userId" to userId.toString()),
    )
} else {
    null
}
