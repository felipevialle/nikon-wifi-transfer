package com.dslrsync.app.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Done
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dslrsync.app.camera.MediaItem
import com.dslrsync.app.camera.MediaKind
import com.dslrsync.app.camera.SessionState
import com.dslrsync.app.download.DownloadState
import com.dslrsync.app.download.TaskStatus
import com.dslrsync.app.formatBytes
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

private sealed interface GridEntry {
    val key: String

    data class Header(val day: LocalDate?, val items: List<MediaItem>) : GridEntry {
        override val key: String get() = "h_$day"
    }

    data class Cell(val item: MediaItem) : GridEntry {
        override val key: String get() = "i_${item.handle}"
    }
}

/** Agrupa por dia (mais recente primeiro), mantendo a ordem dos itens dentro do dia. */
private fun buildEntries(items: List<MediaItem>): List<GridEntry> {
    val groups = items.groupBy { it.day }.entries.sortedWith(compareByDescending(nullsFirst()) { it.key })
    val out = ArrayList<GridEntry>(items.size + groups.size)
    for ((day, list) in groups) {
        out += GridEntry.Header(day, list)
        list.mapTo(out) { GridEntry.Cell(it) }
    }
    return out
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GalleryScreen(vm: MainViewModel, state: SessionState) {
    val listing by vm.media.collectAsStateWithLifecycle()
    val downloaded by vm.downloaded.collectAsStateWithLifecycle()
    val selection by vm.selection.collectAsStateWithLifecycle()
    val filter by vm.filter.collectAsStateWithLifecycle()
    val hideDownloaded by vm.hideDownloaded.collectAsStateWithLifecycle()
    val downloads by vm.downloads.collectAsStateWithLifecycle()

    val visible = remember(listing.items, filter, hideDownloaded, downloaded) {
        listing.items.filter { filter.matches(it) && (!hideDownloaded || it.key !in downloaded) }
    }
    val entries = remember(visible) { buildEntries(visible) }
    val selected = remember(selection, listing.items) { listing.items.filter { it.key in selection } }
    val counts = remember(listing.items) { MediaFilter.entries.associateWith { f -> listing.items.count(f::matches) } }

    BackHandler(enabled = selection.isNotEmpty()) { vm.clearSelection() }

    // Android 13+: pede permissão de notificação no primeiro download (o progresso aparece lá).
    val context = LocalContext.current
    var pending by remember { mutableStateOf<List<MediaItem>>(emptyList()) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        vm.download(pending)
        pending = emptyList()
    }
    val startDownload: (List<MediaItem>) -> Unit = { items ->
        val needsPermission = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        if (needsPermission) {
            pending = items
            permission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            vm.download(items)
        }
    }

    val model = (state as? SessionState.Connected)?.model ?: "Câmera"
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(model)
                        Text(
                            if (listing.loading) "Lendo cartão… ${listing.scanned}/${listing.total}" else "${listing.items.size} arquivos",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                },
                actions = {
                    IconButton(onClick = vm::refresh, enabled = !listing.loading) {
                        Icon(Icons.Filled.Refresh, contentDescription = "Atualizar lista")
                    }
                    IconButton(onClick = vm::disconnect) {
                        Icon(Icons.Filled.Close, contentDescription = "Desconectar")
                    }
                },
            )
        },
        bottomBar = {
            Column(Modifier.navigationBarsPadding()) {
                if (downloads.tasks.isNotEmpty()) {
                    DownloadPanel(downloads, onCancel = vm::cancelDownloads, onDismiss = vm::clearFinishedDownloads)
                }
                if (selected.isNotEmpty()) {
                    SelectionBar(
                        count = selected.size,
                        bytes = selected.sumOf { it.size },
                        onClear = vm::clearSelection,
                        onDownload = { startDownload(selected) },
                    )
                }
            }
        },
    ) { padding ->
        Column(Modifier.padding(padding)) {
            if (state is SessionState.Lost) {
                Banner(
                    text = state.message,
                    action = "Reconectar",
                    onAction = vm::reconnect,
                )
            }
            if (listing.loading) {
                LinearProgressIndicator(
                    progress = { if (listing.total > 0) listing.scanned.toFloat() / listing.total else 0f },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            listing.error?.let { Banner(text = it, action = "Tentar de novo", onAction = vm::refresh) }

            Row(
                Modifier
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                MediaFilter.entries.forEach { f ->
                    FilterChip(
                        selected = filter == f,
                        onClick = { vm.filter.value = f },
                        label = { Text("${f.label} (${counts[f] ?: 0})") },
                    )
                }
                FilterChip(
                    selected = hideDownloaded,
                    onClick = { vm.hideDownloaded.value = !hideDownloaded },
                    label = { Text("Ocultar baixados") },
                )
            }
            Row(Modifier.padding(horizontal = 4.dp)) {
                TextButton(onClick = { vm.setSelected(visible, true) }, enabled = visible.isNotEmpty()) {
                    Text("Selecionar todos")
                }
                TextButton(
                    onClick = { vm.setSelected(visible.filter { it.key !in downloaded }, true) },
                    enabled = visible.any { it.key !in downloaded },
                ) { Text("Só os não baixados") }
            }

            if (entries.isEmpty() && !listing.loading) {
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("Nenhum arquivo", style = MaterialTheme.typography.bodyLarge)
                }
            } else LazyVerticalGrid(
                columns = GridCells.Adaptive(108.dp),
                contentPadding = PaddingValues(6.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier.weight(1f),
            ) {
                items(
                    count = entries.size,
                    key = { entries[it].key },
                    span = { i -> if (entries[i] is GridEntry.Header) GridItemSpan(maxLineSpan) else GridItemSpan(1) },
                    contentType = { i -> if (entries[i] is GridEntry.Header) 0 else 1 },
                ) { i ->
                    when (val e = entries[i]) {
                        is GridEntry.Header -> {
                            val allSelected = e.items.all { it.key in selection }
                            DayHeader(
                                day = e.day,
                                count = e.items.size,
                                allSelected = allSelected,
                                onToggle = { vm.setSelected(e.items, !allSelected) },
                            )
                        }
                        is GridEntry.Cell -> MediaCell(
                            item = e.item,
                            selected = e.item.key in selection,
                            downloaded = e.item.key in downloaded,
                            cached = vm::cachedThumbnail,
                            loader = vm::thumbnail,
                            onClick = { vm.toggle(e.item) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DayHeader(day: LocalDate?, count: Int, allSelected: Boolean, onToggle: () -> Unit) {
    val format = remember { DateTimeFormatter.ofPattern("EEE, d 'de' MMM 'de' yyyy", Locale.getDefault()) }
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = 4.dp, top = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            (day?.format(format) ?: "Sem data") + " · $count",
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.weight(1f),
        )
        TextButton(onClick = onToggle) { Text(if (allSelected) "Desmarcar dia" else "Selecionar dia") }
    }
}

@Composable
private fun MediaCell(
    item: MediaItem,
    selected: Boolean,
    downloaded: Boolean,
    cached: (MediaItem) -> ImageBitmap?,
    loader: suspend (MediaItem) -> ImageBitmap?,
    onClick: () -> Unit,
) {
    var image by remember(item.key) { mutableStateOf(cached(item)) }
    LaunchedEffect(item.key, item.generation) {
        if (image == null) image = loader(item)
    }
    val shape = RoundedCornerShape(6.dp)
    Box(
        Modifier
            .aspectRatio(1f)
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .then(if (selected) Modifier.border(3.dp, MaterialTheme.colorScheme.primary, shape) else Modifier)
            .clickable(onClick = onClick),
    ) {
        val bitmap = image
        if (bitmap != null) {
            Image(
                bitmap = bitmap,
                contentDescription = item.filename,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Text(
                item.filename.substringAfterLast('.', "?").uppercase(),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.align(Alignment.Center),
            )
        }
        if (selected) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.18f)),
            )
        }

        Box(
            Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth()
                .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.65f))))
                .padding(horizontal = 5.dp, vertical = 3.dp),
        ) {
            Text(
                item.filename,
                color = Color.White,
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        Row(
            Modifier
                .align(Alignment.TopStart)
                .padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            when (item.kind) {
                MediaKind.VIDEO -> Tag {
                    Icon(Icons.Filled.PlayArrow, contentDescription = "Vídeo", tint = Color.White, modifier = Modifier.size(14.dp))
                }
                MediaKind.RAW -> Tag { Text("RAW", color = Color.White, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold) }
                else -> Unit
            }
        }

        if (selected) {
            Icon(
                Icons.Filled.CheckCircle,
                contentDescription = "Selecionado",
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(4.dp)
                    .background(Color.White, CircleShape)
                    .size(22.dp),
            )
        } else if (downloaded) {
            Icon(
                Icons.Filled.Done,
                contentDescription = "Já baixado",
                tint = Color.White,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(4.dp)
                    .background(Color(0xCC2E7D32), CircleShape)
                    .padding(2.dp)
                    .size(14.dp),
            )
        }
    }
}

@Composable
private fun Tag(content: @Composable () -> Unit) {
    Box(
        Modifier
            .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(4.dp))
            .padding(horizontal = 4.dp, vertical = 1.dp),
        contentAlignment = Alignment.Center,
    ) { content() }
}

@Composable
private fun Banner(text: String, action: String, onAction: () -> Unit) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
        modifier = Modifier
            .fillMaxWidth()
            .padding(8.dp),
    ) {
        Row(Modifier.padding(start = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                text,
                color = MaterialTheme.colorScheme.onErrorContainer,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier
                    .weight(1f)
                    .padding(vertical = 10.dp),
            )
            TextButton(onClick = onAction) { Text(action) }
        }
    }
}

