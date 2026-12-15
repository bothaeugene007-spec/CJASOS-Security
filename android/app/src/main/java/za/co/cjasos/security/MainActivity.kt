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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.google.firebase.messaging.FirebaseMessaging
import kotlinx.coroutines.launch
import za.co.cjasos.security.auth.AuthSession
import za.co.cjasos.security.guard.GuardModeService
import za.co.cjasos.security.notifications.DeviceTokenRegistrar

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
                val auth = remember { AuthSession(applicationContext) }
                val scope = rememberCoroutineScope()
                var apiUrl by remember { mutableStateOf(auth.apiBaseUrl()) }
                var email by remember { mutableStateOf("") }
                var password by remember { mutableStateOf("") }
                var displayName by remember { mutableStateOf("") }
                var registering by remember { mutableStateOf(false) }
                var signedIn by remember { mutableStateOf(auth.hasSession()) }
                var authBusy by remember { mutableStateOf(false) }
                var authMessage by remember { mutableStateOf("") }
                var workspaceName by remember { mutableStateOf("My Family") }
                var workspaceId by remember { mutableStateOf(auth.workspaceId()) }
                var inviteEmail by remember { mutableStateOf("") }
                var inviteToken by remember { mutableStateOf("") }
                var generatedInviteToken by remember { mutableStateOf("") }
                var shareLocation by remember { mutableStateOf(false) }
                var sosAlerts by remember { mutableStateOf(true) }
                var armed by remember { mutableStateOf(false) }

                LaunchedEffect(signedIn) {
                    if (signedIn) {
                        FirebaseMessaging.getInstance().token
                            .addOnSuccessListener { token ->
                                scope.launch {
                                    val registered = runCatching { auth.registerDeviceToken(token) }.getOrDefault(false)
                                    authMessage = if (registered) "Device registered for push alerts." else
                                        "Signed in. Push registration will retry when the API is available."
                                }
                            }
                            .addOnFailureListener {
                                authMessage = "Signed in. Firebase could not provide a device token yet."
                            }
                    }
                }

                Surface(modifier = Modifier.fillMaxSize()) {
                    Column(
                        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        Text("CJASOS Security", style = MaterialTheme.typography.headlineMedium)
                        Text("Family • Home • Farm safety")

                        Card {
                            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text("Account & alerts", style = MaterialTheme.typography.titleLarge)
                                if (signedIn) {
                                    Text("Signed in on this device. Your session is encrypted using Android Keystore.")
                                    OutlinedButton(
                                        enabled = !authBusy,
                                        onClick = {
                                            authBusy = true
                                            scope.launch {
                                                if (workspaceId != null) runCatching { auth.setGuardMode(false) }
                                                runCatching { auth.logout(apiUrl) }
                                                signedIn = false
                                                stopService(Intent(this@MainActivity, GuardModeService::class.java))
                                                armed = false
                                                workspaceId = null
                                                authBusy = false
                                                authMessage = "Signed out."
                                            }
                                        }
                                    ) { Text("Sign out") }
                                } else {
                                    OutlinedTextField(
                                        value = apiUrl,
                                        onValueChange = { apiUrl = it },
                                        label = { Text("Secure API address (HTTPS)") },
                                        placeholder = { Text("https://your-api.example.com") },
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    OutlinedTextField(
                                        value = email,
                                        onValueChange = { email = it },
                                        label = { Text("Email address") },
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    if (registering) {
                                        OutlinedTextField(
                                            value = displayName,
                                            onValueChange = { displayName = it },
                                            label = { Text("Your name") },
                                            singleLine = true,
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                    }
                                    OutlinedTextField(
                                        value = password,
                                        onValueChange = { password = it },
                                        label = { Text("Password (12+ characters)") },
                                        visualTransformation = PasswordVisualTransformation(),
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Button(
                                            enabled = !authBusy && apiUrl.startsWith("https://") && email.contains("@") &&
                                                password.isNotBlank() && (!registering || (password.length >= 12 && displayName.isNotBlank())),
                                            onClick = {
                                                authBusy = true
                                                authMessage = ""
                                                scope.launch {
                                                    runCatching {
                                                        val normalizedUrl = apiUrl.trim().trimEnd('/')
                                                        auth.saveApiBaseUrl(normalizedUrl)
                                                        if (registering) auth.register(normalizedUrl, email, password, displayName)
                                                        else auth.login(normalizedUrl, email, password)
                                                    }.onSuccess {
                                                        signedIn = true
                                                        workspaceId = auth.workspaceId()
                                                        authMessage = "Signed in. Registering this device for push alerts…"
                                                    }.onFailure {
                                                        authMessage = it.message ?: "Could not sign in. Check the API address and connection."
                                                    }
                                                    authBusy = false
                                                }
                                            }
                                        ) { Text(if (authBusy) "Please wait…" else if (registering) "Create account" else "Sign in") }
                                        TextButton(onClick = { registering = !registering; authMessage = "" }) {
                                            Text(if (registering) "I have an account" else "Create account")
                                        }
                                    }
                                }
                                if (signedIn && workspaceId == null) {
                                    OutlinedTextField(
                                        value = workspaceName,
                                        onValueChange = { workspaceName = it },
                                        label = { Text("Family workspace name") },
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    Button(
                                        enabled = !authBusy && workspaceName.isNotBlank(),
                                        onClick = {
                                            authBusy = true
                                            scope.launch {
                                                runCatching { auth.createFamilyWorkspace(workspaceName) }
                                                    .onSuccess {
                                                        workspaceId = it
                                                        authMessage = "Family workspace created and connected."
                                                    }
                                                    .onFailure {
                                                        authMessage = it.message ?: "Could not create workspace."
                                                    }
                                                authBusy = false
                                            }
                                        }
                                    ) { Text(if (authBusy) "Please wait…" else "Create family workspace") }
                                    HorizontalDivider()
                                    Text("Already invited to a family?")
                                    OutlinedTextField(
                                        value = inviteToken,
                                        onValueChange = { inviteToken = it },
                                        label = { Text("Invitation token") },
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    Button(
                                        enabled = !authBusy && inviteToken.length >= 20,
                                        onClick = {
                                            authBusy = true
                                            scope.launch {
                                                runCatching { auth.acceptWorkspaceInvite(inviteToken) }
                                                    .onSuccess {
                                                        workspaceId = it
                                                        authMessage = "You joined the family workspace."
                                                    }
                                                    .onFailure { authMessage = it.message ?: "Invite could not be accepted." }
                                                authBusy = false
                                            }
                                        }
                                    ) { Text("Accept invitation") }
                                } else if (signedIn && workspaceId != null) {
                                    Text("Family workspace connected.")
                                    OutlinedTextField(
                                        value = inviteEmail,
                                        onValueChange = { inviteEmail = it },
                                        label = { Text("Invite family member by email") },
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    Button(
                                        enabled = !authBusy && inviteEmail.contains("@"),
                                        onClick = {
                                            authBusy = true
                                            scope.launch {
                                                runCatching { auth.createWorkspaceInvite(inviteEmail) }
                                                    .onSuccess {
                                                        generatedInviteToken = it
                                                        authMessage = "Invitation created. Share this token privately with the invited person."
                                                    }
                                                    .onFailure { authMessage = it.message ?: "Invite could not be created." }
                                                authBusy = false
                                            }
                                        }
                                    ) { Text("Create invitation") }
                                    if (generatedInviteToken.isNotBlank()) {
                                        OutlinedTextField(
                                            value = generatedInviteToken,
                                            onValueChange = {},
                                            readOnly = true,
                                            label = { Text("One-time invitation token") },
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                    }
                                    HorizontalDivider()
                                    Text("Privacy and alert preferences", style = MaterialTheme.typography.titleMedium)
                                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                        Column(Modifier.weight(1f)) {
                                            Text("Share my live location")
                                            Text("Off by default. Only enable when you choose.", style = MaterialTheme.typography.bodySmall)
                                        }
                                        Switch(checked = shareLocation, onCheckedChange = { enabled ->
                                            shareLocation = enabled
                                            scope.launch {
                                                runCatching { auth.updateConsent(enabled, sosAlerts) }
                                                    .onFailure { authMessage = it.message ?: "Could not save privacy settings." }
                                            }
                                        })
                                    }
                                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                        Column(Modifier.weight(1f)) { Text("Receive family SOS alerts") }
                                        Switch(checked = sosAlerts, onCheckedChange = { enabled ->
                                            sosAlerts = enabled
                                            scope.launch {
                                                runCatching { auth.updateConsent(shareLocation, enabled) }
                                                    .onFailure { authMessage = it.message ?: "Could not save alert settings." }
                                            }
                                        })
                                    }
                                }
                                if (authMessage.isNotBlank()) Text(authMessage, style = MaterialTheme.typography.bodySmall)
                                Text(
                                    "Use the HTTPS API address supplied by the CJASOS deployment administrator. Do not enter passwords or service-account keys anywhere except this sign-in screen.",
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                        }

                        Card {
                            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("Guard Mode", style = MaterialTheme.typography.titleLarge)
                                Text(if (armed) "Armed — microphone foreground service active" else "Disarmed")
                                Button(onClick = {
                                    if (!armed) requestGuardPermission {
                                        armed = true
                                        if (signedIn && workspaceId != null) scope.launch {
                                            runCatching { auth.setGuardMode(true) }
                                                .onFailure { authMessage = "Guard Mode is armed on this phone, but server sync failed." }
                                        }
                                    } else {
                                        stopService(Intent(this@MainActivity, GuardModeService::class.java))
                                        armed = false
                                        if (signedIn && workspaceId != null) scope.launch {
                                            runCatching { auth.setGuardMode(false) }
                                                .onFailure { authMessage = "Guard Mode is off on this phone, but server sync failed." }
                                        }
                                    }
                                }) { Text(if (armed) "Disarm Guard Mode" else "Arm Guard Mode") }
                                Text("Guard Mode only listens after you explicitly arm it. A persistent system notification remains visible while armed.")
                            }
                        }
                        Button(
                            enabled = armed,
                            onClick = {
                                startService(Intent(this@MainActivity, GuardModeService::class.java).setAction(GuardModeService.ACTION_SOS))
                                if (signedIn && workspaceId != null) scope.launch {
                                    runCatching { auth.sendManualSos("Manual SOS from CJASOS Android app") }
                                        .onSuccess { authMessage = "SOS incident recorded by the server. Push delivery still depends on the live notification worker." }
                                        .onFailure { authMessage = "Local SOS snapshot saved, but server alert failed: " + (it.message ?: "connection error") }
                                } else {
                                    authMessage = "Local SOS snapshot saved. Sign in and create a family workspace to send a server alert."
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("Send SOS + save pre-trigger audio") }
                        Text("With a signed-in account and family workspace, SOS creates a server incident and queues trusted-circle alerts. Actual delivery requires the live notification worker and Firebase credentials.")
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
