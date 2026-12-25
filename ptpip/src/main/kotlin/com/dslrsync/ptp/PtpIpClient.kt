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
 * Cliente PTP/IP (CIPA DC-005) para câmeras com Wi-Fi embutido, como a Nikon D5300.
 *
 * As chamadas são bloqueantes: use a partir de uma thread de I/O. Transações são serializadas
 * internamente (o PTP só processa uma operação por vez), com trava justa para que leituras de
 * miniaturas possam se intercalar com os blocos de um download.
 *
 * @param socketFactory no Android, passe `Network.socketFactory` da rede Wi-Fi da câmera para
 * que o tráfego não seja roteado pelos dados móveis (a rede da câmera não tem internet).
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

        /** Chamado uma única vez quando a conexão cai (ou é fechada por [close], com cause nulo). */
        fun onDisconnected(cause: Throwable?) {}
    }

    init {
        require(clientGuid.size == 16) { "GUID deve ter 16 bytes" }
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

    /** Nome informado pela câmera no handshake (ex.: "D5300"). */
    var cameraName: String = ""
        private set

    var deviceInfo: DeviceInfo? = null
        private set

    // ---------------------------------------------------------------- conexão

    /** Abre os canais de comando e eventos, faz o handshake, abre sessão e lê o DeviceInfo. */
    fun connect(sessionId: Int = 1): DeviceInfo {
        lock.withLock {
            check(!closed) { "Cliente já foi fechado" }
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
                        r.skip(16) // GUID da câmera
                        cameraName = r.utf16z()
                        number
                    }
                    PtpIpPacketType.INIT_FAIL -> throw PtpIpInitException(if (ack.size >= 4) PtpReader(ack).u32() else 0)
                    else -> throw PtpProtocolException("Resposta inesperada ao Init Command: tipo ${ackHeader.type}")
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
                    else -> throw PtpProtocolException("Resposta inesperada ao Init Event: tipo ${evHeader.type}")
                }
                // O canal de eventos fica ocioso por longos períodos: sem timeout de leitura.
                ev.socket.soTimeout = 0
                isConnected = true
                startEventThread(ev)

                // OpenSession usa TransactionID 0; as transações seguintes começam em 1.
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

    // ---------------------------------------------------------------- transações

    /**
     * Executa uma operação sem fase de dados de saída. Os dados recebidos (se houver) vão para
     * [receiver]. Erros de I/O derrubam a conexão (ela não pode ser reaproveitada no meio de
     * uma transação).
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
        if (closed || !isConnected || command == null) throw IOException("Não conectado à câmera")
    }

    private fun transactionLocked(operation: Int, params: IntArray, receiver: PtpDataReceiver?): PtpResponse {
        require(params.size <= 5) { "PTP aceita no máximo 5 parâmetros" }
        val cmd = command ?: throw IOException("Não conectado à câmera")
        val tid = nextTransactionId++

        val request = PtpWriter(32)
            .u32(1) // DataPhaseInfo: sem dados de saída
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
                    if (respTid != tid) continue // resposta atrasada de outra transação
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
     * Executa a operação, repetindo enquanto a câmera responder DeviceBusy, e lança
     * [PtpResponseException] se o resultado final não for OK.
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

    /** Executa a operação e devolve todos os dados recebidos. */
    fun collect(operation: Int, params: IntArray = IntArray(0), maxSize: Int = 64 shl 20): ByteArray {
        var collector: Collector? = null
        checkedTransaction(operation, params, { Collector(maxSize).also { collector = it } })
        return collector?.toByteArray() ?: ByteArray(0)
    }

    private class Collector(private val maxSize: Int) : PtpDataReceiver {
        private val out = ByteArrayOutputStream()

        override fun onData(buffer: ByteArray, offset: Int, length: Int) {
            if (out.size() + length > maxSize) throw PtpProtocolException("Dados excedem $maxSize bytes")
            out.write(buffer, offset, length)
        }

        fun toByteArray(): ByteArray = out.toByteArray()
    }

    // ---------------------------------------------------------------- operações

    fun supports(operation: Int): Boolean = deviceInfo?.supports(operation) == true

    fun refreshDeviceInfo(): DeviceInfo = DeviceInfo.parse(collect(PtpOperation.GET_DEVICE_INFO)).also { deviceInfo = it }

    fun getStorageIds(): IntArray = PtpReader(collect(PtpOperation.GET_STORAGE_IDS)).u32Array()

    /**
     * Lista handles de objetos. Com parent = 0 a câmera retorna todos os objetos (inclusive
     * pastas) de forma recursiva.
     */
    fun getObjectHandles(storageId: Int = PTP_ALL_STORAGES, format: Int = 0, parent: Int = 0): IntArray =
        PtpReader(collect(PtpOperation.GET_OBJECT_HANDLES, intArrayOf(storageId, format, parent))).u32Array()

    fun getObjectInfo(handle: Int): ObjectInfo = ObjectInfo.parse(collect(PtpOperation.GET_OBJECT_INFO, intArrayOf(handle)))

    /** Miniatura embutida (normalmente JPEG 160x120). Retorna null se não houver. */
    fun getThumb(handle: Int): ByteArray? = try {
        collect(PtpOperation.GET_THUMB, intArrayOf(handle), maxSize = 4 shl 20).takeIf { it.isNotEmpty() }
    } catch (e: PtpResponseException) {
        if (e.code == PtpResponseCode.NO_THUMBNAIL_PRESENT || e.code == PtpResponseCode.OPERATION_NOT_SUPPORTED) null
        else throw e
    }

    /** Preview maior da Nikon (se suportado pelo modelo). */
    fun getLargeThumb(handle: Int): ByteArray? {
        if (!supports(PtpOperation.NIKON_GET_LARGE_THUMB)) return null
        return try {
            collect(PtpOperation.NIKON_GET_LARGE_THUMB, intArrayOf(handle), maxSize = 8 shl 20).takeIf { it.isNotEmpty() }
        } catch (e: PtpResponseException) {
            null
        }
    }

    /**
     * Lê um trecho do arquivo ([offset], até [maxBytes]) e entrega a [sink].
     * @return quantos bytes foram recebidos.
     */
    fun getPartialObject(handle: Int, offset: Long, maxBytes: Int, sink: PtpDataReceiver): Int {
        require(offset in 0..0xFFFFFFFFL) { "Offset fora do limite de 32 bits" }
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

    /** Baixa o arquivo inteiro numa única transação (use quando GetPartialObject não existir). */
    fun getObject(handle: Int, sink: PtpDataReceiver) {
        checkedTransaction(PtpOperation.GET_OBJECT, intArrayOf(handle), { sink })
    }

    // ---------------------------------------------------------------- encerramento

    /** Fecha a sessão educadamente (se possível em até 2 s) e encerra os sockets. */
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
