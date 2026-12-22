package com.example.data.sms

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.PersistableBundle

object ClipboardHelper {
    /**
     * Copies text to the system clipboard. When [isSensitive] is true (such as OTP codes),
     * attaches the Android sensitive-content flag so Android 13+ masks the clipboard preview.
     */
    fun copyText(
        context: Context,
        label: String,
        text: String,
        isSensitive: Boolean = false
    ) {
        val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return
        val clip = ClipData.newPlainText(label, text)
        if (isSensitive) {
            val extras = PersistableBundle().apply {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                } else {
                    putBoolean("android.content.extra.IS_SENSITIVE", true)
                }
            }
            clip.description.extras = extras
        }
        clipboard.setPrimaryClip(clip)
    }
}
