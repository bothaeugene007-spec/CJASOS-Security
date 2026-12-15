package za.co.cjasos.security

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.net.Uri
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
    private var onArmed: (() -> Unit)? = null
    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* The app remains usable if alerts are declined. */ }
    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val audioGranted = results[Manifest.permission.RECORD_AUDIO] == true ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val notificationsGranted = Build.VERSION.SDK_INT < 33 ||
            results[Manifest.permission.POST_NOTIFICATIONS] == true ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        if (audioGranted && notificationsGranted) {
            startGuardService()
            onArmed?.invoke()
        }
        onArmed = null
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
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
                                    if (!armed) requestGuardPermission { armed = true } else {
                                        stopService(Intent(this@MainActivity, GuardModeService::class.java))
                                        armed = false
                                    }
                                }) { Text(if (armed) "Disarm Guard Mode" else "Arm Guard Mode") }
                                Text("Guard Mode only listens after you explicitly arm it. A persistent system notification remains visible while armed.")
                            }
                        }
                        Button(
                            enabled = armed,
                            onClick = { startService(Intent(this@MainActivity, GuardModeService::class.java).setAction(GuardModeService.ACTION_SOS)) },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("Save SOS pre-trigger audio snapshot") }
                        Text("This prototype currently saves the local audio snapshot only; it does not yet notify contacts or emergency services.")
                        Text("South Africa emergency contacts", style = MaterialTheme.typography.titleMedium)
                        OutlinedButton(onClick = { openDialer("10111") }, modifier = Modifier.fillMaxWidth()) { Text("Call police — 10111") }
                        OutlinedButton(onClick = { openDialer("10177") }, modifier = Modifier.fillMaxWidth()) { Text("Call ambulance — 10177") }
                        OutlinedButton(onClick = { openDialer("112") }, modifier = Modifier.fillMaxWidth()) { Text("Mobile emergency — 112") }
                    }
                }
            }
        }
    }

    private fun requestGuardPermission(onSuccess: () -> Unit) {
        val permissions = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33) permissions += Manifest.permission.POST_NOTIFICATIONS
        val audioGranted = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val notificationsGranted = Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        if (audioGranted && notificationsGranted) {
            startGuardService()
            onSuccess()
        } else {
            onArmed = onSuccess
            permissionLauncher.launch(permissions.toTypedArray())
        }
    }

    private fun openDialer(number: String) {
        startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:$number")))
    }

    private fun startGuardService() {
        ContextCompat.startForegroundService(this, Intent(this, GuardModeService::class.java))
    }
}
