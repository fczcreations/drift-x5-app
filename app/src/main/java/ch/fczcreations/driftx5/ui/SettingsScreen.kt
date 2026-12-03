package ch.fczcreations.driftx5.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import ch.fczcreations.driftx5.AppViewModel
import ch.fczcreations.driftx5.api.X5

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(vm: AppViewModel) {
    LaunchedEffect(Unit) { vm.readSettings() }
    val s = vm.settings
    var confirm by remember { mutableStateOf<Triple<String, String, String>?>(null) }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = vm::readSettings) { Text("Relire la caméra") }
            OutlinedButton(onClick = vm::syncClock) { Text("Mettre à l'heure") }
        }
        Hint("Chaque choix est envoyé immédiatement à la caméra. Une valeur surlignée = dernière valeur connue.")

        Section("Image") {
            ChoiceRow("Exposition", X5.exposures, s["exposure"]) { vm.setSetting("exposure", it) }
            ChoiceRow("Filtre", X5.filters, s["filter"]) { vm.setSetting("filter", it) }
            ChoiceRow("Champ de vision", X5.fovs, s["fov"]) { vm.setSetting("fov", it) }
            ChoiceRow("ISO", X5.isos, s["iso"]) { vm.setSetting("iso", it) }
            SwitchRow("Stabilisation (EIS)", s["eis"] == "1") { vm.setSetting("eis", if (it) "1" else "0") }
        }

        Section("Enregistrement vidéo") {
            val res = s["video_res"]
            ChoiceRow("Résolution", X5.resolutions, res) { vm.setSetting("video_res", it) }
            val rates = X5.videoFrameRates[res] ?: listOf(24, 25, 30, 50, 60, 100, 120, 240)
            ChoiceRow("Images par seconde", rates.map { "$it" to "$it" }, s["video_framerate"]) {
                vm.setSetting("video_framerate", it)
            }
            BitrateRow("Débit", s["video_bitrate"]) { vm.setSetting("video_bitrate", it) }
            SwitchRow("Enregistrement en boucle", s["cardv"] == "1") { vm.setSetting("cardv", if (it) "1" else "0") }
            if (s["cardv"] == "1") {
                ChoiceRow("Durée des segments", X5.loopIntervals, s["cardv_interval"]) { vm.setSetting("cardv_interval", it) }
            }
            SwitchRow("Timelapse vidéo", s["video_timelapse"] == "1") { vm.setSetting("video_timelapse", if (it) "1" else "0") }
            if (s["video_timelapse"] == "1") {
                ChoiceRow("Intervalle du timelapse", X5.timelapseIntervals, s["video_timelapse_interval"]) {
                    vm.setSetting("video_timelapse_interval", it)
                }
            }
        }

        Section("Aperçu / diffusion en direct", "Doc Drift pour la X5 : 1080p, 6 000 000, 30 i/s recommandés.") {
            ChoiceRow("Résolution du flux", X5.resolutions, s["stream_res"]) { vm.setSetting("stream_res", it) }
            ChoiceRow("Images par seconde", listOf("30" to "30", "60" to "60"), s["stream_framerate"]) {
                vm.setSetting("stream_framerate", it)
            }
            BitrateRow("Débit du flux", s["stream_bitrate"]) { vm.setSetting("stream_bitrate", it) }
        }

        Section("Son") {
            MicSlider(s["mic_sensitivity"]?.toIntOrNull() ?: 2) { vm.setSetting("mic_sensitivity", it.toString()) }
            val speakerKey = vm.speakerKey ?: "speaker_volume"
            ChoiceRow(
                "Volume du haut-parleur (bips, annonces)",
                X5.speakerVolumes,
                s[speakerKey],
            ) { vm.setSpeakerVolume(it.toInt()) }
            SwitchRow("Commande vocale (« Drift, … »)", s["voice"] != "0") { vm.setSetting("voice", if (it) "1" else "0") }
        }

        Section("Divers") {
            SwitchRow("Voyant LED", s["led"] != "0") { vm.setSetting("led", if (it) "1" else "0") }
            SwitchRow("Date et heure incrustées", s["stamp"] == "1") { vm.setSetting("stamp", if (it) "1" else "0") }
            SwitchRow("Générer des miniatures", s["thm"] == "1") { vm.setSetting("thm", if (it) "1" else "0") }
            ChoiceRow("Langue de la caméra", listOf("0" to "Anglais", "1" to "Chinois"), s["language"]) {
                vm.setSetting("language", it)
            }
        }

        AllCameraSettings(vm)

        Section("Caméra") {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    confirm = Triple("Réinitialiser les réglages ?", "La caméra reviendra à ses réglages d'usine.", "reset_setting")
                }) { Text("Réinitialiser") }
                OutlinedButton(onClick = {
                    confirm = Triple("Redémarrer la caméra ?", "La connexion sera coupée le temps du redémarrage.", "reboot")
                }) { Text("Redémarrer") }
                Button(
                    onClick = { confirm = Triple("Éteindre la caméra ?", "Il faudra la rallumer à la main.", "power_off") },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                ) { Text("Éteindre") }
            }
        }
    }

    confirm?.let { (title, text, command) ->
        ConfirmDialog(title, text, "Confirmer", onConfirm = { vm.exec(command, success = "Commande envoyée") }, onDismiss = { confirm = null })
    }
}

