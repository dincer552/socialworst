package com.dincer552.hattrickssh

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

data class StoreAppListing(
    val id: String,
    val name: String,
    val description: String,
    val icon: String,
    val packageName: String,
    val repository: String,
    val release: StoreRelease?,
    val updateHistory: List<StoreReleaseHistory> = emptyList(),
    val assetName: String = "",
    val assetNameAliases: List<String> = emptyList()
) {
    val downloadUrl: String get() = release?.downloadUrl.orEmpty()
    val versionCode: Int get() = release?.versionCode ?: 0
    val versionName: String get() = release?.versionName.orEmpty()
}

data class StoreRelease(
    val versionCode: Int,
    val versionName: String,
    val downloadUrl: String,
    val sha256: String?,
    val assetName: String = "",
    val resolvedFromApi: Boolean = false
)

data class StoreReleaseHistory(val versionName: String, val publishedAt: String, val notes: String)

object StoreCatalogManager {
    private const val CATALOG_URL = "https://raw.githubusercontent.com/dincer552/socialworst/main/app-catalog.json"

    /** Semantic-version patch numbers are not Android versionCodes; resolve from explicit metadata only. */
    internal fun resolveReleaseVersionCode(
        tag: String,
        catalogVersionName: String,
        catalogVersionCode: Int,
        releaseBody: String = ""
    ): Int? {
        val releaseName = tag.trim().removePrefix("v").removePrefix("V")
        val catalogName = catalogVersionName.trim().removePrefix("v").removePrefix("V")
        if (catalogVersionCode > 0 && releaseName.isNotBlank() &&
            releaseName.equals(catalogName, ignoreCase = true)
        ) return catalogVersionCode

        // Release notes can carry the authoritative Android versionCode when the raw catalog CDN is stale.
        val marker = Regex("""(?im)^\s*Version-Code\s*:\s*(\d+)\s*$""")
            .find(releaseBody)?.groupValues?.getOrNull(1)?.toIntOrNull()
        return marker?.takeIf { it > 0 }
    }

    /**
     * Resolves the best matching APK asset name from a GitHub Release assets list.
     * Supports primary assetName, explicit aliases, case-insensitive match, and
     * single-APK fallback when a release contains only one APK file.
     */
    internal fun selectMatchingAssetName(
        availableAssetNames: List<String>,
        primaryAssetName: String,
        aliases: List<String> = emptyList()
    ): String? {
        if (availableAssetNames.isEmpty()) return null
        val candidates = (listOf(primaryAssetName) + aliases).map { it.trim() }.filter { it.isNotBlank() }
        // 1. Exact match in priority order
        for (candidate in candidates) {
            availableAssetNames.firstOrNull { it == candidate }?.let { return it }
        }
        // 2. Case-insensitive match in priority order
        for (candidate in candidates) {
            availableAssetNames.firstOrNull { it.equals(candidate, ignoreCase = true) }?.let { return it }
        }
        // 3. Single APK fallback if the release publishes exactly one APK
        val apks = availableAssetNames.filter { it.endsWith(".apk", ignoreCase = true) }
        return if (apks.size == 1) apks.first() else null
    }

    private const val PREFS = "store_catalog_cache"
    private const val KEY_RELEASES = "releases_json"

    @Volatile var lastHttpCode: Int = 0
        private set
    @Volatile var lastErrorHint: String? = null
        private set
    @Volatile var lastReleaseHistoryError: String? = null
        private set
    @Volatile var usedCache: Boolean = false
        private set

