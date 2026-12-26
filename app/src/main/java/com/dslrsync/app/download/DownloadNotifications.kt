package com.dslrsync.app.download

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.dslrsync.app.R
import com.dslrsync.app.formatBytes
import com.dslrsync.app.localized
import com.dslrsync.app.ui.MainActivity

/** Progress and completion notifications of the download service, in the in-app language. */
class DownloadNotifications(private val context: Context) {
    private val manager = NotificationManagerCompat.from(context)

    init {
        val res = context.localized()
        val nm = context.getSystemService(NotificationManager::class.java)
        // Re-creating a channel with the same id only updates its name/description (language).
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_PROGRESS, res.getString(R.string.channel_progress), NotificationManager.IMPORTANCE_LOW).apply {
                description = res.getString(R.string.channel_progress_desc)
                setShowBadge(false)
            },
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_DONE, res.getString(R.string.channel_done), NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = res.getString(R.string.channel_done_desc)
            },
        )
    }

    private val openApp: PendingIntent by lazy {
        PendingIntent.getActivity(
            context, 0,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    private val cancel: PendingIntent by lazy {
        PendingIntent.getService(
            context, 1,
            Intent(context, DownloadService::class.java).setAction(DownloadService.ACTION_CANCEL),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    fun progress(state: DownloadState): Notification {
        val res = context.localized()
        val current = state.current
        val title = if (current != null) {
            res.getString(R.string.downloading_n_of, state.finished + state.failed + 1, state.total)
        } else {
            res.getString(R.string.preparing_download)
        }
        val text = listOfNotNull(
            current?.item?.filename,
            state.bytesPerSecond.takeIf { it > 0 }?.let { res.getString(R.string.speed, formatBytes(it)) },
            state.notice?.let { res.getString(R.string.retrying, it.attempt, it.max) },
        ).joinToString(" • ")
        return NotificationCompat.Builder(context, CHANNEL_PROGRESS)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setContentText(text)
            .setSubText(res.getString(R.string.bytes_of, formatBytes(state.bytesDone), formatBytes(state.bytesTotal)))
            .setProgress(1000, (state.fraction * 1000).toInt(), current == null)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setContentIntent(openApp)
            .addAction(0, res.getString(R.string.cancel), cancel)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    @SuppressLint("MissingPermission") // checked in canNotify()
    fun updateProgress(state: DownloadState) {
        if (canNotify()) manager.notify(PROGRESS_ID, progress(state))
    }

    @SuppressLint("MissingPermission") // checked in canNotify()
    fun showFinished(state: DownloadState) {
        if (!canNotify() || state.total == 0) return
        val res = context.localized()
        val title = when {
            state.failed == 0 && state.cancelled == 0 -> res.getString(R.string.notif_done_title)
            state.finished == 0 && state.failed == 0 -> res.getString(R.string.notif_cancelled_title)
            else -> res.getString(R.string.notif_finished_title)
        }
        val text = buildList {
            add(res.resources.getQuantityString(R.plurals.notif_saved, state.finished, state.finished))
            if (state.failed > 0) add(res.resources.getQuantityString(R.plurals.downloads_failed, state.failed, state.failed))
            if (state.cancelled > 0) add(res.resources.getQuantityString(R.plurals.downloads_cancelled, state.cancelled, state.cancelled))
        }.joinToString(" • ")
        val location = res.getString(R.string.notif_location, res.getString(R.string.downloads_folder))
        val n = NotificationCompat.Builder(context, CHANNEL_DONE)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText("$text\n$location"))
            .setAutoCancel(true)
            .setContentIntent(openApp)
            .build()
        manager.notify(DONE_ID, n)
    }

    private fun canNotify(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    companion object {
        const val PROGRESS_ID = 1001
        const val DONE_ID = 1002
        private const val CHANNEL_PROGRESS = "downloads_progress"
        private const val CHANNEL_DONE = "downloads_done"
    }
}
