package com.alger.music.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import com.alger.music.AppContainer
import com.alger.music.data.model.Album
import com.alger.music.data.model.DownloadStatus
import com.alger.music.data.model.Playlist
import com.alger.music.data.model.Song
import com.alger.music.ui.components.LoginDialog
import com.alger.music.ui.components.MiniPlayerBar
import com.alger.music.ui.components.PlaylistQueueSheet
import com.alger.music.ui.screens.DiscoverScreen
import com.alger.music.ui.screens.FullPlayerScreen
import com.alger.music.ui.screens.LibraryScreen
import com.alger.music.ui.screens.SearchScreen
import com.alger.music.ui.screens.SettingsScreen
import com.alger.music.ui.screens.SongCollectionDetailScreen
import kotlinx.coroutines.launch

private enum class MainTab(val label: String, val icon: ImageVector) {
    DISCOVER("发现", Icons.Rounded.Explore),
    SEARCH("搜索", Icons.Rounded.Search),
    LIBRARY("音乐库", Icons.Rounded.LibraryMusic),
    SETTINGS("设置", Icons.Rounded.Settings)
}

private sealed interface DetailOverlay {
    data class RemotePlaylist(val playlist: Playlist) : DetailOverlay
    data class RemoteAlbum(val album: Album) : DetailOverlay
    data object DailyRecommend : DetailOverlay
    data class LocalCollection(val title: String, val subtitle: String, val songs: List<Song>) : DetailOverlay
}

