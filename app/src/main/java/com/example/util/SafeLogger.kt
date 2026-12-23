package com.example.util

import android.util.Log
import com.example.BuildConfig

/**
 * Privacy-preserving logger for NOVA Messages.
 * Never logs message bodies, OTP codes, phone numbers, contact names, or content URIs.
 */
object SafeLogger {
    private const val PREFIX = "NOVA"

    fun d(tag: String, message: String) {
        if (BuildConfig.DEBUG) {
            runCatching { Log.d("$PREFIX/$tag", message) }
        }
    }

    fun w(tag: String, message: String, throwable: Throwable? = null) {
        runCatching {
            if (throwable != null) {
                Log.w("$PREFIX/$tag", "$message (${throwable::class.java.simpleName})")
            } else {
                Log.w("$PREFIX/$tag", message)
            }
        }
    }

    fun e(tag: String, message: String, throwable: Throwable? = null) {
        runCatching {
            if (throwable != null) {
                Log.e("$PREFIX/$tag", "$message (${throwable::class.java.simpleName})")
            } else {
                Log.e("$PREFIX/$tag", message)
            }
        }
    }
}
