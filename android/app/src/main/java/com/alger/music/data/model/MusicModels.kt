package com.alger.music.data.model

import kotlinx.serialization.Serializable

@Serializable
enum class SongSourceType {
    ONLINE,
    DOWNLOADED,
    LOCAL
}

@Serializable
enum class PlayMode {
    LOOP,
    SINGLE,
    SHUFFLE
}

@Serializable
data class Artist(
    val id: Long = 0L,
    val name: String = ""
)

@Serializable
data class Album(
    val id: Long = 0L,
    val name: String = "",
    val picUrl: String = ""
)

@Serializable
data class Song(
    val id: Long,
    val name: String,
    val artists: List<Artist> = emptyList(),
    val album: Album = Album(),
    val durationMs: Long = 0L,
    val sourceType: SongSourceType = SongSourceType.ONLINE,
    val localUri: String? = null,
    val localPath: String? = null,
    val isVip: Boolean = false
) {
    val artistNames: String
        get() = artists.joinToString(" / ") { it.name }.ifBlank { "未知歌手" }

    val coverUrl: String
        get() = album.picUrl
}

@Serializable
data class Playlist(
    val id: Long,
    val name: String,
    val coverUrl: String = "",
    val description: String = "",
    val playCount: Long = 0L,
    val trackCount: Int = 0,
    val creatorName: String = "",
    val tracks: List<Song> = emptyList()
)

@Serializable
data class BannerItem(
    val imageUrl: String,
    val title: String = "",
    val targetId: Long = 0L,
    val targetType: Int = 0,
    val url: String = ""
)

@Serializable
data class LyricLine(
    val timeMs: Long,
    val text: String,
    val translation: String? = null
)

@Serializable
data class LyricsData(
    val lines: List<LyricLine> = emptyList(),
    val isInstrumental: Boolean = false
)

@Serializable
data class UserProfile(
    val userId: Long,
    val nickname: String,
    val avatarUrl: String = "",
    val signature: String = "",
    val vipType: Int = 0
)

@Serializable
data class HotSearchItem(
    val keyword: String,
    val content: String = "",
    val score: Long = 0L
)

data class SearchResult(
    val songs: List<Song> = emptyList(),
    val playlists: List<Playlist> = emptyList(),
    val albums: List<Album> = emptyList()
)
