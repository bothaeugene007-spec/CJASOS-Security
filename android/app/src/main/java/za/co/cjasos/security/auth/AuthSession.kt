package za.co.cjasos.security.auth

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Small authenticated API client with refresh-token rotation and Android Keystore
 * encryption for credentials at rest. The API base URL is supplied by the user.
 */
class AuthSession(private val context: Context) : AccessTokenProvider {
    private val prefs = context.getSharedPreferences("cjasos_secure_session", Context.MODE_PRIVATE)
    private val alias = "cjasos_session_aes_key"

    data class SignedInUser(val id: String, val email: String, val displayName: String)

    suspend fun register(baseUrl: String, email: String, password: String, displayName: String): SignedInUser =
        authenticate(baseUrl, "/v1/auth/register", JSONObject()
            .put("email", email.trim())
            .put("password", password)
            .put("display_name", displayName.trim()))

    suspend fun login(baseUrl: String, email: String, password: String): SignedInUser =
        authenticate(baseUrl, "/v1/auth/login", JSONObject()
            .put("email", email.trim())
            .put("password", password))

    private suspend fun authenticate(baseUrl: String, path: String, body: JSONObject): SignedInUser =
        withContext(Dispatchers.IO) {
            val response = request(baseUrl, path, body)
            if (response.first !in 200..299) {
                val message = runCatching { JSONObject(response.second).optString("error") }.getOrNull()
                throw IllegalStateException(message ?: "Sign-in failed (HTTP ${response.first}).")
            }
            val json = JSONObject(response.second)
            val user = json.getJSONObject("user")
            val access = json.getString("access_token")
            val refresh = json.getString("refresh_token")
            saveTokens(access, refresh)
            SignedInUser(user.getString("id"), user.getString("email"), user.optString("display_name"))
        }

    suspend fun logout(baseUrl: String) = withContext(Dispatchers.IO) {
        val refresh = readSecret("refresh_token")
        val access = readSecret("access_token")
        if (!refresh.isNullOrBlank() && !access.isNullOrBlank()) {
            runCatching {
                request(baseUrl, "/v1/auth/logout", JSONObject().put("refresh_token", refresh), access)
            }
        }
        clear()
    }

    override suspend fun getValidAccessToken(): String =
        readSecret("access_token") ?: throw IllegalStateException("Please sign in first.")

    override suspend fun forceRefreshOnUnauthorized(): String = withContext(Dispatchers.IO) {
        val refresh = readSecret("refresh_token") ?: throw IllegalStateException("Session expired. Please sign in again.")
        val response = request("", "/v1/auth/refresh", JSONObject().put("refresh_token", refresh), absolutePathAllowed = true)
        if (response.first !in 200..299) {
            clear()
            throw IllegalStateException("Session expired. Please sign in again.")
        }
        val json = JSONObject(response.second)
        val access = json.getString("access_token")
        val nextRefresh = json.getString("refresh_token")
        saveTokens(access, nextRefresh)
        access
    }

    fun hasSession(): Boolean = !readSecret("access_token").isNullOrBlank()

    fun clear() {
        prefs.edit().remove("access_token").remove("refresh_token").remove("api_base_url").remove("workspace_id").remove("live_location_consent").apply()
    }

    suspend fun createFamilyWorkspace(name: String): String {
        val response = AuthorizedRequestExecutor(this).execute(
            "POST",
            apiBaseUrl() + "/v1/workspaces",
            JSONObject().put("name", name.trim()).put("workspace_type", "family").toString()
        )
        if (response.statusCode !in 200..299) throw IllegalStateException("Workspace creation failed (HTTP " + response.statusCode + ").")
        val id = JSONObject(response.body).getJSONObject("workspace").getString("id")
        prefs.edit().putString("workspace_id", id).apply()
        return id
    }

    fun workspaceId(): String? = prefs.getString("workspace_id", null)

    suspend fun setGuardMode(armed: Boolean) {
        val id = workspaceId() ?: return
        val response = AuthorizedRequestExecutor(this).execute(
            "PATCH",
            apiBaseUrl() + "/v1/workspaces/" + id + "/guard-mode",
            JSONObject().put("armed", armed).put("auto_record_mode", "audio_only").toString()
        )
        if (response.statusCode !in 200..299) throw IllegalStateException("Guard Mode sync failed (HTTP " + response.statusCode + ").")
    }

    suspend fun sendManualSos(note: String): String {
        val id = workspaceId() ?: throw IllegalStateException("Create a family workspace first.")
        val response = AuthorizedRequestExecutor(this).execute(
            "POST",
            apiBaseUrl() + "/v1/workspaces/" + id + "/incidents/sos",
            JSONObject().put("note", note).toString()
        )
        if (response.statusCode !in 200..299) throw IllegalStateException("SOS request failed (HTTP " + response.statusCode + ").")
        return JSONObject(response.body).getJSONObject("incident").getString("id")
    }

