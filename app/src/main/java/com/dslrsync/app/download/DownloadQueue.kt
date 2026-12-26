package com.dslrsync.app.download

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.dslrsync.app.camera.CameraError
import com.dslrsync.app.camera.MediaItem
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class TaskStatus { QUEUED, RUNNING, DONE, FAILED, CANCELLED }

data class DownloadTask(
    val item: MediaItem,
    val status: TaskStatus = TaskStatus.QUEUED,
    val bytesDone: Long = 0,
    val error: CameraError? = null,
)

/** Shown while the service retries after a connection problem. */
data class RetryNotice(val attempt: Int, val max: Int)

data class DownloadState(
    val tasks: List<DownloadTask> = emptyList(),
    val bytesPerSecond: Long = 0,
    val notice: RetryNotice? = null,
) {
    val current: DownloadTask? get() = tasks.firstOrNull { it.status == TaskStatus.RUNNING }
    val isActive: Boolean get() = tasks.any { it.status == TaskStatus.QUEUED || it.status == TaskStatus.RUNNING }
    val total: Int get() = tasks.size
    val finished: Int get() = tasks.count { it.status == TaskStatus.DONE }
    val failed: Int get() = tasks.count { it.status == TaskStatus.FAILED }
    val cancelled: Int get() = tasks.count { it.status == TaskStatus.CANCELLED }
    val bytesTotal: Long get() = tasks.filter { it.status != TaskStatus.CANCELLED }.sumOf { it.item.size }
    val bytesDone: Long
        get() = tasks.sumOf {
            when (it.status) {
                TaskStatus.DONE -> it.item.size
                TaskStatus.RUNNING -> it.bytesDone
                else -> 0L
            }
        }
    val fraction: Float get() = if (bytesTotal > 0) (bytesDone.toDouble() / bytesTotal).toFloat() else 0f
}

/** Download queue, observed by the UI and consumed by [DownloadService]. */
class DownloadQueue(private val context: Context) {
    private val _state = MutableStateFlow(DownloadState())
    val state: StateFlow<DownloadState> = _state.asStateFlow()

    /** Adds items (skipping those already queued) and starts the service. */
    fun enqueue(items: List<MediaItem>) {
        if (items.isEmpty()) return
        _state.update { s ->
            // When nothing is running, drop the finished tasks of previous rounds.
            val base = if (s.isActive) s.tasks else emptyList()
            val pending = base.filter { it.status == TaskStatus.QUEUED || it.status == TaskStatus.RUNNING }
                .map { it.item.key }.toSet()
            s.copy(tasks = base + items.filter { it.key !in pending }.map { DownloadTask(it) }, notice = null)
        }
        ContextCompat.startForegroundService(context, Intent(context, DownloadService::class.java))
    }

    fun cancelAll() {
        _state.update { s ->
            s.copy(
                tasks = s.tasks.map {
                    if (it.status == TaskStatus.QUEUED || it.status == TaskStatus.RUNNING) it.copy(status = TaskStatus.CANCELLED) else it
                },
                notice = null,
            )
        }
    }

    /** Clears the panel once everything has finished. */
    fun clearFinished() {
        _state.update { s -> if (s.isActive) s else DownloadState() }
    }

    // ---- used by the service

    internal fun next(): DownloadTask? {
        var picked: DownloadTask? = null
        _state.update { s ->
            val idx = s.tasks.indexOfFirst { it.status == TaskStatus.QUEUED }
            if (idx < 0) {
                picked = null
                s
            } else {
                val t = s.tasks[idx].copy(status = TaskStatus.RUNNING, bytesDone = 0)
                picked = t
                s.copy(tasks = s.tasks.toMutableList().also { it[idx] = t })
            }
        }
        return picked
    }

    internal fun isCancelled(key: String): Boolean =
        _state.value.tasks.firstOrNull { it.item.key == key }?.status == TaskStatus.CANCELLED

    internal fun progress(key: String, bytesDone: Long, bytesPerSecond: Long) {
        _state.update { s ->
            s.copy(
                tasks = s.tasks.map { if (it.item.key == key && it.status == TaskStatus.RUNNING) it.copy(bytesDone = bytesDone) else it },
                bytesPerSecond = bytesPerSecond,
            )
        }
    }

    internal fun finish(key: String, status: TaskStatus, error: CameraError? = null) {
        _state.update { s ->
            s.copy(
                tasks = s.tasks.map {
                    if (it.item.key == key && it.status == TaskStatus.RUNNING) it.copy(status = status, error = error) else it
                },
                notice = null,
            )
        }
    }

    internal fun notice(notice: RetryNotice?) {
        _state.update { it.copy(notice = notice) }
    }
}
