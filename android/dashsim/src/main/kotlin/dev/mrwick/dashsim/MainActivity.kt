package dev.mrwick.dashsim

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.material3.Surface

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { MaterialTheme { Surface(Modifier.fillMaxSize()) { DashScreen() } } }
    }
}

private val PERMISSIONS: Array<String> = buildList {
    if (Build.VERSION.SDK_INT >= 31) {
        add(Manifest.permission.BLUETOOTH_ADVERTISE)
        add(Manifest.permission.BLUETOOTH_CONNECT)
    }
    if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
}.toTypedArray()

@Composable
private fun DashScreen() {
    val ui by DashSimState.ui.collectAsState()
    val context = androidx.compose.ui.platform.LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants ->
        // POST_NOTIFICATIONS is optional; the two Bluetooth permissions are required.
        val required = PERMISSIONS.filter { it != Manifest.permission.POST_NOTIFICATIONS }
        if (required.all { grants[it] == true }) DashService.start(context)
    }
    val server = DashSimState.server

    Column(Modifier.statusBarsPadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Dash sim — ${DashServer.BLE_NAME}", style = MaterialTheme.typography.titleMedium)
        Text(
            "running=${ui.running} advertising=${ui.advertising} clients=${ui.clients.size} " +
                "subscribed=${ui.subscribed} sent=${ui.sent}" +
                (if (ui.keyedOff) " KEY OFF" else "") + (if (ui.dropout) " DROPOUT" else "") +
                (if (ui.silence) " SILENCE" else ""),
        )
        ui.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!ui.running) Button(onClick = { launcher.launch(PERMISSIONS) }) { Text("Start") }
            else OutlinedButton(onClick = { DashService.stop(context) }) { Text("Stop") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(enabled = ui.running, onClick = { server?.keyOff() }) { Text("Key off 10 s") }
            FilterChip(selected = ui.dropout, enabled = ui.running, onClick = { server?.toggleDropout() }, label = { Text("BLE dropout") })
            FilterChip(selected = ui.silence, enabled = ui.running, onClick = { server?.toggleSilence() }, label = { Text("Silence") })
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (m in listOf(1, 5, 10, 30, 60)) {
                FilterChip(selected = ui.multiplier == m, enabled = ui.running, onClick = { server?.setMultiplier(m) }, label = { Text("${m}x") })
            }
        }

        Text("Received (${ui.received.size}, newest first)", style = MaterialTheme.typography.titleSmall)
        LazyColumn(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            items(ui.received) { r ->
                Column {
                    Text("${r.type}  ${r.decoded}", fontSize = 12.sp)
                    Text(r.hex, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                }
            }
        }
    }
}
