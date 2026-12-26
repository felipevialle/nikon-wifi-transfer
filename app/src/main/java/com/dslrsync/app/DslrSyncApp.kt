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
 * Application-scoped objects. They live as long as the process does — and the foreground
 * service keeps the process alive during downloads, together with the camera network request.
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