    suspend fun registerDeviceToken(token: String): Boolean {
        za.co.cjasos.security.notifications.DeviceTokenRegistrar.saveToken(context, token)
        val response = AuthorizedRequestExecutor(this).execute(
            "POST",
            apiBaseUrl() + "/v1/devices/tokens",
            JSONObject().put("platform", "android").put("provider", "fcm").put("token", token).toString()
        )
        return response.statusCode in 200..299
    }

    suspend fun createWorkspaceInvite(email: String): String {
        val id = workspaceId() ?: throw IllegalStateException("Create a family workspace first.")
        val response = AuthorizedRequestExecutor(this).execute(
            "POST",
            apiBaseUrl() + "/v1/workspaces/" + id + "/invites",
            JSONObject().put("invited_email", email.trim()).put("role", "member").toString()
        )
        if (response.statusCode !in 200..299) throw IllegalStateException("Invite creation failed (HTTP " + response.statusCode + ").")
        return JSONObject(response.body).getString("invite_token")
    }

    suspend fun acceptWorkspaceInvite(token: String): String {
        val response = AuthorizedRequestExecutor(this).execute(
            "POST",
            apiBaseUrl() + "/v1/invites/accept",
            JSONObject().put("invite_token", token.trim()).toString()
        )
        if (response.statusCode !in 200..299) throw IllegalStateException("Invite acceptance failed (HTTP " + response.statusCode + ").")
        val id = JSONObject(response.body).getString("workspace_id")
        prefs.edit().putString("workspace_id", id).apply()
        return id
    }

    suspend fun updateConsent(liveShareEnabled: Boolean, sosAlertsEnabled: Boolean) {
        val id = workspaceId() ?: throw IllegalStateException("Join a family workspace first.")
        val response = AuthorizedRequestExecutor(this).execute(
            "PATCH",
            apiBaseUrl() + "/v1/workspaces/" + id + "/consent",
            JSONObject().put("live_share_enabled", liveShareEnabled)
                .put("share_until", JSONObject.NULL)
                .put("sos_alerts_enabled", sosAlertsEnabled).toString()
        )
        if (response.statusCode !in 200..299) throw IllegalStateException("Consent settings failed (HTTP " + response.statusCode + ").")
        setLocalLiveLocationConsent(liveShareEnabled)
    }

    fun liveLocationConsentEnabled(): Boolean = prefs.getBoolean("live_location_consent", false)

    fun setLocalLiveLocationConsent(enabled: Boolean) {
        prefs.edit().putBoolean("live_location_consent", enabled).apply()
    }

    suspend fun updateIncidentLocation(workspaceId: String, incidentId: String, latitude: Double, longitude: Double): Int {
        val response = AuthorizedRequestExecutor(this).execute(
            "PATCH",
            apiBaseUrl() + "/v1/workspaces/" + workspaceId + "/incidents/" + incidentId + "/location",
            JSONObject().put("lat", latitude).put("lon", longitude).toString()
        )
        return response.statusCode
    }

    fun saveApiBaseUrl(value: String) {
        prefs.edit().putString("api_base_url", value.trim().trimEnd('/')).apply()
    }

    fun apiBaseUrl(): String = prefs.getString("api_base_url", "") ?: ""

    private fun saveTokens(access: String, refresh: String) {
        writeSecret("access_token", access)
        writeSecret("refresh_token", refresh)
    }

    private fun request(
        baseUrl: String,
        path: String,
        body: JSONObject,
        bearer: String? = null,
        absolutePathAllowed: Boolean = false
    ): Pair<Int, String> {
        val root = if (absolutePathAllowed) apiBaseUrl() else baseUrl.trim().trimEnd('/')
        require(root.startsWith("https://") || root.startsWith("http://10.0.2.2")) {
            "Enter your deployed HTTPS API address."
        }
        val connection = (URL(root + path).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 12_000
            readTimeout = 15_000
            doOutput = true
            setRequestProperty("Accept", "application/json")
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            if (!bearer.isNullOrBlank()) setRequestProperty("Authorization", "Bearer $bearer")
        }
        try {
            connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() } ?: ""
            return code to text
        } finally {
            connection.disconnect()
        }
    }

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(
                alias,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            ).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build()
        )
        return generator.generateKey()
    }

    private fun writeSecret(name: String, value: String) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val encrypted = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        prefs.edit()
            .putString("${name}_iv", Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
            .putString(name, Base64.encodeToString(encrypted, Base64.NO_WRAP))
            .apply()
    }

    private fun readSecret(name: String): String? {
        val encoded = prefs.getString(name, null) ?: return null
        val iv = prefs.getString("${name}_iv", null) ?: return null
        return runCatching {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE,
                key(),
                GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP))
            )
            String(cipher.doFinal(Base64.decode(encoded, Base64.NO_WRAP)), Charsets.UTF_8)
        }.getOrNull()
    }
}