@Composable
private fun BitrateRow(label: String, current: String?, onSelect: (String) -> Unit) {
    val options = X5.bitratePresets.map { "$it" to String.format(java.util.Locale.US, "%,d", it).replace(',', ' ') }
    ChoiceRow(label, options, current, onSelect)
}

@Composable
private fun MicSlider(initial: Int, onSet: (Int) -> Unit) {
    // La doc annonce 0 à 4, mais la X5 renvoie jusqu'à 5 : on s'adapte.
    val max = maxOf(5, initial)
    var value by remember(initial) { mutableFloatStateOf(initial.toFloat()) }
    Column {
        Text("Sensibilité du micro : ${value.toInt()} / $max", style = MaterialTheme.typography.labelLarge)
        Slider(
            value = value,
            onValueChange = { value = it },
            onValueChangeFinished = { onSet(value.toInt()) },
            valueRange = 0f..max.toFloat(),
            steps = max - 1,
        )
    }
}

/**
 * Tous les réglages renvoyés par la caméra, modifiables un par un.
 * Sert pour ceux que Drift ne documente pas (laser, volume du haut-parleur…).
 */
@Composable
private fun AllCameraSettings(vm: AppViewModel) {
    var editing by remember { mutableStateOf<Pair<String, String>?>(null) }
    var laserKey by remember { mutableStateOf(vm.pref("laser_key")) }
    var speakerKey by remember { mutableStateOf(vm.pref("speaker_key")) }

    Section(
        "Tous les réglages de la caméra",
        "Valeurs brutes lues avec get_camera_setting. Touche une ligne pour la modifier.",
    ) {
        if (vm.cameraSettings.isEmpty()) {
            Hint(if (vm.cameraSettingsRaw.isBlank()) "Rien de lu pour l'instant." else vm.cameraSettingsRaw.take(500))
        }
        vm.cameraSettings.toSortedMap().forEach { (k, v) ->
            Row(
                Modifier.fillMaxWidth().clickable { editing = k to v }.padding(vertical = 6.dp),
            ) {
                Text(k, Modifier.weight(1f), fontFamily = FontFamily.Monospace)
                Text(v, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.primary)
            }
        }
        Text("Noms de commande (si la détection automatique se trompe)", style = MaterialTheme.typography.labelLarge)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = laserKey,
                onValueChange = {
                    laserKey = it.trim()
                    vm.savePref("laser_key", laserKey)
                },
                label = { Text("Laser : ${vm.laserKey ?: "laser"}") },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            OutlinedTextField(
                value = speakerKey,
                onValueChange = {
                    speakerKey = it.trim()
                    vm.savePref("speaker_key", speakerKey)
                },
                label = { Text("Haut-parleur : ${vm.speakerKey ?: "speaker_volume"}") },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
        }
    }

    editing?.let { (key, current) ->
        var value by remember(key) { mutableStateOf(current) }
        AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text(key) },
            text = {
                OutlinedTextField(value = value, onValueChange = { value = it.trim() }, singleLine = true)
            },
            confirmButton = {
                TextButton(onClick = {
                    vm.setSetting(key, value)
                    vm.cameraSettings[key] = value
                    editing = null
                }) { Text("Envoyer") }
            },
            dismissButton = { TextButton(onClick = { editing = null }) { Text("Annuler") } },
        )
    }
}
