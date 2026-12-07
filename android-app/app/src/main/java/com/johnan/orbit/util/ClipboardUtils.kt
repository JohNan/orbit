package com.johnan.orbit.util

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.PersistableBundle

/**
 * Safely reads plain text from the system clipboard.
 */
fun getTextFromClipboard(context: Context): String? =
    try {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        val clip = clipboard?.primaryClip
        if (clip != null && clip.itemCount > 0) {
            clip.getItemAt(0).coerceToText(context)?.toString()
        } else {
            null
        }
    } catch (_: Exception) {
        null
    }

/**
 * Safely writes plain text to the system clipboard, marking it sensitive on Android 13+.
 */
fun copyToClipboard(
    context: Context,
    label: String,
    text: String,
    isSensitive: Boolean = true,
): Boolean {
    if (text.isEmpty()) return false
    return try {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return false
        val clip = ClipData.newPlainText(label, text)
        if (isSensitive && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            clip.description.extras =
                PersistableBundle().apply {
                    putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                }
        }
        clipboard.setPrimaryClip(clip)
        true
    } catch (_: Exception) {
        false
    }
}