@Composable
private fun SelectionBar(count: Int, bytes: Long, onClear: () -> Unit, onDownload: () -> Unit) {
    Surface(tonalElevation = 3.dp) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("$count selecionado${if (count == 1) "" else "s"}", style = MaterialTheme.typography.titleSmall)
                Text(formatBytes(bytes), style = MaterialTheme.typography.bodySmall)
            }
            TextButton(onClick = onClear) { Text("Limpar") }
            Spacer(Modifier.size(4.dp))
            Button(onClick = onDownload) { Text("Baixar") }
        }
    }
}

@Composable
private fun DownloadPanel(state: DownloadState, onCancel: () -> Unit, onDismiss: () -> Unit) {
    Surface(tonalElevation = 2.dp) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (state.isActive) {
                val current = state.current
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            "Baixando ${state.finished + state.failed + 1} de ${state.total}",
                            style = MaterialTheme.typography.titleSmall,
                        )
                        Text(
                            listOfNotNull(
                                current?.item?.filename,
                                state.bytesPerSecond.takeIf { it > 0 }?.let { "${formatBytes(it)}/s" },
                                "${formatBytes(state.bytesDone)} de ${formatBytes(state.bytesTotal)}",
                            ).joinToString(" · "),
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    TextButton(onClick = onCancel) { Text("Cancelar") }
                }
                LinearProgressIndicator(progress = { state.fraction }, modifier = Modifier.fillMaxWidth())
                Text(
                    state.notice ?: "Pode bloquear a tela ou usar outros apps: o download continua.",
                    style = MaterialTheme.typography.labelSmall,
                )
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        listOfNotNull(
                            "${state.finished} baixado${if (state.finished == 1) "" else "s"}",
                            state.failed.takeIf { it > 0 }?.let { "$it com erro" },
                            state.cancelled.takeIf { it > 0 }?.let { "$it cancelado${if (it == 1) "" else "s"}" },
                        ).joinToString(" · "),
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = onDismiss) { Text("OK") }
                }
                state.tasks.filter { it.status == TaskStatus.FAILED }.take(3).forEach {
                    Text(
                        "${it.item.filename}: ${it.error ?: "erro"}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        }
        HorizontalDivider()
    }
}
