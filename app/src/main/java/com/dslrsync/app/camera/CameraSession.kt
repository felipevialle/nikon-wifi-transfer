package com.dslrsync.app.camera

import android.os.SystemClock
import androidx.compose.ui.graphics.ImageBitmap
import com.dslrsync.app.settings.AppSettings
import com.dslrsync.app.wifi.CameraNetwork
import com.dslrsync.app.wifi.CameraWifi
import com.dslrsync.app.wifi.WifiMode
import com.dslrsync.ptp.PtpDataReceiver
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
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

sealed interface SessionState {
    data object Disconnected : SessionState
    data class Connecting(val step: Step) : SessionState

    /** [model] is the camera model reported by the camera (may be blank). */
    data class Connected(val model: String) : SessionState

    /** The connection dropped; the file list stays visible. */
    data class Lost(val error: CameraError) : SessionState

    /** The connection attempt failed. */
    data class Failed(val error: CameraError) : SessionState

    enum class Step { WIFI, CAMERA }
}

data class MediaListing(
    val items: List<MediaItem> = emptyList(),
    val total: Int = 0,
    val scanned: Int = 0,
    val loading: Boolean = false,
    val error: CameraError? = null,
)

/** The handle belongs to a session older than the current one. */
private class StaleGenerationException : IOException("Camera session changed")

/**
 * Session with the camera, shared by the gallery and the download service.
 *
 * Every PTP operation goes through a fair (FIFO) [Mutex]: while a download reads 1 MB chunks,
 * thumbnail requests queue up between one chunk and the next, and waiting is cancellable
 * (thumbnails that scroll off screen leave the queue).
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

    /** Incremented on every new PTP connection (guarded by [mutex]). */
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
                _state.value = SessionState.Lost(CameraError.from(cause))
            }
        }
    }

    // ------------------------------------------------------------ connection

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
                _state.value = SessionState.Failed(CameraError.from(e))
            }
        }
    }

    /** Tries to re-establish the PTP session after a drop ("Reconnect" button). */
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
                _state.value = SessionState.Lost(CameraError.from(e))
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
        throw last ?: IOException("Could not connect")
    }

    /** Returns the connected client; with [reconnect], tries to reopen the session if it dropped. */
    private suspend fun ensureClientLocked(reconnect: Boolean): PtpIpClient {
        client?.takeIf { it.isConnected }?.let { return it }
        if (userDisconnected) throw IOException("Disconnected from the camera")
        if (!reconnect) throw IOException("No connection to the camera")
        client?.close()
        client = null
        val net = wifi.current ?: wifi.awaitConnected(20_000)
        val c = openClientLocked(net, attempts = 2)
        // Handles may have changed: refresh the list in the background.
        scope.launch { loadMedia() }
        return c
    }

    private fun modelOf(c: PtpIpClient): String = c.deviceInfo?.model?.ifBlank { null } ?: c.cameraName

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

    /** Runs [block] with exclusive access to the camera. */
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

    // ------------------------------------------------------------ listing

    fun refresh() = loadMedia()

    private fun loadMedia() {
        listJob?.cancel()
        listJob = scope.launch {
            // First load: show items as they arrive. Refresh: swap the list at the end.
            val progressive = _media.value.items.isEmpty()
            _media.update { it.copy(loading = true, error = null, scanned = 0) }
            var restarts = 0
            while (true) {
                try {
                    scan(progressive)
                    return@launch
                } catch (e: StaleGenerationException) {
                    if (++restarts > 3) {
                        _media.update { it.copy(loading = false, error = CameraError.from(e)) }
                        return@launch
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    _media.update { it.copy(loading = false, error = CameraError.from(e)) }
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
        // Handles grow over time: walking from the end gives the newest files first.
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
                // With parent = 0 most cameras already return everything; still walk the folders
                // for cameras that only return the root. Already-seen handles are skipped.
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

    // ------------------------------------------------------------ thumbnails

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

    /** Reads one chunk of the file; reconnects if the session dropped. */
    suspend fun readChunk(item: MediaItem, offset: Long, maxBytes: Int, sink: PtpDataReceiver): Int =
        withClient(reconnect = true) { c -> c.getPartialObject(resolveHandleLocked(c, item), offset, maxBytes, sink) }

    /** Reads the whole file in a single transaction (cameras without GetPartialObject). */
    suspend fun readWhole(item: MediaItem, sink: PtpDataReceiver) =
        withClient(reconnect = true) { c -> c.getObject(resolveHandleLocked(c, item), sink) }

    /** After a reconnect, confirms (or finds again) the file's handle. Called with the mutex held. */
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
        throw FileGoneException(item.filename)
    }

    companion object {
        /** Name the app announces to the camera in the PTP/IP handshake. */
        const val CLIENT_NAME = "DslrSync"
    }
}
