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

data class AiDeveloperProposal(
    val proposalId: String,
    val appId: String,
    val repository: String,
    val baseBranch: String,
    val targetBranch: String,
    val summary: String,
    val files: List<String>,
    val diff: String,
    val status: String,
    val commitSha: String?,
    val commitUrl: String?
)

data class AiDeveloperWorkflow(
    val id: Long,
    val name: String,
    val path: String
)

data class AiDeveloperBuildJob(
    val name: String,
    val status: String,
    val conclusion: String?,
    val failedSteps: List<String>,
    val logExcerpt: String?,
    val logsComplete: Boolean,
    val logsNote: String?,
    val logError: String?
)

data class AiDeveloperBuild(
    val taskId: String,
    val repository: String,
    val branch: String,
    val commitSha: String,
    val workflowName: String,
    val runId: Long?,
    val status: String,
    val conclusion: String?,
    val htmlUrl: String?,
    val message: String?,
    val error: String?,
    val jobs: List<AiDeveloperBuildJob>
)

object AiDeveloperConversationStore {
    private const val PREFS = "ai_developer_conversations"

    fun clear(context: Context, appId: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .remove(appId)
            .apply()
    }

    fun loadOperations(context: Context, appId: String): List<String> {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString("$appId.operations", null) ?: return emptyList()
        return try {
            val array = JSONArray(AiDeveloperSettings.decryptFromStorage(raw))
            (0 until array.length()).map { array.optString(it) }
                .filter { it.isNotBlank() }
                .takeLast(20)
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun saveOperations(context: Context, appId: String, operations: List<String>) {
        val array = JSONArray()
        operations.takeLast(20).forEach { array.put(it) }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("$appId.operations", AiDeveloperSettings.encryptForStorage(array.toString()))
            .apply()
    }

    fun load(context: Context, appId: String): List<AiDeveloperMessage> {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(appId, null) ?: return emptyList()
        return try {
            val array = JSONArray(AiDeveloperSettings.decryptFromStorage(raw))
            (0 until array.length()).mapNotNull { index ->
                val item = array.optJSONObject(index) ?: return@mapNotNull null
                val role = item.optString("role")
                val content = item.optString("content")
                if (role in setOf("user", "assistant") && content.isNotBlank()) {
                    AiDeveloperMessage(role, content)
                } else {
                    null
                }
            }.takeLast(40)
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun save(context: Context, appId: String, messages: List<AiDeveloperMessage>) {
        val array = JSONArray()
        messages.takeLast(40).forEach { message ->
            array.put(JSONObject().put("role", message.role).put("content", message.content))
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(appId, AiDeveloperSettings.encryptForStorage(array.toString()))
            .apply()
    }
}

object AiDeveloperSettings {
    private const val PREFS = "ai_developer_settings"
    private const val KEY_ALIAS = "my_app_store_ai_developer_token_key"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    const val DEFAULT_BASE_URL = "https://ai.dinceryuksek.com"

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
            decryptFromStorage(encrypted)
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
        val encrypted = encryptForStorage(token.trim())
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("base_url", normalizedUrl)
            .putString("access_token", encrypted)
            .apply()
    }

    internal fun encryptForStorage(value: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val encrypted = cipher.iv + cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(encrypted, Base64.NO_WRAP)
    }

    internal fun decryptFromStorage(value: String): String {
        val bytes = Base64.decode(value, Base64.NO_WRAP)
        require(bytes.size > 12)
        val iv = bytes.copyOfRange(0, 12)
        val ciphertext = bytes.copyOfRange(12, bytes.size)
        return Cipher.getInstance(TRANSFORMATION).run {
            init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
            String(doFinal(ciphertext), Charsets.UTF_8)
        }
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
        boundedMessages(messages).forEach { message ->
            messageArray.put(JSONObject()
                .put("role", message.role)
                .put("content", message.content))
        }
        val payload = JSONObject()
            .put("app_id", app.id)
            .put("app_name", app.name)
            .put("package_name", app.packageName)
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

    suspend fun createProposal(
        context: Context,
        app: StoreAppListing,
        messages: List<AiDeveloperMessage>
    ): AiDeveloperProposal = withContext(Dispatchers.IO) {
        val payload = JSONObject()
            .put("app_id", app.id)
            .put("app_name", app.name)
            .put("package_name", app.packageName)
            .put("repository", app.repository)
            .put("messages", messages.filter { it.role == "user" }.takeLast(6).toJsonArray())
        parseProposal(
            request(context, "/v1/proposals", payload).getJSONObject("result")
        )
    }

    suspend fun approveProposal(
        context: Context,
        app: StoreAppListing,
        proposal: AiDeveloperProposal
    ): AiDeveloperProposal = withContext(Dispatchers.IO) {
        val payload = proposalActionPayload(app, proposal)
        parseProposal(
            request(
                context,
                "/v1/proposals/${android.net.Uri.encode(proposal.proposalId)}/approve",
                payload
            ).getJSONObject("result")
        )
    }

    suspend fun rejectProposal(
        context: Context,
        app: StoreAppListing,
        proposal: AiDeveloperProposal
    ): AiDeveloperProposal = withContext(Dispatchers.IO) {
        val payload = proposalActionPayload(app, proposal)
        parseProposal(
            request(
                context,
                "/v1/proposals/${android.net.Uri.encode(proposal.proposalId)}/reject",
                payload
            ).getJSONObject("result")
        )
    }

    suspend fun listSafeWorkflows(
        context: Context,
        app: StoreAppListing
    ): List<AiDeveloperWorkflow> = withContext(Dispatchers.IO) {
        val response = request(
            context,
            "/v1/workflows?app_id=${android.net.Uri.encode(app.id)}" +
                "&repository=${android.net.Uri.encode(app.repository)}",
            null
        ).getJSONObject("result")
        val workflows = response.optJSONArray("workflows") ?: JSONArray()
        (0 until workflows.length()).mapNotNull { index ->
            val item = workflows.optJSONObject(index) ?: return@mapNotNull null
            val id = item.optLong("id")
            val name = item.optString("name")
            if (id > 0L && name.isNotBlank()) {
                AiDeveloperWorkflow(id, name, item.optString("path"))
            } else {
                null
            }
        }
    }

    suspend fun listProposals(
        context: Context,
        app: StoreAppListing
    ): List<AiDeveloperProposal> = withContext(Dispatchers.IO) {
        val path = "/v1/proposals?app_id=${android.net.Uri.encode(app.id)}" +
            "&repository=${android.net.Uri.encode(app.repository)}"
        val items = request(context, path, null).getJSONArray("result")
        (0 until items.length()).mapNotNull { index ->
            items.optJSONObject(index)?.let(::parseProposal)
        }
    }

    suspend fun fetchProposal(
        context: Context,
        app: StoreAppListing,
        proposal: AiDeveloperProposal
    ): AiDeveloperProposal = withContext(Dispatchers.IO) {
        val path = "/v1/proposals/${android.net.Uri.encode(proposal.proposalId)}" +
            "?app_id=${android.net.Uri.encode(app.id)}" +
            "&repository=${android.net.Uri.encode(app.repository)}" +
            "&branch=${android.net.Uri.encode(proposal.targetBranch)}"
        parseProposal(request(context, path, null).getJSONObject("result"))
    }

    suspend fun listBuilds(
        context: Context,
        app: StoreAppListing
    ): List<AiDeveloperBuild> = withContext(Dispatchers.IO) {
        val path = "/v1/builds?app_id=${android.net.Uri.encode(app.id)}" +
            "&repository=${android.net.Uri.encode(app.repository)}"
        val items = request(context, path, null).getJSONArray("result")
        (0 until items.length()).mapNotNull { index ->
            items.optJSONObject(index)?.let(::parseBuild)
        }
    }

    suspend fun dispatchBuild(
        context: Context,
        app: StoreAppListing,
        proposal: AiDeveloperProposal,
        workflow: AiDeveloperWorkflow,
        dispatchKey: String
    ): AiDeveloperBuild = withContext(Dispatchers.IO) {
        val payload = JSONObject()
            .put("app_id", app.id)
            .put("repository", app.repository)
            .put("proposal_id", proposal.proposalId)
            .put("branch", proposal.targetBranch)
            .put("workflow_id", workflow.id)
            .put("dispatch_key", dispatchKey)
        parseBuild(
            request(context, "/v1/builds/dispatch", payload).getJSONObject("result")
        )
    }

    suspend fun fetchBuild(
        context: Context,
        app: StoreAppListing,
        build: AiDeveloperBuild
    ): AiDeveloperBuild = withContext(Dispatchers.IO) {
        val path = "/v1/builds/${android.net.Uri.encode(build.taskId)}" +
            "?app_id=${android.net.Uri.encode(app.id)}" +
            "&repository=${android.net.Uri.encode(app.repository)}" +
            "&branch=${android.net.Uri.encode(build.branch)}"
        parseBuild(request(context, path, null).getJSONObject("result"))
    }

    private fun proposalActionPayload(
        app: StoreAppListing,
        proposal: AiDeveloperProposal
    ) = JSONObject()
        .put("app_id", app.id)
        .put("repository", app.repository)
        .put("branch", proposal.targetBranch)

    private fun parseProposal(json: JSONObject): AiDeveloperProposal {
        val files = json.optJSONArray("files") ?: JSONArray()
        return AiDeveloperProposal(
            proposalId = json.optString("proposal_id"),
            appId = json.optString("app_id"),
            repository = json.optString("repository"),
            baseBranch = json.optString("base_branch"),
            targetBranch = json.optString("target_branch"),
            summary = json.optString("summary"),
            files = (0 until files.length()).map { files.optString(it) },
            diff = json.optString("diff"),
            status = json.optString("status"),
            commitSha = json.optString("commit_sha").takeUnless { it.isBlank() || it == "null" },
            commitUrl = json.optString("commit_url").takeUnless { it.isBlank() || it == "null" }
        )
    }

    private fun parseBuild(json: JSONObject): AiDeveloperBuild {
        val jobs = json.optJSONArray("jobs") ?: JSONArray()
        return AiDeveloperBuild(
            taskId = json.optString("task_id"),
            repository = json.optString("repository"),
            branch = json.optString("branch"),
            commitSha = json.optString("commit_sha"),
            workflowName = json.optString("workflow_name"),
            runId = json.optLong("run_id").takeIf { it > 0L },
            status = json.optString("status"),
            conclusion = json.optString("conclusion").takeUnless { it.isBlank() || it == "null" },
            htmlUrl = json.optString("html_url").takeUnless { it.isBlank() || it == "null" },
            message = json.optString("message").takeUnless { it.isBlank() || it == "null" },
            error = json.optString("error").takeUnless { it.isBlank() || it == "null" },
            jobs = (0 until jobs.length()).mapNotNull { index ->
                val item = jobs.optJSONObject(index) ?: return@mapNotNull null
                val failed = item.optJSONArray("failed_steps") ?: JSONArray()
                AiDeveloperBuildJob(
                    name = item.optString("name", "Build job"),
                    status = item.optString("status"),
                    conclusion = item.optString("conclusion")
                        .takeUnless { it.isBlank() || it == "null" },
                    failedSteps = (0 until failed.length()).map { failed.optString(it) },
                    logExcerpt = item.optString("log_excerpt")
                        .takeUnless { it.isBlank() || it == "null" },
                    logsComplete = item.optBoolean("logs_complete"),
                    logsNote = item.optString("logs_note")
                        .takeUnless { it.isBlank() || it == "null" },
                    logError = item.optString("log_error")
                        .takeUnless { it.isBlank() || it == "null" }
                )
            }
        )
    }

    private fun List<AiDeveloperMessage>.toJsonArray(): JSONArray = JSONArray().also { array ->
        forEach { message ->
            array.put(JSONObject().put("role", message.role).put("content", message.content))
        }
    }

    private fun boundedMessages(messages: List<AiDeveloperMessage>): List<AiDeveloperMessage> {
        val bounded = messages.takeLast(20).map { message ->
            message.copy(content = message.content.takeLast(8_000))
        }.toMutableList()
        while (bounded.size > 1 && bounded.sumOf { it.content.length } > 24_000) {
            bounded.removeAt(0)
        }
        return bounded
    }

    suspend fun fetchBuildStatus(context: Context, app: StoreAppListing): GithubBuildStatus? =
        withContext(Dispatchers.IO) {
            val response = request(
                context,
                "/v1/diagnostics?app_id=${android.net.Uri.encode(app.id)}" +
                    "&repository=${android.net.Uri.encode(app.repository)}",
                null
            )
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
            setRequestProperty("User-Agent", "MyAppStore-Android/${BuildConfig.VERSION_NAME}")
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
