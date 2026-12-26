package com.dslrsync.app.camera

import com.dslrsync.ptp.ObjectInfo
import com.dslrsync.ptp.PtpObjectFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDateTime

class MediaItemTest {

    private fun info(name: String, format: Int = PtpObjectFormat.UNDEFINED, date: String = "20261224T183012") = ObjectInfo(
        storageId = 0x00010001, objectFormat = format, protectionStatus = 0, compressedSize = 1234,
        thumbFormat = PtpObjectFormat.JFIF, thumbCompressedSize = 100, thumbPixWidth = 160, thumbPixHeight = 120,
        imagePixWidth = 0, imagePixHeight = 0, imageBitDepth = 0, parentObject = 0, associationType = 0,
        associationDesc = 0, sequenceNumber = 0, filename = name, captureDate = date, modificationDate = date, keywords = "",
    )

    @Test
    fun classifiesNikonFiles() {
        assertEquals(MediaKind.JPEG, MediaItem.kindOf(info("DSC_0001.JPG")))
        assertEquals(MediaKind.RAW, MediaItem.kindOf(info("DSC_0001.NEF")))
        assertEquals(MediaKind.VIDEO, MediaItem.kindOf(info("DSC_0002.MOV")))
        assertEquals(MediaKind.JPEG, MediaItem.kindOf(info("SEMEXT", PtpObjectFormat.EXIF_JPEG)))
        assertEquals(MediaKind.OTHER, MediaItem.kindOf(info("NC_FLLST.DAT")))
    }

    @Test
    fun parsesCaptureDateVariants() {
        val expected = LocalDateTime.of(2026, 12, 24, 18, 30, 12)
        assertEquals(expected, MediaItem.parseDate("20261224T183012"))
        assertEquals(expected, MediaItem.parseDate("20261224T183012.0"))
        assertEquals(expected, MediaItem.parseDate("20261224T183012-0300"))
        assertNull(MediaItem.parseDate(""))
        assertNull(MediaItem.parseDate("garbage"))
    }

    @Test
    fun mimeTypesAndKey() {
        val nef = MediaItem.from(7, 1, info("DSC_0001.NEF"))
        assertEquals("image/x-nikon-nef", nef.mimeType)
        assertEquals("DSC_0001.NEF|1234|20261224T183012", nef.key)
        assertEquals("video/quicktime", MediaItem.from(8, 1, info("DSC_0002.MOV")).mimeType)
    }
}
