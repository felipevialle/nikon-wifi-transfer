package com.dslrsync.app.camera

import com.dslrsync.ptp.ObjectInfo
import com.dslrsync.ptp.PtpObjectFormat
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

enum class MediaKind { JPEG, RAW, VIDEO, OTHER }

/** A file on the camera's memory card. */
data class MediaItem(
    /** PTP handle; valid for the session it was listed in ([generation]). */
    val handle: Int,
    val generation: Int,
    val filename: String,
    val size: Long,
    val kind: MediaKind,
    val captureDate: String,
    val captureTime: LocalDateTime?,
    val hasThumb: Boolean,
) {
    /** Identity that is stable across sessions (the handle may change after reconnecting). */
    val key: String get() = "$filename|$size|$captureDate"

    val day: LocalDate? get() = captureTime?.toLocalDate()

    val captureMillis: Long? get() = captureTime?.atZone(ZoneId.systemDefault())?.toInstant()?.toEpochMilli()

    val mimeType: String
        get() = when (extension) {
            "jpg", "jpeg" -> "image/jpeg"
            "nef" -> "image/x-nikon-nef"
            "nrw" -> "image/x-nikon-nrw"
            "mov" -> "video/quicktime"
            "mp4" -> "video/mp4"
            "avi" -> "video/x-msvideo"
            else -> "application/octet-stream"
        }

    private val extension: String get() = filename.substringAfterLast('.', "").lowercase()

    fun matches(info: ObjectInfo): Boolean = info.filename == filename && info.compressedSize == size

    companion object {
        private val DATE_FORMAT = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss")

        fun from(handle: Int, generation: Int, info: ObjectInfo): MediaItem = MediaItem(
            handle = handle,
            generation = generation,
            filename = info.filename,
            size = info.compressedSize,
            kind = kindOf(info),
            captureDate = info.captureDate,
            captureTime = parseDate(info.captureDate),
            hasThumb = info.thumbCompressedSize > 0 || info.thumbFormat != 0,
        )

        fun kindOf(info: ObjectInfo): MediaKind {
            return when (info.filename.substringAfterLast('.', "").lowercase()) {
                "jpg", "jpeg" -> MediaKind.JPEG
                "nef", "nrw", "dng", "cr2", "cr3", "arw", "raf", "orf", "rw2" -> MediaKind.RAW
                "mov", "mp4", "avi", "mts" -> MediaKind.VIDEO
                else -> when (info.objectFormat) {
                    PtpObjectFormat.EXIF_JPEG, PtpObjectFormat.JFIF -> MediaKind.JPEG
                    PtpObjectFormat.QUICKTIME, PtpObjectFormat.AVI, PtpObjectFormat.MPEG -> MediaKind.VIDEO
                    else -> MediaKind.OTHER
                }
            }
        }

        /** "YYYYMMDDThhmmss" with optional suffixes (".s", "Z", "+hhmm"). */
        fun parseDate(value: String): LocalDateTime? =
            if (value.length < 15) null else runCatching { LocalDateTime.parse(value.substring(0, 15), DATE_FORMAT) }.getOrNull()
    }
}
