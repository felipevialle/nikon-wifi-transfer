package com.dslrsync.app

import java.util.Locale

/** "850 KB", "12.4 MB", "1.80 GB" (decimal separator follows the default locale). */
fun formatBytes(bytes: Long): String {
    val kb = 1024.0
    return when {
        bytes < kb -> "$bytes B"
        bytes < kb * kb -> String.format(Locale.getDefault(), "%.0f KB", bytes / kb)
        bytes < kb * kb * kb -> String.format(Locale.getDefault(), "%.1f MB", bytes / (kb * kb))
        else -> String.format(Locale.getDefault(), "%.2f GB", bytes / (kb * kb * kb))
    }
}
