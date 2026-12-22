package com.alger.music

import android.content.Context
import com.alger.music.data.network.MusicApiClient
import com.alger.music.data.repository.DownloadRepository
import com.alger.music.data.repository.LocalMusicRepository
import com.alger.music.data.repository.MusicRepository
import com.alger.music.data.repository.SettingsRepository
import com.alger.music.player.PlayerController
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

class AppContainer(context: Context) {
    val okHttpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .writeTimeout(25, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    val settingsRepository = SettingsRepository(context)
    val localMusicRepository = LocalMusicRepository(context)
    val apiClient = MusicApiClient(okHttpClient)
    val musicRepository = MusicRepository(apiClient, settingsRepository, localMusicRepository)
    val downloadRepository = DownloadRepository(
        context = context,
        okHttpClient = okHttpClient,
        urlResolver = { song -> musicRepository.resolveOnlineUrl(song) }
    ).also {
        musicRepository.downloadRepository = it
    }
    val playerController = PlayerController(context, musicRepository, settingsRepository)
}
