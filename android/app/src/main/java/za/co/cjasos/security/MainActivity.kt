package za.co.cjasos.security

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import za.co.cjasos.security.guard.GuardModeService

class MainActivity : ComponentActivity() {
    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val granted = results[Manifest.permission.RECORD_AUDIO] == true ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (granted) startGuardService()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                var armed by remember { mutableStateOf(false) }
                Surface(modifier = Modifier.fillMaxSize()) {
                    Column(modifier = Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        Text("CJASOS Security", style = MaterialTheme.typography.headlineMedium)
                        Text("Family • Home • Farm safety")
                        Card {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("Guard Mode", style = MaterialTheme.typography.titleLarge)
                                Text(if (armed) "Armed — microphone foreground service active" else "Disarmed")
                                Button(onClick = {
                                    if (!armed) requestGuardPermission() else {
                                        stopService(Intent(this@MainActivity, GuardModeService::class.java))
                                        armed = false
                                    }
                                }) { Text(if (armed) "Disarm Guard Mode" else "Arm Guard Mode") }
                                Text("Guard Mode only listens after you explicitly arm it. A persistent system notification remains visible while armed.")
                            }
                        }
                        Button(onClick = { /* SOS action is wired to incident API in the next integration step. */ }, modifier = Modifier.fillMaxWidth()) {
                            Text("SOS — emergency help")
                        }
                        Text("Emergency call shortcuts (South Africa): Police 10111 • Ambulance 10177 • Mobile emergency 112")
                    }
                }
            }
        }
    }

    private fun requestGuardPermission() {
        val permissions = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33) permissions += Manifest.permission.POST_NOTIFICATIONS
        permissionLauncher.launch(permissions.toTypedArray())
    }

    private fun startGuardService() {
        val intent = Intent(this, GuardModeService::class.java)
        ContextCompat.startForegroundService(this, intent)
    }
}
