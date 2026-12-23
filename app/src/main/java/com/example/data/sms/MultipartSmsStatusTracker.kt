package com.example.data.sms

import com.example.domain.model.MessageStatus
import java.util.concurrent.ConcurrentHashMap

/**
 * Tracks part-by-part SENT and DELIVERED callbacks for multipart SMS messages so status
 * transitions reflect complete confirmation across all parts rather than just part 0.
 */
class MultipartSmsStatusTracker {

    private data class PartProgress(
        val totalParts: Int,
        val succeededParts: MutableSet<Int> = mutableSetOf(),
        var anyFailed: Boolean = false
    )

    private val sentStates = ConcurrentHashMap<Long, PartProgress>()
    private val deliveryStates = ConcurrentHashMap<Long, PartProgress>()

    fun recordSentResult(
        messageId: Long,
        partIndex: Int,
        totalParts: Int,
        success: Boolean
    ): MessageStatus? {
        if (messageId <= 0L) return null
        val safeTotal = totalParts.coerceAtLeast(1)
        if (safeTotal == 1) {
            return if (success) MessageStatus.SENT else MessageStatus.FAILED
        }
        val safeIndex = partIndex.coerceIn(0, safeTotal - 1)
        val state = sentStates.computeIfAbsent(messageId) { PartProgress(safeTotal) }
        synchronized(state) {
            if (!success) {
                state.anyFailed = true
                sentStates.remove(messageId)
                return MessageStatus.FAILED
            }
            if (state.anyFailed) return MessageStatus.FAILED
            state.succeededParts.add(safeIndex)
            return if (state.succeededParts.size >= state.totalParts) {
                sentStates.remove(messageId)
                MessageStatus.SENT
            } else {
                null // Waiting for remaining parts
            }
        }
    }

    fun recordDeliveryResult(
        messageId: Long,
        partIndex: Int,
        totalParts: Int,
        success: Boolean
    ): MessageStatus? {
        if (messageId <= 0L) return null
        val safeTotal = totalParts.coerceAtLeast(1)
        if (safeTotal == 1) {
            return if (success) MessageStatus.DELIVERED else MessageStatus.FAILED
        }
        val safeIndex = partIndex.coerceIn(0, safeTotal - 1)
        val state = deliveryStates.computeIfAbsent(messageId) { PartProgress(safeTotal) }
        synchronized(state) {
            if (!success) {
                state.anyFailed = true
                deliveryStates.remove(messageId)
                return MessageStatus.FAILED
            }
            if (state.anyFailed) return MessageStatus.FAILED
            state.succeededParts.add(safeIndex)
            return if (state.succeededParts.size >= state.totalParts) {
                deliveryStates.remove(messageId)
                MessageStatus.DELIVERED
            } else {
                null
            }
        }
    }
}
