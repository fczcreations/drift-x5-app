package ch.fczcreations.driftx5.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import ch.fczcreations.driftx5.AppViewModel
import ch.fczcreations.driftx5.api.X5

@Composable
fun BroadcastScreen(vm: AppViewModel) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        RtmpSection(vm)
        AudioSection(vm)
    }
}

@Composable
private fun RtmpSection(vm: AppViewModel) {
    var url by rememberSaveable { mutableStateOf(vm.pref("rtmp_url")) }
    var res by rememberSaveable { mutableStateOf(vm.pref("rtmp_res", "3")) }
    var bitrate by rememberSaveable { mutableStateOf(vm.pref("rtmp_bitrate", "6000000")) }

    Section(
        "Diffusion en direct (RTMP)",
        "La caméra envoie elle-même la vidéo vers ton serveur (YouTube, Twitch, serveur perso…). " +
            "Elle doit être sur un réseau qui a accès à ce serveur (mode « réseau local »).",
    ) {
        OutlinedTextField(
            value = url,
            onValueChange = { url = it },
            label = { Text("Adresse RTMP (rtmp://serveur/app/clé)") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            modifier = Modifier.fillMaxWidth(),
        )
        ChoiceRow("Résolution", X5.resolutions, res) {
            res = it
            vm.savePref("rtmp_res", it)
        }
        ChoiceRow(
            "Débit",
            X5.bitratePresets.map { "$it" to String.format(java.util.Locale.US, "%,d", it).replace(',', ' ') },
            bitrate,
        ) {
            bitrate = it
            vm.savePref("rtmp_bitrate", it)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { vm.startRtmp(url, res, bitrate) }, enabled = url.isNotBlank()) { Text("Démarrer") }
            Button(
                onClick = vm::stopRtmp,
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
            ) { Text("Arrêter") }
        }
        Text(
            if (vm.rtmpLive) "● Diffusion en cours" else "Pas de diffusion lancée depuis l'app",
            color = if (vm.rtmpLive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Hint("La clé de diffusion reste uniquement sur ce téléphone et dans la caméra.")
    }
}

@Composable
private fun AudioSection(vm: AppViewModel) {
    var sdFile by rememberSaveable { mutableStateOf(vm.pref("audio_sd", "audio_16K.aac")) }
    var remoteUrl by rememberSaveable { mutableStateOf(vm.pref("audio_url")) }
    var remoteSize by rememberSaveable { mutableStateOf("") }
    var rtspUrl by rememberSaveable { mutableStateOf(vm.pref("audio_rtsp")) }

    Section(
        "Haut-parleur de la caméra",
        "Fait jouer un son par la X5. Format obligatoire : AAC stéréo, 16 kHz.",
    ) {
        Text("Fichier sur la carte SD", style = MaterialTheme.typography.labelLarge)
        OutlinedTextField(
            value = sdFile,
            onValueChange = { sdFile = it },
            label = { Text("Nom du fichier à la racine de la carte") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { vm.playSdAudio(sdFile) }, enabled = sdFile.isNotBlank()) { Text("Lire") }
            OutlinedButton(onClick = vm::stopSdAudio) { Text("Stop") }
        }

        Text("Fichier sur un serveur (http/https)", style = MaterialTheme.typography.labelLarge)
        OutlinedTextField(
            value = remoteUrl,
            onValueChange = { remoteUrl = it },
            label = { Text("Adresse du fichier .aac") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = remoteSize,
            onValueChange = { remoteSize = it.filter(Char::isDigit) },
            label = { Text("Taille en octets (vide = détection auto)") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.fillMaxWidth(),
        )
        Button(onClick = { vm.playRemoteAudio(remoteUrl, remoteSize) }, enabled = remoteUrl.isNotBlank()) { Text("Lire") }

        Text("Flux RTSP audio", style = MaterialTheme.typography.labelLarge)
        OutlinedTextField(
            value = rtspUrl,
            onValueChange = { rtspUrl = it },
            label = { Text("rtsp://…/audio.aac") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            modifier = Modifier.fillMaxWidth(),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { vm.startRtspAudio(rtspUrl) }, enabled = rtspUrl.isNotBlank()) { Text("Lire") }
            OutlinedButton(onClick = vm::stopRtspAudio) { Text("Stop") }
        }
    }
}
