package com.rajma.agent.core

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers

/** Injectable dispatchers keep the engine testable off-device. */
data class AppDispatchers(
    val io: CoroutineDispatcher = Dispatchers.IO,
    val default: CoroutineDispatcher = Dispatchers.Default,
    val main: CoroutineDispatcher = Dispatchers.Main,
)

/** Result wrapper used by non-streaming code paths. */
sealed interface RajmaResult<out T> {
    data class Ok<T>(val value: T) : RajmaResult<T>
    data class Err(val message: String, val cause: Throwable? = null) : RajmaResult<Nothing>

    fun valueOrNull(): T? = (this as? Ok)?.value

    companion object {
        fun <T> ok(value: T): RajmaResult<T> = Ok(value)
        fun err(message: String, cause: Throwable? = null): RajmaResult<Nothing> = Err(message, cause)
    }
}

inline fun <T, R> RajmaResult<T>.map(transform: (T) -> R): RajmaResult<R> = when (this) {
    is RajmaResult.Ok -> RajmaResult.Ok(transform(value))
    is RajmaResult.Err -> this
}