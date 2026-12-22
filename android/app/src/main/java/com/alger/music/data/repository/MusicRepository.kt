package com.alger.music.data.repository

import com.alger.music.data.model.BannerItem
import com.alger.music.data.model.HotSearchItem
import com.alger.music.data.model.LyricsData
import com.alger.music.data.model.Playlist
import com.alger.music.data.model.SearchResult
import com.alger.music.data.model.Song
import com.alger.music.data.model.SongSourceType
import com.alger.music.data.model.UserProfile
import com.alger.music.data.network.MusicApiClient
import com.alger.music.data.network.QrLoginCheckResult
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * 统一音乐业务仓库：封装双模式 API 调用、离线优先播放解析与歌词内存缓存。
 */
class MusicRepository(
    private val apiClient: MusicApiClient,
    private val settingsRepository: SettingsRepository,
    private val localMusicRepository: LocalMusicRepository
) {
    private val lyricsCache = ConcurrentHashMap<Long, LyricsData>()
    private val urlCache = ConcurrentHashMap<Long, Pair<String, Long>>()
    private val urlCacheTtlMs = 15 * 60_000L
    var downloadRepository: DownloadRepository? = null

    suspend fun getBanners(): Result<List<BannerItem>> =
        apiClient.getBanners(settingsRepository.getSettings(), settingsRepository.getCookie())

    suspend fun getPersonalizedPlaylists(limit: Int = 18): Result<List<Playlist>> =
        apiClient.getPersonalizedPlaylists(
            settingsRepository.getSettings(),
            limit,
            settingsRepository.getCookie()
        )

    suspend fun getPersonalizedNewSongs(limit: Int = 15): Result<List<Song>> =
        apiClient.getPersonalizedNewSongs(
            settingsRepository.getSettings(),
            limit,
            settingsRepository.getCookie()
        )

    suspend fun getTopLists(): Result<List<Playlist>> =
        apiClient.getTopLists(settingsRepository.getSettings(), settingsRepository.getCookie())

    suspend fun getDailyRecommendSongs(): Result<List<Song>> =
        apiClient.getDailyRecommendSongs(settingsRepository.getSettings(), settingsRepository.getCookie())

    suspend fun getPlaylistDetail(playlistId: Long): Result<Playlist> =
        apiClient.getPlaylistDetail(
            settingsRepository.getSettings(),
            playlistId,
            settingsRepository.getCookie()
        )

    suspend fun getAlbumDetail(albumId: Long): Result<Playlist> =
        apiClient.getAlbumDetail(
            settingsRepository.getSettings(),
            albumId,
            settingsRepository.getCookie()
        )

    suspend fun getHotSearch(): Result<List<HotSearchItem>> =
        apiClient.getHotSearch(settingsRepository.getSettings(), settingsRepository.getCookie())

    suspend fun search(keywords: String): Result<SearchResult> =
        apiClient.search(settingsRepository.getSettings(), keywords, settingsRepository.getCookie())

    suspend fun resolveOnlineUrl(song: Song): Result<String> {
        val now = System.currentTimeMillis()
        urlCache[song.id]?.let { (cachedUrl, expireAt) ->
            if (now < expireAt) return Result.success(cachedUrl)
            urlCache.remove(song.id)
        }
        val result = apiClient.getSongUrl(
            settingsRepository.getSettings(),
            song,
            settingsRepository.getCookie()
        )
        result.onSuccess { url ->
            urlCache[song.id] = url to (System.currentTimeMillis() + urlCacheTtlMs)
        }
        return result
    }

    suspend fun prefetchSongUrl(song: Song) {
        if (song.sourceType != SongSourceType.ONLINE || song.id <= 0L) return
        if (downloadRepository?.isDownloaded(song.id) == true) return
        val cached = urlCache[song.id]
        if (cached != null && System.currentTimeMillis() < cached.second) return
        runCatching { resolveOnlineUrl(song) }
    }

    fun clearUrlCache() {
        urlCache.clear()
    }

    suspend fun resolvePlayableUri(song: Song): Result<String> {
        if (song.sourceType == SongSourceType.LOCAL && !song.localUri.isNullOrBlank()) {
            return Result.success(song.localUri)
        }
        if (song.sourceType == SongSourceType.DOWNLOADED && !song.localPath.isNullOrBlank()) {
            if (File(song.localPath).exists()) {
                return Result.success(File(song.localPath).toURI().toString())
            }
        }
        downloadRepository?.getDownloadedPath(song.id)?.let { path ->
            return Result.success(File(path).toURI().toString())
        }
        return resolveOnlineUrl(song)
    }

    suspend fun getLyrics(song: Song): LyricsData {
        if (song.sourceType == SongSourceType.LOCAL || song.id <= 0L) {
            return LyricsData(emptyList(), isInstrumental = true)
        }
        lyricsCache[song.id]?.let { return it }
        val result = apiClient.getLyrics(
            settingsRepository.getSettings(),
            song.id,
            settingsRepository.getCookie()
        )
        val parsed = result.getOrDefault(LyricsData(emptyList(), isInstrumental = true))
        if (parsed.lines.isNotEmpty()) {
            lyricsCache[song.id] = parsed
        }
        return parsed
    }

    fun clearLyricsCache() {
        lyricsCache.clear()
        urlCache.clear()
    }

    suspend fun scanLocalSongs(): List<Song> = localMusicRepository.scanLocalSongs()

    suspend fun createQrKey(): Result<String> =
        apiClient.createQrKey(settingsRepository.getSettings())

    suspend fun checkQrStatus(unikey: String): Result<QrLoginCheckResult> =
        apiClient.checkQrStatus(settingsRepository.getSettings(), unikey)

    suspend fun verifyAndSaveCookie(cookie: String): Result<UserProfile> {
        val cleaned = cookie.trim()
        if (cleaned.isBlank()) {
            return Result.failure(IllegalArgumentException("Cookie 不能为空"))
        }
        val normalized = if (cleaned.contains("=")) cleaned else "MUSIC_U=$cleaned"
        val profileRes = apiClient.getUserAccount(settingsRepository.getSettings(), normalized)
        profileRes.onSuccess { profile ->
            settingsRepository.saveSession(normalized, profile)
        }
        return profileRes
    }

    suspend fun getUserPlaylists(userId: Long): Result<List<Playlist>> =
        apiClient.getUserPlaylists(
            settingsRepository.getSettings(),
            userId,
            settingsRepository.getCookie()
        )

    suspend fun testRemoteServer(url: String): Result<String> =
        apiClient.testRemoteServer(url)

    suspend fun toggleFavoriteWithSync(song: Song): Boolean {
        val added = settingsRepository.toggleFavorite(song)
        val cookie = settingsRepository.getCookie()
        if (cookie.isNotBlank() && song.sourceType != SongSourceType.LOCAL && song.id > 0L) {
            runCatching {
                apiClient.likeSongRemote(settingsRepository.getSettings(), song.id, added, cookie)
            }
        }
        return added
    }
}
