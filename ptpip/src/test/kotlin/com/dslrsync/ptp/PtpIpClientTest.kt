package com.dslrsync.ptp

import java.io.ByteArrayOutputStream
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PtpIpClientTest {

    private val photo = Random(1).nextBytes(250_000)
    private val raw = Random(2).nextBytes(1_000_003)
    private val thumb = Random(3).nextBytes(5_432)

    private fun info(name: String, size: Int, format: Int, parent: Int = 1, thumbSize: Int = 0) = ObjectInfo(
        storageId = 0x00010001, objectFormat = format, protectionStatus = 0, compressedSize = size.toLong(),
        thumbFormat = if (thumbSize > 0) PtpObjectFormat.JFIF else 0, thumbCompressedSize = thumbSize.toLong(),
        thumbPixWidth = 160, thumbPixHeight = 120, imagePixWidth = 6000, imagePixHeight = 4000, imageBitDepth = 24,
        parentObject = parent, associationType = 0, associationDesc = 0, sequenceNumber = 0,
        filename = name, captureDate = "20261224T183012", modificationDate = "20261224T183012", keywords = "",
    )

    private val objects = mapOf(
        1 to FakePtpIpCamera.FakeObject(info("100D5300", 0, PtpObjectFormat.ASSOCIATION, parent = 0), ByteArray(0), null),
        0x10 to FakePtpIpCamera.FakeObject(info("DSC_0001.JPG", photo.size, PtpObjectFormat.EXIF_JPEG, thumbSize = thumb.size), photo, thumb),
        0x11 to FakePtpIpCamera.FakeObject(info("DSC_0001.NEF", raw.size, PtpObjectFormat.UNDEFINED), raw, null),
    )

    private val cameras = mutableListOf<FakePtpIpCamera>()
    private val clients = mutableListOf<PtpIpClient>()

    @AfterTest
    fun tearDown() {
        clients.forEach { runCatching { it.close() } }
        cameras.forEach { it.close() }
    }

    private fun start(
        supportsPartial: Boolean = true,
        busyOnFirstThumb: Boolean = false,
        listener: PtpIpClient.Listener? = null,
    ): Pair<FakePtpIpCamera, PtpIpClient> {
        val camera = FakePtpIpCamera(objects, supportsPartial = supportsPartial, busyOnFirstThumb = busyOnFirstThumb)
        cameras += camera
        val client = PtpIpClient("127.0.0.1", camera.port, readTimeoutMs = 5_000, listener = listener)
        clients += client
        return camera to client
    }

    @Test
    fun handshakeOpensSessionAndReadsDeviceInfo() {
        val (camera, client) = start()
        val info = client.connect()

        assertEquals("D5300", client.cameraName)
        assertEquals("D5300", info.model)
        assertEquals("Nikon Corporation", info.manufacturer)
        assertTrue(client.supports(PtpOperation.GET_PARTIAL_OBJECT))
        assertTrue(client.isConnected)
        // OpenSession uses TransactionID 0, GetDeviceInfo uses 1.
        assertEquals(listOf(PtpOperation.OPEN_SESSION, PtpOperation.GET_DEVICE_INFO), camera.operations.take(2))
        assertEquals(listOf(0, 1), camera.transactionIds.take(2))
    }

    @Test
    fun listsObjectsAndParsesObjectInfo() {
        val (camera, client) = start()
        client.connect()

        assertContentEquals(intArrayOf(0x00010001), client.getStorageIds())
        val handles = client.getObjectHandles()
        assertContentEquals(intArrayOf(1, 0x10, 0x11), handles)

        val folder = client.getObjectInfo(1)
        assertTrue(folder.isFolder)
        val jpg = client.getObjectInfo(0x10)
        assertEquals("DSC_0001.JPG", jpg.filename)
        assertEquals(photo.size.toLong(), jpg.compressedSize)
        assertEquals("20261224T183012", jpg.captureDate)
        assertFalse(jpg.isFolder)

        // Transaction IDs grow without repeating.
        assertEquals(camera.transactionIds.indices.toList(), camera.transactionIds)
    }

    @Test
    fun answersProbesOnBothChannelsAndDeliversEvents() {
        val events = CopyOnWriteArrayList<PtpEvent>()
        val (camera, client) = start(listener = object : PtpIpClient.Listener {
            override fun onEvent(event: PtpEvent) {
                events += event
            }
        })
        client.connect()
        client.getStorageIds() // the fake camera sends a probe on the command channel here
        client.getObjectHandles()

        val deadline = System.currentTimeMillis() + 3_000
        while ((camera.probeResponses.get() < 2 || events.isEmpty()) && System.currentTimeMillis() < deadline) {
            Thread.sleep(20)
        }
        assertEquals(2, camera.probeResponses.get())
        assertEquals(PtpEvent(0x4002, 0, intArrayOf(42)), events.single())
    }

    @Test
    fun thumbnailRetriesWhenBusyAndReturnsNullWhenMissing() {
        val (_, client) = start(busyOnFirstThumb = true)
        client.connect()
        assertContentEquals(thumb, client.getThumb(0x10))
        assertNull(client.getThumb(0x11))
    }

    @Test
    fun partialDownloadReassemblesFile() {
        val (_, client) = start()
        client.connect()

        val out = ByteArrayOutputStream()
        val sink = object : PtpDataReceiver {
            override fun onData(buffer: ByteArray, offset: Int, length: Int) = out.write(buffer, offset, length)
        }
        var offset = 0L
        val chunk = 128 * 1024
        while (offset < raw.size) {
            val n = client.getPartialObject(0x11, offset, chunk, sink)
            assertTrue(n > 0)
            offset += n
        }
        assertContentEquals(raw, out.toByteArray())
    }

    @Test
    fun fullDownloadStreamsAllDataPackets() {
        val (_, client) = start(supportsPartial = false)
        client.connect()
        assertFalse(client.supports(PtpOperation.GET_PARTIAL_OBJECT))

        val out = ByteArrayOutputStream()
        var announced = -1L
        client.getObject(0x10, object : PtpDataReceiver {
            override fun onStart(totalLength: Long) {
                announced = totalLength
            }

            override fun onData(buffer: ByteArray, offset: Int, length: Int) = out.write(buffer, offset, length)
        })
        assertEquals(photo.size.toLong(), announced)
        assertContentEquals(photo, out.toByteArray())
    }

    @Test
    fun responseErrorsDoNotBreakTheConnection() {
        val (_, client) = start(supportsPartial = false)
        client.connect()
        val e = assertFailsWith<PtpResponseException> {
            client.getPartialObject(0x10, 0, 1024, object : PtpDataReceiver {
                override fun onData(buffer: ByteArray, offset: Int, length: Int) = Unit
            })
        }
        assertEquals(PtpResponseCode.OPERATION_NOT_SUPPORTED, e.code)
        assertTrue(client.isConnected)
        assertEquals("DSC_0001.NEF", client.getObjectInfo(0x11).filename)
    }

    @Test
    fun closeSendsCloseSessionAndNotifiesListener() {
        var disconnected = false
        val (camera, client) = start(listener = object : PtpIpClient.Listener {
            override fun onDisconnected(cause: Throwable?) {
                disconnected = true
            }
        })
        client.connect()
        client.close()
        assertTrue(camera.awaitSessionClosed())
        assertTrue(disconnected)
        assertFalse(client.isConnected)
    }

    @Test
    fun cameraDisappearingMarksClientDisconnected() {
        val disconnected = java.util.concurrent.CountDownLatch(1)
        val (camera, client) = start(listener = object : PtpIpClient.Listener {
            override fun onDisconnected(cause: Throwable?) {
                this@PtpIpClientTest.lastCause = cause
                disconnected.countDown()
            }
        })
        client.connect()
        camera.close()
        assertTrue(disconnected.await(5, java.util.concurrent.TimeUnit.SECONDS))
        assertFalse(client.isConnected)
        assertTrue(lastCause != null)
        assertFailsWith<java.io.IOException> { client.getStorageIds() }
    }

    private var lastCause: Throwable? = null

    @Test
    fun ptpStringRoundTrip() {
        val data = PtpWriter().ptpString("Câmera ç").ptpString("").u16(0xBEEF).toByteArray()
        val r = PtpReader(data)
        assertEquals("Câmera ç", r.ptpString())
        assertEquals("", r.ptpString())
        assertEquals(0xBEEF, r.u16())
    }
}
