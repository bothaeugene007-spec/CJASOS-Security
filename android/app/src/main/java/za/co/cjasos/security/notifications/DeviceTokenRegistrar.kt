package za.co.cjasos.security.notifications

import android.content.Context
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Stores the latest FCM registration token and registers it with the API only
 * when the app has an authenticated access token.
 *
 * Call registerPendingToken() immediately after login/session restoration.
 * The access token is used only for this request and is never persisted here.
 */
object DeviceTokenRegistrar {
    private const val PREFS = "cjasos_device_registration"
    private const val TOKEN_KEY = "pending_fcm_token"

    fun saveToken(context: Context, token: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(TOKEN_KEY, token)
            .apply()
    }

    suspend fun registerPendingToken(
        context: Context,
        apiBaseUrl: String,
        accessToken: String
    ): Boolean = withContext(Dispatchers.IO) {
        val token = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(TOKEN_KEY, null) ?: return@withContext false
        if (accessToken.isBlank()) return@withContext false

        val base = apiBaseUrl.trimEnd('/')
        val connection = (URL("$base/v1/devices/tokens").openConnection() as HttpURLConnection)
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 10_000
            connection.readTimeout = 10_000
            connection.doOutput = true
            connection.setRequestProperty("Authorization", "Bearer $accessToken")
            connection.setRequestProperty("Content-Type", "application/json")
            val payload = JSONObject()
                .put("platform", "android")
                .put("provider", "fcm")
                .put("token", token)
                .toString()
            connection.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
            val status = connection.responseCode
            if (status in 200..299) {
                true
            } else {
                false
            }
        } finally {
            connection.disconnect()
        }
    }
}
