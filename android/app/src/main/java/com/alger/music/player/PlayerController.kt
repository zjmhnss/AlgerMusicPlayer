package com.alger.music.player

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.alger.music.data.model.LyricsData
import com.alger.music.data.model.PlayMode
import com.alger.music.data.model.Song
import com.alger.music.data.repository.LyricParser
import com.alger.music.data.repository.MusicRepository
import com.alger.music.data.repository.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.random.Random

data class PlayerUiState(
    val queue: List<Song> = emptyList(),
    val currentIndex: Int = -1,
    val currentSong: Song? = null,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val playMode: PlayMode = PlayMode.LOOP,
    val lyrics: LyricsData = LyricsData(),
    val activeLyricIndex: Int = -1,
    val resolvedUrl: String? = null
)

/**
 * 全局播放控制器：通过 MediaController 连接 AlgerPlaybackService，
 * 负责播放队列、模式切换、异步解析播放地址、进度轮询与歌词同步。
 */
class PlayerController(
    private val context: Context,
    private val musicRepository: MusicRepository,
    private val settingsRepository: SettingsRepository
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var mediaController: MediaController? = null
    private var progressJob: Job? = null
    private var resolveJob: Job? = null

    private val _uiState = MutableStateFlow(PlayerUiState())
    val uiState: StateFlow<PlayerUiState> = _uiState.asStateFlow()

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            _uiState.update { it.copy(isPlaying = isPlaying) }
            if (isPlaying) startProgressPolling() else stopProgressPolling()
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            when (playbackState) {
                Player.STATE_BUFFERING -> {
                    _uiState.update { it.copy(isBuffering = true) }
                }

                Player.STATE_READY -> {
                    val dur = mediaController?.duration?.takeIf { it > 0 }
                        ?: _uiState.value.currentSong?.durationMs
                        ?: 0L
                    _uiState.update { it.copy(isBuffering = false, durationMs = dur) }
                }

                Player.STATE_ENDED -> {
                    handleTrackEnded()
                }

                Player.STATE_IDLE -> {
                    _uiState.update { it.copy(isBuffering = false) }
                }
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            _uiState.update { it.copy(isBuffering = false, isPlaying = false) }
            val songName = _uiState.value.currentSong?.name.orEmpty()
            _messages.tryEmit("播放「$songName」失败：${error.localizedMessage ?: "音频流无法加载"}")
        }
    }

    init {
        connectController()
    }

    private fun connectController() {
        val sessionToken = SessionToken(context, ComponentName(context, AlgerPlaybackService::class.java))
        val future = MediaController.Builder(context, sessionToken).buildAsync()
        future.addListener(
            {
                runCatching {
                    val controller = future.get()
                    controller.addListener(playerListener)
                    mediaController = controller
                }
            },
            ContextCompat.getMainExecutor(context)
        )
    }

    fun playSong(song: Song, newQueue: List<Song>? = null) {
        val queue = when {
            newQueue != null && newQueue.isNotEmpty() -> newQueue
            _uiState.value.queue.any { it.id == song.id && it.sourceType == song.sourceType } -> _uiState.value.queue
            else -> listOf(song) + _uiState.value.queue
        }
        val index = queue.indexOfFirst { it.id == song.id && it.sourceType == song.sourceType }
            .coerceAtLeast(0)
        startAt(queue, index)
    }

    fun addToQueueNext(song: Song) {
        val current = _uiState.value
        if (current.queue.isEmpty()) {
            playSong(song, listOf(song))
            return
        }
        val mutable = current.queue.toMutableList()
        val existingIdx = mutable.indexOfFirst { it.id == song.id && it.sourceType == song.sourceType }
        if (existingIdx >= 0) {
            if (existingIdx == current.currentIndex) return
            mutable.removeAt(existingIdx)
        }
        val insertIdx = (current.currentIndex + 1).coerceIn(0, mutable.size)
        mutable.add(insertIdx, song)
        val newCurrentIdx = mutable.indexOfFirst {
            it.id == current.currentSong?.id && it.sourceType == current.currentSong.sourceType
        }.coerceAtLeast(0)
        _uiState.update { it.copy(queue = mutable, currentIndex = newCurrentIdx) }
        _messages.tryEmit("已将「${song.name}」设为下一首播放")
    }

    fun removeFromQueue(index: Int) {
        val current = _uiState.value
        if (index !in current.queue.indices) return
        val mutable = current.queue.toMutableList()
        val removedCurrent = index == current.currentIndex
        mutable.removeAt(index)
        if (mutable.isEmpty()) {
            clearQueue()
            return
        }
        val nextIndex = when {
            index < current.currentIndex -> current.currentIndex - 1
            removedCurrent -> index.coerceAtMost(mutable.lastIndex)
            else -> current.currentIndex
        }
        _uiState.update { it.copy(queue = mutable, currentIndex = nextIndex) }
        if (removedCurrent) {
            startAt(mutable, nextIndex)
        }
    }

    fun clearQueue() {
        resolveJob?.cancel()
        stopProgressPolling()
        mediaController?.stop()
        mediaController?.clearMediaItems()
        _uiState.value = PlayerUiState(playMode = _uiState.value.playMode)
    }

    private fun startAt(queue: List<Song>, index: Int) {
        val song = queue.getOrNull(index) ?: return
        resolveJob?.cancel()

        _uiState.update {
            it.copy(
                queue = queue,
                currentIndex = index,
                currentSong = song,
                isBuffering = true,
                positionMs = 0L,
                durationMs = song.durationMs,
                lyrics = LyricsData(),
                activeLyricIndex = -1,
                resolvedUrl = null
            )
        }

        resolveJob = scope.launch {
            launch { settingsRepository.addRecentSong(song) }
            launch {
                val lyrics = musicRepository.getLyrics(song)
                if (_uiState.value.currentSong?.id == song.id) {
                    _uiState.update { state ->
                        state.copy(
                            lyrics = lyrics,
                            activeLyricIndex = LyricParser.findActiveLineIndex(lyrics.lines, state.positionMs)
                        )
                    }
                }
            }

            val urlResult = musicRepository.resolvePlayableUri(song)
            val playableUri = urlResult.getOrElse { err ->
                _uiState.update { it.copy(isBuffering = false, isPlaying = false) }
                _messages.tryEmit("获取「${song.name}」音源失败：${err.message ?: "请检查网络或配置远程服务"}")
                return@launch
            }

            if (_uiState.value.currentSong?.id != song.id) return@launch
            _uiState.update { it.copy(resolvedUrl = playableUri) }
            loadAndPlayOnController(song, playableUri)

            if (queue.size > 1) {
                val nextIndex = (index + 1) % queue.size
                val nextSong = queue.getOrNull(nextIndex)
                if (nextSong != null && nextSong.id != song.id) {
                    launch(Dispatchers.IO) { musicRepository.prefetchSongUrl(nextSong) }
                }
            }
        }
    }

    private fun loadAndPlayOnController(song: Song, playableUri: String) {
        val controller = mediaController
        if (controller == null) {
            _messages.tryEmit("播放服务正在初始化，请稍后重试")
            connectController()
            return
        }

        val metadataBuilder = MediaMetadata.Builder()
            .setTitle(song.name)
            .setArtist(song.artistNames)
            .setAlbumTitle(song.album.name)
        if (song.coverUrl.isNotBlank()) {
            runCatching { metadataBuilder.setArtworkUri(Uri.parse(song.coverUrl)) }
        }

        val mediaItem = MediaItem.Builder()
            .setMediaId(song.id.toString())
            .setUri(playableUri)
            .setMediaMetadata(metadataBuilder.build())
            .build()

        controller.setMediaItem(mediaItem)
        controller.prepare()
        controller.play()
        startProgressPolling()
    }

    fun togglePlayPause() {
        val controller = mediaController ?: return
        val current = _uiState.value
        if (current.currentSong == null) return
        if (controller.playbackState == Player.STATE_IDLE && current.resolvedUrl != null) {
            loadAndPlayOnController(current.currentSong, current.resolvedUrl)
            return
        }
        if (controller.isPlaying) {
            controller.pause()
        } else {
            controller.play()
        }
    }

    fun seekTo(positionMs: Long) {
        val target = positionMs.coerceAtLeast(0L)
        mediaController?.seekTo(target)
        _uiState.update { state ->
            state.copy(
                positionMs = target,
                activeLyricIndex = LyricParser.findActiveLineIndex(state.lyrics.lines, target)
            )
        }
    }

    fun skipToNext() {
        val state = _uiState.value
        if (state.queue.isEmpty()) return
        val nextIndex = when (state.playMode) {
            PlayMode.SHUFFLE -> if (state.queue.size > 1) {
                var candidate = Random.nextInt(state.queue.size)
                if (candidate == state.currentIndex) candidate = (candidate + 1) % state.queue.size
                candidate
            } else 0
            else -> (state.currentIndex + 1) % state.queue.size
        }
        startAt(state.queue, nextIndex)
    }

    fun skipToPrevious() {
        val state = _uiState.value
        if (state.queue.isEmpty()) return
        if (state.positionMs > 4000L) {
            seekTo(0L)
            return
        }
        val prevIndex = if (state.currentIndex <= 0) state.queue.lastIndex else state.currentIndex - 1
        startAt(state.queue, prevIndex)
    }

    fun cyclePlayMode() {
        val next = when (_uiState.value.playMode) {
            PlayMode.LOOP -> PlayMode.SHUFFLE
            PlayMode.SHUFFLE -> PlayMode.SINGLE
            PlayMode.SINGLE -> PlayMode.LOOP
        }
        _uiState.update { it.copy(playMode = next) }
        val tip = when (next) {
            PlayMode.LOOP -> "列表循环"
            PlayMode.SHUFFLE -> "随机播放"
            PlayMode.SINGLE -> "单曲循环"
        }
        _messages.tryEmit("播放模式：$tip")
    }

    private fun handleTrackEnded() {
        val state = _uiState.value
        if (state.playMode == PlayMode.SINGLE && state.currentSong != null) {
            seekTo(0L)
            mediaController?.play()
        } else {
            skipToNext()
        }
    }

    private fun startProgressPolling() {
        progressJob?.cancel()
        progressJob = scope.launch {
            while (true) {
                val controller = mediaController
                if (controller != null && controller.isPlaying) {
                    val pos = controller.currentPosition.coerceAtLeast(0L)
                    val dur = controller.duration.takeIf { it > 0 } ?: _uiState.value.durationMs
                    _uiState.update { state ->
                        val activeIdx = LyricParser.findActiveLineIndex(state.lyrics.lines, pos)
                        state.copy(
                            positionMs = pos,
                            durationMs = dur,
                            activeLyricIndex = activeIdx
                        )
                    }
                }
                delay(250L)
            }
        }
    }

    private fun stopProgressPolling() {
        progressJob?.cancel()
        progressJob = null
    }
}
