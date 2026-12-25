package com.dslrsync.app.camera

import android.os.SystemClock
import androidx.compose.ui.graphics.ImageBitmap
import com.dslrsync.app.settings.AppSettings
import com.dslrsync.app.wifi.CameraNetwork
import com.dslrsync.app.wifi.CameraWifi
import com.dslrsync.app.wifi.WifiMode
import com.dslrsync.app.wifi.WifiUnavailableException
import com.dslrsync.ptp.PTPIP_PORT
import com.dslrsync.ptp.PtpDataReceiver
import com.dslrsync.ptp.PtpException
import com.dslrsync.ptp.PtpIpClient
import com.dslrsync.ptp.PtpIpInitException
import com.dslrsync.ptp.PtpOperation
import com.dslrsync.ptp.PtpResponseException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.FileNotFoundException
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.util.concurrent.ConcurrentHashMap

sealed interface SessionState {
    data object Disconnected : SessionState
    data class Connecting(val step: Step) : SessionState
    data class Connected(val model: String) : SessionState

    /** A conexão caiu; a lista de arquivos continua visível. */
    data class Lost(val message: String) : SessionState

    /** A tentativa de conexão falhou. */
    data class Failed(val message: String) : SessionState

    enum class Step { WIFI, CAMERA }
}

data class MediaListing(
    val items: List<MediaItem> = emptyList(),
    val total: Int = 0,
    val scanned: Int = 0,
    val loading: Boolean = false,
    val error: String? = null,
)

/** O handle pertence a uma sessão anterior à atual. */
private class StaleGenerationException : IOException("Sessão da câmera mudou")

/**
 * Sessão com a câmera, compartilhada pela galeria e pelo serviço de download.
 *
 * Todas as operações PTP passam por um [Mutex] justo (FIFO): enquanto um download lê blocos de
 * 1 MB, pedidos de miniatura entram na fila entre um bloco e outro, e a espera é cancelável
 * (miniaturas que saem da tela deixam a fila).
 */
