package com.dslrsync.app.download

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import com.dslrsync.app.R
import com.dslrsync.app.camera.MediaItem
import com.dslrsync.app.camera.MediaKind
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/** Writing to the phone's storage failed (not a camera/network problem, so no retry). */
class StorageException(cause: Throwable) : RuntimeException(cause.message, cause)

/**
 * Saves files to the gallery through MediaStore (no storage permission needed): photos in
 * Pictures/<folder>, videos in Movies/<folder>, anything else in Download/<folder>. The entry stays
 * "pending" (invisible to other apps) until the download finishes.
 */
class MediaStoreWriter(context: Context) {
    private val resolver = context.contentResolver
    private val folder = context.getString(R.string.downloads_folder)

    class Target(val uri: Uri, private val pfd: ParcelFileDescriptor) : AutoCloseable {
        private val channel: FileChannel = FileOutputStream(pfd.fileDescriptor).channel

        /** Moves the write position (to resume after a failure in the middle of a chunk). */
        fun seek(position: Long) {
            channel.position(position)
        }

        fun write(buffer: ByteArray, offset: Int, length: Int) {
            val bb = ByteBuffer.wrap(buffer, offset, length)
            while (bb.hasRemaining()) channel.write(bb)
        }

        fun truncate(size: Long) {
            channel.truncate(size)
        }

        override fun close() {
            runCatching { channel.force(false) }
            runCatching { channel.close() }
            runCatching { pfd.close() }
        }
    }

    fun create(item: MediaItem): Target {
        val uri = try {
            insert(item)
        } catch (e: Exception) {
            throw StorageException(e)
        } ?: throw StorageException(IOException("Could not create ${item.filename} in MediaStore"))
        val pfd = try {
            resolver.openFileDescriptor(uri, "rw") ?: throw IOException("No access to ${item.filename}")
        } catch (e: Exception) {
            delete(uri)
            throw StorageException(e)
        }
        return Target(uri, pfd)
    }

    private fun insert(item: MediaItem): Uri? {
        val (collection, dir) = when (item.kind) {
            MediaKind.VIDEO -> MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY) to
                Environment.DIRECTORY_MOVIES
            MediaKind.JPEG, MediaKind.RAW -> MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY) to
                Environment.DIRECTORY_PICTURES
            MediaKind.OTHER -> MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY) to
                Environment.DIRECTORY_DOWNLOADS
        }
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, item.filename)
            put(MediaStore.MediaColumns.MIME_TYPE, item.mimeType)
            put(MediaStore.MediaColumns.RELATIVE_PATH, "$dir/$folder")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
            if (item.kind != MediaKind.OTHER) item.captureMillis?.let { put(MediaStore.MediaColumns.DATE_TAKEN, it) }
        }
        return try {
            resolver.insert(collection, values)
        } catch (e: IllegalArgumentException) {
            // Some devices reject RAW files in the images collection: fall back to Downloads.
            if (item.kind == MediaKind.OTHER) throw e
            values.remove(MediaStore.MediaColumns.DATE_TAKEN)
            values.put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/$folder")
            resolver.insert(MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)
        }
    }

    /** Makes the file visible in the gallery. */
    fun publish(uri: Uri) {
        val values = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
        resolver.update(uri, values, null, null)
    }

    fun delete(uri: Uri) {
        runCatching { resolver.delete(uri, null, null) }
    }
}
