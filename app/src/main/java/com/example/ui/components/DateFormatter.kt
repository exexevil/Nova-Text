package com.example.ui.components

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

object DateFormatter {
    fun formatConversationTime(timestampMs: Long, nowMs: Long = System.currentTimeMillis()): String {
        if (timestampMs <= 0L) return ""
        val cal = Calendar.getInstance().apply { timeInMillis = timestampMs }
        val now = Calendar.getInstance().apply { timeInMillis = nowMs }

        return when {
            isSameDay(cal, now) -> SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date(timestampMs))
            isYesterday(cal, now) -> "Yesterday"
            cal.get(Calendar.YEAR) == now.get(Calendar.YEAR) &&
                now.get(Calendar.DAY_OF_YEAR) - cal.get(Calendar.DAY_OF_YEAR) in 2..6 ->
                SimpleDateFormat("EEE", Locale.getDefault()).format(Date(timestampMs))
            cal.get(Calendar.YEAR) == now.get(Calendar.YEAR) ->
                SimpleDateFormat("MMM d", Locale.getDefault()).format(Date(timestampMs))
            else -> SimpleDateFormat("M/d/yy", Locale.getDefault()).format(Date(timestampMs))
        }
    }

    fun formatMessageTime(timestampMs: Long): String {
        if (timestampMs <= 0L) return ""
        return SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date(timestampMs))
    }

    fun formatDateSeparator(timestampMs: Long, nowMs: Long = System.currentTimeMillis()): String {
        val cal = Calendar.getInstance().apply { timeInMillis = timestampMs }
        val now = Calendar.getInstance().apply { timeInMillis = nowMs }
        return when {
            isSameDay(cal, now) -> "Today"
            isYesterday(cal, now) -> "Yesterday"
            cal.get(Calendar.YEAR) == now.get(Calendar.YEAR) ->
                SimpleDateFormat("EEEE, MMM d", Locale.getDefault()).format(Date(timestampMs))
            else -> SimpleDateFormat("MMM d, yyyy", Locale.getDefault()).format(Date(timestampMs))
        }
    }

    fun formatFullTimestamp(timestampMs: Long): String {
        if (timestampMs <= 0L) return ""
        return SimpleDateFormat("MMM d, yyyy · h:mm a", Locale.getDefault()).format(Date(timestampMs))
    }

    fun isSameDay(aMs: Long, bMs: Long): Boolean {
        val a = Calendar.getInstance().apply { timeInMillis = aMs }
        val b = Calendar.getInstance().apply { timeInMillis = bMs }
        return isSameDay(a, b)
    }

    private fun isSameDay(a: Calendar, b: Calendar): Boolean =
        a.get(Calendar.YEAR) == b.get(Calendar.YEAR) &&
            a.get(Calendar.DAY_OF_YEAR) == b.get(Calendar.DAY_OF_YEAR)

    private fun isYesterday(target: Calendar, now: Calendar): Boolean {
        val clone = (now.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, -1) }
        return isSameDay(target, clone)
    }

    fun inHours(hours: Int, nowMs: Long = System.currentTimeMillis()): Long =
        nowMs + hours * 60L * 60L * 1000L

    fun tomorrowAtHour(hour: Int = 9, nowMs: Long = System.currentTimeMillis()): Long =
        Calendar.getInstance().apply {
            timeInMillis = nowMs
            add(Calendar.DAY_OF_YEAR, 1)
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
}
