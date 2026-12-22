package com.alger.music.data.network

import com.alger.music.data.model.Album
import com.alger.music.data.model.ApiMode
import com.alger.music.data.model.AppSettings
import com.alger.music.data.model.Artist
import com.alger.music.data.model.AudioQuality
import com.alger.music.data.model.BannerItem
import com.alger.music.data.model.HotSearchItem
import com.alger.music.data.model.LyricsData
import com.alger.music.data.model.Playlist
import com.alger.music.data.model.SearchResult
import com.alger.music.data.model.Song
import com.alger.music.data.model.UserProfile
import com.alger.music.data.repository.LyricParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.URLEncoder

data class QrLoginCheckResult(
    val code: Int,
    val message: String,
    val cookie: String? = null
)

private data class OfficialUrlResult(
    val url: String,
    val isTrial: Boolean
)

/**
 * 混合模式音乐 API 客户端：
 * - DIRECT: 客户端直连网易云 WEAPI / EAPI 接口，开箱即用
 * - REMOTE: 连接用户自建的 NeteaseCloudMusicApi / AlgerMusicPlayer 本地或远程服务
 * - HYBRID: 优先使用已配置的远程服务（若未配置则走直连），失败时自动回退
 */
class MusicApiClient(
    private val okHttpClient: OkHttpClient,
    private val json: Json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }
) {
    private val musicUnblocker = MusicUnblocker(okHttpClient, json)

    private val desktopUserAgent =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    private fun extractCookieValue(cookie: String, name: String): String {
        val match = Regex("(?:^|;\\s*)${Regex.escape(name)}=([^;]+)").find(cookie)
        return match?.groupValues?.get(1)?.trim().orEmpty()
    }

    private fun extractCsrf(cookie: String): String = extractCookieValue(cookie, "__csrf")

    private fun deduplicateCookies(headers: List<String>): String {
        val cookieMap = linkedMapOf<String, String>()
        for (header in headers) {
            val pair = header.substringBefore(';').trim()
            val eqIndex = pair.indexOf('=')
            if (eqIndex <= 0) continue
            val key = pair.substring(0, eqIndex).trim()
            val value = pair.substring(eqIndex + 1).trim()
            if (key.isNotEmpty() && value.isNotEmpty()) {
                cookieMap[key] = value
            }
        }
        return cookieMap.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    private fun normalizeBaseUrl(raw: String): String {
        val trimmed = raw.trim().trimEnd('/')
        if (trimmed.isEmpty()) return ""
        return if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            trimmed
        } else {
            "http://$trimmed"
        }
    }

    private fun shouldTryRemote(settings: AppSettings): Boolean {
        val url = normalizeBaseUrl(settings.remoteApiUrl)
        return when (settings.apiMode) {
            ApiMode.DIRECT -> false
            ApiMode.REMOTE -> url.isNotEmpty()
            ApiMode.HYBRID -> url.isNotEmpty()
        }
    }

    private fun shouldFallbackDirect(settings: AppSettings): Boolean {
        return settings.apiMode != ApiMode.REMOTE
    }

    private suspend fun <T> executeDual(
        settings: AppSettings,
        remoteCall: suspend (baseUrl: String) -> T,
        directCall: suspend () -> T
    ): Result<T> = withContext(Dispatchers.IO) {
        val baseUrl = normalizeBaseUrl(settings.remoteApiUrl)
        if (shouldTryRemote(settings)) {
            val remoteResult = runCatching { remoteCall(baseUrl) }
            if (remoteResult.isSuccess) return@withContext remoteResult
            if (!shouldFallbackDirect(settings)) return@withContext remoteResult
        } else if (settings.apiMode == ApiMode.REMOTE) {
            return@withContext Result.failure(IllegalStateException("请先在设置中填写远程 API 地址"))
        }
        runCatching { directCall() }
    }

    private fun remoteGetJson(
        baseUrl: String,
        path: String,
        params: Map<String, String> = emptyMap(),
        cookie: String = ""
    ): JsonObject {
        val urlBuilder = (baseUrl + path).toHttpUrlOrNull()?.newBuilder()
            ?: throw IOException("无效的远程服务地址: $baseUrl")
        params.forEach { (k, v) -> urlBuilder.addQueryParameter(k, v) }
        urlBuilder.addQueryParameter("timestamp", System.currentTimeMillis().toString())
        val requestBuilder = Request.Builder()
            .url(urlBuilder.build())
            .header("User-Agent", desktopUserAgent)
            .get()
        if (cookie.isNotBlank()) {
            requestBuilder.header("Cookie", cookie)
        }
        okHttpClient.newCall(requestBuilder.build()).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw IOException("远程服务返回 HTTP ${resp.code}")
            return json.parseToJsonElement(body).jsonObject
        }
    }

    private fun weapiPostJson(
        path: String,
        body: JsonObject,
        cookie: String = ""
    ): Pair<JsonObject, List<String>> {
        val csrf = extractCsrf(cookie)
        val payloadObj = if (csrf.isNotEmpty() && !body.containsKey("csrf_token")) {
            buildJsonObject {
                body.forEach { (k, v) -> put(k, v) }
                put("csrf_token", csrf)
            }
        } else {
            body
        }
        val encrypted = NeteaseCrypto.weapi(payloadObj.toString())
        val formBody = FormBody.Builder()
            .add("params", encrypted.params)
            .add("encSecKey", encrypted.encSecKey)
            .build()
        val url = "https://music.163.com/weapi$path" +
            if (csrf.isNotEmpty()) "?csrf_token=$csrf" else ""
        val reqCookie = buildString {
            if (cookie.isNotBlank()) {
                append(cookie.trim().trimEnd(';'))
                append("; ")
            }
            append("os=pc; appver=2.9.7; channel=netease; osver=Microsoft-Windows-10-Professional-build-19041-64bit")
        }
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", desktopUserAgent)
            .header("Referer", "https://music.163.com/")
            .header("Origin", "https://music.163.com")
            .header("Content-Type", "application/x-www-form-urlencoded")
            .header("Cookie", reqCookie)
            .post(formBody)
            .build()
        okHttpClient.newCall(request).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw IOException("直连请求失败 HTTP ${resp.code}")
            val cookies = resp.headers("Set-Cookie")
            return json.parseToJsonElement(text).jsonObject to cookies
        }
    }

    private fun eapiPostJson(
        eapiPath: String,
        encryptPath: String,
        body: JsonObject,
        cookie: String = ""
    ): JsonObject {
        val musicU = extractCookieValue(cookie, "MUSIC_U")
        val csrf = extractCsrf(cookie)
        val headerObj = buildJsonObject {
            put("osver", "undefined")
            put("deviceId", "alger-android-client")
            put("appver", "8.9.75")
            put("versioncode", "140")
            put("os", "android")
            put("channel", "netease")
            put("requestId", "${System.currentTimeMillis()}_0001")
            if (musicU.isNotEmpty()) put("MUSIC_U", musicU)
            if (csrf.isNotEmpty()) put("__csrf", csrf)
        }
        val fullPayload = buildJsonObject {
            body.forEach { (k, v) -> put(k, v) }
            put("header", headerObj.toString())
        }
        val encryptedParams = NeteaseCrypto.eapi(encryptPath, fullPayload.toString())
        val formBody = FormBody.Builder()
            .add("params", encryptedParams)
            .build()
        val reqCookie = buildString {
            if (cookie.isNotBlank()) {
                append(cookie.trim().trimEnd(';'))
                append("; ")
            }
            append("os=android; appver=8.9.75; channel=netease")
        }
        val request = Request.Builder()
            .url("https://interface3.music.163.com/eapi$eapiPath")
            .header("User-Agent", desktopUserAgent)
            .header("Referer", "https://music.163.com/")
            .header("Content-Type", "application/x-www-form-urlencoded")
            .header("Cookie", reqCookie)
            .post(formBody)
            .build()
        okHttpClient.newCall(request).execute().use { resp ->
            val bytes = resp.body?.bytes() ?: ByteArray(0)
            if (!resp.isSuccessful) throw IOException("EAPI 请求失败 HTTP ${resp.code}")
            val text = try {
                NeteaseCrypto.eapiDecrypt(bytes)
            } catch (_: Exception) {
                String(bytes, Charsets.UTF_8)
            }
            return json.parseToJsonElement(text).jsonObject
        }
    }

    suspend fun testRemoteServer(rawUrl: String): Result<String> = withContext(Dispatchers.IO) {
        val baseUrl = normalizeBaseUrl(rawUrl)
        if (baseUrl.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("请输入有效的服务地址"))
        }
        runCatching {
            val res = remoteGetJson(baseUrl, "/banner", mapOf("type" to "2"))
            val code = res["code"]?.jsonPrimitive?.intOrNull ?: 0
            if (code == 200) {
                "连接成功（服务响应正常）"
            } else {
                "服务已响应，但状态码为 $code"
            }
        }
    }

    suspend fun getBanners(settings: AppSettings, cookie: String): Result<List<BannerItem>> =
        executeDual(
            settings = settings,
            remoteCall = { base ->
                val root = remoteGetJson(base, "/banner", mapOf("type" to "2"), cookie)
                parseBanners(root["banners"]?.jsonArray)
            },
            directCall = {
                val (root, _) = weapiPostJson(
                    "/v2/banner/get",
                    buildJsonObject { put("clientType", "android") },
                    cookie
                )
                parseBanners(root["banners"]?.jsonArray)
            }
        )

    suspend fun getPersonalizedPlaylists(
        settings: AppSettings,
        limit: Int = 18,
        cookie: String = ""
    ): Result<List<Playlist>> = executeDual(
        settings = settings,
        remoteCall = { base ->
            val root = remoteGetJson(base, "/personalized", mapOf("limit" to limit.toString()), cookie)
            parseSimplePlaylists(root["result"]?.jsonArray)
        },
        directCall = {
            val (root, _) = weapiPostJson(
                "/personalized/playlist",
                buildJsonObject {
                    put("limit", limit)
                    put("total", true)
                    put("n", 1000)
                },
                cookie
            )
            parseSimplePlaylists(root["result"]?.jsonArray)
        }
    )

    suspend fun getPersonalizedNewSongs(
        settings: AppSettings,
        limit: Int = 15,
        cookie: String = ""
    ): Result<List<Song>> = executeDual(
        settings = settings,
        remoteCall = { base ->
            val root = remoteGetJson(base, "/personalized/newsong", mapOf("limit" to limit.toString()), cookie)
            parseNewSongs(root["result"]?.jsonArray)
        },
        directCall = {
            val (root, _) = weapiPostJson(
                "/personalized/newsong",
                buildJsonObject {
                    put("type", "recommend")
                    put("limit", limit)
                    put("areaId", 0)
                },
                cookie
            )
            parseNewSongs(root["result"]?.jsonArray)
        }
    )

    suspend fun getTopLists(settings: AppSettings, cookie: String = ""): Result<List<Playlist>> =
        executeDual(
            settings = settings,
            remoteCall = { base ->
                val root = remoteGetJson(base, "/toplist", emptyMap(), cookie)
                parsePlaylistList(root["list"]?.jsonArray)
            },
            directCall = {
                val (root, _) = weapiPostJson("/toplist", buildJsonObject {}, cookie)
                parsePlaylistList(root["list"]?.jsonArray)
            }
        )

    suspend fun getDailyRecommendSongs(settings: AppSettings, cookie: String): Result<List<Song>> =
        executeDual(
            settings = settings,
            remoteCall = { base ->
                val root = remoteGetJson(base, "/recommend/songs", emptyMap(), cookie)
                val data = root["data"]?.jsonObject
                parseSongs(data?.get("dailySongs")?.jsonArray)
            },
            directCall = {
                val (root, _) = weapiPostJson(
                    "/v3/discovery/recommend/songs",
                    buildJsonObject {},
                    cookie
                )
                val data = root["data"]?.jsonObject
                parseSongs(data?.get("dailySongs")?.jsonArray)
            }
        )

    suspend fun getPlaylistDetail(
        settings: AppSettings,
        playlistId: Long,
        cookie: String = ""
    ): Result<Playlist> = executeDual(
        settings = settings,
        remoteCall = { base ->
            val root = remoteGetJson(
                base,
                "/playlist/detail",
                mapOf("id" to playlistId.toString()),
                cookie
            )
            val playlistObj = root["playlist"]?.jsonObject
                ?: throw IOException("歌单数据为空")
            val parsed = parsePlaylistDetail(playlistObj)
            if (parsed.tracks.isEmpty() && parsed.trackCount > 0) {
                val trackIds = playlistObj["trackIds"]?.jsonArray
                    ?.mapNotNull { it.jsonObject["id"]?.jsonPrimitive?.longOrNull }
                    ?.take(100)
                    .orEmpty()
                if (trackIds.isNotEmpty()) {
                    val songs = getSongsDetailDirectOrRemote(settings, trackIds, cookie)
                    return@executeDual parsed.copy(tracks = songs)
                }
            }
            parsed
        },
        directCall = {
            val (root, _) = weapiPostJson(
                "/v6/playlist/detail",
                buildJsonObject {
                    put("id", playlistId)
                    put("n", 1000)
                    put("s", 8)
                },
                cookie
            )
            val playlistObj = root["playlist"]?.jsonObject
                ?: throw IOException("歌单数据为空")
            val parsed = parsePlaylistDetail(playlistObj)
            val trackIds = playlistObj["trackIds"]?.jsonArray
                ?.mapNotNull { it.jsonObject["id"]?.jsonPrimitive?.longOrNull }
                ?.take(100)
                .orEmpty()
            if (trackIds.size > parsed.tracks.size) {
                val fullTracks = runCatching { fetchSongsByIdsDirect(trackIds, cookie) }
                    .getOrDefault(parsed.tracks)
                parsed.copy(tracks = fullTracks)
            } else {
                parsed
            }
        }
    )

    suspend fun getAlbumDetail(
        settings: AppSettings,
        albumId: Long,
        cookie: String = ""
    ): Result<Playlist> = executeDual(
        settings = settings,
        remoteCall = { base ->
            val root = remoteGetJson(base, "/album", mapOf("id" to albumId.toString()), cookie)
            parseAlbumAsPlaylist(root)
        },
        directCall = {
            val (root, _) = weapiPostJson(
                "/v1/album/$albumId",
                buildJsonObject {},
                cookie
            )
            parseAlbumAsPlaylist(root)
        }
    )

    private fun getSongsDetailDirectOrRemote(
        settings: AppSettings,
        ids: List<Long>,
        cookie: String
    ): List<Song> {
        val base = normalizeBaseUrl(settings.remoteApiUrl)
        if (shouldTryRemote(settings)) {
            val res = runCatching {
                val root = remoteGetJson(base, "/song/detail", mapOf("ids" to ids.joinToString(",")), cookie)
                parseSongs(root["songs"]?.jsonArray)
            }
            if (res.isSuccess) return res.getOrThrow()
        }
        return fetchSongsByIdsDirect(ids, cookie)
    }

    private fun fetchSongsByIdsDirect(ids: List<Long>, cookie: String): List<Song> {
        if (ids.isEmpty()) return emptyList()
        val cParam = ids.joinToString(prefix = "[", postfix = "]") { "{\"id\":$it}" }
        val (root, _) = weapiPostJson(
            "/v3/song/detail",
            buildJsonObject { put("c", cParam) },
            cookie
        )
        return parseSongs(root["songs"]?.jsonArray)
    }

    suspend fun getHotSearch(settings: AppSettings, cookie: String = ""): Result<List<HotSearchItem>> =
        executeDual(
            settings = settings,
            remoteCall = { base ->
                val root = remoteGetJson(base, "/search/hot/detail", emptyMap(), cookie)
                root["data"]?.jsonArray?.mapNotNull { el ->
                    val obj = el.jsonObject
                    val kw = obj["searchWord"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                    HotSearchItem(
                        keyword = kw,
                        content = obj["content"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                        score = obj["score"]?.jsonPrimitive?.longOrNull ?: 0L
                    )
                }.orEmpty()
            },
            directCall = {
                val (root, _) = weapiPostJson("/search/hot", buildJsonObject { put("type", 1111) }, cookie)
                root["result"]?.jsonObject?.get("hots")?.jsonArray?.mapNotNull { el ->
                    val kw = el.jsonObject["first"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                    HotSearchItem(keyword = kw)
                }.orEmpty()
            }
        )

    suspend fun search(
        settings: AppSettings,
        keywords: String,
        cookie: String = ""
    ): Result<SearchResult> = withContext(Dispatchers.IO) {
        val songsRes = executeDual(
            settings = settings,
            remoteCall = { base ->
                val root = remoteGetJson(
                    base,
                    "/cloudsearch",
                    mapOf("keywords" to keywords, "type" to "1", "limit" to "30"),
                    cookie
                )
                parseSongs(root["result"]?.jsonObject?.get("songs")?.jsonArray)
            },
            directCall = {
                val (root, _) = weapiPostJson(
                    "/cloudsearch/get/web",
                    buildJsonObject {
                        put("s", keywords)
                        put("type", 1)
                        put("limit", 30)
                        put("offset", 0)
                        put("total", true)
                    },
                    cookie
                )
                parseSongs(root["result"]?.jsonObject?.get("songs")?.jsonArray)
            }
        )

        val playlistsRes = executeDual(
            settings = settings,
            remoteCall = { base ->
                val root = remoteGetJson(
                    base,
                    "/cloudsearch",
                    mapOf("keywords" to keywords, "type" to "1000", "limit" to "20"),
                    cookie
                )
                parsePlaylistList(root["result"]?.jsonObject?.get("playlists")?.jsonArray)
            },
            directCall = {
                val (root, _) = weapiPostJson(
                    "/cloudsearch/get/web",
                    buildJsonObject {
                        put("s", keywords)
                        put("type", 1000)
                        put("limit", 20)
                        put("offset", 0)
                    },
                    cookie
                )
                parsePlaylistList(root["result"]?.jsonObject?.get("playlists")?.jsonArray)
            }
        )

        val albumsRes = executeDual(
            settings = settings,
            remoteCall = { base ->
                val root = remoteGetJson(
                    base,
                    "/cloudsearch",
                    mapOf("keywords" to keywords, "type" to "10", "limit" to "20"),
                    cookie
                )
                parseAlbums(root["result"]?.jsonObject?.get("albums")?.jsonArray)
            },
            directCall = {
                val (root, _) = weapiPostJson(
                    "/cloudsearch/get/web",
                    buildJsonObject {
                        put("s", keywords)
                        put("type", 10)
                        put("limit", 20)
                        put("offset", 0)
                    },
                    cookie
                )
                parseAlbums(root["result"]?.jsonObject?.get("albums")?.jsonArray)
            }
        )

        if (songsRes.isFailure && playlistsRes.isFailure && albumsRes.isFailure) {
            return@withContext Result.failure(songsRes.exceptionOrNull() ?: IOException("搜索失败"))
        }

        Result.success(
            SearchResult(
                songs = songsRes.getOrDefault(emptyList()),
                playlists = playlistsRes.getOrDefault(emptyList()),
                albums = albumsRes.getOrDefault(emptyList())
            )
        )
    }

    private fun logUrl(msg: String) {
        runCatching { android.util.Log.d("AlgerUrl", msg) }
    }

    private fun parseOfficialUrlResult(root: JsonObject, expectedDurationMs: Long): OfficialUrlResult {
        val item = root["data"]?.jsonArray?.firstOrNull()?.jsonObject
            ?: throw IOException("未获取到播放地址")
        val url = item["url"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: throw IOException("该歌曲暂无可用直连音源")
        val freeTrialInfo = item["freeTrialInfo"]
        val hasTrialInfo = freeTrialInfo != null && freeTrialInfo !is JsonNull
        val timeMs = item["time"]?.jsonPrimitive?.longOrNull ?: 0L
        val isShortTrial = timeMs in 1L..45_000L && (expectedDurationMs == 0L || expectedDurationMs > 50_000L)
        val isTrial = hasTrialInfo || isShortTrial
        logUrl("official timeMs=$timeMs expectedMs=$expectedDurationMs hasTrialInfo=$hasTrialInfo isTrial=$isTrial")
        return OfficialUrlResult(url = ensureHttps(url), isTrial = isTrial)
    }

    suspend fun getSongUrl(
        settings: AppSettings,
        song: Song,
        cookie: String = ""
    ): Result<String> = withContext(Dispatchers.IO) {
        val quality = settings.audioQuality

        // 1. 按当前模式尝试获取官方播放地址（并检测是否为 30 秒试听）
        val primary = executeDual(
            settings = settings,
            remoteCall = { base ->
                val root = remoteGetJson(
                    base,
                    "/song/url/v1",
                    mapOf("id" to song.id.toString(), "level" to quality.apiLevel),
                    cookie
                )
                parseOfficialUrlResult(root, song.durationMs)
            },
            directCall = {
                val eapiRes = runCatching {
                    val eapiBody = buildJsonObject {
                        put("ids", "[${song.id}]")
                        put("level", quality.apiLevel)
                        put("encodeType", "flac")
                    }
                    val root = eapiPostJson(
                        eapiPath = "/song/enhance/player/url/v1",
                        encryptPath = "/api/song/enhance/player/url/v1",
                        body = eapiBody,
                        cookie = cookie
                    )
                    parseOfficialUrlResult(root, song.durationMs)
                }
                if (eapiRes.isSuccess) {
                    return@executeDual eapiRes.getOrThrow()
                }
                logUrl("eapi failed for ${song.name}: ${eapiRes.exceptionOrNull()?.message}, fallback weapi")
                val (root, _) = weapiPostJson(
                    "/song/enhance/player/url/v1",
                    buildJsonObject {
                        put("ids", "[${song.id}]")
                        put("level", quality.apiLevel)
                        put("encodeType", "flac")
                    },
                    cookie
                )
                parseOfficialUrlResult(root, song.durationMs)
            }
        )

        val officialResult = primary.getOrNull()
        if (officialResult != null && !officialResult.isTrial) {
            logUrl("hit=official_full song=${song.name}")
            return@withContext Result.success(officialResult.url)
        }

        // 2. 官方无 URL 或仅为 30 秒试听 → 优先尝试自定义解析接口
        val customResolver = normalizeBaseUrl(settings.customResolveUrl)
        if (customResolver.isNotEmpty()) {
            val resolved = runCatching { fetchFromCustomResolver(customResolver, song, quality) }
            if (resolved.isSuccess) {
                logUrl("hit=custom_resolver song=${song.name}")
                return@withContext resolved
            }
        }

        // 3. 尝试内置完整音源解锁（酷我直连 / GDStudio 备用）
        musicUnblocker.resolveFullTrackUrl(song, quality)?.let { (fullUrl, sourceName) ->
            logUrl("hit=unblock:$sourceName song=${song.name}")
            return@withContext Result.success(fullUrl)
        }

        // 4. 所有完整音源均失败时降级：优先返回官方试听地址，保证至少可播放
        if (officialResult != null) {
            logUrl("hit=official_trial_fallback song=${song.name}")
            return@withContext Result.success(officialResult.url)
        }

        // 5. 非 VIP 曲目尝试 outer mp3 地址兜底
        if (!song.isVip) {
            val fallbackUrl = "https://music.163.com/song/media/outer/url?id=${song.id}.mp3"
            return@withContext Result.success(fallbackUrl)
        }

        Result.failure(primary.exceptionOrNull() ?: IOException("未获取到完整播放地址"))
    }

    private fun fetchFromCustomResolver(
        resolverBaseUrl: String,
        song: Song,
        quality: AudioQuality
    ): String {
        val encodedName = URLEncoder.encode(song.name, "UTF-8")
        val targetUrl = if (resolverBaseUrl.contains("{id}")) {
            resolverBaseUrl
                .replace("{id}", song.id.toString())
                .replace("{name}", encodedName)
                .replace("{level}", quality.apiLevel)
        } else {
            val sep = if (resolverBaseUrl.contains("?")) "&" else "?"
            "$resolverBaseUrl${sep}id=${song.id}&level=${quality.apiLevel}"
        }
        val req = Request.Builder()
            .url(targetUrl)
            .header("User-Agent", desktopUserAgent)
            .get()
            .build()
        okHttpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("自定义解析接口返回 HTTP ${resp.code}")
            val text = resp.body?.string().orEmpty()
            val root = json.parseToJsonElement(text).jsonObject
            val url = root["url"]?.jsonPrimitive?.contentOrNull
                ?: root["data"]?.let { el ->
                    when (el) {
                        is JsonObject -> el["url"]?.jsonPrimitive?.contentOrNull
                        is JsonArray -> el.firstOrNull()?.jsonObject?.get("url")?.jsonPrimitive?.contentOrNull
                        is JsonPrimitive -> el.contentOrNull
                    }
                }
            return url?.takeIf { it.startsWith("http") } ?: throw IOException("自定义解析未返回有效 URL")
        }
    }

    suspend fun getLyrics(
        settings: AppSettings,
        songId: Long,
        cookie: String = ""
    ): Result<LyricsData> = executeDual(
        settings = settings,
        remoteCall = { base ->
            val root = remoteGetJson(base, "/lyric", mapOf("id" to songId.toString()), cookie)
            val lrc = root["lrc"]?.jsonObject?.get("lyric")?.jsonPrimitive?.contentOrNull
            val tlrc = root["tlyric"]?.jsonObject?.get("lyric")?.jsonPrimitive?.contentOrNull
            LyricParser.parse(lrc, tlrc)
        },
        directCall = {
            val (root, _) = weapiPostJson(
                "/song/lyric",
                buildJsonObject {
                    put("id", songId)
                    put("lv", -1)
                    put("kv", -1)
                    put("tv", -1)
                },
                cookie
            )
            val lrc = root["lrc"]?.jsonObject?.get("lyric")?.jsonPrimitive?.contentOrNull
            val tlrc = root["tlyric"]?.jsonObject?.get("lyric")?.jsonPrimitive?.contentOrNull
            LyricParser.parse(lrc, tlrc)
        }
    )

    suspend fun createQrKey(settings: AppSettings): Result<String> = executeDual(
        settings = settings,
        remoteCall = { base ->
            val root = remoteGetJson(base, "/login/qr/key")
            root["data"]?.jsonObject?.get("unikey")?.jsonPrimitive?.contentOrNull
                ?: throw IOException("生成二维码 key 失败")
        },
        directCall = {
            val (root, _) = weapiPostJson(
                "/login/qrcode/unikey",
                buildJsonObject { put("type", 1) }
            )
            root["unikey"]?.jsonPrimitive?.contentOrNull
                ?: root["data"]?.jsonObject?.get("unikey")?.jsonPrimitive?.contentOrNull
                ?: throw IOException("生成二维码 key 失败")
        }
    )

    suspend fun checkQrStatus(settings: AppSettings, unikey: String): Result<QrLoginCheckResult> =
        executeDual(
            settings = settings,
            remoteCall = { base ->
                val root = remoteGetJson(base, "/login/qr/check", mapOf("key" to unikey))
                val code = root["code"]?.jsonPrimitive?.intOrNull ?: 0
                val msg = root["message"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val cookie = root["cookie"]?.jsonPrimitive?.contentOrNull
                QrLoginCheckResult(code, msg, cookie)
            },
            directCall = {
                val (root, setCookies) = weapiPostJson(
                    "/login/qrcode/client/login",
                    buildJsonObject {
                        put("key", unikey)
                        put("type", 1)
                    }
                )
                val code = root["code"]?.jsonPrimitive?.intOrNull ?: 0
                val msg = root["message"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val cookie = if (code == 803) {
                    deduplicateCookies(setCookies)
                } else {
                    null
                }
                QrLoginCheckResult(code, msg, cookie)
            }
        )

    suspend fun getUserAccount(settings: AppSettings, cookie: String): Result<UserProfile> =
        executeDual(
            settings = settings,
            remoteCall = { base ->
                val root = remoteGetJson(base, "/user/account", emptyMap(), cookie)
                parseUserProfile(root)
            },
            directCall = {
                val (root, _) = weapiPostJson("/w/nuser/account/get", buildJsonObject {}, cookie)
                parseUserProfile(root)
            }
        )

    suspend fun getUserPlaylists(
        settings: AppSettings,
        userId: Long,
        cookie: String
    ): Result<List<Playlist>> = executeDual(
        settings = settings,
        remoteCall = { base ->
            val root = remoteGetJson(
                base,
                "/user/playlist",
                mapOf("uid" to userId.toString(), "limit" to "50"),
                cookie
            )
            parsePlaylistList(root["playlist"]?.jsonArray)
        },
        directCall = {
            val (root, _) = weapiPostJson(
                "/user/playlist",
                buildJsonObject {
                    put("uid", userId)
                    put("limit", 50)
                    put("offset", 0)
                    put("includeVideo", true)
                },
                cookie
            )
            parsePlaylistList(root["playlist"]?.jsonArray)
        }
    )

    suspend fun likeSongRemote(
        settings: AppSettings,
        songId: Long,
        like: Boolean,
        cookie: String
    ): Result<Boolean> = executeDual(
        settings = settings,
        remoteCall = { base ->
            val root = remoteGetJson(
                base,
                "/like",
                mapOf("id" to songId.toString(), "like" to like.toString()),
                cookie
            )
            (root["code"]?.jsonPrimitive?.intOrNull ?: 0) == 200
        },
        directCall = {
            val (root, _) = weapiPostJson(
                "/radio/like",
                buildJsonObject {
                    put("trackId", songId)
                    put("like", like)
                    put("alg", "itembased")
                    put("time", 25)
                },
                cookie
            )
            (root["code"]?.jsonPrimitive?.intOrNull ?: 0) == 200
        }
    )

    private fun parseBanners(array: JsonArray?): List<BannerItem> =
        array?.mapNotNull { el ->
            val obj = el.jsonObject
            val image = obj["pic"]?.jsonPrimitive?.contentOrNull
                ?: obj["imageUrl"]?.jsonPrimitive?.contentOrNull
                ?: return@mapNotNull null
            BannerItem(
                imageUrl = ensureHttps(image),
                title = obj["typeTitle"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                targetId = obj["targetId"]?.jsonPrimitive?.longOrNull ?: 0L,
                targetType = obj["targetType"]?.jsonPrimitive?.intOrNull ?: 0,
                url = obj["url"]?.jsonPrimitive?.contentOrNull.orEmpty()
            )
        }.orEmpty()

    private fun parseSimplePlaylists(array: JsonArray?): List<Playlist> =
        array?.mapNotNull { el ->
            val obj = el.jsonObject
            val id = obj["id"]?.jsonPrimitive?.longOrNull ?: return@mapNotNull null
            Playlist(
                id = id,
                name = obj["name"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                coverUrl = ensureHttps(
                    obj["picUrl"]?.jsonPrimitive?.contentOrNull
                        ?: obj["coverImgUrl"]?.jsonPrimitive?.contentOrNull
                        ?: ""
                ),
                playCount = obj["playCount"]?.jsonPrimitive?.longOrNull ?: 0L,
                trackCount = obj["trackCount"]?.jsonPrimitive?.intOrNull ?: 0
            )
        }.orEmpty()

    private fun parsePlaylistList(array: JsonArray?): List<Playlist> =
        array?.mapNotNull { el ->
            val obj = el.jsonObject
            val id = obj["id"]?.jsonPrimitive?.longOrNull ?: return@mapNotNull null
            Playlist(
                id = id,
                name = obj["name"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                coverUrl = ensureHttps(
                    obj["coverImgUrl"]?.jsonPrimitive?.contentOrNull
                        ?: obj["picUrl"]?.jsonPrimitive?.contentOrNull
                        ?: ""
                ),
                description = obj["description"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                playCount = obj["playCount"]?.jsonPrimitive?.longOrNull ?: 0L,
                trackCount = obj["trackCount"]?.jsonPrimitive?.intOrNull ?: 0,
                creatorName = obj["creator"]?.jsonObject?.get("nickname")?.jsonPrimitive?.contentOrNull.orEmpty()
            )
        }.orEmpty()

    private fun parsePlaylistDetail(obj: JsonObject): Playlist {
        val id = obj["id"]?.jsonPrimitive?.longOrNull ?: 0L
        return Playlist(
            id = id,
            name = obj["name"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            coverUrl = ensureHttps(
                obj["coverImgUrl"]?.jsonPrimitive?.contentOrNull
                    ?: obj["picUrl"]?.jsonPrimitive?.contentOrNull
                    ?: ""
            ),
            description = obj["description"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            playCount = obj["playCount"]?.jsonPrimitive?.longOrNull ?: 0L,
            trackCount = obj["trackCount"]?.jsonPrimitive?.intOrNull ?: 0,
            creatorName = obj["creator"]?.jsonObject?.get("nickname")?.jsonPrimitive?.contentOrNull.orEmpty(),
            tracks = parseSongs(obj["tracks"]?.jsonArray)
        )
    }

    private fun parseAlbumAsPlaylist(root: JsonObject): Playlist {
        val albumObj = root["album"]?.jsonObject ?: throw IOException("专辑数据为空")
        val albumId = albumObj["id"]?.jsonPrimitive?.longOrNull ?: 0L
        val albumName = albumObj["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val picUrl = ensureHttps(albumObj["picUrl"]?.jsonPrimitive?.contentOrNull.orEmpty())
        val tracks = parseSongs(root["songs"]?.jsonArray).map {
            if (it.coverUrl.isBlank()) it.copy(album = it.album.copy(picUrl = picUrl)) else it
        }
        return Playlist(
            id = albumId,
            name = albumName,
            coverUrl = picUrl,
            description = albumObj["description"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            trackCount = tracks.size,
            creatorName = albumObj["artist"]?.jsonObject?.get("name")?.jsonPrimitive?.contentOrNull.orEmpty(),
            tracks = tracks
        )
    }

    private fun parseAlbums(array: JsonArray?): List<Album> =
        array?.mapNotNull { el ->
            val obj = el.jsonObject
            val id = obj["id"]?.jsonPrimitive?.longOrNull ?: return@mapNotNull null
            Album(
                id = id,
                name = obj["name"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                picUrl = ensureHttps(obj["picUrl"]?.jsonPrimitive?.contentOrNull.orEmpty())
            )
        }.orEmpty()

    private fun parseNewSongs(array: JsonArray?): List<Song> =
        array?.mapNotNull { el ->
            val obj = el.jsonObject
            val songObj = obj["song"]?.jsonObject ?: obj
            val id = obj["id"]?.jsonPrimitive?.longOrNull
                ?: songObj["id"]?.jsonPrimitive?.longOrNull
                ?: return@mapNotNull null
            val name = obj["name"]?.jsonPrimitive?.contentOrNull
                ?: songObj["name"]?.jsonPrimitive?.contentOrNull
                ?: "未知歌曲"
            val artistsArr = songObj["artists"]?.jsonArray ?: songObj["ar"]?.jsonArray
            val artists = artistsArr?.mapNotNull { a ->
                val ao = a.jsonObject
                Artist(
                    id = ao["id"]?.jsonPrimitive?.longOrNull ?: 0L,
                    name = ao["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                )
            }.orEmpty()
            val albumObj = songObj["album"]?.jsonObject ?: songObj["al"]?.jsonObject
            val cover = ensureHttps(
                obj["picUrl"]?.jsonPrimitive?.contentOrNull
                    ?: albumObj?.get("picUrl")?.jsonPrimitive?.contentOrNull
                    ?: ""
            )
            val fee = songObj["fee"]?.jsonPrimitive?.intOrNull ?: 0
            Song(
                id = id,
                name = name,
                artists = artists,
                album = Album(
                    id = albumObj?.get("id")?.jsonPrimitive?.longOrNull ?: 0L,
                    name = albumObj?.get("name")?.jsonPrimitive?.contentOrNull.orEmpty(),
                    picUrl = cover
                ),
                durationMs = songObj["duration"]?.jsonPrimitive?.longOrNull
                    ?: songObj["dt"]?.jsonPrimitive?.longOrNull
                    ?: 0L,
                isVip = fee == 1
            )
        }.orEmpty()

    private fun parseSongs(array: JsonArray?): List<Song> =
        array?.mapNotNull { el ->
            val obj = el.jsonObject
            val id = obj["id"]?.jsonPrimitive?.longOrNull ?: return@mapNotNull null
            val name = obj["name"]?.jsonPrimitive?.contentOrNull ?: "未知歌曲"
            val artistsArr = obj["ar"]?.jsonArray ?: obj["artists"]?.jsonArray
            val artists = artistsArr?.mapNotNull { a ->
                val ao = a.jsonObject
                Artist(
                    id = ao["id"]?.jsonPrimitive?.longOrNull ?: 0L,
                    name = ao["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                )
            }.orEmpty()
            val albumObj = obj["al"]?.jsonObject ?: obj["album"]?.jsonObject
            val fee = obj["fee"]?.jsonPrimitive?.intOrNull ?: 0
            Song(
                id = id,
                name = name,
                artists = artists,
                album = Album(
                    id = albumObj?.get("id")?.jsonPrimitive?.longOrNull ?: 0L,
                    name = albumObj?.get("name")?.jsonPrimitive?.contentOrNull.orEmpty(),
                    picUrl = ensureHttps(albumObj?.get("picUrl")?.jsonPrimitive?.contentOrNull.orEmpty())
                ),
                durationMs = obj["dt"]?.jsonPrimitive?.longOrNull
                    ?: obj["duration"]?.jsonPrimitive?.longOrNull
                    ?: 0L,
                isVip = fee == 1
            )
        }.orEmpty()

    private fun parseUserProfile(root: JsonObject): UserProfile {
        val profile = root["profile"]?.jsonObject
            ?: root["account"]?.jsonObject
            ?: throw IOException("未登录或 Cookie 已失效")
        val userId = profile["userId"]?.jsonPrimitive?.longOrNull
            ?: root["account"]?.jsonObject?.get("id")?.jsonPrimitive?.longOrNull
            ?: throw IOException("未获取到用户信息")
        if (userId <= 0L) throw IOException("未登录")
        return UserProfile(
            userId = userId,
            nickname = profile["nickname"]?.jsonPrimitive?.contentOrNull ?: "网易云用户",
            avatarUrl = ensureHttps(profile["avatarUrl"]?.jsonPrimitive?.contentOrNull.orEmpty()),
            signature = profile["signature"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            vipType = profile["vipType"]?.jsonPrimitive?.intOrNull ?: 0
        )
    }

    private fun ensureHttps(url: String): String {
        return if (url.startsWith("http://")) "https://" + url.removePrefix("http://") else url
    }
}
