package com.dslrsync.app.download

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

/**
 * Lembra quais arquivos da câmera já foram baixados (chave = nome|tamanho|data), para marcar
 * as miniaturas e permitir "selecionar só os novos".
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
