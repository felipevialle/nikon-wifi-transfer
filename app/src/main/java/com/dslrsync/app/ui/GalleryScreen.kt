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
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dslrsync.app.R
import com.dslrsync.app.camera.MediaItem
import com.dslrsync.app.camera.MediaKind
import com.dslrsync.app.camera.SessionState
import com.dslrsync.app.download.DownloadState
import com.dslrsync.app.download.TaskStatus
import com.dslrsync.app.formatBytes
import java.time.LocalDate
import java.time.format.DateTimeFormatter

private sealed interface GridEntry {
    val key: String

    data class Header(val day: LocalDate?, val items: List<MediaItem>) : GridEntry {
        override val key: String get() = "h_$day"
    }

    data class Cell(val item: MediaItem) : GridEntry {
        override val key: String get() = "i_${item.handle}"
    }
}

/** Groups by day (newest first), keeping the item order within each day. */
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

    // Android 13+: ask for the notification permission on the first download (progress shows there).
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

    val model = (state as? SessionState.Connected)?.model?.ifBlank { null } ?: stringResource(R.string.camera_default_name)
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(model)
                        Text(
                            if (listing.loading) {
                                stringResource(R.string.gallery_reading, listing.scanned, listing.total)
                            } else {
                                pluralStringResource(R.plurals.gallery_files, listing.items.size, listing.items.size)
                            },
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                },
                actions = {
                    IconButton(onClick = vm::refresh, enabled = !listing.loading) {
                        Icon(Icons.Filled.Refresh, contentDescription = stringResource(R.string.refresh))
                    }
                    LanguageMenuButton()
                    IconButton(onClick = vm::disconnect) {
                        Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.disconnect))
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
                Banner(text = state.error.text(), action = stringResource(R.string.reconnect), onAction = vm::reconnect)
            }
            if (listing.loading) {
                LinearProgressIndicator(
                    progress = { if (listing.total > 0) listing.scanned.toFloat() / listing.total else 0f },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            listing.error?.let { Banner(text = it.text(), action = stringResource(R.string.retry), onAction = vm::refresh) }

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
                        label = { Text(stringResource(R.string.filter_count, stringResource(f.label), counts[f] ?: 0)) },
                    )
                }
                FilterChip(
                    selected = hideDownloaded,
                    onClick = { vm.hideDownloaded.value = !hideDownloaded },
                    label = { Text(stringResource(R.string.hide_downloaded)) },
                )
            }
            Row(Modifier.padding(horizontal = 4.dp)) {
                TextButton(onClick = { vm.setSelected(visible, true) }, enabled = visible.isNotEmpty()) {
                    Text(stringResource(R.string.select_all))
                }
                TextButton(
                    onClick = { vm.setSelected(visible.filter { it.key !in downloaded }, true) },
                    enabled = visible.any { it.key !in downloaded },
                ) { Text(stringResource(R.string.select_not_downloaded)) }
            }

            if (entries.isEmpty() && !listing.loading) {
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(stringResource(R.string.no_files), style = MaterialTheme.typography.bodyLarge)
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
                            selectionMode = selection.isNotEmpty(),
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

/**
 * Round selection marker, shared by the day headers and the thumbnails: an empty ring when
 * unselected, a filled check when selected.
 */
@Composable
private fun SelectionCircle(
    selected: Boolean,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    size: Dp = 24.dp,
    onImage: Boolean = false,
) {
    if (selected) {
        Icon(
            Icons.Filled.CheckCircle,
            contentDescription = contentDescription,
            tint = MaterialTheme.colorScheme.primary,
            modifier = modifier
                .size(size)
                .background(if (onImage) Color.White else MaterialTheme.colorScheme.surface, CircleShape),
        )
    } else {
        Box(
            modifier
                .size(size)
                .semantics { if (contentDescription != null) this.contentDescription = contentDescription }
                .then(if (onImage) Modifier.background(Color.Black.copy(alpha = 0.25f), CircleShape) else Modifier)
                .border(2.dp, if (onImage) Color.White else MaterialTheme.colorScheme.outline, CircleShape),
        )
    }
}

@Composable
private fun DayHeader(day: LocalDate?, count: Int, allSelected: Boolean, onToggle: () -> Unit) {
    val pattern = stringResource(R.string.day_format)
    val locale = LocalConfiguration.current.locales[0]
    val format = remember(pattern, locale) { DateTimeFormatter.ofPattern(pattern, locale) }
    val label = day?.format(format) ?: stringResource(R.string.no_date)
    Row(
        Modifier
            .fillMaxWidth()
            .padding(top = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onToggle) {
            SelectionCircle(
                selected = allSelected,
                contentDescription = stringResource(if (allSelected) R.string.unselect_day else R.string.select_day),
            )
        }
        Text(
            stringResource(R.string.day_header, label, count),
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun MediaCell(
    item: MediaItem,
    selected: Boolean,
    selectionMode: Boolean,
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
                    Icon(
                        Icons.Filled.PlayArrow,
                        contentDescription = stringResource(R.string.video),
                        tint = Color.White,
                        modifier = Modifier.size(14.dp),
                    )
                }
                MediaKind.RAW -> Tag {
                    Text(
                        stringResource(R.string.raw_tag),
                        color = Color.White,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                    )
                }
                else -> Unit
            }
            if (downloaded) {
                Tag(background = Color(0xCC2E7D32)) {
                    Icon(
                        Icons.Filled.Done,
                        contentDescription = stringResource(R.string.already_downloaded),
                        tint = Color.White,
                        modifier = Modifier.size(14.dp),
                    )
                }
            }
        }

        // Same round marker as the day header; the empty ring only shows while selecting.
        if (selected || selectionMode) {
            SelectionCircle(
                selected = selected,
                contentDescription = stringResource(if (selected) R.string.item_selected else R.string.item_not_selected),
                onImage = true,
                size = 22.dp,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(4.dp),
            )
        }
    }
}

