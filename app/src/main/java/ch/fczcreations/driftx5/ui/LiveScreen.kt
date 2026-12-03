package ch.fczcreations.driftx5.ui

import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import ch.fczcreations.driftx5.AppViewModel
import ch.fczcreations.driftx5.StreamMode
import ch.fczcreations.driftx5.api.DriftApi
import ch.fczcreations.driftx5.util.H264TcpPlayer
import kotlinx.coroutines.delay

@Composable
fun LiveScreen(vm: AppViewModel, api: DriftApi) {
    val view = LocalView.current
    DisposableEffect(Unit) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }
    var reload by remember { mutableIntStateOf(0) }
    var showNamed by rememberSaveable { mutableStateOf(false) }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).background(Color.Black)) {
            key(api.host, vm.streamMode, reload, vm.liveEpoch) {
                when (vm.streamMode) {
                    StreamMode.RTSP_TCP -> RtspPlayer(api.rtspUrl, forceTcp = true) { reload++ }
                    StreamMode.DIRECT -> RawH264Player(api.host, prepare = { vm.startViewfinderBlocking(api.host) }) { reload++ }
                }
            }
            if (vm.recording) {
                Row(
                    Modifier.align(Alignment.TopStart).padding(10.dp)
                        .background(Color.Black.copy(alpha = 0.55f), MaterialTheme.shapes.small)
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.size(10.dp).background(Color.Red, CircleShape))
                    Spacer(Modifier.size(6.dp))
                    val t = vm.status?.recTime
                    Text(
                        if (t != null && t > 0) "REC ${formatSeconds(t)}" else "REC",
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        }

        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            StatusLine(vm)

            ChoiceRow(
                "Source de l'aperçu",
                StreamMode.entries.map { it.name to it.label },
                vm.streamMode.name,
            ) { vm.changeStreamMode(StreamMode.valueOf(it)) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Hint("L'aperçu se relance tout seul s'il se fige.")
                TextButton(onClick = { reload++ }) { Text("Relancer") }
            }

            ChoiceRow(
                "Mode",
                listOf("video" to "Vidéo", "photo" to "Photo"),
                if (vm.photoMode) "photo" else "video",
            ) { vm.changePhotoMode(it == "photo") }

            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(
                    onClick = vm::toggleRecord,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (vm.recording) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                    ),
                    modifier = Modifier.weight(1f).height(56.dp),
                ) { Text(if (vm.recording) "■  Arrêter" else "●  Enregistrer") }
                FilledTonalButton(
                    onClick = vm::takePhoto,
                    modifier = Modifier.weight(1f).height(56.dp),
                ) { Text("Photo") }
            }

            if (vm.laserKnown) {
                SwitchRow("Laser de visée (point rouge)", vm.laserOn) { vm.setLaser(it) }
            }

            ZoomControl(vm)

            TextButton(onClick = { showNamed = !showNamed }) {
                Text(if (showNamed) "Masquer l'enregistrement nommé" else "Enregistrement avec nom de fichier…")
            }
            if (showNamed) NamedRecording(vm)
            Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
