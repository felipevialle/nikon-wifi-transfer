package com.dslrsync.app.download

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import com.dslrsync.app.camera.MediaItem
import com.dslrsync.app.camera.MediaKind
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/**
 * Grava os arquivos na galeria via MediaStore (sem permissão de armazenamento):
 * fotos em Pictures/DslrSync, vídeos em Movies/DslrSync, outros em Download/DslrSync.
 * O item fica "pendente" (invisível para outros apps) até o download terminar.
 */
class MediaStoreWriter(context: Context) {
    private val resolver = context.contentResolver

    class Target(val uri: Uri, private val pfd: ParcelFileDescriptor) : AutoCloseable {
        private val channel: FileChannel = FileOutputStream(pfd.fileDescriptor).channel

        /** Posiciona a escrita (para retomar após uma falha no meio de um bloco). */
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
        val uri = insert(item) ?: throw IOException("Não foi possível criar ${item.filename} na galeria")
        val pfd = try {
            resolver.openFileDescriptor(uri, "rw") ?: throw IOException("Sem acesso a ${item.filename}")
        } catch (e: Exception) {
            delete(uri)
            throw e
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
            put(MediaStore.MediaColumns.RELATIVE_PATH, "$dir/$FOLDER")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
            if (item.kind != MediaKind.OTHER) item.captureMillis?.let { put(MediaStore.MediaColumns.DATE_TAKEN, it) }
        }
        return try {
            resolver.insert(collection, values)
        } catch (e: IllegalArgumentException) {
            // Alguns aparelhos não aceitam RAW na coleção de imagens: usa Downloads.
            if (item.kind == MediaKind.OTHER) throw e
            values.remove(MediaStore.MediaColumns.DATE_TAKEN)
            values.put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/$FOLDER")
            resolver.insert(MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)
        }
    }

    /** Torna o arquivo visível na galeria. */
    fun publish(uri: Uri) {
        val values = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
        resolver.update(uri, values, null, null)
    }

    fun delete(uri: Uri) {
        runCatching { resolver.delete(uri, null, null) }
    }

    companion object {
        const val FOLDER = "DslrSync"
    }
}
