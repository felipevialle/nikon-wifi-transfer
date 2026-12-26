package com.dslrsync.app.camera

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import java.io.File
import java.security.MessageDigest

/**
 * Thumbnails in memory (LRU by bytes) and on disk (cacheDir), keyed by the file's stable key,
 * so reconnecting to the camera does not download the thumbnails again.
 */
class ThumbnailCache(context: Context) {
    private val dir = File(context.cacheDir, "thumbs").apply { mkdirs() }

    private val memory = object : LruCache<String, ImageBitmap>(48 * 1024 * 1024) {
        override fun sizeOf(key: String, value: ImageBitmap): Int = value.width * value.height * 4
    }

    fun inMemory(key: String): ImageBitmap? = memory.get(key)

    /** Looks up the disk cache (call off the main thread). */
    fun fromDisk(key: String): ImageBitmap? {
        val f = fileFor(key)
        if (!f.exists()) return null
        return decode(f.readBytes())?.also { memory.put(key, it) }
    }

    /** Stores the JPEG received from the camera and returns the decoded image. */
    fun store(key: String, jpeg: ByteArray): ImageBitmap? {
        val image = decode(jpeg) ?: return null
        runCatching { fileFor(key).writeBytes(jpeg) }
        memory.put(key, image)
        return image
    }

    private fun decode(bytes: ByteArray): ImageBitmap? {
        val opts = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)?.asImageBitmap()
    }

    private fun fileFor(key: String): File {
        val digest = MessageDigest.getInstance("SHA-1").digest(key.toByteArray())
        return File(dir, digest.joinToString("") { "%02x".format(it) } + ".jpg")
    }
}
