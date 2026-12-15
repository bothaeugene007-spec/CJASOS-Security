package za.co.cjasos.security.auth

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.BufferedReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

interface AccessTokenProvider {
    suspend fun getValidAccessToken(): String
    suspend fun forceRefreshOnUnauthorized(): String
}

data class ApiResponse(val statusCode: Int, val body: String)

/**
 * Executes an authenticated request and retries exactly once after HTTP 401.
 * Request bodies are rebuilt for the retry. The refresh mutex prevents parallel
 * requests from racing refresh-token rotation.
 */
class AuthorizedRequestExecutor(private val tokens: AccessTokenProvider) {
    private val refreshMutex = Mutex()

    suspend fun execute(
        method: String,
        url: String,
        jsonBody: String? = null
    ): ApiResponse = withContext(Dispatchers.IO) {
        val firstToken = tokens.getValidAccessToken()
        val first = sendOnce(method, url, jsonBody, firstToken)
        if (first.statusCode != 401) return@withContext first

        val freshToken = refreshMutex.withLock {
            // Another request may already have refreshed while this request waited.
            val current = tokens.getValidAccessToken()
            if (current != firstToken) current
            else tokens.forceRefreshOnUnauthorized()
        }
        sendOnce(method, url, jsonBody, freshToken)
    }

    private fun sendOnce(method: String, url: String, body: String?, bearer: String): ApiResponse {
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 10_000
            readTimeout = 15_000
            setRequestProperty("Authorization", "Bearer $bearer")
            setRequestProperty("Accept", "application/json")
            if (body != null && method !in setOf("GET", "HEAD")) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
            }
        }
        try {
            if (body != null && method !in setOf("GET", "HEAD")) {
                OutputStreamWriter(connection.outputStream, Charsets.UTF_8).use {
                    it.write(body)
                    it.flush()
                }
            }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val text = stream?.bufferedReader()?.use(BufferedReader::readText) ?: ""
            return ApiResponse(code, text)
        } finally {
            connection.disconnect()
        }
    }
}