class CameraSession(
    private val settings: AppSettings,
    private val wifi: CameraWifi,
    private val thumbnails: ThumbnailCache,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()

    @Volatile
    private var client: PtpIpClient? = null

    /** Incrementa a cada nova conexão PTP (protegido por [mutex]). */
    @Volatile
    private var generation = 0
    private val verifiedHandles = ConcurrentHashMap<String, Int>()

    private var connectJob: Job? = null
    private var listJob: Job? = null
    private var keepAliveJob: Job? = null

    @Volatile
    private var lastUse = 0L

    @Volatile
    private var userDisconnected = true

    private val _state = MutableStateFlow<SessionState>(SessionState.Disconnected)
    val state: StateFlow<SessionState> = _state.asStateFlow()

    private val _media = MutableStateFlow(MediaListing())
    val media: StateFlow<MediaListing> = _media.asStateFlow()

    private val listener = object : PtpIpClient.Listener {
        override fun onDisconnected(cause: Throwable?) {
            if (cause != null && !userDisconnected && _state.value is SessionState.Connected) {
                _state.value = SessionState.Lost(describe(cause))
            }
        }
    }

    // ------------------------------------------------------------ conexão

    fun connect(mode: WifiMode) {
        connectJob?.cancel()
        listJob?.cancel()
        userDisconnected = false
        _media.value = MediaListing()
        connectJob = scope.launch {
            try {
                _state.value = SessionState.Connecting(SessionState.Step.WIFI)
                closeClient()
                wifi.request(mode)
                val net = wifi.awaitConnected(95_000)
                _state.value = SessionState.Connecting(SessionState.Step.CAMERA)
                mutex.withLock { openClientLocked(net, attempts = 3) }
                startKeepAlive()
                loadMedia()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                closeClient()
                wifi.release()
                _state.value = SessionState.Failed(describe(e))
            }
        }
    }

    /** Tenta restabelecer a sessão PTP depois de uma queda (botão "Reconectar"). */
    fun reconnect() {
        if (userDisconnected) return
        connectJob?.cancel()
        connectJob = scope.launch {
            try {
                val c = mutex.withLock { ensureClientLocked(reconnect = true) }
                _state.value = SessionState.Connected(modelOf(c))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.value = SessionState.Lost(describe(e))
            }
        }
    }

    fun disconnect() {
        userDisconnected = true
        connectJob?.cancel()
        listJob?.cancel()
        keepAliveJob?.cancel()
        _state.value = SessionState.Disconnected
        _media.value = MediaListing()
        scope.launch {
            closeClient()
            wifi.release()
        }
    }

    private suspend fun openClientLocked(net: CameraNetwork, attempts: Int): PtpIpClient {
        val host = settings.cameraIp.ifBlank { net.cameraIp ?: CameraWifi.DEFAULT_CAMERA_IP }
        var last: Exception? = null
        for (attempt in 1..attempts) {
            val c = PtpIpClient(
                host = host,
                socketFactory = net.network.socketFactory,
                clientName = CLIENT_NAME,
                clientGuid = settings.clientGuid,
                listener = listener,
            )
            try {
                runInterruptible(Dispatchers.IO) { c.connect() }
                client = c
                generation++
                verifiedHandles.clear()
                lastUse = SystemClock.elapsedRealtime()
                _state.value = SessionState.Connected(modelOf(c))
                return c
            } catch (e: CancellationException) {
                c.close()
                throw e
            } catch (e: Exception) {
                c.close()
                last = if (e is IOException && e !is PtpIpInitException) CameraUnreachableException(host, e) else e
                if (attempt < attempts) delay(1_500L * attempt)
            }
        }
        throw last ?: IOException("Falha ao conectar")
    }

    /** Devolve o cliente conectado; se [reconnect], tenta reabrir a sessão quando ela caiu. */
    private suspend fun ensureClientLocked(reconnect: Boolean): PtpIpClient {
        client?.takeIf { it.isConnected }?.let { return it }
        if (userDisconnected) throw IOException("Desconectado da câmera")
        if (!reconnect) throw IOException("Sem conexão com a câmera")
        client?.close()
        client = null
        val net = wifi.current ?: wifi.awaitConnected(20_000)
        val c = openClientLocked(net, attempts = 2)
        // Os handles podem ter mudado: atualiza a lista em segundo plano.
        scope.launch { loadMedia() }
        return c
    }

    private fun modelOf(c: PtpIpClient): String =
        c.deviceInfo?.model?.ifBlank { null } ?: c.cameraName.ifBlank { "Câmera" }

    private fun closeClient() {
        val c = client
        client = null
        c?.close()
    }

    private fun startKeepAlive() {
        keepAliveJob?.cancel()
        keepAliveJob = scope.launch {
            while (isActive) {
                delay(10_000)
                val c = client ?: continue
                if (!c.isConnected || SystemClock.elapsedRealtime() - lastUse < 15_000) continue
                if (mutex.tryLock()) {
                    try {
                        runInterruptible { c.getStorageIds() }
                        lastUse = SystemClock.elapsedRealtime()
                    } catch (_: Exception) {
                    } finally {
                        mutex.unlock()
                    }
                }
            }
        }
    }

    /** Executa [block] com acesso exclusivo à câmera. */
    private suspend fun <T> withClient(
        reconnect: Boolean = false,
        expectedGeneration: Int? = null,
        block: (PtpIpClient) -> T,
    ): T = mutex.withLock {
        val c = ensureClientLocked(reconnect)
        if (expectedGeneration != null && expectedGeneration != generation) throw StaleGenerationException()
        lastUse = SystemClock.elapsedRealtime()
        try {
            runInterruptible(Dispatchers.IO) { block(c) }
        } finally {
            lastUse = SystemClock.elapsedRealtime()
        }
    }

    // ------------------------------------------------------------ listagem

    fun refresh() = loadMedia()

    private fun loadMedia() {
        listJob?.cancel()
        listJob = scope.launch {
            // Primeira carga: mostra os itens conforme chegam. Atualização: troca no final.
            val progressive = _media.value.items.isEmpty()
            _media.update { it.copy(loading = true, error = null, scanned = 0) }
            var restarts = 0
            while (true) {
                try {
                    scan(progressive)
                    return@launch
                } catch (e: StaleGenerationException) {
                    if (++restarts > 3) {
                        _media.update { it.copy(loading = false, error = describe(e)) }
                        return@launch
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    _media.update { it.copy(loading = false, error = describe(e)) }
                    return@launch
                }
            }
        }
    }

    private suspend fun scan(progressive: Boolean) {
        var gen = 0
        val handles = withClient { c ->
            gen = generation
            c.getObjectHandles()
        }
        // Handles crescem com o tempo: do fim para o começo = mais recentes primeiro.
        val pending = ArrayDeque(handles.reversed())
        val seen = handles.toHashSet()
        var total = handles.size
        var scanned = 0
        _media.update { it.copy(total = total, scanned = 0, items = if (progressive) emptyList() else it.items) }
        val items = ArrayList<MediaItem>(handles.size)
        var lastEmit = 0L
        while (pending.isNotEmpty()) {
            val h = pending.removeFirst()
            val info = try {
                withClient(expectedGeneration = gen) { it.getObjectInfo(h) }
            } catch (e: PtpResponseException) {
                null
            }
            if (info != null && info.isFolder) {
                // Com parent = 0 a maioria das câmeras já devolve tudo; ainda assim, percorre as
                // pastas para câmeras que só devolvem a raiz. Os já vistos são ignorados.
                val children = try {
                    withClient(expectedGeneration = gen) { it.getObjectHandles(info.storageId, 0, h) }
                } catch (e: PtpResponseException) {
                    IntArray(0)
                }
                for (child in children.reversed()) {
                    if (seen.add(child)) {
                        pending.addLast(child)
                        total++
                    }
                }
            } else if (info != null && info.filename.isNotEmpty()) {
                val item = MediaItem.from(h, gen, info)
                if (item.kind != MediaKind.OTHER) items += item
            }
            scanned++
            val now = SystemClock.elapsedRealtime()
            if (now - lastEmit > 400 || pending.isEmpty()) {
                lastEmit = now
                val snapshot = if (progressive) items.toList() else null
                _media.update { it.copy(scanned = scanned, total = total, items = snapshot ?: it.items) }
            }
        }
        val sorted = items.sortedWith(
            compareByDescending<MediaItem> { it.captureTime }.thenByDescending { it.filename },
        )
        _media.value = MediaListing(items = sorted, total = total, scanned = scanned, loading = false)
    }

    // ------------------------------------------------------------ miniaturas

    fun cachedThumbnail(item: MediaItem): ImageBitmap? = thumbnails.inMemory(item.key)

    suspend fun thumbnail(item: MediaItem): ImageBitmap? {
        thumbnails.inMemory(item.key)?.let { return it }
        withContext(Dispatchers.IO) { thumbnails.fromDisk(item.key) }?.let { return it }
        if (!item.hasThumb) return null
        val jpeg = try {
            withClient(expectedGeneration = item.generation) { it.getThumb(item.handle) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        } ?: return null
        return withContext(Dispatchers.Default) { thumbnails.store(item.key, jpeg) }
    }

    // ------------------------------------------------------------ download

    suspend fun supportsPartialDownload(): Boolean =
        withClient(reconnect = true) { it.supports(PtpOperation.GET_PARTIAL_OBJECT) }

    /** Lê um bloco do arquivo; reconecta se a sessão tiver caído. */
    suspend fun readChunk(item: MediaItem, offset: Long, maxBytes: Int, sink: PtpDataReceiver): Int =
        withClient(reconnect = true) { c -> c.getPartialObject(resolveHandleLocked(c, item), offset, maxBytes, sink) }

    /** Lê o arquivo inteiro numa só transação (câmeras sem GetPartialObject). */
    suspend fun readWhole(item: MediaItem, sink: PtpDataReceiver) =
        withClient(reconnect = true) { c -> c.getObject(resolveHandleLocked(c, item), sink) }

    /** Após uma reconexão, confirma (ou reencontra) o handle do arquivo. Chamado com o mutex. */
    private fun resolveHandleLocked(c: PtpIpClient, item: MediaItem): Int {
        if (item.generation == generation) return item.handle
        verifiedHandles[item.key]?.let { return it }
        val direct = try {
            c.getObjectInfo(item.handle)
        } catch (e: PtpResponseException) {
            null
        }
        if (direct != null && item.matches(direct)) {
            verifiedHandles[item.key] = item.handle
            return item.handle
        }
        for (h in c.getObjectHandles().reversed()) {
            val info = try {
                c.getObjectInfo(h)
            } catch (e: PtpResponseException) {
                continue
            }
            if (item.matches(info)) {
                verifiedHandles[item.key] = h
                return h
            }
        }
        throw FileNotFoundException("${item.filename} não está mais no cartão")
    }

    // ------------------------------------------------------------ mensagens

    class CameraUnreachableException(val host: String, cause: Throwable) :
        IOException("Sem resposta da câmera em $host:$PTPIP_PORT", cause)

    companion object {
        const val CLIENT_NAME = "DslrSync"

        fun describe(e: Throwable): String = when (e) {
            is WifiUnavailableException -> e.message ?: "Wi-Fi da câmera indisponível"
            is CameraUnreachableException -> when (e.cause) {
                is PtpIpInitException -> "A câmera recusou a conexão. Feche outros apps conectados a ela e tente de novo."
                is SocketTimeoutException, is ConnectException, is NoRouteToHostException ->
                    "A câmera não respondeu em ${e.host}. Confira se o Wi-Fi da câmera está ativo e se o celular está na rede dela."
                else -> "Falha de comunicação com a câmera em ${e.host}: ${e.cause?.message ?: e.cause?.javaClass?.simpleName}"
            }
            is PtpIpInitException -> "A câmera recusou a conexão. Feche outros apps conectados a ela e tente de novo."
            is FileNotFoundException -> e.message ?: "Arquivo não encontrado"
            is PtpException -> e.message ?: "Erro do protocolo PTP"
            is SocketTimeoutException -> "A câmera parou de responder (tempo esgotado)"
            is IOException -> "Conexão com a câmera perdida" + (e.message?.let { ": $it" } ?: "")
            else -> e.message ?: e.javaClass.simpleName
        }
    }
}
