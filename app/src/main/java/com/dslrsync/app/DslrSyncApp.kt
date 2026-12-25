package com.dslrsync.app

import android.app.Application
import android.content.Context
import com.dslrsync.app.camera.CameraSession
import com.dslrsync.app.camera.ThumbnailCache
import com.dslrsync.app.download.DownloadQueue
import com.dslrsync.app.download.DownloadedRegistry
import com.dslrsync.app.download.MediaStoreWriter
import com.dslrsync.app.settings.AppSettings
import com.dslrsync.app.wifi.CameraWifi

/**
 * Objetos de escopo da aplicação. Eles vivem enquanto o processo viver — e o serviço em
 * primeiro plano mantém o processo vivo durante os downloads, junto com a rede da câmera.
 */
class AppGraph(context: Context) {
    val settings = AppSettings(context)
    val wifi = CameraWifi(context)
    val registry = DownloadedRegistry(context)
    val thumbnails = ThumbnailCache(context)
    val session = CameraSession(settings, wifi, thumbnails)
    val writer = MediaStoreWriter(context)
    val downloads = DownloadQueue(context)
}

class DslrSyncApp : Application() {
    lateinit var graph: AppGraph
        private set

    override fun onCreate() {
        super.onCreate()
        graph = AppGraph(this)
    }
}

val Context.graph: AppGraph get() = (applicationContext as DslrSyncApp).graph
