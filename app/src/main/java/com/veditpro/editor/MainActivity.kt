package com.veditpro.editor

import android.content.Context
import android.content.Intent
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val Charcoal = Color(0xFF15171C)
private val Panel = Color(0xFF1F2229)
private val Accent = Color(0xFFFF5A3C)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = Accent, background = Charcoal, surface = Panel,
                    onPrimary = Color.White, onBackground = Color.White, onSurface = Color.White
                )
            ) {
                Surface(Modifier.fillMaxSize(), color = Charcoal) { EditorScreen() }
            }
        }
    }
}

private fun mediaDurationMs(ctx: Context, uri: Uri): Long = try {
    val r = MediaMetadataRetriever()
    r.setDataSource(ctx, uri)
    val d = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
    r.release()
    d
} catch (e: Exception) { 0L }

private fun displayName(ctx: Context, uri: Uri): String = try {
    ctx.contentResolver.query(uri, null, null, null, null)?.use { c ->
        val i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
        if (i >= 0 && c.moveToFirst()) c.getString(i) else null
    } ?: "audio"
} catch (e: Exception) { "audio" }

private fun fmt(ms: Long): String {
    val s = ms / 1000.0
    return String.format("%.1fs", s)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditorScreen() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val state = remember { EditorState() }
    val snackbar = remember { SnackbarHostState() }
    var showText by remember { mutableStateOf(false) }
    var exportState by remember { mutableStateOf<ExportState>(ExportState.Idle) }
    var showExport by remember { mutableStateOf(false) }
    val exporter = remember { Exporter(ctx) { exportState = it } }
    var player by remember { mutableStateOf<ExoPlayer?>(null) }

    val pickMedia = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { uris ->
        scope.launch {
            val clips = withContext(Dispatchers.IO) {
                uris.mapNotNull { uri ->
                    val type = ctx.contentResolver.getType(uri) ?: ""
                    if (type.startsWith("image/")) {
                        Clip(state.newId(), uri, true, IMAGE_CLIP_MS, 0, IMAGE_CLIP_MS)
                    } else {
                        val d = mediaDurationMs(ctx, uri)
                        if (d <= 0) null else Clip(state.newId(), uri, false, d, 0, d)
                    }
                }
            }
            state.addClips(clips)
        }
    }
    val pickMusic = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching {
                ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            state.setMusic(uri, displayName(ctx, uri))
        }
    }

    // Poll export progress while running.
    LaunchedEffect(exportState) {
        while (exportState is ExportState.Running) {
            exporter.progress()?.let { exportState = ExportState.Running(it) }
            delay(300)
        }
    }

    val p = state.project
    val sel = state.selected

    Scaffold(
        containerColor = Charcoal,
        snackbarHost = { SnackbarHost(snackbar) }
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().padding(horizontal = 12.dp)) {
            // Top bar
            Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("VEDIT PRO", style = MaterialTheme.typography.titleLarge, color = Accent)
                Spacer(Modifier.weight(1f))
                TextButton(onClick = { state.undo() }, enabled = state.canUndo) { Text(stringResource(R.string.undo)) }
                TextButton(onClick = { state.redo() }, enabled = state.canRedo) { Text(stringResource(R.string.redo)) }
                Button(onClick = {
                    if (p.clips.isEmpty()) scope.launch { snackbar.showSnackbar(ctx.getString(R.string.no_clips)) }
                    else { showExport = true; exporter.start(p) }
                }) { Text(stringResource(R.string.export)) }
            }

            // Preview
            Box(
                Modifier.fillMaxWidth().weight(1f).clip(RoundedCornerShape(12.dp)).background(Color.Black),
                contentAlignment = Alignment.Center
            ) {
                if (sel == null) {
                    Text(stringResource(R.string.empty_hint), color = Color.Gray)
                } else {
                    key(sel.id, sel.startMs, sel.endMs) {
                        val exo = remember {
                            ExoPlayer.Builder(ctx).build().also { e ->
                                val item = if (sel.isImage) {
                                    MediaItem.Builder().setUri(sel.uri).setImageDurationMs(sel.lengthMs).build()
                                } else {
                                    MediaItem.Builder().setUri(sel.uri).setClippingConfiguration(
                                        MediaItem.ClippingConfiguration.Builder()
                                            .setStartPositionMs(sel.startMs).setEndPositionMs(sel.endMs).build()
                                    ).build()
                                }
                                e.setMediaItem(item)
                                e.prepare()
                            }
                        }
                        DisposableEffect(exo) {
                            player = exo
                            onDispose { if (player === exo) player = null; exo.release() }
                        }
                        AndroidView(
                            modifier = Modifier.fillMaxSize(),
                            factory = { c -> PlayerView(c).apply { this.player = exo } }
                        )
                    }
                    if (p.text.isNotBlank()) {
                        Text(
                            p.text, color = Color.White,
                            modifier = Modifier.align(Alignment.BottomCenter).padding(12.dp)
                        )
                    }
                }
            }

            Spacer(Modifier.height(8.dp))

            // Timeline
            if (p.clips.isEmpty()) {
                Text(stringResource(R.string.empty_hint), color = Color.Gray, modifier = Modifier.padding(8.dp))
            } else {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(p.clips, key = { it.id }) { c ->
                        val width = (c.lengthMs / 40).coerceIn(70, 400).dp
                        val selected = c.id == state.selectedId
                        Box(
                            Modifier.width(width).height(56.dp).clip(RoundedCornerShape(8.dp))
                                .background(Panel)
                                .border(2.dp, if (selected) Accent else Color.Transparent, RoundedCornerShape(8.dp))
                                .clickable { state.selectedId = c.id }
                                .padding(6.dp)
                        ) {
                            Column {
                                Text(if (c.isImage) "🖼" else "🎬", style = MaterialTheme.typography.labelSmall)
                                Text(fmt(c.lengthMs), style = MaterialTheme.typography.labelSmall, maxLines = 1)
                            }
                        }
                    }
                }
                if (p.musicUri != null) {
                    Text(
                        "♪ " + stringResource(R.string.music_on, p.musicName),
                        style = MaterialTheme.typography.labelSmall, color = Accent,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }
            }

            // Clip tools
            if (sel != null) {
                Column(Modifier.background(Panel, RoundedCornerShape(12.dp)).padding(8.dp).fillMaxWidth()) {
                    if (!sel.isImage) {
                        var range by remember(sel.id, sel.startMs, sel.endMs) {
                            mutableStateOf(sel.startMs.toFloat()..sel.endMs.toFloat())
                        }
                        Text(
                            stringResource(R.string.trim, fmt(range.start.toLong()), fmt(range.endInclusive.toLong())),
                            style = MaterialTheme.typography.labelMedium
                        )
                        RangeSlider(
                            value = range,
                            onValueChange = { range = it },
                            valueRange = 0f..sel.durationMs.toFloat(),
                            onValueChangeFinished = {
                                val s = range.start.toLong()
                                val e = range.endInclusive.toLong()
                                if (e - s >= 300 && (s != sel.startMs || e != sel.endMs)) {
                                    state.updateClip(sel.copy(startMs = s, endMs = e))
                                }
                            }
                        )
                    } else {
                        Text(stringResource(R.string.image_clip), style = MaterialTheme.typography.labelMedium)
                    }
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        ToolBtn(stringResource(R.string.split)) {
                            val pos = player?.currentPosition ?: 0L
                            if (!state.split(sel.id, sel.startMs + pos)) {
                                scope.launch { snackbar.showSnackbar(ctx.getString(R.string.split_failed)) }
                            }
                        }
                        ToolBtn(stringResource(R.string.duplicate)) { state.duplicate(sel.id) }
                        ToolBtn(stringResource(R.string.move_left)) { state.move(sel.id, -1) }
                        ToolBtn(stringResource(R.string.move_right)) { state.move(sel.id, 1) }
                        ToolBtn(stringResource(R.string.delete)) { state.delete(sel.id) }
                    }
                    Row(
                        Modifier.horizontalScroll(rememberScrollState()).padding(top = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(stringResource(R.string.filter) + ":", style = MaterialTheme.typography.labelMedium)
                        FilterType.entries.forEach { f ->
                            FilterChip(
                                selected = sel.filter == f,
                                onClick = { if (sel.filter != f) state.updateClip(sel.copy(filter = f)) },
                                label = { Text(stringResource(f.labelRes)) }
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(6.dp))

            // Bottom tool panel
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(onClick = {
                    pickMedia.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
                }) { Text(stringResource(R.string.add_media)) }
                OutlinedButton(onClick = { pickMusic.launch(arrayOf("audio/*")) }) { Text(stringResource(R.string.music)) }
                if (p.musicUri != null) {
                    OutlinedButton(onClick = { state.setMusic(null, "") }) { Text(stringResource(R.string.remove) + " ♪") }
                }
                OutlinedButton(onClick = { showText = true }) { Text(stringResource(R.string.text)) }
                var ratioMenu by remember { mutableStateOf(false) }
                Box {
                    OutlinedButton(onClick = { ratioMenu = true }) {
                        Text(stringResource(R.string.ratio) + " " + Ratios[p.ratioIndex].first)
                    }
                    DropdownMenu(expanded = ratioMenu, onDismissRequest = { ratioMenu = false }) {
                        Ratios.forEachIndexed { i, r ->
                            DropdownMenuItem(text = { Text(r.first) }, onClick = { state.setRatio(i); ratioMenu = false })
                        }
                    }
                }
            }
        }
    }

    if (showText) {
        var draft by remember { mutableStateOf(p.text) }
        AlertDialog(
            onDismissRequest = { showText = false },
            title = { Text(stringResource(R.string.text_title)) },
            text = { OutlinedTextField(value = draft, onValueChange = { draft = it }) },
            confirmButton = { TextButton(onClick = { state.setText(draft); showText = false }) { Text(stringResource(R.string.ok)) } },
            dismissButton = { TextButton(onClick = { showText = false }) { Text(stringResource(R.string.cancel)) } }
        )
    }

    if (showExport) {
        AlertDialog(
            onDismissRequest = {},
            title = { Text(stringResource(R.string.export)) },
            text = {
                when (val s = exportState) {
                    is ExportState.Running -> Column {
                        Text(stringResource(R.string.exporting))
                        Spacer(Modifier.height(8.dp))
                        LinearProgressIndicator(progress = { s.progress }, modifier = Modifier.fillMaxWidth())
                    }
                    is ExportState.Done -> Text(stringResource(R.string.export_done))
                    is ExportState.Failed -> Text(stringResource(R.string.error_prefix, s.message))
                    ExportState.Idle -> Text("")
                }
            },
            confirmButton = {
                when (val s = exportState) {
                    is ExportState.Done -> Row {
                        TextButton(onClick = {
                            val send = Intent(Intent.ACTION_SEND).apply {
                                type = "video/mp4"
                                putExtra(Intent.EXTRA_STREAM, s.uri)
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }
                            ctx.startActivity(Intent.createChooser(send, null))
                        }) { Text(stringResource(R.string.share)) }
                        TextButton(onClick = { showExport = false; exportState = ExportState.Idle }) {
                            Text(stringResource(R.string.close))
                        }
                    }
                    is ExportState.Failed -> TextButton(onClick = { showExport = false; exportState = ExportState.Idle }) {
                        Text(stringResource(R.string.close))
                    }
                    else -> {}
                }
            },
            dismissButton = {
                if (exportState is ExportState.Running) {
                    TextButton(onClick = { exporter.cancel(); showExport = false }) { Text(stringResource(R.string.cancel)) }
                }
            }
        )
    }
}

@Composable
private fun ToolBtn(label: String, onClick: () -> Unit) {
    OutlinedButton(onClick = onClick, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)) { Text(label) }
}

@Composable
private fun stringResource(id: Int, vararg args: Any): String =
    androidx.compose.ui.res.stringResource(id, *args)
