package ch.fczcreations.driftx5

import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.viewmodel.compose.viewModel
import ch.fczcreations.driftx5.ui.BroadcastScreen
import ch.fczcreations.driftx5.ui.ConnectScreen
import ch.fczcreations.driftx5.ui.ConsoleScreen
import ch.fczcreations.driftx5.ui.GalleryScreen
import ch.fczcreations.driftx5.ui.LiveScreen
import ch.fczcreations.driftx5.ui.SettingsScreen
import kotlinx.coroutines.flow.filterNotNull

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            DriftTheme {
                DriftApp()
            }
        }
    }
}

@Composable
fun DriftTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val context = LocalContext.current
    val scheme = when {
        Build.VERSION.SDK_INT >= 31 && dark -> dynamicDarkColorScheme(context)
        Build.VERSION.SDK_INT >= 31 -> dynamicLightColorScheme(context)
        dark -> darkColorScheme()
        else -> lightColorScheme()
    }
    MaterialTheme(colorScheme = scheme, content = content)
}

private fun Tab.icon(): ImageVector = when (this) {
    Tab.LIVE -> Icons.Filled.PlayArrow
    Tab.SETTINGS -> Icons.Filled.Settings
    Tab.GALLERY -> Icons.AutoMirrored.Filled.List
    Tab.BROADCAST -> Icons.Filled.Share
    Tab.CONSOLE -> Icons.Filled.Build
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DriftApp(vm: AppViewModel = viewModel()) {
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(Unit) {
        snapshotFlow { vm.message }.filterNotNull().collect { msg ->
            vm.message = null
            snackbar.showSnackbar(msg)
        }
    }
    val api = vm.api

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Drift X5")
                        if (api != null) {
                            val state = if (vm.online) "connectée" else "injoignable…"
                            Text(
                                "${api.host} · $state",
                                style = MaterialTheme.typography.labelMedium,
                                color = if (vm.online) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                },
                actions = {
                    if (api != null) {
                        IconButton(onClick = vm::disconnect) {
                            Icon(Icons.AutoMirrored.Filled.ExitToApp, contentDescription = "Changer de caméra")
                        }
                    }
                },
            )
        },
        bottomBar = {
            if (api != null) {
                NavigationBar {
                    Tab.entries.forEach { t ->
                        NavigationBarItem(
                            selected = vm.tab == t,
                            onClick = { vm.tab = t },
                            icon = { Icon(t.icon(), contentDescription = null) },
                            label = { Text(t.label) },
                        )
                    }
                }
            }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            if (api == null) {
                ConnectScreen(vm)
            } else {
                when (vm.tab) {
                    Tab.LIVE -> LiveScreen(vm, api)
                    Tab.SETTINGS -> SettingsScreen(vm)
                    Tab.GALLERY -> GalleryScreen(vm, api)
                    Tab.BROADCAST -> BroadcastScreen(vm)
                    Tab.CONSOLE -> ConsoleScreen(vm)
                }
            }
        }
    }
}
