package com.alger.music.data.model

import kotlinx.serialization.Serializable

@Serializable
enum class ApiMode {
    HYBRID,
    DIRECT,
    REMOTE
}

@Serializable
enum class AudioQuality(val apiLevel: String, val label: String) {
    STANDARD("standard", "标准音质"),
    EXHIGH("exhigh", "极高音质"),
    LOSSLESS("lossless", "无损音质")
}

@Serializable
enum class ThemeMode(val label: String) {
    SYSTEM("跟随系统"),
    DARK("深色模式"),
    LIGHT("浅色模式")
}

@Serializable
data class AppSettings(
    val apiMode: ApiMode = ApiMode.HYBRID,
    val remoteApiUrl: String = "",
    val customResolveUrl: String = "",
    val audioQuality: AudioQuality = AudioQuality.EXHIGH,
    val themeMode: ThemeMode = ThemeMode.DARK
)
