package com.example.data.sms

/**
 * Explicit outcome wrapper for Telephony Provider queries.
 * Prevents transient SecurityExceptions, null cursors, or SQLite failures from ever
 * being misread as "empty inbox" or causing destructive deletion/cursor corruption.
 */
sealed class ProviderResult<out T> {
    data class Success<T>(val value: T) : ProviderResult<T>()
    data object PermissionDenied : ProviderResult<Nothing>()
    data class Failure(val reason: String, val throwable: Throwable? = null) : ProviderResult<Nothing>()
}
