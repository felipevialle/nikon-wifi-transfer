package com.dslrsync.ptp

import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.security.SecureRandom
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import javax.net.SocketFactory
import kotlin.concurrent.withLock

/**
 * PTP/IP (CIPA DC-005) client for cameras with built-in Wi-Fi, such as the Nikon D5300.
 *
 * Calls are blocking: use it from an I/O thread. Transactions are serialized internally (PTP
 * handles one operation at a time) with a fair lock, so thumbnail reads can interleave with the
 * chunks of a download.
 *
 * @param socketFactory on Android, pass `Network.socketFactory` of the camera Wi-Fi network so
 * traffic is not routed over mobile data (the camera network has no internet access).
 */
class PtpIpClient(
    private val host: String,
    private val port: Int = PTPIP_PORT,
    private val socketFactory: SocketFactory = SocketFactory.getDefault(),
    private val clientName: String = "DslrSync",
    private val clientGuid: ByteArray = randomGuid(),
    private val connectTimeoutMs: Int = 10_000,
    private val readTimeoutMs: Int = 30_000,
    private val listener: Listener? = null,
) : Closeable {

    interface Listener {
        fun onEvent(event: PtpEvent) {}

        /** Called once when the connection drops (or is closed by [close], with a null cause). */
        fun onDisconnected(cause: Throwable?) {}
    }

    init {
        require(clientGuid.size == 16) { "GUID must be 16 bytes" }
    }

    private val lock = ReentrantLock(true)
    private var command: PtpIpChannel? = null
    private var event: PtpIpChannel? = null
    private var eventThread: Thread? = null
    private var nextTransactionId = 0
    private var sessionOpen = false
    private val buffer = ByteArray(128 * 1024)

    @Volatile
    var isConnected: Boolean = false
        private set

    @Volatile
    private var closed = false

    @Volatile
    private var disconnectNotified = false

    /** Name reported by the camera during the handshake (e.g. "D5300"). */
    var cameraName: String = ""
        private set

    var deviceInfo: DeviceInfo? = null
        private set

    // ---------------------------------------------------------------- connection

    /** Opens the command and event channels, performs the handshake, opens a session and reads DeviceInfo. */
    fun connect(sessionId: Int = 1): DeviceInfo {
        lock.withLock {
            check(!closed) { "Client already closed" }
            try {
                val cmd = PtpIpChannel(openSocket())
                command = cmd

                val initPayload = PtpWriter(64)
                    .bytes(clientGuid)
                    .utf16z(clientName)
                    .u32(PTPIP_PROTOCOL_VERSION)
                    .toByteArray()
                cmd.send(PtpIpPacketType.INIT_COMMAND_REQUEST, initPayload)

                val ackHeader = readSkippingProbes(cmd)
                val ack = cmd.readPayload(ackHeader, 4096)
                val connectionNumber = when (ackHeader.type) {
                    PtpIpPacketType.INIT_COMMAND_ACK -> {
                        val r = PtpReader(ack)
                        val number = r.u32()
                        r.skip(16) // camera GUID
                        cameraName = r.utf16z()
                        number
                    }
                    PtpIpPacketType.INIT_FAIL -> throw PtpIpInitException(if (ack.size >= 4) PtpReader(ack).u32() else 0)
                    else -> throw PtpProtocolException("Unexpected reply to Init Command: type ${ackHeader.type}")
                }

                val ev = PtpIpChannel(openSocket())
                event = ev
                ev.send(PtpIpPacketType.INIT_EVENT_REQUEST, PtpWriter(4).u32(connectionNumber).toByteArray())
                val evHeader = readSkippingProbes(ev)
                val evPayload = ev.readPayload(evHeader, 4096)
                when (evHeader.type) {
                    PtpIpPacketType.INIT_EVENT_ACK -> Unit
                    PtpIpPacketType.INIT_FAIL ->
                        throw PtpIpInitException(if (evPayload.size >= 4) PtpReader(evPayload).u32() else 0)
                    else -> throw PtpProtocolException("Unexpected reply to Init Event: type ${evHeader.type}")
                }
                // The event channel stays idle for long periods: no read timeout.
                ev.socket.soTimeout = 0
                isConnected = true
                startEventThread(ev)

                // OpenSession uses TransactionID 0; the following transactions start at 1.
                nextTransactionId = 0
                val open = transactionLocked(PtpOperation.OPEN_SESSION, intArrayOf(sessionId), null)
                if (open.code != PtpResponseCode.OK && open.code != PtpResponseCode.SESSION_ALREADY_OPEN) {
                    throw PtpResponseException(PtpOperation.OPEN_SESSION, open.code)
                }
                sessionOpen = true
                if (nextTransactionId == 0) nextTransactionId = 1

                val info = DeviceInfo.parse(collectLocked(PtpOperation.GET_DEVICE_INFO, IntArray(0)))
                deviceInfo = info
                return info
            } catch (e: Throwable) {
                shutdown(e)
                throw e
            }
        }
    }

    private fun openSocket(): Socket {
        val socket = socketFactory.createSocket()
        try {
            socket.tcpNoDelay = true
            socket.keepAlive = true
            socket.receiveBufferSize = 512 * 1024
            socket.connect(InetSocketAddress(host, port), connectTimeoutMs)
            socket.soTimeout = readTimeoutMs
        } catch (e: Throwable) {
            socket.close()
            throw e
        }
        return socket
    }

    private fun readSkippingProbes(ch: PtpIpChannel): PtpIpChannel.Header {
        while (true) {
            val h = ch.readHeader()
            if (h.type == PtpIpPacketType.PROBE_REQUEST) {
                ch.skip(h.payloadLength)
                ch.send(PtpIpPacketType.PROBE_RESPONSE)
                continue
            }
            return h
        }
    }

    private fun startEventThread(ch: PtpIpChannel) {
        eventThread = Thread({
            try {
                while (!closed) {
                    val h = ch.readHeader()
                    when (h.type) {
                        PtpIpPacketType.PROBE_REQUEST -> {
                            ch.skip(h.payloadLength)
                            ch.send(PtpIpPacketType.PROBE_RESPONSE)
                        }
                        PtpIpPacketType.EVENT -> {
                            val p = ch.readPayload(h, 4096)
                            parseEvent(p)?.let { e -> runCatching { listener?.onEvent(e) } }
                        }
                        else -> ch.skip(h.payloadLength)
                    }
                }
            } catch (e: Throwable) {
                if (!closed) shutdown(e)
            }
        }, "ptpip-events").apply {
            isDaemon = true
            start()
        }
    }

    private fun parseEvent(p: ByteArray): PtpEvent? {
        if (p.size < 6) return null
        val r = PtpReader(p)
        val code = r.u16()
        val tid = r.u32()
        val params = IntArray(r.remaining / 4) { r.u32() }
        return PtpEvent(code, tid, params)
    }

    // ---------------------------------------------------------------- transactions

    /**
     * Runs an operation without an outgoing data phase. Received data (if any) goes to
     * [receiver]. I/O errors drop the connection (it cannot be reused in the middle of a
     * transaction).
     */
    fun transaction(operation: Int, params: IntArray = IntArray(0), receiver: PtpDataReceiver? = null): PtpResponse =
        lock.withLock {
            ensureConnected()
            try {
                transactionLocked(operation, params, receiver)
            } catch (e: Throwable) {
                shutdown(e)
                throw e
            }
        }

    private fun ensureConnected() {
        if (closed || !isConnected || command == null) throw IOException("Not connected to the camera")
    }

    private fun transactionLocked(operation: Int, params: IntArray, receiver: PtpDataReceiver?): PtpResponse {
        require(params.size <= 5) { "PTP accepts at most 5 parameters" }
        val cmd = command ?: throw IOException("Not connected to the camera")
        val tid = nextTransactionId++

        val request = PtpWriter(32)
            .u32(1) // DataPhaseInfo: no outgoing data
            .u16(operation)
            .u32(tid)
        params.forEach { request.u32(it) }
        cmd.send(PtpIpPacketType.OPERATION_REQUEST, request.toByteArray())

        while (true) {
            val h = cmd.readHeader()
            when (h.type) {
                PtpIpPacketType.START_DATA -> {
                    val r = PtpReader(cmd.readPayload(h, 64))
                    val packetTid = r.u32()
                    val total = r.u64()
                    if (packetTid == tid) receiver?.onStart(total)
                }
                PtpIpPacketType.DATA, PtpIpPacketType.END_DATA -> {
                    val packetTid = cmd.readU32()
                    var remaining = h.payloadLength - 4
                    if (packetTid != tid || receiver == null) {
                        cmd.skip(remaining)
                    } else {
                        while (remaining > 0) {
                            val n = cmd.readSome(buffer, 0, minOf(remaining, buffer.size.toLong()).toInt())
                            receiver.onData(buffer, 0, n)
                            remaining -= n
                        }
                    }
                }
                PtpIpPacketType.OPERATION_RESPONSE -> {
                    val r = PtpReader(cmd.readPayload(h, 64))
                    val code = r.u16()
                    val respTid = r.u32()
                    val respParams = IntArray(r.remaining / 4) { r.u32() }
                    if (respTid != tid) continue // late response from another transaction
                    return PtpResponse(code, respTid, respParams)
                }
                PtpIpPacketType.PROBE_REQUEST -> {
                    cmd.skip(h.payloadLength)
                    cmd.send(PtpIpPacketType.PROBE_RESPONSE)
                }
                PtpIpPacketType.EVENT -> {
                    parseEvent(cmd.readPayload(h, 4096))?.let { e -> runCatching { listener?.onEvent(e) } }
                }
                PtpIpPacketType.INIT_FAIL -> {
                    val p = cmd.readPayload(h, 64)
                    throw PtpIpInitException(if (p.size >= 4) PtpReader(p).u32() else 0)
                }
                else -> cmd.skip(h.payloadLength)
            }
        }
    }

    private fun collectLocked(operation: Int, params: IntArray, maxSize: Int = 64 shl 20): ByteArray {
        val collector = Collector(maxSize)
        val resp = transactionLocked(operation, params, collector)
        if (!resp.isOk) throw PtpResponseException(operation, resp.code)
        return collector.toByteArray()
    }

    /**
     * Runs the operation, retrying while the camera answers DeviceBusy, and throws
     * [PtpResponseException] if the final result is not OK.
     */
    fun checkedTransaction(
        operation: Int,
        params: IntArray = IntArray(0),
        receiverFactory: (() -> PtpDataReceiver)? = null,
        busyRetries: Int = 10,
    ): PtpResponse {
        var attempt = 0
        while (true) {
            val resp = transaction(operation, params, receiverFactory?.invoke())
            if (resp.code == PtpResponseCode.DEVICE_BUSY && attempt < busyRetries) {
                attempt++
                Thread.sleep(150L * attempt)
                continue
            }
            if (!resp.isOk) throw PtpResponseException(operation, resp.code)
            return resp
        }
    }

    /** Runs the operation and returns all received data. */
    fun collect(operation: Int, params: IntArray = IntArray(0), maxSize: Int = 64 shl 20): ByteArray {
        var collector: Collector? = null
        checkedTransaction(operation, params, { Collector(maxSize).also { collector = it } })
        return collector?.toByteArray() ?: ByteArray(0)
    }

    private class Collector(private val maxSize: Int) : PtpDataReceiver {
        private val out = ByteArrayOutputStream()

        override fun onData(buffer: ByteArray, offset: Int, length: Int) {
            if (out.size() + length > maxSize) throw PtpProtocolException("Data exceeds $maxSize bytes")
            out.write(buffer, offset, length)
        }

        fun toByteArray(): ByteArray = out.toByteArray()
    }

    // ---------------------------------------------------------------- operations

    fun supports(operation: Int): Boolean = deviceInfo?.supports(operation) == true

    fun refreshDeviceInfo(): DeviceInfo = DeviceInfo.parse(collect(PtpOperation.GET_DEVICE_INFO)).also { deviceInfo = it }

    fun getStorageIds(): IntArray = PtpReader(collect(PtpOperation.GET_STORAGE_IDS)).u32Array()

    /**
     * Lists object handles. With parent = 0 the camera returns every object (folders included)
     * recursively.
     */
    fun getObjectHandles(storageId: Int = PTP_ALL_STORAGES, format: Int = 0, parent: Int = 0): IntArray =
        PtpReader(collect(PtpOperation.GET_OBJECT_HANDLES, intArrayOf(storageId, format, parent))).u32Array()

    fun getObjectInfo(handle: Int): ObjectInfo = ObjectInfo.parse(collect(PtpOperation.GET_OBJECT_INFO, intArrayOf(handle)))

    /** Embedded thumbnail (usually a 160x120 JPEG). Returns null if there is none. */
    fun getThumb(handle: Int): ByteArray? = try {
        collect(PtpOperation.GET_THUMB, intArrayOf(handle), maxSize = 4 shl 20).takeIf { it.isNotEmpty() }
    } catch (e: PtpResponseException) {
        if (e.code == PtpResponseCode.NO_THUMBNAIL_PRESENT || e.code == PtpResponseCode.OPERATION_NOT_SUPPORTED) null
        else throw e
    }

    /** Nikon larger preview (if the model supports it). */
    fun getLargeThumb(handle: Int): ByteArray? {
        if (!supports(PtpOperation.NIKON_GET_LARGE_THUMB)) return null
        return try {
            collect(PtpOperation.NIKON_GET_LARGE_THUMB, intArrayOf(handle), maxSize = 8 shl 20).takeIf { it.isNotEmpty() }
        } catch (e: PtpResponseException) {
            null
        }
    }

    /**
     * Reads part of the file (from [offset], up to [maxBytes]) and hands it to [sink].
     * @return how many bytes were received.
     */
    fun getPartialObject(handle: Int, offset: Long, maxBytes: Int, sink: PtpDataReceiver): Int {
        require(offset in 0..0xFFFFFFFFL) { "Offset exceeds the 32-bit limit" }
        var received = 0
        checkedTransaction(
            PtpOperation.GET_PARTIAL_OBJECT,
            intArrayOf(handle, offset.toInt(), maxBytes),
            {
                received = 0
                object : PtpDataReceiver {
                    override fun onStart(totalLength: Long) = sink.onStart(totalLength)
                    override fun onData(buffer: ByteArray, offset: Int, length: Int) {
                        received += length
                        sink.onData(buffer, offset, length)
                    }
                }
            },
        )
        return received
    }

    /** Downloads the whole file in a single transaction (use when GetPartialObject is unavailable). */
    fun getObject(handle: Int, sink: PtpDataReceiver) {
        checkedTransaction(PtpOperation.GET_OBJECT, intArrayOf(handle), { sink })
    }

    // ---------------------------------------------------------------- shutdown

    /** Closes the session politely (within 2 s if possible) and closes the sockets. */
    override fun close() {
        if (closed) return
        if (lock.tryLock(2, TimeUnit.SECONDS)) {
            try {
                if (sessionOpen && isConnected) {
                    runCatching {
                        command?.socket?.soTimeout = 2000
                        transactionLocked(PtpOperation.CLOSE_SESSION, IntArray(0), null)
                    }
                }
            } finally {
                lock.unlock()
            }
        }
        shutdown(null)
    }

    private fun shutdown(cause: Throwable?) {
        closed = true
        isConnected = false
        sessionOpen = false
        command?.close()
        event?.close()
        if (!disconnectNotified) {
            disconnectNotified = true
            runCatching { listener?.onDisconnected(cause) }
        }
    }

    companion object {
        fun randomGuid(): ByteArray = ByteArray(16).also { SecureRandom().nextBytes(it) }
    }
}
