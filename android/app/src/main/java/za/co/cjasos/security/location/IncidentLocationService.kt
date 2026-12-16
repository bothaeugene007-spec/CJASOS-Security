package za.co.cjasos.security.location

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import za.co.cjasos.security.auth.AuthSession
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Streams GPS updates only for an incident explicitly created by the signed-in user
 * after that user enabled live-location consent. The service is foreground-visible.
 */
class IncidentLocationService : Service() {
    companion object {
        const val EXTRA_WORKSPACE_ID = "workspace_id"
        const val EXTRA_INCIDENT_ID = "incident_id"
        private const val CHANNEL_ID = "cjasos_live_location"
        private const val NOTIFICATION_ID = 4202
        private const val UPDATE_INTERVAL_MS = 15_000L
        private const val MIN_UPDATE_INTERVAL_MS = 10_000L
        private const val MIN_UPDATE_DISTANCE_METERS = 25f
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val updateInFlight = AtomicBoolean(false)
    private var workspaceId: String? = null
    private var incidentId: String? = null
    private var fusedClient: com.google.android.gms.location.FusedLocationProviderClient? = null

    private val locationCallback = object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
            val location = result.lastLocation ?: return
            val workspace = workspaceId ?: return
            val incident = incidentId ?: return
            if (!updateInFlight.compareAndSet(false, true)) return

            serviceScope.launch {
                try {
                    val status = AuthSession(applicationContext).updateIncidentLocation(
                        workspace, incident, location.latitude, location.longitude
                    )
                    // Consent revocation or a closed incident ends this foreground service.
                    if (status == 403 || status == 404) stopSelf()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // Keep the foreground service alive and retry on the next GPS fix.
                } finally {
                    updateInFlight.set(false)
                }
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val workspace = intent?.getStringExtra(EXTRA_WORKSPACE_ID)
        val incident = intent?.getStringExtra(EXTRA_INCIDENT_ID)
        if (workspace.isNullOrBlank() || incident.isNullOrBlank()) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        workspaceId = workspace
        incidentId = incident

        createNotificationChannel()
        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setContentTitle("CJASOS live location sharing")
            .setContentText("GPS updates are active for your SOS incident.")
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceCompat.startForeground(
                    this,
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (_: Exception) {
            stopSelf(startId)
            return START_NOT_STICKY
        }

        if (!hasLocationPermission()) {
            stopSelf(startId)
            return START_NOT_STICKY
        }

        val request = LocationRequest.Builder(Priority.PRIORITY_BALANCED_POWER_ACCURACY, UPDATE_INTERVAL_MS)
            .setMinUpdateIntervalMillis(MIN_UPDATE_INTERVAL_MS)
            .setMinUpdateDistanceMeters(MIN_UPDATE_DISTANCE_METERS)
            .setWaitForAccurateLocation(false)
            .build()
        fusedClient = LocationServices.getFusedLocationProviderClient(this)
        try {
            fusedClient?.requestLocationUpdates(request, locationCallback, Looper.getMainLooper())
        } catch (_: SecurityException) {
            stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    private fun hasLocationPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Live incident location", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "Visible notification while CJASOS sends consented GPS updates for an active SOS."
                }
            )
        }
    }

    override fun onDestroy() {
        fusedClient?.removeLocationUpdates(locationCallback)
        serviceScope.cancel()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }
}