    suspend fun loadCatalog(context: Context): List<StoreAppListing> = withContext(Dispatchers.IO) {
        lastErrorHint = null
        lastHttpCode = 0
        usedCache = false
        val catalogText = try {
            // Bypass GitHub raw-content CDN caching so a newly committed catalog cannot be paired
            // with a newer Release tag and produce an invalid versionCode.
            getText("$CATALOG_URL?ts=${System.currentTimeMillis()}", forGithubApi = false)
        } catch (error: IOException) {
            throw mapNetworkError(error)
        }
        val catalog = JSONArray(catalogText)
        val cached = loadCachedReleases(context)
        val liveReleases = JSONObject()
        var anyLive = false
        var anyFallback = false
        val listings = ArrayList<StoreAppListing>(catalog.length())

        for (index in 0 until catalog.length()) {
            val item = catalog.getJSONObject(index)
            val id = item.getString("id")
            val repository = item.getString("repository")
            val assetName = item.getString("assetName")
            val aliases = item.optJSONArray("assetNameAliases")?.let { arr ->
                (0 until arr.length()).mapNotNull { arr.optString(it).takeIf(String::isNotBlank) }
            }.orEmpty()
            var release = fetchLatestRelease(
                repository = repository,
                assetName = assetName,
                aliases = aliases,
                catalogVersionCode = item.optInt("versionCode", 0),
                catalogVersionName = item.optString("versionName")
            )
            if (release != null) {
                anyLive = true
                liveReleases.put(id, releaseToJson(release))
            } else {
                val fromCache = cached.optJSONObject(id)?.let { jsonToRelease(it) }
                val fromCatalog = releaseFromCatalogHints(item, repository, assetName)
                // Prefer the highest known version. A stale local cache must not hide
                // a newer catalog hint when GitHub API is rate-limited or unavailable.
                release = listOfNotNull(fromCache, fromCatalog).maxByOrNull { it.versionCode }
                if (release != null) {
                    anyFallback = true
                    liveReleases.put(id, releaseToJson(release))
                }
            }
            listings.add(
                StoreAppListing(
                    id = id,
                    name = item.getString("name"),
                    description = item.optString("description"),
                    icon = item.optString("icon", "📦"),
                    packageName = item.getString("packageName"),
                    repository = repository,
                    release = release,
                    updateHistory = emptyList(),
                    assetName = assetName,
                    assetNameAliases = aliases
                )
            )
        }

        if (liveReleases.length() > 0) {
            saveCachedReleases(context, liveReleases)
        }
        usedCache = anyFallback && !anyLive
        if (anyLive) {
            lastErrorHint = null
        }
        if (usedCache) {
            lastErrorHint = "GitHub API sınırı veya bazı depolarda release bulunmaması nedeniyle katalog sürümleri gösteriliyor."
        } else if (!anyLive && listings.any { it.release == null }) {
            lastErrorHint = if (lastHttpCode == 404) {
                "Bazı depolarda yayınlanmış APK release bulunamadı; mevcut katalog sürümleri gösteriliyor."
            } else {
                "Bazı uygulamaların sürüm bilgisi alınamadı (HTTP $lastHttpCode). Birkaç dakika sonra YENİLE."
            }
        }
        listings
    }

    /**
     * Re-queries GitHub Releases API for a single app (e.g., when DownloadManager hits 404)
     * and validates the candidate URL before returning it.
     */
    suspend fun refreshReleaseForApp(context: Context, app: StoreAppListing): StoreRelease? =
        withContext(Dispatchers.IO) {
            val primaryAsset = app.assetName.ifBlank {
                app.downloadUrl.substringAfterLast('/').substringBefore('?')
            }
            val live = fetchLatestRelease(
                repository = app.repository,
                assetName = primaryAsset,
                aliases = app.assetNameAliases,
                catalogVersionCode = app.release?.versionCode ?: 0,
                catalogVersionName = app.release?.versionName.orEmpty()
            )
            if (live != null) {
                val cached = loadCachedReleases(context)
                cached.put(app.id, releaseToJson(live))
                saveCachedReleases(context, cached)
            }
            live
        }