private fun StatusLine(vm: AppViewModel) {
    val s = vm.status
    if (s == null) {
        Hint(if (vm.online) "Lecture de l'état…" else "En attente de la caméra…")
        return
    }
    val parts = buildList {
        s.battery?.let { add("Batterie $it %") }
        s.sd?.let { add("Carte SD : $it") }
        s.modeLabel?.let { add(it) }
        s.version?.let { add("v$it") }
    }
    if (parts.isNotEmpty()) {
        Text(parts.joinToString("  ·  "), style = MaterialTheme.typography.bodyMedium)
    } else if (s.raw.isNotBlank()) {
        Text(s.raw.take(300), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun ZoomControl(vm: AppViewModel) {
    var value by remember { mutableFloatStateOf(vm.zoom.toFloat()) }
    Column {
        Text("Zoom numérique : ${value.toInt()}", style = MaterialTheme.typography.labelLarge)
        Slider(
            value = value,
            onValueChange = { value = it },
            onValueChangeFinished = { vm.changeZoom(value.toInt()) },
            valueRange = 0f..10f,
            steps = 9,
        )
    }
}

@Composable
private fun NamedRecording(vm: AppViewModel) {
    var name by rememberSaveable { mutableStateOf(vm.pref("rec_name", "T001")) }
    var id by rememberSaveable { mutableStateOf(vm.pref("rec_id", "L0000001")) }
    val valid = name.isNotBlank() && id.isNotBlank() && (name + id).all { it.isLetterOrDigit() && it.code < 128 }
    Section("Enregistrement nommé", "Le fichier sera nommé NOM_ID (lettres et chiffres uniquement).") {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(name, { name = it }, label = { Text("Nom") }, singleLine = true, modifier = Modifier.weight(1f))
            OutlinedTextField(id, { id = it }, label = { Text("ID") }, singleLine = true, modifier = Modifier.weight(1f))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(enabled = valid && !vm.recording, onClick = {
                vm.savePref("rec_name", name)
                vm.savePref("rec_id", id)
                vm.recordNamed(name, id)
            }) { Text("Démarrer") }
            OutlinedButton(onClick = { vm.exec("mediaInfo") }) { Text("Infos dernier fichier") }
        }
        Hint("La réponse de « Infos dernier fichier » s'affiche dans l'onglet Console.")
    }
}

private fun formatSeconds(total: Int): String {
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
}

@OptIn(UnstableApi::class)
@Composable
private fun RtspPlayer(url: String, forceTcp: Boolean, onDead: () -> Unit) {
    val context = LocalContext.current
    var error by remember { mutableStateOf<String?>(null) }
    var buffering by remember { mutableStateOf(true) }
    var ended by remember { mutableStateOf(false) }

    // Relance automatique : erreur, fin de flux, ou chargement bloqué trop longtemps.
    LaunchedEffect(error, ended) {
        if (error != null || ended) {
            delay(2000)
            onDead()
        }
    }
    LaunchedEffect(buffering) {
        if (buffering) {
            delay(8000)
            onDead()
        }
    }
    val exo = remember {
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(300, 2000, 200, 200)
            .build()
        ExoPlayer.Builder(context).setLoadControl(loadControl).build().apply {
            val source = RtspMediaSource.Factory()
                .setForceUseRtpTcp(forceTcp)
                .setTimeoutMs(8000)
                .createMediaSource(MediaItem.fromUri(url))
            setMediaSource(source)
            volume = 1f
            playWhenReady = true
            prepare()
        }
    }
    DisposableEffect(exo) {
        val listener = object : Player.Listener {
            override fun onPlayerError(e: PlaybackException) {
                error = "${e.errorCodeName}${e.cause?.message?.let { " · $it" } ?: ""}"
            }

            override fun onPlaybackStateChanged(state: Int) {
                buffering = state == Player.STATE_BUFFERING || state == Player.STATE_IDLE
                ended = state == Player.STATE_ENDED
                if (state == Player.STATE_READY) error = null
            }
        }
        exo.addListener(listener)
        onDispose {
            exo.removeListener(listener)
            exo.release()
        }
    }
    Box(Modifier.fillMaxSize()) {
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    useController = false
                    resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                    player = exo
                }
            },
            modifier = Modifier.fillMaxSize(),
        )
        PlayerOverlay(error ?: if (buffering) "Connexion au flux…" else null)
    }
}

@Composable
private fun RawH264Player(host: String, prepare: () -> Unit, onDead: () -> Unit) {
    var state by remember { mutableStateOf<String?>("Connexion…") }
    var dead by remember { mutableStateOf(false) }
    val player = remember {
        H264TcpPlayer(host, prepare = prepare) { s ->
            state = s
            if (s != null && (s.startsWith("Flux") || s.contains("interrompu"))) dead = true
        }
    }
    // Relance automatique si le flux s'arrête (ex. début ou fin d'enregistrement).
    LaunchedEffect(dead) {
        if (dead) {
            delay(2000)
            onDead()
        }
    }
    DisposableEffect(player) { onDispose { player.stop() } }
    Box(Modifier.fillMaxSize()) {
        AndroidView(
            factory = { ctx ->
                SurfaceView(ctx).apply {
                    holder.addCallback(object : SurfaceHolder.Callback {
                        override fun surfaceCreated(holder: SurfaceHolder) = player.start(holder.surface)
                        override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit
                        override fun surfaceDestroyed(holder: SurfaceHolder) = player.stop()
                    })
                }
            },
            modifier = Modifier.fillMaxSize(),
        )
        PlayerOverlay(state)
    }
}

@Composable
private fun PlayerOverlay(text: String?) {
    if (text == null) return
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(
            text,
            color = Color.White,
            modifier = Modifier.background(Color.Black.copy(alpha = 0.6f), MaterialTheme.shapes.small).padding(10.dp),
        )
    }
}
