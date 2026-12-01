package com.dincer552.hattrickssh

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URI
import java.net.UnknownHostException
import java.net.URL
import javax.net.ssl.SSLHandshakeException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class AiDeveloperMessage(
    val role: String,
    val content: String
)

object AiDeveloperSettings {
    private const val PREFS = "ai_developer_settings"
    private const val KEY_ALIAS = "my_app_store_ai_developer_token_key"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    const val DEFAULT_BASE_URL = "https://ai.dinceryuk.com"

    fun baseUrl(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString("base_url", null).orEmpty().ifBlank { DEFAULT_BASE_URL }

    internal fun normalizeBaseUrl(value: String): String {
        val trimmed = value.trim()
        val uri = try {
            URI(trimmed)
        } catch (_: Exception) {
            throw IllegalArgumentException("AI servis adresi geçerli bir HTTPS adresi olmalı.")
        }
        require(uri.scheme.equals("https", ignoreCase = true) && !uri.host.isNullOrBlank()) {
            "AI servis adresi HTTPS olmalı."
        }
        require(uri.rawUserInfo == null && uri.rawFragment == null && uri.rawQuery == null) {
            "AI servis adresinde kullanıcı bilgisi, sorgu veya fragment bulunamaz."
        }
        require(uri.rawPath.isNullOrEmpty() || uri.rawPath == "/") {
            "AI servis adresinde yalnızca sunucu adı kullanılmalı."
        }
        require(uri.port == -1 || uri.port in 1..65535) {
            "AI servis portu geçersiz."
        }
        return trimmed.trimEnd('/')
    }

    fun accessToken(context: Context): String {
        val encrypted = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString("access_token", null) ?: return ""
        return try {
            val bytes = Base64.decode(encrypted, Base64.NO_WRAP)
            require(bytes.size > 12)
            val iv = bytes.copyOfRange(0, 12)
            val ciphertext = bytes.copyOfRange(12, bytes.size)
            Cipher.getInstance(TRANSFORMATION).run {
                init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
                String(doFinal(ciphertext), Charsets.UTF_8)
            }
        } catch (_: Exception) {
            ""
        }
    }

    fun isConfigured(context: Context): Boolean =
        baseUrl(context).startsWith("https://", ignoreCase = true) &&
            accessToken(context).isNotBlank()

    fun save(context: Context, url: String, token: String) {
        val normalizedUrl = normalizeBaseUrl(url)
        require(token.isNotBlank()) { "AI erişim token'ı gerekli." }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val encrypted = cipher.iv + cipher.doFinal(token.trim().toByteArray(Charsets.UTF_8))
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("base_url", normalizedUrl)
            .putString("access_token", Base64.encodeToString(encrypted, Base64.NO_WRAP))
            .apply()
    }

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            ).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build())
            generateKey()
        }
    }
}

object AiDeveloperClient {
    suspend fun health(context: Context): JSONObject = withContext(Dispatchers.IO) {
        request(context, "/health", null)
    }

    suspend fun testConnection(baseUrl: String, accessToken: String): JSONObject =
        withContext(Dispatchers.IO) {
            request(
                AiDeveloperSettings.normalizeBaseUrl(baseUrl),
                accessToken,
                "/health",
                null,
                connectTimeout = 8_000,
                readTimeout = 10_000
            )
        }

    suspend fun send(
        context: Context,
        app: StoreAppListing,
        messages: List<AiDeveloperMessage>
    ): String = withContext(Dispatchers.IO) {
        val messageArray = JSONArray()
        messages.forEach { message ->
            messageArray.put(JSONObject()
                .put("role", message.role)
                .put("content", message.content))
        }
        val payload = JSONObject()
            .put("app_id", app.id)
            .put("app_name", app.name)
            .put("repository", app.repository)
            .put("messages", messageArray)
        val response = request(context, "/v1/chat", payload)
        val reply = response.optString("reply").takeIf { it.isNotBlank() }
            ?: throw IOException(response.optString("error", "AI yanıtı boş döndü."))
        val summary = response.optJSONObject("diagnostics_summary")
        when (response.optString("diagnostics_state")) {
            "loaded" -> {
                val runId = summary?.optLong("run_id")?.takeIf { it > 0L }
                val branch = summary?.optString("branch").orEmpty()
                val conclusion = summary?.optString("conclusion").orEmpty()
                val jobs = summary?.optInt("job_count", 0) ?: 0
                val files = summary?.optInt("file_count", 0) ?: 0
                "GitHub kanıtı: ${app.repository} • ${branch.ifBlank { "branch bilinmiyor" }} • " +
                    "${runId?.let { "build #$it" } ?: "workflow bulunamadı"} • " +
                    "${conclusion.ifBlank { "sonuç bilinmiyor" }} • $jobs job • $files dosya\n\n$reply"
            }
            "not_configured" ->
                "UYARI: Sunucuda GitHub salt-okunur erişimi yapılandırılmamış. Bu yanıt gerçek Actions logları ve kaynak dosyalar okunmadan hazırlandı.\n\n$reply"
            else -> reply
        }
    }


