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
import com.dslrsync.app.formatBytes
import com.dslrsync.app.ui.MainActivity

class DownloadNotifications(private val context: Context) {
    private val manager = NotificationManagerCompat.from(context)

    init {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_PROGRESS, "Downloads em andamento", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Progresso dos downloads da câmera"
                setShowBadge(false)
            },
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_DONE, "Downloads concluídos", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "Aviso quando os downloads terminam"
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
        val current = state.current
        val title = if (current != null) {
            "Baixando ${state.finished + state.failed + 1} de ${state.total}"
        } else {
            "Preparando download…"
        }
        val text = buildString {
            if (current != null) append(current.item.filename)
            if (state.bytesPerSecond > 0) append(" • ${formatBytes(state.bytesPerSecond)}/s")
            state.notice?.let { append(" • $it") }
        }
        return NotificationCompat.Builder(context, CHANNEL_PROGRESS)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setContentText(text)
            .setSubText("${formatBytes(state.bytesDone)} de ${formatBytes(state.bytesTotal)}")
            .setProgress(1000, (state.fraction * 1000).toInt(), current == null)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setContentIntent(openApp)
            .addAction(0, "Cancelar", cancel)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    @SuppressLint("MissingPermission") // verificado em canNotify()
    fun updateProgress(state: DownloadState) {
        if (canNotify()) manager.notify(PROGRESS_ID, progress(state))
    }

    @SuppressLint("MissingPermission") // verificado em canNotify()
    fun showFinished(state: DownloadState) {
        if (!canNotify() || state.total == 0) return
        val title = when {
            state.failed == 0 && state.cancelled == 0 -> "Download concluído"
            state.finished == 0 && state.failed == 0 -> "Download cancelado"
            else -> "Download finalizado"
        }
        val text = buildList {
            add("${state.finished} ${if (state.finished == 1) "arquivo salvo" else "arquivos salvos"}")
            if (state.failed > 0) add("${state.failed} com erro")
            if (state.cancelled > 0) add("${state.cancelled} cancelado(s)")
        }.joinToString(" • ")
        val n = NotificationCompat.Builder(context, CHANNEL_DONE)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText("$text\nFotos em Imagens/DslrSync e vídeos em Filmes/DslrSync."))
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