@Composable
fun AlgerApp(
    container: AppContainer,
    openPlayerSignal: Int = 0
) {
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    val settings by container.settingsRepository.settingsFlow.collectAsState(
        initial = com.alger.music.data.model.AppSettings()
    )
    val userProfile by container.settingsRepository.userProfileFlow.collectAsState(initial = null)
    val favoriteSongs by container.settingsRepository.favoriteSongsFlow.collectAsState(initial = emptyList())
    val recentSongs by container.settingsRepository.recentSongsFlow.collectAsState(initial = emptyList())
    val downloads by container.downloadRepository.items.collectAsState()
    val playerState by container.playerController.uiState.collectAsState()

    var currentTab by remember { mutableStateOf(MainTab.DISCOVER) }
    var libraryInitialTab by remember { mutableIntStateOf(0) }
    var detailOverlay by remember { mutableStateOf<DetailOverlay?>(null) }
    var showFullPlayer by remember { mutableStateOf(false) }
    var showQueueSheet by remember { mutableStateOf(false) }
    var showLoginDialog by remember { mutableStateOf(false) }

    var userPlaylists by remember { mutableStateOf<List<Playlist>>(emptyList()) }
    var localSongs by remember { mutableStateOf<List<Song>>(emptyList()) }

    var detailTitle by remember { mutableStateOf("") }
    var detailSubtitle by remember { mutableStateOf("") }
    var detailCover by remember { mutableStateOf("") }
    var detailSongs by remember { mutableStateOf<List<Song>>(emptyList()) }
    var detailLoading by remember { mutableStateOf(false) }
    var detailError by remember { mutableStateOf<String?>(null) }

    val favoriteIds = remember(favoriteSongs) { favoriteSongs.map { it.id }.toSet() }
    val downloadedIds = remember(downloads) {
        downloads.filter { it.status == DownloadStatus.COMPLETED }.map { it.song.id }.toSet()
    }

    LaunchedEffect(openPlayerSignal) {
        if (openPlayerSignal > 0 && playerState.currentSong != null) {
            showFullPlayer = true
        }
    }

    LaunchedEffect(Unit) {
        container.playerController.messages.collect { msg ->
            snackbarHostState.showSnackbar(msg)
        }
    }

    LaunchedEffect(userProfile?.userId) {
        val uid = userProfile?.userId
        if (uid != null && uid > 0L) {
            userPlaylists = container.musicRepository.getUserPlaylists(uid).getOrDefault(emptyList())
        } else {
            userPlaylists = emptyList()
        }
    }

    LaunchedEffect(detailOverlay) {
        when (val overlay = detailOverlay) {
            null -> Unit
            is DetailOverlay.LocalCollection -> {
                detailTitle = overlay.title
                detailSubtitle = overlay.subtitle
                detailCover = overlay.songs.firstOrNull()?.coverUrl.orEmpty()
                detailSongs = overlay.songs
                detailLoading = false
                detailError = null
            }

            is DetailOverlay.DailyRecommend -> {
                detailTitle = "每日推荐"
                detailSubtitle = "根据你的听歌口味每日更新（需登录）"
                detailCover = ""
                detailSongs = emptyList()
                detailLoading = true
                detailError = null
                val res = container.musicRepository.getDailyRecommendSongs()
                res.onSuccess { list ->
                    detailSongs = list
                    detailCover = list.firstOrNull()?.coverUrl.orEmpty()
                    if (list.isEmpty()) detailError = "未获取到每日推荐，请先登录网易云账号"
                }.onFailure { err ->
                    detailError = "获取每日推荐失败（需登录）：${err.message}"
                }
                detailLoading = false
            }

            is DetailOverlay.RemotePlaylist -> {
                detailTitle = overlay.playlist.name
                detailSubtitle = overlay.playlist.description.ifBlank { overlay.playlist.creatorName }
                detailCover = overlay.playlist.coverUrl
                detailSongs = emptyList()
                detailLoading = true
                detailError = null
                container.musicRepository.getPlaylistDetail(overlay.playlist.id)
                    .onSuccess { full ->
                        detailTitle = full.name.ifBlank { overlay.playlist.name }
                        detailSubtitle = full.description.ifBlank { full.creatorName }
                        detailCover = full.coverUrl.ifBlank { overlay.playlist.coverUrl }
                        detailSongs = full.tracks
                    }
                    .onFailure { err ->
                        detailError = "加载歌单失败：${err.message}"
                    }
                detailLoading = false
            }

            is DetailOverlay.RemoteAlbum -> {
                detailTitle = overlay.album.name
                detailSubtitle = "专辑详情"
                detailCover = overlay.album.picUrl
                detailSongs = emptyList()
                detailLoading = true
                detailError = null
                container.musicRepository.getAlbumDetail(overlay.album.id)
                    .onSuccess { full ->
                        detailTitle = full.name.ifBlank { overlay.album.name }
                        detailSubtitle = full.creatorName.ifBlank { full.description }
                        detailCover = full.coverUrl.ifBlank { overlay.album.picUrl }
                        detailSongs = full.tracks
                    }
                    .onFailure { err ->
                        detailError = "加载专辑失败：${err.message}"
                    }
                detailLoading = false
            }
        }
    }

    val handleToggleFavorite: (Song) -> Unit = { song ->
        scope.launch {
            val added = container.musicRepository.toggleFavoriteWithSync(song)
            snackbarHostState.showSnackbar(if (added) "已收藏「${song.name}」" else "已取消收藏「${song.name}」")
        }
    }

    val handleDownloadSong: (Song) -> Unit = { song ->
        container.downloadRepository.enqueueDownload(song)
        scope.launch { snackbarHostState.showSnackbar("已加入下载队列：${song.name}") }
    }

    BackHandler(
        enabled = showLoginDialog || showQueueSheet || showFullPlayer || detailOverlay != null || currentTab != MainTab.DISCOVER
    ) {
        when {
            showLoginDialog -> showLoginDialog = false
            showQueueSheet -> showQueueSheet = false
            showFullPlayer -> showFullPlayer = false
            detailOverlay != null -> detailOverlay = null
            currentTab != MainTab.DISCOVER -> currentTab = MainTab.DISCOVER
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Scaffold(
            snackbarHost = { SnackbarHost(snackbarHostState) },
            bottomBar = {
                Column {
                    if (playerState.currentSong != null) {
                        MiniPlayerBar(
                            state = playerState,
                            onExpand = { showFullPlayer = true },
                            onTogglePlay = { container.playerController.togglePlayPause() },
                            onNext = { container.playerController.skipToNext() },
                            onOpenQueue = { showQueueSheet = true }
                        )
                    }
                    NavigationBar {
                        MainTab.entries.forEach { tab ->
                            NavigationBarItem(
                                selected = currentTab == tab && detailOverlay == null,
                                onClick = {
                                    detailOverlay = null
                                    currentTab = tab
                                },
                                icon = { Icon(tab.icon, contentDescription = tab.label) },
                                label = { Text(tab.label) }
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                val activeDetail = detailOverlay
                if (activeDetail != null) {
                    SongCollectionDetailScreen(
                        title = detailTitle,
                        subtitle = detailSubtitle,
                        coverUrl = detailCover,
                        songs = detailSongs,
                        isLoading = detailLoading,
                        errorText = detailError,
                        currentSongId = playerState.currentSong?.id,
                        favoriteIds = favoriteIds,
                        downloadedIds = downloadedIds,
                        onBack = { detailOverlay = null },
                        onPlaySong = { song, list -> container.playerController.playSong(song, list) },
                        onPlayNext = { container.playerController.addToQueueNext(it) },
                        onToggleFavorite = handleToggleFavorite,
                        onDownloadSong = handleDownloadSong
                    )
                } else {
                    when (currentTab) {
                        MainTab.DISCOVER -> DiscoverScreen(
                            musicRepository = container.musicRepository,
                            currentSongId = playerState.currentSong?.id,
                            favoriteIds = favoriteIds,
                            downloadedIds = downloadedIds,
                            onOpenSearch = { currentTab = MainTab.SEARCH },
                            onOpenPlaylist = { detailOverlay = DetailOverlay.RemotePlaylist(it) },
                            onOpenDailyRecommend = {
                                if (userProfile == null) {
                                    showLoginDialog = true
                                } else {
                                    detailOverlay = DetailOverlay.DailyRecommend
                                }
                            },
                            onOpenLocalMusic = {
                                libraryInitialTab = 2
                                currentTab = MainTab.LIBRARY
                            },
                            onPlaySong = { song, list -> container.playerController.playSong(song, list) },
                            onPlayNext = { container.playerController.addToQueueNext(it) },
                            onToggleFavorite = handleToggleFavorite,
                            onDownloadSong = handleDownloadSong
                        )

                        MainTab.SEARCH -> SearchScreen(
                            musicRepository = container.musicRepository,
                            currentSongId = playerState.currentSong?.id,
                            favoriteIds = favoriteIds,
                            downloadedIds = downloadedIds,
                            onPlaySong = { song, list -> container.playerController.playSong(song, list) },
                            onPlayNext = { container.playerController.addToQueueNext(it) },
                            onToggleFavorite = handleToggleFavorite,
                            onDownloadSong = handleDownloadSong,
                            onOpenPlaylist = { detailOverlay = DetailOverlay.RemotePlaylist(it) },
                            onOpenAlbum = { detailOverlay = DetailOverlay.RemoteAlbum(it) }
                        )

                        MainTab.LIBRARY -> LibraryScreen(
                            userProfile = userProfile,
                            userPlaylists = userPlaylists,
                            favoriteSongs = favoriteSongs,
                            recentSongs = recentSongs,
                            downloads = downloads,
                            localSongs = localSongs,
                            initialTab = libraryInitialTab,
                            currentSongId = playerState.currentSong?.id,
                            onOpenLogin = { showLoginDialog = true },
                            onLogout = {
                                scope.launch {
                                    container.settingsRepository.clearSession()
                                    snackbarHostState.showSnackbar("已退出登录")
                                }
                            },
                            onOpenFavorites = {
                                detailOverlay = DetailOverlay.LocalCollection(
                                    title = "我喜欢的音乐",
                                    subtitle = "本地与账号同步的收藏歌曲",
                                    songs = favoriteSongs
                                )
                            },
                            onOpenRecent = {
                                detailOverlay = DetailOverlay.LocalCollection(
                                    title = "最近播放",
                                    subtitle = "最多记录最近 100 首播放曲目",
                                    songs = recentSongs
                                )
                            },
                            onOpenPlaylist = { detailOverlay = DetailOverlay.RemotePlaylist(it) },
                            onScanLocal = {
                                localSongs = container.musicRepository.scanLocalSongs()
                            },
                            onPlaySong = { song, list -> container.playerController.playSong(song, list) },
                            onPlayNext = { container.playerController.addToQueueNext(it) },
                            onToggleFavorite = handleToggleFavorite,
                            onDownloadSong = handleDownloadSong,
                            onDeleteDownload = { songId ->
                                container.downloadRepository.deleteDownload(songId)
                                scope.launch { snackbarHostState.showSnackbar("已删除离线文件") }
                            }
                        )

                        MainTab.SETTINGS -> SettingsScreen(
                            settings = settings,
                            onUpdateSettings = { transform ->
                                scope.launch {
                                    container.settingsRepository.updateSettings(transform)
                                    container.musicRepository.clearUrlCache()
                                }
                            },
                            onTestRemoteServer = { url -> container.musicRepository.testRemoteServer(url) },
                            onClearCache = {
                                scope.launch {
                                    container.musicRepository.clearLyricsCache()
                                    container.settingsRepository.clearRecentSongs()
                                    snackbarHostState.showSnackbar("缓存已清除")
                                }
                            }
                        )
                    }
                }
            }
        }

        AnimatedVisibility(
            visible = showFullPlayer && playerState.currentSong != null,
            enter = slideInVertically { it },
            exit = slideOutVertically { it }
        ) {
            val currentSong = playerState.currentSong
            FullPlayerScreen(
                state = playerState,
                isFavorite = currentSong != null && currentSong.id in favoriteIds,
                isDownloaded = currentSong != null && currentSong.id in downloadedIds,
                onCollapse = { showFullPlayer = false },
                onTogglePlay = { container.playerController.togglePlayPause() },
                onPrevious = { container.playerController.skipToPrevious() },
                onNext = { container.playerController.skipToNext() },
                onSeek = { container.playerController.seekTo(it) },
                onCycleMode = { container.playerController.cyclePlayMode() },
                onToggleFavorite = { currentSong?.let(handleToggleFavorite) },
                onDownload = { currentSong?.let(handleDownloadSong) },
                onOpenQueue = { showQueueSheet = true }
            )
        }

        if (showQueueSheet) {
            PlaylistQueueSheet(
                queue = playerState.queue,
                currentIndex = playerState.currentIndex,
                onSelectIndex = { idx ->
                    playerState.queue.getOrNull(idx)?.let { song ->
                        container.playerController.playSong(song, playerState.queue)
                    }
                    showQueueSheet = false
                },
                onRemoveIndex = { idx -> container.playerController.removeFromQueue(idx) },
                onClearAll = {
                    container.playerController.clearQueue()
                    showQueueSheet = false
                    showFullPlayer = false
                },
                onDismiss = { showQueueSheet = false }
            )
        }

        if (showLoginDialog) {
            LoginDialog(
                musicRepository = container.musicRepository,
                onLoginSuccess = { profile ->
                    showLoginDialog = false
                    scope.launch { snackbarHostState.showSnackbar("欢迎回来，${profile.nickname}") }
                },
                onDismiss = { showLoginDialog = false }
            )
        }
    }
}
