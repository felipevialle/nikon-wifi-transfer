package com.dslrsync.ptp

import java.io.Closeable
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * Simulated PTP/IP camera for tests: implements the handshake, session, listing, thumbnails and
 * downloads (whole and partial), splitting data into several Data packets like a real camera.
 */
class FakePtpIpCamera(
    private val objects: Map<Int, FakeObject>,
    private val dataPacketSize: Int = 7_000,
    private val supportsPartial: Boolean = true,
    private val busyOnFirstThumb: Boolean = false,
) : Closeable {

    class FakeObject(val info: ObjectInfo, val data: ByteArray, val thumb: ByteArray?)

    private val server = ServerSocket(0, 2, InetAddress.getLoopbackAddress())
    val port: Int get() = server.localPort
    val probeResponses = AtomicInteger(0)
    val operations = mutableListOf<Int>()
    val transactionIds = mutableListOf<Int>()
    val sessionClosed = CountDownLatch(1)
    private var thumbCalls = 0
    private val accepted = java.util.concurrent.CopyOnWriteArrayList<java.net.Socket>()

    private val worker = thread(isDaemon = true, name = "fake-camera") {
        runCatching { serve() }
    }

    private fun serve() {
        val cmdSock = server.accept().also { accepted += it }
        val cmd = PtpIpChannel(cmdSock)
        val h = cmd.readHeader()
        check(h.type == PtpIpPacketType.INIT_COMMAND_REQUEST)
        val req = PtpReader(cmd.readPayload(h))
        req.skip(16)
        val clientName = req.utf16z()
        check(clientName.isNotEmpty())
        check(req.u32() == PTPIP_PROTOCOL_VERSION)
        cmd.send(
            PtpIpPacketType.INIT_COMMAND_ACK,
            PtpWriter().u32(7).bytes(ByteArray(16) { it.toByte() }).utf16z("D5300").u32(PTPIP_PROTOCOL_VERSION).toByteArray(),
        )

        val evSock = server.accept().also { accepted += it }
        val ev = PtpIpChannel(evSock)
        val eh = ev.readHeader()
        check(eh.type == PtpIpPacketType.INIT_EVENT_REQUEST)
        check(PtpReader(ev.readPayload(eh)).u32() == 7)
        ev.send(PtpIpPacketType.INIT_EVENT_ACK)

        // Sends a probe and an event on the event channel; counts the replies.
        thread(isDaemon = true, name = "fake-camera-events") {
            runCatching {
                ev.send(PtpIpPacketType.PROBE_REQUEST)
                ev.send(PtpIpPacketType.EVENT, PtpWriter().u16(0x4002).u32(0).u32(42).toByteArray())
                while (true) {
                    val p = ev.readHeader()
                    ev.skip(p.payloadLength)
                    if (p.type == PtpIpPacketType.PROBE_RESPONSE) probeResponses.incrementAndGet()
                }
            }
        }

        var sentCommandProbe = false
        while (true) {
            val rh = cmd.readHeader()
            val payload = cmd.readPayload(rh)
            if (rh.type == PtpIpPacketType.PROBE_RESPONSE) {
                probeResponses.incrementAndGet()
                continue
            }
            check(rh.type == PtpIpPacketType.OPERATION_REQUEST) { "unexpected type ${rh.type}" }
            val r = PtpReader(payload)
            check(r.u32() == 1)
            val op = r.u16()
            val tid = r.u32()
            val params = IntArray(r.remaining / 4) { r.u32() }
            synchronized(operations) {
                operations += op
                transactionIds += tid
            }

            // A probe in the middle of a transaction on the command channel.
            if (!sentCommandProbe && op == PtpOperation.GET_STORAGE_IDS) {
                sentCommandProbe = true
                cmd.send(PtpIpPacketType.PROBE_REQUEST)
            }

            when (op) {
                PtpOperation.OPEN_SESSION -> respond(cmd, PtpResponseCode.OK, tid)
                PtpOperation.CLOSE_SESSION -> {
                    respond(cmd, PtpResponseCode.OK, tid)
                    sessionClosed.countDown()
                }
                PtpOperation.GET_DEVICE_INFO -> sendData(cmd, tid, deviceInfo().encode())
                PtpOperation.GET_STORAGE_IDS -> sendData(cmd, tid, PtpWriter().u32Array(listOf(0x00010001)).toByteArray())
                PtpOperation.GET_OBJECT_HANDLES ->
                    sendData(cmd, tid, PtpWriter().u32Array(objects.keys.sorted()).toByteArray())
                PtpOperation.GET_OBJECT_INFO -> {
                    val o = objects[params[0]]
                    if (o == null) respond(cmd, PtpResponseCode.INVALID_OBJECT_HANDLE, tid)
                    else sendData(cmd, tid, o.info.encode())
                }
                PtpOperation.GET_THUMB -> {
                    thumbCalls++
                    val o = objects[params[0]]
                    when {
                        busyOnFirstThumb && thumbCalls == 1 -> respond(cmd, PtpResponseCode.DEVICE_BUSY, tid)
                        o?.thumb == null -> respond(cmd, PtpResponseCode.NO_THUMBNAIL_PRESENT, tid)
                        else -> sendData(cmd, tid, o.thumb)
                    }
                }
                PtpOperation.GET_OBJECT -> {
                    val o = objects.getValue(params[0])
                    sendData(cmd, tid, o.data)
                }
                PtpOperation.GET_PARTIAL_OBJECT -> {
                    if (!supportsPartial) {
                        respond(cmd, PtpResponseCode.OPERATION_NOT_SUPPORTED, tid)
                    } else {
                        val o = objects.getValue(params[0])
                        val offset = params[1].toLong() and 0xFFFFFFFFL
                        val max = params[2].toLong() and 0xFFFFFFFFL
                        val end = minOf(o.data.size.toLong(), offset + max).toInt()
                        val slice = o.data.copyOfRange(offset.toInt().coerceAtMost(end), end)
                        sendData(cmd, tid, slice, intArrayOf(slice.size))
                    }
                }
                else -> respond(cmd, PtpResponseCode.OPERATION_NOT_SUPPORTED, tid)
            }
        }
    }

    private fun deviceInfo(): DeviceInfo {
        val ops = mutableSetOf(
            PtpOperation.GET_DEVICE_INFO, PtpOperation.OPEN_SESSION, PtpOperation.CLOSE_SESSION,
            PtpOperation.GET_STORAGE_IDS, PtpOperation.GET_OBJECT_HANDLES, PtpOperation.GET_OBJECT_INFO,
            PtpOperation.GET_OBJECT, PtpOperation.GET_THUMB,
        )
        if (supportsPartial) ops += PtpOperation.GET_PARTIAL_OBJECT
        return DeviceInfo(
            standardVersion = 100, vendorExtensionId = 0x0000000A, vendorExtensionVersion = 100,
            vendorExtensionDesc = "microsoft.com: 1.0", functionalMode = 0,
            operationsSupported = ops, eventsSupported = setOf(0x4002), devicePropertiesSupported = emptySet(),
            captureFormats = emptyList(), imageFormats = listOf(PtpObjectFormat.EXIF_JPEG),
            manufacturer = "Nikon Corporation", model = "D5300", deviceVersion = "V1.02", serialNumber = "0000000001",
        )
    }

    private fun respond(cmd: PtpIpChannel, code: Int, tid: Int, params: IntArray = IntArray(0)) {
        val w = PtpWriter().u16(code).u32(tid)
        params.forEach { w.u32(it) }
        cmd.send(PtpIpPacketType.OPERATION_RESPONSE, w.toByteArray())
    }

    private fun sendData(cmd: PtpIpChannel, tid: Int, data: ByteArray, params: IntArray = IntArray(0)) {
        cmd.send(PtpIpPacketType.START_DATA, PtpWriter().u32(tid).u64(data.size.toLong()).toByteArray())
        var offset = 0
        while (data.size - offset > dataPacketSize) {
            cmd.send(PtpIpPacketType.DATA, PtpWriter().u32(tid).bytes(data.copyOfRange(offset, offset + dataPacketSize)).toByteArray())
            offset += dataPacketSize
        }
        cmd.send(PtpIpPacketType.END_DATA, PtpWriter().u32(tid).bytes(data.copyOfRange(offset, data.size)).toByteArray())
        respond(cmd, PtpResponseCode.OK, tid, params)
    }

    fun awaitSessionClosed(seconds: Long = 5): Boolean = sessionClosed.await(seconds, TimeUnit.SECONDS)

    override fun close() {
        server.close()
        accepted.forEach { runCatching { it.close() } }
        worker.interrupt()
    }
}
