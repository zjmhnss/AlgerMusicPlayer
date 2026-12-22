package com.alger.music.data.network

import com.alger.music.data.model.AudioQuality
import com.alger.music.data.model.Song
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import kotlin.math.abs

data class KuwoCandidate(
    val rid: String,
    val name: String,
    val artist: String,
    val durationSec: Int
)

data class MiguCandidate(
    val id: String,
    val name: String,
    val artist: String
)

data class KugouCandidate(
    val hash: String,
    val hash320: String,
    val sqHash: String,
    val albumId: String,
    val name: String,
    val artist: String,
    val durationSec: Int
)

/**
 * 客户端内置完整音源解锁器（对齐桌面端 AlgerMusicPlayer / @unblockneteasemusic/server）：
 * 按录音室原版优先顺序尝试：咪咕（Migu）→ 酷我（Kuwo）→ 酷狗（Kugou）→ GDStudio（pyncmd）。
 */
class MusicUnblocker(
    okHttpClient: OkHttpClient,
    private val json: Json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }
) {
    private val fastClient = okHttpClient.newBuilder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .build()

    private val gdClient = okHttpClient.newBuilder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(3, TimeUnit.SECONDS)
        .build()

    @Volatile
    private var gdCooldownUntilMs: Long = 0L

    fun resolveFullTrackUrl(song: Song, quality: AudioQuality): Pair<String, String>? {
        resolveFromMigu(song, quality)?.let { return it to "咪咕音源" }
        resolveFromKuwo(song, quality)?.let { return it to "酷我音源" }
        resolveFromKugou(song, quality)?.let { return it to "酷狗音源" }
        resolveFromGdStudio(song, quality)?.let { return it to "GD音源" }
        return null
    }

    fun resolveFromMigu(song: Song, quality: AudioQuality): String? {
        val query = buildSearchQuery(song)
        if (query.length < 2) return null

        val encoded = URLEncoder.encode(query, "UTF-8")
        val searchUrl =
            "https://pd.musicapp.migu.cn/MIGUM3.0/v1.0/content/search_all.do?text=$encoded&pageNo=1&pageSize=10&searchSwitch=%7B%22song%22:1%7D"

        val body = runCatching {
            val req = Request.Builder()
                .url(searchUrl)
                .header("User-Agent", "Mozilla/5.0")
                .get()
                .build()
            fastClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                resp.body?.string()
            }
        }.getOrNull() ?: return null

        val candidates = parseMiguSearchCandidates(body, json)
        val ranked = rankMiguCandidates(candidates, song).take(2)
        runCatching {
            android.util.Log.d(
                "AlgerUrl",
                "migu search='$query' parsed=${candidates.size} matched=${ranked.size}"
            )
        }
        if (ranked.isEmpty()) return null

        val toneFlags = when (quality) {
            AudioQuality.LOSSLESS -> listOf("SQ", "HQ", "PQ")
            AudioQuality.EXHIGH -> listOf("HQ", "PQ")
            AudioQuality.STANDARD -> listOf("PQ")
        }

        for (candidate in ranked) {
            for (tone in toneFlags) {
                val url = fetchMiguListenUrl(candidate.id, tone)
                if (url != null) {
                    runCatching {
                        android.util.Log.d(
                            "AlgerUrl",
                            "migu hit id=${candidate.id} name='${candidate.name}' tone=$tone"
                        )
                    }
                    return url
                }
            }
        }
        return null
    }

    private fun fetchMiguListenUrl(songId: String, toneFlag: String): String? {
        val apiUrl =
            "https://app.c.nf.migu.cn/MIGUM2.0/strategy/listen-url/v2.4?netType=01&resourceType=E&songId=${URLEncoder.encode(songId, "UTF-8")}&toneFlag=$toneFlag"
        return runCatching {
            val req = Request.Builder()
                .url(apiUrl)
                .header("channel", "014000D")
                .header("token", "")
                .header("aversionid", "")
                .header("User-Agent", "Mozilla/5.0")
                .get()
                .build()
            fastClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val text = resp.body?.string().orEmpty()
                val root = json.parseToJsonElement(text).jsonObject
                val data = root["data"] as? JsonObject ?: return@use null
                val playUrl = data["url"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                playUrl.takeIf { it.startsWith("http") }
            }
        }.getOrNull()
    }

    fun resolveFromKugou(song: Song, quality: AudioQuality): String? {
        val query = buildSearchQuery(song)
        if (query.length < 2) return null

        val encoded = URLEncoder.encode(query, "UTF-8")
        val searchUrl =
            "http://mobilecdn.kugou.com/api/v3/search/song?keyword=$encoded&page=1&pagesize=8&showtype=1"

        val body = runCatching {
            val req = Request.Builder()
                .url(searchUrl)
                .header("User-Agent", "Mozilla/5.0")
                .get()
                .build()
            fastClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                resp.body?.string()
            }
        }.getOrNull() ?: return null

        val candidates = parseKugouSearchCandidates(body, json)
        val ranked = rankKugouCandidates(candidates, song).take(2)
        runCatching {
            android.util.Log.d(
                "AlgerUrl",
                "kugou search='$query' parsed=${candidates.size} matched=${ranked.size}"
            )
        }
        if (ranked.isEmpty()) return null

        for (candidate in ranked) {
            val hashes = when (quality) {
                AudioQuality.LOSSLESS -> listOf(candidate.sqHash, candidate.hash320, candidate.hash)
                AudioQuality.EXHIGH -> listOf(candidate.hash320, candidate.hash)
                AudioQuality.STANDARD -> listOf(candidate.hash)
            }.filter { it.isNotBlank() }.distinct()

            for (hash in hashes) {
                val url = fetchKugouTrackUrl(hash, candidate.albumId)
                if (url != null) {
                    runCatching {
                        android.util.Log.d(
                            "AlgerUrl",
                            "kugou hit hash=$hash name='${candidate.name}' dur=${candidate.durationSec}s"
                        )
                    }
                    return url
                }
            }
        }
        return null
    }

    private fun fetchKugouTrackUrl(hash: String, albumId: String): String? {
        val key = NeteaseCrypto.md5Hex("${hash}kgcloudv2")
        val apiUrl =
            "http://trackercdn.kugou.com/i/v2/?key=$key&hash=$hash&appid=1005&pid=2&cmd=25&behavior=play&album_id=$albumId"
        return runCatching {
            val req = Request.Builder()
                .url(apiUrl)
                .header("User-Agent", "Mozilla/5.0")
                .get()
                .build()
            fastClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val text = resp.body?.string().orEmpty()
                val root = json.parseToJsonElement(text).jsonObject
                val urls = root["url"] as? JsonArray ?: return@use null
                urls.firstOrNull()?.jsonPrimitive?.contentOrNull
                    ?.trim()
                    ?.takeIf { it.startsWith("http") }
            }
        }.getOrNull()
    }

    fun resolveFromKuwo(song: Song, quality: AudioQuality): String? {
        val query = buildSearchQuery(song)
        if (query.length < 2) return null

        val encoded = URLEncoder.encode(query, "UTF-8")
        val searchUrl =
            "http://search.kuwo.cn/r.s?all=$encoded&ft=music&rformat=json&encoding=utf8&rn=15&pn=0"

        val body = runCatching {
            val req = Request.Builder()
                .url(searchUrl)
                .header("User-Agent", "Mozilla/5.0")
                .get()
                .build()
            fastClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                resp.body?.string()
            }
        }.getOrNull() ?: return null

        val candidates = parseKuwoSearchCandidates(body)
        val ranked = rankKuwoCandidates(candidates, song).take(3)
        runCatching {
            android.util.Log.d(
                "AlgerUrl",
                "kuwo search='$query' parsed=${candidates.size} matched=${ranked.size}"
            )
        }
        if (ranked.isEmpty()) return null

        val bitrates = when (quality) {
            AudioQuality.LOSSLESS -> listOf("2000kflac", "320kmp3")
            AudioQuality.EXHIGH -> listOf("320kmp3")
            AudioQuality.STANDARD -> listOf("128kmp3")
        }

        for (candidate in ranked) {
            for (br in bitrates) {
                val url = fetchKuwoMobiUrl(candidate.rid, br, song.durationMs)
                if (url != null) {
                    runCatching {
                        android.util.Log.d(
                            "AlgerUrl",
                            "kuwo hit rid=${candidate.rid} br=$br dur=${candidate.durationSec}s"
                        )
                    }
                    return url
                }
            }
            val antiUrl = fetchKuwoAntiUrl(candidate.rid)
            if (antiUrl != null) {
                runCatching {
                    android.util.Log.d(
                        "AlgerUrl",
                        "kuwo hit(anti) rid=${candidate.rid} dur=${candidate.durationSec}s"
                    )
                }
                return antiUrl
            }
        }
        return null
    }

    private fun fetchKuwoMobiUrl(rid: String, br: String, expectedDurationMs: Long): String? {
        val apiUrl =
            "http://mobi.kuwo.cn/mobi.s?f=web&source=kwplayer_ar_5.1.0.0_B_jiakong_vh.apk&type=convert_url_with_sign&rid=$rid&br=$br"
        return runCatching {
            val req = Request.Builder()
                .url(apiUrl)
                .header("User-Agent", "okhttp/3.10.0")
                .get()
                .build()
            fastClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val text = resp.body?.string().orEmpty()
                val root = json.parseToJsonElement(text).jsonObject
                val data = root["data"]?.jsonObject ?: return@use null
                val url = data["url"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                val durationSec = data["duration"]?.jsonPrimitive?.intOrNull ?: 0
                if (!url.startsWith("http")) return@use null
                if (expectedDurationMs > 60_000L && durationSec in 1..40) return@use null
                url
            }
        }.getOrNull()
    }

    private fun fetchKuwoAntiUrl(rid: String): String? {
        val apiUrl =
            "http://antiserver.kuwo.cn/anti.s?type=convert_url&rid=MUSIC_$rid&format=mp3&response=url"
        return runCatching {
            val req = Request.Builder()
                .url(apiUrl)
                .header("User-Agent", "okhttp/3.10.0")
                .get()
                .build()
            fastClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val url = resp.body?.string()?.trim().orEmpty()
                if (url.startsWith("http")) url else null
            }
        }.getOrNull()
    }

    fun resolveFromGdStudio(song: Song, quality: AudioQuality): String? {
        if (System.currentTimeMillis() < gdCooldownUntilMs) return null

        val query = buildSearchQuery(song)
        if (query.length < 2) return null

        val baseUrl = "https://music-api.gdstudio.xyz/api.php"
        val encoded = URLEncoder.encode(query, "UTF-8")
        val br = when (quality) {
            AudioQuality.LOSSLESS -> "999"
            AudioQuality.EXHIGH -> "320"
            AudioQuality.STANDARD -> "128"
        }
        val expectedArtists = song.artists.map { normalizeText(it.name) }.filter { it.isNotEmpty() }

        for (source in listOf("kuwo", "joox", "tidal", "netease")) {
            val searchUrl = "$baseUrl?types=search&source=$source&name=$encoded&count=5&pages=1"
            val matched = runCatching {
                val req = Request.Builder()
                    .url(searchUrl)
                    .header("User-Agent", "Mozilla/5.0")
                    .get()
                    .build()
                gdClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        if (resp.code >= 500 || resp.code == 403 || resp.code == 429) {
                            gdCooldownUntilMs = System.currentTimeMillis() + 10 * 60_000L
                        }
                        return@use null
                    }
                    val text = resp.body?.string().orEmpty()
                    val arr = json.parseToJsonElement(text) as? JsonArray ?: return@use null
                    arr.mapNotNull { el ->
                        val obj = el as? JsonObject ?: return@mapNotNull null
                        val id = obj["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                        val name = obj["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        if (!isNameMatched(song.name, name)) return@mapNotNull null
                        val artistText = when (val art = obj["artist"]) {
                            is JsonArray -> art.joinToString(" ") {
                                it.jsonPrimitive.contentOrNull.orEmpty()
                            }
                            else -> art?.jsonPrimitive?.contentOrNull.orEmpty()
                        }
                        if (!isArtistMatched(expectedArtists, artistText)) return@mapNotNull null
                        val itemSource = obj["source"]?.jsonPrimitive?.contentOrNull ?: source
                        id to itemSource
                    }.firstOrNull()
                }
            }.onFailure {
                gdCooldownUntilMs = System.currentTimeMillis() + 10 * 60_000L
            }.getOrNull()
            if (matched == null) {
                if (System.currentTimeMillis() < gdCooldownUntilMs) return null
                continue
            }

            val (trackId, trackSource) = matched
            val songUrl = "$baseUrl?types=url&source=$trackSource&id=$trackId&br=$br"
            val resolvedUrl = runCatching {
                val req = Request.Builder()
                    .url(songUrl)
                    .header("User-Agent", "Mozilla/5.0")
                    .get()
                    .build()
                gdClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    val text = resp.body?.string().orEmpty()
                    val obj = json.parseToJsonElement(text).jsonObject
                    obj["url"]?.jsonPrimitive?.contentOrNull
                        ?.replace("\\", "")
                        ?.takeIf { it.startsWith("http") }
                }
            }.getOrNull()
            if (resolvedUrl != null) return resolvedUrl
        }
        return null
    }

    private fun buildSearchQuery(song: Song): String {
        val artists = song.artists.joinToString(" ") { it.name }.trim()
        return "${song.name} $artists".trim()
    }

    companion object {
        private val ABSLIST_KEY_REGEX = Regex("(?:'|\")abslist(?:'|\")\\s*:\\s*\\[")
        private val RID_REGEX = Regex("(?:'|\")MUSICRID(?:'|\")\\s*:\\s*(?:'|\")MUSIC_(\\d+)(?:'|\")")
        private val SONGNAME_REGEX = Regex("(?:'|\")SONGNAME(?:'|\")\\s*:\\s*'((?:\\\\'|[^'])*)'|(?:'|\")SONGNAME(?:'|\")\\s*:\\s*\"((?:\\\\\"|[^\"])*)\"")
        private val NAME_REGEX = Regex("(?:'|\")NAME(?:'|\")\\s*:\\s*'((?:\\\\'|[^'])*)'|(?:'|\")NAME(?:'|\")\\s*:\\s*\"((?:\\\\\"|[^\"])*)\"")
        private val ARTIST_REGEX = Regex("(?:'|\")ARTIST(?:'|\")\\s*:\\s*'((?:\\\\'|[^'])*)'|(?:'|\")ARTIST(?:'|\")\\s*:\\s*\"((?:\\\\\"|[^\"])*)\"")
        private val DURATION_REGEX = Regex("(?:'|\")DURATION(?:'|\")\\s*:\\s*(?:'|\")?(\\d+)(?:'|\")?")
        private val NON_ALNUM_REGEX = Regex("[\\p{Punct}\\p{IsPunctuation}\\s]+")
        private val BRACKET_CONTENT_REGEX = Regex("[（(\\[【][^）)\\]】]*[）)\\]】]")
        private val SEVERE_VARIANT_KEYWORDS = listOf(
            "伴奏", "纯音乐", "instrumental", "消音", "ktv", "karaoke",
            "翻唱", "cover", "翻自", "铃声", "片段", "试听"
        )
        private val DJ_VARIANT_KEYWORDS = listOf(
            "dj", "remix", "电音", "慢摇", "加快", "加速", "降调", "升调"
        )
        private val LIVE_VARIANT_KEYWORDS = listOf(
            "live", "现场", "演唱会", "concert", "音乐节", "unplugged"
        )

        fun extractAbslistObjects(rawBody: String): List<String> {
            val startMatch = ABSLIST_KEY_REGEX.find(rawBody) ?: return emptyList()
            val arrayStartIndex = startMatch.range.last
            val objects = mutableListOf<String>()

            var inSingleQuote = false
            var inDoubleQuote = false
            var escaped = false
            var bracketDepth = 0
            var braceDepth = 0
            var objStart = -1

            for (i in arrayStartIndex until rawBody.length) {
                val ch = rawBody[i]
                if (escaped) {
                    escaped = false
                    continue
                }
                if (inSingleQuote) {
                    when (ch) {
                        '\\' -> escaped = true
                        '\'' -> inSingleQuote = false
                    }
                    continue
                }
                if (inDoubleQuote) {
                    when (ch) {
                        '\\' -> escaped = true
                        '"' -> inDoubleQuote = false
                    }
                    continue
                }
                when (ch) {
                    '\'' -> inSingleQuote = true
                    '"' -> inDoubleQuote = true
                    '[' -> bracketDepth++
                    ']' -> {
                        bracketDepth--
                        if (bracketDepth <= 0) break
                    }
                    '{' -> {
                        if (bracketDepth == 1 && braceDepth == 0) {
                            objStart = i
                        }
                        braceDepth++
                    }
                    '}' -> {
                        if (braceDepth > 0) {
                            braceDepth--
                            if (bracketDepth == 1 && braceDepth == 0 && objStart >= 0) {
                                objects.add(rawBody.substring(objStart, i + 1))
                                objStart = -1
                            }
                        }
                    }
                }
            }
            return objects
        }

        fun parseKuwoSearchCandidates(rawBody: String): List<KuwoCandidate> {
            val entries = extractAbslistObjects(rawBody)
            val result = mutableListOf<KuwoCandidate>()
            for (block in entries) {
                val rid = RID_REGEX.find(block)?.groupValues?.get(1) ?: continue
                val songNameMatch = SONGNAME_REGEX.find(block)
                val rawSongName = songNameMatch?.groupValues?.get(1)?.takeIf { it.isNotEmpty() }
                    ?: songNameMatch?.groupValues?.get(2).orEmpty()
                val fallbackNameMatch = NAME_REGEX.find(block)
                val rawFallbackName = fallbackNameMatch?.groupValues?.get(1)?.takeIf { it.isNotEmpty() }
                    ?: fallbackNameMatch?.groupValues?.get(2).orEmpty()
                val name = unescapeHtml(rawSongName.ifBlank { rawFallbackName })
                val artistMatch = ARTIST_REGEX.find(block)
                val artist = unescapeHtml(
                    artistMatch?.groupValues?.get(1)?.takeIf { it.isNotEmpty() }
                        ?: artistMatch?.groupValues?.get(2).orEmpty()
                )
                val duration = DURATION_REGEX.find(block)?.groupValues?.get(1)?.toIntOrNull() ?: 0
                if (name.isNotBlank()) {
                    result.add(
                        KuwoCandidate(
                            rid = rid,
                            name = name,
                            artist = artist,
                            durationSec = duration
                        )
                    )
                }
            }
            return result
        }

        fun parseMiguSearchCandidates(
            rawBody: String,
            json: Json = Json { ignoreUnknownKeys = true; isLenient = true }
        ): List<MiguCandidate> {
            return runCatching {
                val root = json.parseToJsonElement(rawBody).jsonObject
                val list = root["songResultData"]?.jsonObject?.get("result") as? JsonArray
                    ?: return@runCatching emptyList()
                list.mapNotNull { el ->
                    val obj = el as? JsonObject ?: return@mapNotNull null
                    val id = obj["id"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                        ?: return@mapNotNull null
                    val name = obj["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    if (name.isBlank()) return@mapNotNull null
                    val singers = (obj["singers"] as? JsonArray)?.mapNotNull { s ->
                        (s as? JsonObject)?.get("name")?.jsonPrimitive?.contentOrNull
                    }.orEmpty().joinToString(" ")
                    MiguCandidate(id = id, name = name, artist = singers)
                }
            }.getOrDefault(emptyList())
        }

        fun rankMiguCandidates(candidates: List<MiguCandidate>, song: Song): List<MiguCandidate> {
            data class Scored(val candidate: MiguCandidate, val score: Int)
            return candidates.mapNotNull { candidate ->
                val score = scoreCandidate(song, candidate.name, candidate.artist, 0) ?: return@mapNotNull null
                Scored(candidate, score)
            }.sortedByDescending { it.score }.map { it.candidate }
        }

        fun parseKugouSearchCandidates(
            rawBody: String,
            json: Json = Json { ignoreUnknownKeys = true; isLenient = true }
        ): List<KugouCandidate> {
            return runCatching {
                val root = json.parseToJsonElement(rawBody).jsonObject
                val list = root["data"]?.jsonObject?.get("info") as? JsonArray
                    ?: return@runCatching emptyList()
                list.mapNotNull { el ->
                    val obj = el as? JsonObject ?: return@mapNotNull null
                    val hash = obj["hash"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val name = obj["songname"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    if (hash.isBlank() || name.isBlank()) return@mapNotNull null
                    KugouCandidate(
                        hash = hash,
                        hash320 = obj["320hash"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                        sqHash = obj["sqhash"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                        albumId = obj["album_id"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                        name = name,
                        artist = obj["singername"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                        durationSec = obj["duration"]?.jsonPrimitive?.intOrNull ?: 0
                    )
                }
            }.getOrDefault(emptyList())
        }

        fun rankKugouCandidates(candidates: List<KugouCandidate>, song: Song): List<KugouCandidate> {
            val expectedDurationSec = (song.durationMs / 1000L).toInt()
            data class Scored(val candidate: KugouCandidate, val score: Int, val durationDiff: Int)
            return candidates.mapNotNull { candidate ->
                val score = scoreCandidate(song, candidate.name, candidate.artist, candidate.durationSec)
                    ?: return@mapNotNull null
                val diff = if (expectedDurationSec > 0 && candidate.durationSec > 0) {
                    abs(candidate.durationSec - expectedDurationSec)
                } else 999
                Scored(candidate, score, diff)
            }.sortedWith(compareByDescending<Scored> { it.score }.thenBy { it.durationDiff }).map { it.candidate }
        }

        private fun scoreCandidate(
            song: Song,
            candidateName: String,
            candidateArtist: String,
            candidateDurationSec: Int
        ): Int? {
            val expectedArtists = song.artists.map { normalizeText(it.name) }.filter { it.isNotEmpty() }
            val expectedDurationSec = (song.durationMs / 1000L).toInt()
            val rawExpectedLower = unescapeHtml(song.name).lowercase()
            val expectedCompact = rawExpectedLower.replace(Regex("\\s+"), "")

            val expectedHasSevere = SEVERE_VARIANT_KEYWORDS.any { rawExpectedLower.contains(it) }
            val expectedHasDj = DJ_VARIANT_KEYWORDS.any { rawExpectedLower.contains(it) }
            val expectedHasLive = LIVE_VARIANT_KEYWORDS.any { rawExpectedLower.contains(it) }

            if (!isNameMatched(song.name, candidateName)) return null

            val rawCandidateLower = unescapeHtml(candidateName).lowercase()
            val normArtist = normalizeText(candidateArtist)
            val exactArtistMatch = expectedArtists.any { it == normArtist }

            val isCoverTag = rawCandidateLower.contains("cover") || rawCandidateLower.contains("翻唱") || rawCandidateLower.contains("翻自")
            if (!expectedHasSevere && isCoverTag && !exactArtistMatch) {
                return null
            }

            if (!isArtistMatched(expectedArtists, candidateArtist)) return null

            var score = 0
            val normExpected = normalizeText(song.name)
            val normCandidate = normalizeText(candidateName)
            if (normExpected == normCandidate) score += 100 else score += 50

            val candidateCompact = rawCandidateLower.replace(Regex("\\s+"), "")
            if (candidateCompact == expectedCompact) score += 45

            if (expectedArtists.isNotEmpty() && normArtist.isNotEmpty()) score += 40
            if (exactArtistMatch) score += 30

            if (!expectedHasSevere && SEVERE_VARIANT_KEYWORDS.any { rawCandidateLower.contains(it) }) {
                score -= 200
            }
            if (!expectedHasDj && DJ_VARIANT_KEYWORDS.any { rawCandidateLower.contains(it) }) {
                score -= 140
            }
            if (!expectedHasLive && LIVE_VARIANT_KEYWORDS.any { rawCandidateLower.contains(it) }) {
                score -= 100
            }

            if (candidateDurationSec >= 45) score += 30
            if (expectedDurationSec > 60 && candidateDurationSec in 1..40) score -= 80

            val durationDiff = if (expectedDurationSec > 0 && candidateDurationSec > 0) {
                abs(candidateDurationSec - expectedDurationSec)
            } else {
                999
            }
            if (durationDiff <= 5) score += 35 else if (durationDiff <= 15) score += 20
            return score
        }

        fun pickBestKuwoCandidate(candidates: List<KuwoCandidate>, song: Song): KuwoCandidate? {
            return rankKuwoCandidates(candidates, song).firstOrNull()
        }

        fun rankKuwoCandidates(candidates: List<KuwoCandidate>, song: Song): List<KuwoCandidate> {
            val expectedDurationSec = (song.durationMs / 1000L).toInt()
            data class Scored(val candidate: KuwoCandidate, val score: Int, val durationDiff: Int)

            return candidates.mapNotNull { candidate ->
                val score = scoreCandidate(song, candidate.name, candidate.artist, candidate.durationSec)
                    ?: return@mapNotNull null
                val durationDiff = if (expectedDurationSec > 0 && candidate.durationSec > 0) {
                    abs(candidate.durationSec - expectedDurationSec)
                } else {
                    999
                }
                Scored(candidate, score, durationDiff)
            }
                .sortedWith(compareByDescending<Scored> { it.score }.thenBy { it.durationDiff })
                .map { it.candidate }
        }

        fun normalizeText(raw: String): String {
            val unescaped = unescapeHtml(raw).lowercase()
            val strippedBracket = BRACKET_CONTENT_REGEX.replace(unescaped, "")
                .ifBlank { unescaped }
            return NON_ALNUM_REGEX.replace(strippedBracket, "")
        }

        private fun isNameMatched(expectedName: String, candidateName: String): Boolean {
            val expected = normalizeText(expectedName)
            val candidate = normalizeText(candidateName)
            if (expected.isEmpty() || candidate.isEmpty()) return false
            return expected == candidate || candidate.contains(expected) || expected.contains(candidate)
        }

        private fun isArtistMatched(expectedArtists: List<String>, candidateArtistRaw: String): Boolean {
            if (expectedArtists.isEmpty()) return true
            val candidateArtist = normalizeText(candidateArtistRaw)
            if (candidateArtist.isEmpty()) return true
            return expectedArtists.any { expected ->
                expected.isNotEmpty() && (candidateArtist.contains(expected) || expected.contains(candidateArtist))
            }
        }

        private fun unescapeHtml(raw: String): String = raw
            .replace("\\\\u0026", "&")
            .replace("\\u0026", "&")
            .replace("&nbsp;", " ")
            .replace("&amp;", "&")
            .replace("&apos;", "'")
            .replace("&#039;", "'")
            .replace("&quot;", "\"")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("\\'", "'")
            .replace("\\\"", "\"")
            .trim()
    }
}