    /**
     * Performs a lightweight HTTPS preflight check following redirects manually so
     * DownloadManager never blindly retries a dead 404 asset URL.
     */
    suspend fun preflightDownloadUrl(
        url: String,
        maxRedirects: Int = 5
    ): StoreUrlPreflightResult = withContext(Dispatchers.IO) {
        if (!url.startsWith("https://")) {
            return@withContext StoreUrlPreflightResult(
                ok = false,
                finalUrl = null,
                httpCode = 0,
                redirectCount = 0,
                errorMessage = "Yalnızca HTTPS indirme bağlantılarına izin veriliyor."
            )
        }
        var currentUrl = url
        val chain = mutableListOf<String>()
        var redirects = 0
        while (redirects <= maxRedirects) {
            val headResult = probeUrlOnce(currentUrl, method = "HEAD")
            // Some CDN edges reject HEAD with 403/405; fall back to a 1-byte GET range request.
            val result = if (headResult.httpCode == 405 || headResult.httpCode == 403 || headResult.httpCode == 501) {
                probeUrlOnce(currentUrl, method = "GET")
            } else {
                headResult
            }
            if (result.httpCode in 200..299) {
                return@withContext result.copy(
                    ok = true,
                    finalUrl = currentUrl,
                    redirectCount = redirects,
                    redirectChain = chain.toList()
                )
            }
            if (result.httpCode in listOf(301, 302, 303, 307, 308)) {
                val location = result.finalUrl
                if (location.isNullOrBlank() || !location.startsWith("https://")) {
                    return@withContext StoreUrlPreflightResult(
                        ok = false,
                        finalUrl = location,
                        httpCode = result.httpCode,
                        redirectCount = redirects,
                        redirectChain = chain.toList(),
                        errorMessage = "Güvensiz veya geçersiz yönlendirme (HTTP ${result.httpCode})."
                    )
                }
                chain.add("${result.httpCode}->${location.substringAfter("://").substringBefore('/')}")
                currentUrl = location
                redirects++
                continue
            }
            return@withContext result.copy(
                ok = false,
                finalUrl = currentUrl,
                redirectCount = redirects,
                redirectChain = chain.toList()
            )
        }
        StoreUrlPreflightResult(
            ok = false,
            finalUrl = currentUrl,
            httpCode = 310,
            redirectCount = redirects,
            redirectChain = chain.toList(),
            errorMessage = "Çok fazla HTTP yönlendirmesi ($redirects)."
        )
    }

    private fun probeUrlOnce(address: String, method: String): StoreUrlPreflightResult {
        val connection = try {
            (URL(address).openConnection() as HttpURLConnection).apply {
                requestMethod = method
                instanceFollowRedirects = false
                connectTimeout = 10_000
                readTimeout = 12_000
                setRequestProperty("User-Agent", "My-App-Store-Android/1.0")
                if (method == "GET") {
                    setRequestProperty("Range", "bytes=0-0")
                }
            }
        } catch (error: Exception) {
            return StoreUrlPreflightResult(
                ok = false,
                finalUrl = null,
                httpCode = 0,
                redirectCount = 0,
                errorMessage = "URL bağlantı hatası: ${error.message ?: error.javaClass.simpleName}"
            )
        }
        return try {
            val code = connection.responseCode
            lastHttpCode = code
            val location = connection.getHeaderField("Location")?.let { raw ->
                try { URL(URL(address), raw).toString() } catch (_: Exception) { raw }
            }
            val length = connection.contentLengthLong
            StoreUrlPreflightResult(
                ok = code in 200..299,
                finalUrl = location ?: address,
                httpCode = code,
                redirectCount = 0,
                contentLength = length,
                errorMessage = if (code in 200..299 || code in listOf(301, 302, 303, 307, 308)) {
                    null
                } else {
                    "HTTP $code yanıtı alındı"
                }
            )
        } catch (error: Exception) {
            lastHttpCode = 0
            StoreUrlPreflightResult(
                ok = false,
                finalUrl = null,
                httpCode = 0,
                redirectCount = 0,
                errorMessage = "Ağ hatası: ${error.message ?: error.javaClass.simpleName}"
            )
        } finally {
            connection.disconnect()
        }
    }

    /** app-catalog.json içindeki versionCode/versionName ile GitHub indirme URL'si üretir. */
    private fun releaseFromCatalogHints(item: JSONObject, repository: String, assetName: String): StoreRelease? {
        val versionCode = item.optInt("versionCode", 0)
        val versionName = item.optString("versionName").trim()
        if (versionCode <= 0 || versionName.isBlank()) return null
        val tag = if (versionName.startsWith("v")) versionName else "v$versionName"
        val url = "https://github.com/$repository/releases/download/$tag/$assetName"
        return StoreRelease(
            versionCode = versionCode,
            versionName = versionName.removePrefix("v"),
            downloadUrl = url,
            sha256 = null,
            assetName = assetName,
            resolvedFromApi = false
        )
    }

    suspend fun loadReleaseHistory(repository: String): List<StoreReleaseHistory> =
        withContext(Dispatchers.IO) {
            lastReleaseHistoryError = null
            fetchReleaseHistory(repository)
        }

    private fun releaseToJson(r: StoreRelease): JSONObject =
        JSONObject()
            .put("versionCode", r.versionCode)
            .put("versionName", r.versionName)
            .put("downloadUrl", r.downloadUrl)
            .put("sha256", r.sha256 ?: JSONObject.NULL)
            .put("assetName", r.assetName)
            .put("resolvedFromApi", r.resolvedFromApi)

    private fun jsonToRelease(o: JSONObject): StoreRelease? {
        return try {
            val url = o.optString("downloadUrl")
            if (!url.startsWith("https://")) {
                null
            } else {
                StoreRelease(
                    versionCode = o.getInt("versionCode"),
                    versionName = o.optString("versionName"),
                    downloadUrl = url,
                    sha256 = o.optString("sha256").takeIf { it.length == 64 },
                    assetName = o.optString("assetName"),
                    resolvedFromApi = o.optBoolean("resolvedFromApi", false)
                )
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun loadCachedReleases(context: Context): JSONObject {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_RELEASES, "{}") ?: "{}"
        return try {
            JSONObject(raw)
        } catch (_: Exception) {
            JSONObject()
        }
    }

    private fun saveCachedReleases(context: Context, releases: JSONObject) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_RELEASES, releases.toString())
            .apply()
    }

    private fun fetchReleaseHistory(repository: String): List<StoreReleaseHistory> {
        val apiResponse = getTextOrNull(
            "https://api.github.com/repos/$repository/releases?per_page=10",
            forGithubApi = true
        )
        if (apiResponse != null) {
            try {
                val releases = JSONArray(apiResponse)
                val parsed = (0 until releases.length()).map { index ->
                    val item = releases.getJSONObject(index)
                    val rawDate = item.optString("published_at")
                    val date = rawDate.takeIf { it.length >= 10 && it[4] == '-' && it[7] == '-' }
                        ?.take(10).orEmpty()
                    StoreReleaseHistory(
                        item.optString("tag_name").removePrefix("v"),
                        date,
                        item.optString("body").trim()
                    )
                }
                if (parsed.isNotEmpty()) return parsed
            } catch (_: Exception) {
                // Fall through to the public Releases Atom feed.
            }
        }

        // The public Atom feed is independent of the REST releases endpoint and does not
        // consume the unauthenticated REST API rate limit.
        val atom = getTextOrNull(
            "https://github.com/$repository/releases.atom",
            forGithubApi = false
        )
        if (!atom.isNullOrBlank()) {
            val entries = Regex(
                """(?is)<entry\b[^>]*>(.*?)</entry>"""
            ).findAll(atom).mapNotNull { match ->
                val entry = match.groupValues[1]
                fun field(name: String): String {
                    val raw = Regex(
                        """(?is)<$name\b[^>]*>(.*?)</$name>"""
                    ).find(entry)?.groupValues?.getOrNull(1).orEmpty()
                    return raw.replace("<![CDATA[", "").replace("]]>", "")
                        .replace("&lt;", "<").replace("&gt;", ">")
                        .replace("&quot;", "\\\"").replace("&apos;", "'")
                        .replace("&amp;", "&").trim()
                }
                val tag = field("title").removePrefix("v").trim()
                if (tag.isBlank()) return@mapNotNull null
                val rawDate = field("published").ifBlank { field("updated") }
                val date = rawDate.takeIf { it.length >= 10 }?.take(10).orEmpty()
                val notes = field("content").replace(Regex("""(?is)<[^>]+>"""), " ")
                    .replace(Regex("""\s+"""), " ").trim()
                StoreReleaseHistory(tag, date, notes)
            }.take(10).toList()
            if (entries.isNotEmpty()) {
                lastReleaseHistoryError = null
                return entries
            }
        }

        lastReleaseHistoryError = when (lastHttpCode) {
            403, 429 -> "GitHub API sınırı doldu; release geçmişi şu anda alınamıyor."
            404 -> "GitHub Release geçmişi 404 döndürdü. Depo yayını veya GitHub erişimi kontrol edilmeli."
            0 -> "GitHub'a bağlanılamadı; release geçmişi çevrimdışı."
            else -> "Release geçmişi alınamadı (HTTP $lastHttpCode)."
        }
        return emptyList()
    }

    private fun fetchLatestRelease(
        repository: String,
        assetName: String,
        aliases: List<String>,
        catalogVersionCode: Int,
        catalogVersionName: String
    ): StoreRelease? {
        val latest = getTextOrNull(
            "https://api.github.com/repos/$repository/releases/latest",
            forGithubApi = true
        )
        parseReleaseAsset(latest, assetName, aliases, catalogVersionCode, catalogVersionName)?.let { return it }

        val response = getTextOrNull(
            "https://api.github.com/repos/$repository/releases?per_page=15",
            forGithubApi = true
        ) ?: return null
        return try {
            val releases = JSONArray(response)
            (0 until releases.length()).asSequence()
                .map { releases.getJSONObject(it) }
                .filterNot { it.optBoolean("draft", false) }
                .mapNotNull { parseReleaseAsset(it, assetName, aliases, catalogVersionCode, catalogVersionName) }
                .firstOrNull()
        } catch (_: Exception) {
            null
        }
    }

    private fun parseReleaseAsset(
        response: String?,
        assetName: String,
        aliases: List<String>,
        catalogVersionCode: Int,
        catalogVersionName: String
    ): StoreRelease? {
        if (response.isNullOrBlank()) return null
        return try {
            parseReleaseAsset(JSONObject(response), assetName, aliases, catalogVersionCode, catalogVersionName)
        } catch (_: Exception) {
            null
        }
    }

    private fun parseReleaseAsset(
        release: JSONObject,
        assetName: String,
        aliases: List<String>,
        catalogVersionCode: Int,
        catalogVersionName: String
    ): StoreRelease? {
        return try {
            val tag = release.optString("tag_name")
            val versionCode = resolveReleaseVersionCode(
                tag,
                catalogVersionName,
                catalogVersionCode,
                release.optString("body")
            ) ?: return null
            val assets = release.optJSONArray("assets") ?: return null
            val assetList = (0 until assets.length()).map { assets.getJSONObject(it) }
            val matchedName = selectMatchingAssetName(
                availableAssetNames = assetList.map { it.optString("name") },
                primaryAssetName = assetName,
                aliases = aliases
            ) ?: return null
            val asset = assetList.firstOrNull { it.optString("name") == matchedName } ?: return null
            val url = asset.optString("browser_download_url")
            if (!url.startsWith("https://")) return null
            val digest = asset.optString("digest").removePrefix("sha256:").takeIf { it.length == 64 }
            StoreRelease(
                versionCode = versionCode,
                versionName = tag.removePrefix("v"),
                downloadUrl = url,
                sha256 = digest,
                assetName = matchedName,
                resolvedFromApi = true
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun mapNetworkError(error: IOException): IOException {
        val code = lastHttpCode
        val message = when (code) {
            403, 429 -> "GitHub istek sınırı (HTTP $code). Birkaç dakika sonra YENİLE."
            0 -> "Ağ hatası: ${error.message ?: "bağlantı yok"}. İnterneti kontrol et."
            else -> error.message ?: "GitHub yanıt vermedi (HTTP $code)."
        }
        lastErrorHint = message
        return IOException(message, error)
    }

    private fun getText(url: String, forGithubApi: Boolean): String =
        getTextOrNull(url, forGithubApi)
            ?: throw IOException(
                if (lastHttpCode == 403 || lastHttpCode == 429) {
                    "GitHub istek sınırı (HTTP $lastHttpCode). Birkaç dakika sonra YENİLE."
                } else {
                    "Katalog veya GitHub servisi yanıt vermedi (HTTP $lastHttpCode)."
                }
            )

    private fun getTextOrNull(address: String, forGithubApi: Boolean): String? {
        val connection = (URL(address).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 12_000
            readTimeout = 18_000
            setRequestProperty("User-Agent", "My-App-Store-Android/1.0")
            if (!forGithubApi) {
                setRequestProperty("Cache-Control", "no-cache, no-store, max-age=0")
                setRequestProperty("Pragma", "no-cache")
            }
            if (forGithubApi) {
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            } else {
                setRequestProperty("Accept", "application/json, text/plain, */*")
            }
        }
        try {
            val code = connection.responseCode
            lastHttpCode = code
            return when (code) {
                in 200..299 -> connection.inputStream.bufferedReader().use { it.readText() }
                HttpURLConnection.HTTP_NOT_FOUND,
                HttpURLConnection.HTTP_FORBIDDEN,
                429 -> {
                    lastErrorHint = "GitHub HTTP $code"
                    null
                }
                else -> {
                    lastErrorHint = "GitHub HTTP $code"
                    null
                }
            }
        } catch (error: Exception) {
            lastHttpCode = 0
            lastErrorHint = error.message
            return null
        } finally {
            connection.disconnect()
        }
    }
}