@Composable
private fun Tag(background: Color = Color.Black.copy(alpha = 0.6f), content: @Composable () -> Unit) {
    Box(
        Modifier
            .background(background, RoundedCornerShape(4.dp))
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
                Text(pluralStringResource(R.plurals.selection_count, count, count), style = MaterialTheme.typography.titleSmall)
                Text(formatBytes(bytes), style = MaterialTheme.typography.bodySmall)
            }
            TextButton(onClick = onClear) { Text(stringResource(R.string.clear)) }
            Spacer(Modifier.size(4.dp))
            Button(onClick = onDownload) { Text(stringResource(R.string.download)) }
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
                            stringResource(R.string.downloading_n_of, state.finished + state.failed + 1, state.total),
                            style = MaterialTheme.typography.titleSmall,
                        )
                        Text(
                            listOfNotNull(
                                current?.item?.filename,
                                state.bytesPerSecond.takeIf { it > 0 }?.let { stringResource(R.string.speed, formatBytes(it)) },
                                stringResource(R.string.bytes_of, formatBytes(state.bytesDone), formatBytes(state.bytesTotal)),
                            ).joinToString(" · "),
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    TextButton(onClick = onCancel) { Text(stringResource(R.string.cancel)) }
                }
                LinearProgressIndicator(progress = { state.fraction }, modifier = Modifier.fillMaxWidth())
                Text(
                    state.notice?.let { stringResource(R.string.retrying, it.attempt, it.max) }
                        ?: stringResource(R.string.download_keeps_running),
                    style = MaterialTheme.typography.labelSmall,
                )
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        listOfNotNull(
                            pluralStringResource(R.plurals.downloads_done, state.finished, state.finished),
                            if (state.failed > 0) pluralStringResource(R.plurals.downloads_failed, state.failed, state.failed) else null,
                            if (state.cancelled > 0) pluralStringResource(R.plurals.downloads_cancelled, state.cancelled, state.cancelled) else null,
                        ).joinToString(" · "),
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = onDismiss) { Text(stringResource(R.string.ok)) }
                }
                state.tasks.filter { it.status == TaskStatus.FAILED }.take(3).forEach { task ->
                    Text(
                        stringResource(R.string.task_error, task.item.filename, task.error?.text() ?: ""),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        }
        HorizontalDivider()
    }
}
