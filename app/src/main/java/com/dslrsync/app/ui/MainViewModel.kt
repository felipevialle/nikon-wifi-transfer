package com.dslrsync.app.ui

import android.app.Application
import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.lifecycle.AndroidViewModel
import com.dslrsync.app.R
import com.dslrsync.app.camera.MediaItem
import com.dslrsync.app.camera.MediaKind
import com.dslrsync.app.graph
import com.dslrsync.app.settings.AppSettings
import com.dslrsync.app.wifi.WifiMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

enum class MediaFilter(@StringRes val label: Int) {
    ALL(R.string.filter_all),
    JPEG(R.string.filter_jpeg),
    RAW(R.string.filter_raw),
    VIDEO(R.string.filter_video);

    fun matches(item: MediaItem): Boolean = when (this) {
        ALL -> true
        JPEG -> item.kind == MediaKind.JPEG
        RAW -> item.kind == MediaKind.RAW
        VIDEO -> item.kind == MediaKind.VIDEO
    }
}

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val g = app.graph

    val sessionState = g.session.state
    val media = g.session.media
    val downloaded = g.registry.keys
    val downloads = g.downloads.state

    val selection = MutableStateFlow<Set<String>>(emptySet())
    val filter = MutableStateFlow(MediaFilter.ALL)
    val hideDownloaded = MutableStateFlow(false)

    var ssidPrefix by mutableStateOf(g.settings.ssidPrefix)
    var password by mutableStateOf(g.settings.wifiPassword)
    var cameraIp by mutableStateOf(g.settings.cameraIp)

    fun connect(useCurrentWifi: Boolean) {
        g.settings.ssidPrefix = ssidPrefix
        g.settings.wifiPassword = password
        g.settings.cameraIp = cameraIp
        val mode = if (useCurrentWifi) {
            WifiMode.CurrentWifi
        } else {
            WifiMode.Specifier(ssidPrefix.trim().ifBlank { AppSettings.DEFAULT_SSID_PREFIX }, password)
        }
        selection.value = emptySet()
        g.session.connect(mode)
    }

    fun disconnect() {
        g.downloads.cancelAll()
        g.session.disconnect()
        selection.value = emptySet()
    }

    fun reconnect() = g.session.reconnect()

    fun refresh() = g.session.refresh()

    fun toggle(item: MediaItem) = selection.update { if (item.key in it) it - item.key else it + item.key }

    fun setSelected(items: List<MediaItem>, selected: Boolean) = selection.update { current ->
        val keys = items.map { it.key }
        if (selected) current + keys else current - keys.toSet()
    }

    fun clearSelection() {
        selection.value = emptySet()
    }

    fun download(items: List<MediaItem>) {
        g.downloads.enqueue(items)
        selection.value = emptySet()
    }

    fun cancelDownloads() = g.downloads.cancelAll()

    fun clearFinishedDownloads() = g.downloads.clearFinished()

    fun cachedThumbnail(item: MediaItem): ImageBitmap? = g.session.cachedThumbnail(item)

    suspend fun thumbnail(item: MediaItem): ImageBitmap? = g.session.thumbnail(item)
}
