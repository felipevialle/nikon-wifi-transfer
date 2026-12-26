package com.dslrsync.app.download

import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.app.ServiceCompat
import com.dslrsync.app.camera.CameraError
import com.dslrsync.app.camera.FileGoneException
import com.dslrsync.app.camera.MediaItem
import com.dslrsync.app.graph
import com.dslrsync.ptp.PtpDataReceiver
import com.dslrsync.ptp.PtpResponseCode
import com.dslrsync.ptp.PtpResponseException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * Foreground service (type connectedDevice) that downloads the [DownloadQueue].
 *
 * It keeps the process alive (and with it the camera Wi-Fi network request) and holds a partial
 * wake lock and a Wi-Fi lock so the transfer continues with the screen locked and the app closed.
 */
class DownloadService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var worker: Job? = null
    private var notifier: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private lateinit var notifications: DownloadNotifications
    private val notifyLock = Any()

    @Volatile
    private var running = false

    private val queue get() = graph.downloads

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        notifications = DownloadNotifications(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) {
            queue.cancelAll()
            if (worker == null) stopSelf()
            return START_NOT_STICKY
        }
        try {
            ServiceCompat.startForeground(
                this,
                DownloadNotifications.PROGRESS_ID,
                notifications.progress(queue.state.value),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
            )
        } catch (e: Exception) {
            Log.e(TAG, "Could not start in the foreground", e)
            stopSelf()
            return START_NOT_STICKY
        }
        acquireLocks()
        if (worker == null) {
            running = true
            worker = scope.launch { runQueue() }
            notifier = scope.launch {
                while (isActive) {
                    delay(1_000)
                    // Under the lock: never re-post the notification after the service removed it.
                    synchronized(notifyLock) {
                        if (running) notifications.updateProgress(queue.state.value)
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    private suspend fun runQueue() {
        while (true) {
            val task = queue.next()
            if (task == null) {
                // Check and stop on the main thread, the same one onStartCommand runs on: no race
                // with an enqueue() arriving right now.
                val finished = withContext(Dispatchers.Main) {
                    if (queue.state.value.isActive) {
                        false
                    } else {
                        finishService()
                        true
                    }
                }
                if (finished) return else continue
            }
            download(task.item)
        }
    }

    private fun finishService() {
        synchronized(notifyLock) { running = false }
        worker = null
        notifier?.cancel()
        notifier = null
        notifications.showFinished(queue.state.value)
        releaseLocks()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private class DownloadCancelled : Exception()

    private suspend fun download(item: MediaItem) {
        val session = graph.session
        var target: MediaStoreWriter.Target? = null
        try {
            val t = graph.writer.create(item)
            target = t
            val meter = SpeedMeter()
            var partial: Boolean? = null
            var offset = 0L
            var failures = 0
            var lastReport = 0L

            fun report(done: Long, force: Boolean = false) {
                val now = SystemClock.elapsedRealtime()
                if (force || now - lastReport > 250) {
                    lastReport = now
                    queue.progress(item.key, done, meter.bytesPerSecond())
                }
            }

            fun write(buffer: ByteArray, offset: Int, length: Int) {
                try {
                    t.write(buffer, offset, length)
                } catch (e: IOException) {
                    throw StorageException(e)
                }
            }

            while (true) {
                if (queue.isCancelled(item.key)) throw DownloadCancelled()
                try {
                    if (partial == null) partial = session.supportsPartialDownload()
                    if (partial == true) {
                        if (offset >= item.size) break
                        val chunkStart = offset
                        var inChunk = 0L
                        t.seek(chunkStart)
                        val n = session.readChunk(item, chunkStart, CHUNK_SIZE, object : PtpDataReceiver {
                            override fun onData(buffer: ByteArray, offset: Int, length: Int) {
                                write(buffer, offset, length)
                                inChunk += length
                                meter.add(length)
                                report(chunkStart + inChunk)
                            }
                        })
                        if (n <= 0) throw IOException("The camera sent no data")
                        offset = chunkStart + n
                    } else {
                        // No GetPartialObject: whole file in one transaction, from the start.
                        offset = 0
                        t.seek(0)
                        session.readWhole(item, object : PtpDataReceiver {
                            override fun onData(buffer: ByteArray, offset0: Int, length: Int) {
                                if (queue.isCancelled(item.key)) throw IOException("Cancelled")
                                write(buffer, offset0, length)
                                offset += length
                                meter.add(length)
                                report(offset)
                            }
                        })
                        break
                    }
                    if (failures > 0) queue.notice(null)
                    failures = 0
                } catch (e: PtpResponseException) {
                    if (partial == true && e.code == PtpResponseCode.OPERATION_NOT_SUPPORTED) {
                        partial = false
                        continue
                    }
                    throw e
                } catch (e: FileGoneException) {
                    throw e
                } catch (e: IOException) {
                    if (queue.isCancelled(item.key)) throw DownloadCancelled()
                    failures++
                    Log.w(TAG, "Failed downloading ${item.filename} (attempt $failures)", e)
                    if (failures > MAX_RETRIES) throw e
                    queue.notice(RetryNotice(failures, MAX_RETRIES))
                    delay(minOf(2_000L * failures, 15_000L))
                }
            }
            t.truncate(offset)
            report(offset, force = true)
            t.close()
            graph.writer.publish(t.uri)
            graph.registry.markDownloaded(item.key)
            queue.finish(item.key, TaskStatus.DONE)
        } catch (e: DownloadCancelled) {
            target?.close()
            target?.let { graph.writer.delete(it.uri) }
        } catch (e: CancellationException) {
            target?.close()
            target?.let { graph.writer.delete(it.uri) }
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Download failed: ${item.filename}", e)
            target?.close()
            target?.let { graph.writer.delete(it.uri) }
            queue.finish(item.key, TaskStatus.FAILED, CameraError.from(e))
        }
    }

    private fun acquireLocks() {
        if (wakeLock == null) {
            wakeLock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "DslrSync:download")
                .apply {
                    setReferenceCounted(false)
                    acquire(WAKE_LOCK_TIMEOUT_MS)
                }
        }
        if (wifiLock == null) {
            @Suppress("DEPRECATION")
            wifiLock = applicationContext.getSystemService(WifiManager::class.java)
                .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "DslrSync:download")
                .apply {
                    setReferenceCounted(false)
                    acquire()
                }
        }
    }

    private fun releaseLocks() {
        wakeLock?.takeIf { it.isHeld }?.release()
        wakeLock = null
        wifiLock?.takeIf { it.isHeld }?.release()
        wifiLock = null
    }

    override fun onDestroy() {
        // If the system destroys the service mid-way, mark what is left as cancelled.
        if (worker != null) queue.cancelAll()
        scope.cancel()
        releaseLocks()
        super.onDestroy()
    }

    /** Average speed over the last ~5 seconds. */
    private class SpeedMeter {
        private val times = ArrayDeque<Long>()
        private val sizes = ArrayDeque<Int>()
        private var windowBytes = 0L

        @Synchronized
        fun add(bytes: Int) {
            val now = SystemClock.elapsedRealtime()
            times.addLast(now)
            sizes.addLast(bytes)
            windowBytes += bytes
            trim(now)
        }

        @Synchronized
        fun bytesPerSecond(): Long {
            val now = SystemClock.elapsedRealtime()
            trim(now)
            val first = times.firstOrNull() ?: return 0
            val span = (now - first).coerceAtLeast(500)
            return windowBytes * 1000 / span
        }

        private fun trim(now: Long) {
            while (times.isNotEmpty() && now - times.first() > 5_000) {
                times.removeFirst()
                windowBytes -= sizes.removeFirst()
            }
        }
    }

    companion object {
        const val ACTION_CANCEL = "com.dslrsync.app.action.CANCEL_DOWNLOADS"
        private const val TAG = "DownloadService"
        private const val CHUNK_SIZE = 1024 * 1024
        private const val MAX_RETRIES = 8
        private const val WAKE_LOCK_TIMEOUT_MS = 6L * 60 * 60 * 1000
    }
}
