package ch.fczcreations.driftx5.ui

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import ch.fczcreations.driftx5.AppViewModel
import ch.fczcreations.driftx5.api.Discovery
import ch.fczcreations.driftx5.util.Qr

@Composable
fun ConnectScreen(vm: AppViewModel) {
    var manualIp by rememberSaveable { mutableStateOf(vm.lastIp ?: Discovery.AP_DEFAULT_IP) }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Section(
            "Trouver la caméra",
            "Allume le Wi-Fi de la X5, puis connecte le téléphone à son réseau (ou au même réseau qu'elle).",
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Button(onClick = vm::search, enabled = !vm.searching) { Text("Rechercher") }
                if (vm.searching) {
                    Spacer(Modifier.width(16.dp))
                    CircularProgressIndicator(Modifier.size(24.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Recherche…")
                }
            }
            vm.found.forEach { cam ->
                ListItem(
                    modifier = Modifier.clickable { vm.connect(cam.ip) },
                    headlineContent = { Text("${cam.model} · ${cam.ip}") },
                    supportingContent = {
                        Text(buildString {
                            append(cam.via)
                            if (cam.serial.isNotBlank()) append(" · n° ${cam.serial}")
                            if (cam.rtmpLive) append(" · en direct RTMP")
                        })
                    },
                    trailingContent = { TextButton(onClick = { vm.connect(cam.ip) }) { Text("Connecter") } },
                )
            }
            val phoneIp = vm.wifi.phoneIp()
            val gateway = vm.wifi.gateway()
            if (phoneIp != null || gateway != null) {
                Hint("Wi-Fi du téléphone : ${phoneIp ?: "?"} · passerelle : ${gateway ?: "?"}")
            }
        }

        Section("Adresse manuelle") {
            OutlinedTextField(
                value = manualIp,
                onValueChange = { manualIp = it },
                label = { Text("Adresse IP de la caméra") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                modifier = Modifier.fillMaxWidth(),
            )
            Button(onClick = { vm.connect(manualIp) }, enabled = manualIp.isNotBlank()) { Text("Se connecter") }
            Hint(
                "Sur le Wi-Fi de la caméra, l'adresse habituelle est ${Discovery.AP_DEFAULT_IP}. " +
                    "Sur ton propre réseau, le dernier chiffre de l'adresse s'affiche à l'arrière de la caméra."
            )
        }

        Section(
            "Mode 1 · Wi-Fi de la caméra",
            "Le plus simple, sans box ni Internet.",
        ) {
            Text("1. Active le Wi-Fi sur la X5.\n2. Dans les réglages Wi-Fi du téléphone, choisis « X5-xxxxx-5G » (mot de passe par défaut : 1234567890).\n3. Reviens ici et appuie sur Rechercher.")
            Hint("L'app force son trafic sur ce Wi-Fi même s'il n'a pas Internet.")
        }

        StationModeSection(vm)

        Section("Confidentialité") {
            Text("Cette app ne parle qu'à ta caméra, sur ton réseau local. Aucun compte, aucun serveur, aucune statistique. Les fichiers téléchargés vont uniquement dans la galerie du téléphone.")
        }
    }
}

@Composable
private fun StationModeSection(vm: AppViewModel) {
    val context = LocalContext.current
    var ssid by rememberSaveable { mutableStateOf(vm.pref("ssid")) }
    var password by rememberSaveable { mutableStateOf("") }
    var staticIp by rememberSaveable { mutableStateOf(vm.pref("static_ip")) }
    var staticRouter by rememberSaveable { mutableStateOf(vm.pref("static_router")) }
    var showQr by remember { mutableStateOf(false) }

    val confText = buildString {
        appendLine("router_ssid=$ssid")
        appendLine("router_password=$password")
        if (staticIp.isNotBlank()) {
            appendLine("static_ip=$staticIp")
            appendLine("static_router=${staticRouter.ifBlank { staticIp.substringBeforeLast('.') + ".1" }}")
            appendLine("static_netmask=255.255.255.0")
        }
        appendLine("stream_type=rtsp")
        appendLine("stream_resolution=1080P")
        appendLine("stream_bitrate=6000000")
        appendLine("stream_framerate=30")
    }

    val saveConf = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.openOutputStream(uri)?.use { it.write(confText.toByteArray()) }
            }.onSuccess { vm.message = "fmcam.conf enregistré : copie-le à la racine de la carte SD" }
                .onFailure { vm.message = "Échec de l'enregistrement : ${it.message}" }
        }
    }

    Section(
        "Mode 2 · La caméra rejoint ton Wi-Fi",
        "La caméra se connecte à ta box ou au partage de connexion du téléphone. Vidéo en RTSP, détection automatique.",
    ) {
        OutlinedTextField(
            value = ssid,
            onValueChange = { ssid = it },
            label = { Text("Nom du Wi-Fi (SSID)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = password,
            onValueChange = { password = it },
            label = { Text("Mot de passe (8 à 64 caractères, vide si ouvert)") },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            modifier = Modifier.fillMaxWidth(),
        )
        Text("Optionnel : adresse fixe", style = MaterialTheme.typography.labelLarge)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = staticIp,
                onValueChange = { staticIp = it },
                label = { Text("IP fixe") },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            OutlinedTextField(
                value = staticRouter,
                onValueChange = { staticRouter = it },
                label = { Text("Routeur") },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
        }

        val ssidOk = ssid.isNotBlank() && ssid.none { it == '|' }
        val pwdOk = password.isEmpty() || password.length in 8..64
        if (!pwdOk) Text("Le mot de passe doit faire 8 à 64 caractères.", color = MaterialTheme.colorScheme.error)

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(enabled = ssidOk && pwdOk, onClick = {
                vm.savePref("ssid", ssid)
                vm.savePref("static_ip", staticIp)
                vm.savePref("static_router", staticRouter)
                showQr = !showQr
            }) { Text(if (showQr) "Masquer le QR" else "QR code") }
            OutlinedButton(enabled = ssidOk && pwdOk, onClick = {
                vm.savePref("ssid", ssid)
                saveConf.launch("fmcam.conf")
            }) { Text("Fichier fmcam.conf") }
        }

        if (showQr && ssidOk && pwdOk) {
            val bitmap = remember(ssid, password) { Qr.bitmap("17|$ssid|$password|rtsp") }
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                Image(
                    bitmap = bitmap.asImageBitmap(),
                    contentDescription = "QR code de configuration Wi-Fi",
                    modifier = Modifier.size(260.dp).background(Color.White),
                )
                Hint("Caméra en veille : présente-lui ce QR code. Elle rejoindra « $ssid ».")
            }
        }

        Hint("Alternative : enregistre fmcam.conf et copie-le à la racine de la carte SD. Supprime-le (ou appuie sur le bouton Wi-Fi) pour revenir au mode normal.")

        TextButton(onClick = {
            val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, confText)
            context.startActivity(Intent.createChooser(send, "fmcam.conf"))
        }) { Text("Partager le contenu de fmcam.conf") }
        Text(confText.trim(), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
    }
}
