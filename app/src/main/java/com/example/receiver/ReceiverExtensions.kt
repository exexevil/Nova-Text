package com.example.receiver

import android.content.BroadcastReceiver
import com.example.util.SafeLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Executes async BroadcastReceiver work inside the application's supervised CoroutineScope,
 * enforces a bounded timeout under Android's BroadcastReceiver ANR window, catches unexpected
 * exceptions cleanly, and guarantees PendingResult.finish() is called exactly once.
 */
fun BroadcastReceiver.goAsyncSafely(
    scope: CoroutineScope,
    tag: String,
    timeoutMs: Long = 8_500L,
    block: suspend () -> Unit
) {
    val pendingResult: BroadcastReceiver.PendingResult? = goAsync()
    val finished = AtomicBoolean(false)

    fun finishOnce() {
        if (finished.compareAndSet(false, true)) {
            runCatching { pendingResult?.finish() }
        }
    }

    try {
        scope.launch {
            try {
                withTimeout(timeoutMs) {
                    block()
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                SafeLogger.e(tag, "Async receiver execution failed safely", t)
            } finally {
                finishOnce()
            }
        }
    } catch (t: Throwable) {
        SafeLogger.e(tag, "Failed to launch async receiver job", t)
        finishOnce()
    }
}
