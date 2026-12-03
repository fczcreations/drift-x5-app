package ch.fczcreations.driftx5.ui

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import ch.fczcreations.driftx5.AppViewModel
import ch.fczcreations.driftx5.api.DriftApi
import ch.fczcreations.driftx5.api.MediaItem
import ch.fczcreations.driftx5.util.Thumbnails

@kotlin.OptIn(ExperimentalFoundationApi::class)
@Composable
fun GalleryScreen(vm: AppViewModel, api: DriftApi) {
    val context = LocalContext.current
    LaunchedEffect(api.host) { if (vm.media.isEmpty()) vm.loadMedia() }

    val selected = remember { mutableStateListOf<MediaItem>() }
    var viewing by remember { mutableStateOf<MediaItem?>(null) }
    var confirmDelete by remember { mutableStateOf<List<MediaItem>?>(null) }
    var showRaw by remember { mutableStateOf(false) }

    // Android 8/9 : permission d'écriture nécessaire pour enregistrer dans la galerie.
    var pendingDownload by remember { mutableStateOf<List<MediaItem>?>(null) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val items = pendingDownload
        pendingDownload = null
        if (granted && items != null) vm.downloadMedia(items) else if (!granted) vm.message = "Permission refusée"
    }
    fun download(items: List<MediaItem>) {
        val needsPermission = Build.VERSION.SDK_INT < 29 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
        if (needsPermission) {
            pendingDownload = items
            permission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        } else {
            vm.downloadMedia(items)
        }
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (selected.isEmpty()) {
                OutlinedButton(onClick = vm::loadMedia, enabled = !vm.mediaLoading) { Text("Actualiser") }
                Text("${vm.media.size} fichier(s)", Modifier.weight(1f))
                if (vm.mediaLoading) CircularProgressIndicator()
            } else {
                Text("${selected.size} sélectionné(s)", Modifier.weight(1f))
                TextButton(onClick = { selected.clear() }) { Text("Annuler") }
                Button(onClick = {
                    download(selected.toList())
                    selected.clear()
                }, enabled = vm.transfer == null) { Text("Télécharger") }
                OutlinedButton(onClick = { confirmDelete = selected.toList() }) { Text("Suppr.") }
            }
        }
        vm.transfer?.let {
            Column(Modifier.padding(horizontal = 12.dp)) {
                Text(it, style = MaterialTheme.typography.bodySmall)
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        }
        if (selected.isEmpty() && vm.media.isNotEmpty()) {
            Hint("  Appui = ouvrir · appui long = sélectionner")
        }

        LazyVerticalGrid(
            columns = GridCells.Adaptive(112.dp),
            modifier = Modifier.fillMaxSize(),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(8.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            items(vm.media, key = { it.path }) { item ->
                val isSelected = item in selected
                Box(
                    Modifier.aspectRatio(1f)
                        .background(MaterialTheme.colorScheme.surfaceVariant, MaterialTheme.shapes.small)
                        .border(
                            width = if (isSelected) 3.dp else 0.dp,
                            color = if (isSelected) MaterialTheme.colorScheme.primary else Color.Transparent,
                            shape = MaterialTheme.shapes.small,
                        )
                        .combinedClickable(
                            onClick = {
                                if (selected.isNotEmpty()) {
                                    if (isSelected) selected.remove(item) else selected.add(item)
                                } else {
                                    viewing = item
                                }
                            },
                            onLongClick = { if (isSelected) selected.remove(item) else selected.add(item) },
                        ),
                ) {
                    Thumb(vm.thumbUrl(item))
                    Text(
                        (if (item.isVideo) "▶ " else "") + item.name,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.align(Alignment.BottomStart).fillMaxWidth()
                            .background(Color.Black.copy(alpha = 0.55f)).padding(4.dp),
                    )
                }
            }
            item(span = { GridItemSpan(maxLineSpan) }) {
                Column(Modifier.padding(8.dp)) {
                    TextButton(onClick = { showRaw = !showRaw }) {
                        Text(if (showRaw) "Masquer les réponses brutes" else "Détail technique (réponses de la caméra)")
                    }
                    if (showRaw) {
                        SelectionContainer {
                            Text(vm.mediaRaw.ifBlank { "—" }, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }
    }

    viewing?.let { item ->
        MediaViewer(
            item = item,
            url = api.fileUrl(item),
            onClose = { viewing = null },
            onDownload = { download(listOf(item)) },
            onDelete = { confirmDelete = listOf(item) },
        )
    }

    confirmDelete?.let { items ->
        ConfirmDialog(
            title = "Supprimer ${items.size} fichier(s) ?",
            text = "Les fichiers seront effacés de la carte SD de la caméra. Cette action est définitive.",
            confirm = "Supprimer",
            onConfirm = {
                vm.deleteMedia(items)
                selected.removeAll(items)
                if (viewing in items) viewing = null
            },
            onDismiss = { confirmDelete = null },
        )
    }
}

@Composable
private fun Thumb(url: String?) {
    if (url == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("▶", style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }
    val bitmap by produceState<Bitmap?>(Thumbnails.cached(url), url) {
        if (value == null) value = Thumbnails.load(url)
    }
    val b = bitmap
    if (b != null) {
        Image(b.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
    } else {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
    }
}

@Composable
private fun MediaViewer(
    item: MediaItem,
    url: String,
    onClose: () -> Unit,
    onDownload: () -> Unit,
    onDelete: () -> Unit,
) {
    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Column(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding()) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                if (item.isVideo) {
                    VideoPlayer(url)
                } else {
                    val bitmap by produceState<Bitmap?>(null, url) { value = Thumbnails.loadFull(url) }
                    val b = bitmap
                    if (b != null) {
                        Image(b.asImageBitmap(), contentDescription = item.name, modifier = Modifier.fillMaxSize())
                    } else {
                        CircularProgressIndicator()
                    }
                }
            }
            Text(item.path, color = Color.White, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
            Row(
                Modifier.fillMaxWidth().padding(12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(onClick = onDownload) { Text("Télécharger") }
                OutlinedButton(onClick = onDelete) { Text("Supprimer") }
                TextButton(onClick = onClose) { Text("Fermer") }
            }
        }
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun VideoPlayer(url: String) {
    val context = LocalContext.current
    val exo = remember(url) {
        ExoPlayer.Builder(context).build().apply {
            setMediaItem(androidx.media3.common.MediaItem.fromUri(url))
            playWhenReady = true
            prepare()
        }
    }
    DisposableEffect(exo) { onDispose { exo.release() } }
    AndroidView(
        factory = { ctx -> PlayerView(ctx).apply { player = exo } },
        modifier = Modifier.fillMaxSize(),
    )
}
