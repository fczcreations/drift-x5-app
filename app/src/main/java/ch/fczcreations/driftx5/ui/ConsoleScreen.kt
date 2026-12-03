package ch.fczcreations.driftx5.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import ch.fczcreations.driftx5.AppViewModel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val quickCommands = listOf(
    "get_camera_status",
    "get_camera_setting",
    "list_folders=/tmp/SD0/DCIM",
    "list_files=/tmp/SD0/DCIM",
    "mediaInfo",
)

/**
 * Console : envoie n'importe quelle commande à la caméra et affiche la réponse brute.
 * Pratique pour tester une commande et pour comprendre un problème.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ConsoleScreen(vm: AppViewModel) {
    val context = LocalContext.current
    var command by rememberSaveable { mutableStateOf("") }
    val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.getDefault())

    fun send(c: String) {
        if (c.isNotBlank()) vm.exec(c.trim())
    }

    Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = command,
                onValueChange = { command = it },
                label = { Text("Commande (ex : led=1)") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { send(command) }),
                modifier = Modifier.weight(1f),
            )
            Button(onClick = { send(command) }) { Text("Envoyer") }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            quickCommands.forEach { c -> AssistChip(onClick = { send(c) }, label = { Text(c) }) }
        }
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Trouver la commande du laser", style = MaterialTheme.typography.titleSmall)
                Hint("Essaie ${ch.fczcreations.driftx5.api.X5.laserCandidates.size} noms possibles. Regarde la caméra : si le point rouge s'allume, c'est trouvé.")
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Button(onClick = vm::probeLaser, enabled = vm.laserProbe == null) { Text("Lancer la recherche") }
                    if (vm.laserKnown) TextButton(onClick = vm::forgetLaser) { Text("Oublier (${vm.laserKey})") }
                }
                vm.laserProbe?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Hint("Journal des commandes (${vm.log.size})", )
            TextButton(onClick = {
                val text = vm.log.joinToString("\n\n") {
                    "[${timeFmt.format(Date(it.at))}] ${it.command} → ${if (it.ok) "HTTP ${it.code}" else it.shortError}\n${it.body}"
                }
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("Journal Drift X5", text))
                vm.message = "Journal copié"
            }) { Text("Copier") }
            TextButton(onClick = { vm.log.clear() }) { Text("Vider") }
        }
        HorizontalDivider()
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            items(vm.log) { r ->
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(10.dp)) {
                        Text(
                            "${timeFmt.format(Date(r.at))} · ${r.command}",
                            style = MaterialTheme.typography.labelLarge,
                        )
                        Text(
                            if (r.ok) "HTTP ${r.code} · ${r.millis} ms" else r.shortError,
                            color = if (r.ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.labelMedium,
                        )
                        if (r.body.isNotBlank()) {
                            SelectionContainer {
                                Text(r.body.take(4000), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }
        }
    }
}