    suspend fun fetchBuildStatus(context: Context, app: StoreAppListing): GithubBuildStatus? =
        withContext(Dispatchers.IO) {
            val response = request(context, "/v1/diagnostics?app_id=${android.net.Uri.encode(app.id)}", null)
            val diagnostics = response.optJSONObject("diagnostics")
                ?: throw IOException("GitHub tanılama yanıtı eksik.")
            if (!diagnostics.optBoolean("has_workflow_run")) return@withContext null
            val run = diagnostics.optJSONObject("run")
                ?: throw IOException("GitHub son build kaydı okunamadı.")
            val jobsJson = diagnostics.optJSONArray("jobs") ?: JSONArray()
            val jobs = (0 until jobsJson.length()).mapNotNull { index ->
                val job = jobsJson.optJSONObject(index) ?: return@mapNotNull null
                val failed = job.optJSONArray("failed_steps") ?: JSONArray()
                GithubBuildJob(
                    name = job.optString("name", "Build job"),
                    conclusion = job.optString("conclusion").takeUnless { it.isBlank() || it == "null" },
                    failedSteps = (0 until failed.length()).map { failed.optString(it) }.filter { it.isNotBlank() }
                )
            }
            GithubBuildStatus(
                id = run.optLong("id"),
                workflowName = run.optString("name", "GitHub Actions"),
                displayTitle = run.optString("display_title", "Build"),
                branch = diagnostics.optString("branch", "main"),
                event = run.optString("event", ""),
                status = run.optString("status", "completed"),
                conclusion = run.optString("conclusion").takeUnless { it.isBlank() || it == "null" },
                htmlUrl = run.optString("html_url"),
                createdAt = run.optString("created_at"),
                updatedAt = run.optString("updated_at"),
                jobs = jobs
            )
        }

    private fun request(context: Context, path: String, payload: JSONObject?): JSONObject {
        val baseUrl = AiDeveloperSettings.baseUrl(context)
        val token = AiDeveloperSettings.accessToken(context)
        return request(baseUrl, token, path, payload)
    }

    private fun request(
        baseUrl: String,
        token: String,
        path: String,
        payload: JSONObject?,
        connectTimeout: Int = 12_000,
        readTimeout: Int = 75_000
    ): JSONObject {
        require(baseUrl.startsWith("https://", ignoreCase = true)) {
            "AI servisi HTTPS adresi Ayarlar bölümünden yapılandırılmalı."
        }
        require(token.isNotBlank()) { "AI erişim token'ı Ayarlar bölümünden girilmeli." }

        val connection = (URL(baseUrl.trimEnd('/') + path).openConnection() as HttpURLConnection).apply {
            requestMethod = if (payload == null) "GET" else "POST"
            this.connectTimeout = connectTimeout
            this.readTimeout = readTimeout
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Accept", "application/json")
            if (payload != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
            }
        }
        try {
            if (payload != null) {
                connection.outputStream.use { output ->
                    output.write(payload.toString().toByteArray(Charsets.UTF_8))
                }
            }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { reader ->
                val text = reader.readText()
                if (text.length > 256_000) throw IOException("AI yanıtı izin verilen boyutu aştı.")
                text
            }.orEmpty()
            val json = try {
                JSONObject(body)
            } catch (_: Exception) {
                throw IOException("AI servisi geçerli JSON döndürmedi (HTTP $code).")
            }
            if (code !in 200..299) {
                throw IOException(json.optString("error").ifBlank { "AI servisi HTTP $code yanıtı verdi." })
            }
            return json
        } catch (_: UnknownHostException) {
            throw IOException("AI gateway adresi bulunamadı. HTTPS adresini ve ağ bağlantısını kontrol edin.")
        } catch (_: SocketTimeoutException) {
            throw IOException("AI gateway zaman aşımına uğradı. Bağlantıyı kontrol edip tekrar deneyin.")
        } catch (_: SSLHandshakeException) {
            throw IOException("AI gateway HTTPS sertifikası doğrulanamadı.")
        } finally {
            connection.disconnect()
        }
    }
}
