package com.dslrsync.app.download

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

/**
 * Remembers which camera files were already downloaded (key = name|size|date), to badge the
 * thumbnails and support "select only not downloaded".
 */
class DownloadedRegistry(context: Context) {
    private val file = File(context.filesDir, "downloaded.txt")
    private val _keys = MutableStateFlow(load())
    val keys: StateFlow<Set<String>> = _keys.asStateFlow()

    private fun load(): Set<String> =
        if (file.exists()) file.readLines().filter { it.isNotBlank() }.toSet() else emptySet()

    @Synchronized
    fun markDownloaded(key: String) {
        if (key in _keys.value) return
        file.appendText(key + "\n")
        _keys.value = _keys.value + key
    }

    @Synchronized
    fun clear() {
        file.delete()
        _keys.value = emptySet()
    }
}
