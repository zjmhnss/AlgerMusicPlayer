package com.alger.music.data.repository

import android.content.Context
import android.os.Environment
import com.alger.music.data.model.DownloadItem
import com.alger.music.data.model.DownloadStatus
import com.alger.music.data.model.Song
import com.alger.music.data.model.SongSourceType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/**
 * 音乐下载与离线缓存管理仓库。
 * 文件保存到应用外部 Music 目录（无需危险存储写权限，卸载前持久保留）。
 */
class DownloadRepository(
    context: Context,
    private val okHttpClient: OkHttpClient,
    private val urlResolver: suspend (Song) -> Result<String>
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private val downloadDir: File = File(
        context.getExternalFilesDir(Environment.DIRECTORY_MUSIC) ?: context.filesDir,
        "AlgerMusic"
    ).apply { mkdirs() }

    private val indexFile: File = File(downloadDir, "downloads_index.json")

    private val _items = MutableStateFlow<List<DownloadItem>>(emptyList())
    val items: StateFlow<List<DownloadItem>> = _items.asStateFlow()

    init {
        loadIndex()
    }

    private fun loadIndex() {
        runCatching {
            if (indexFile.exists()) {
                val restored = json.decodeFromString<List<DownloadItem>>(indexFile.readText())
                    .map { item ->
                        if (item.status == DownloadStatus.COMPLETED && item.filePath != null && File(item.filePath).exists()) {
                            item
                        } else if (item.status == DownloadStatus.DOWNLOADING || item.status == DownloadStatus.QUEUED) {
                            item.copy(status = DownloadStatus.FAILED, errorMessage = "下载已中断")
                        } else {
                            item
                        }
                    }
                _items.value = restored
            }
        }
    }

    private fun persistIndex() {
        runCatching {
            indexFile.writeText(json.encodeToString(_items.value))
        }
    }

    fun getDownloadedPath(songId: Long): String? {
        val item = _items.value.firstOrNull {
            it.song.id == songId && it.status == DownloadStatus.COMPLETED
        } ?: return null
        val path = item.filePath ?: return null
        return if (File(path).exists()) path else null
    }

    fun isDownloaded(songId: Long): Boolean = getDownloadedPath(songId) != null

    fun enqueueDownload(song: Song) {
        if (song.sourceType == SongSourceType.LOCAL) return
        val existing = _items.value.firstOrNull { it.song.id == song.id }
        if (existing != null &&
            (existing.status == DownloadStatus.DOWNLOADING || existing.status == DownloadStatus.QUEUED)
        ) {
            return
        }
        if (existing?.status == DownloadStatus.COMPLETED && existing.filePath != null && File(existing.filePath).exists()) {
            return
        }

        val item = DownloadItem(
            song = song,
            status = DownloadStatus.QUEUED,
            progress = 0f
        )
        _items.update { list -> listOf(item) + list.filterNot { it.song.id == song.id } }
        persistIndex()

        scope.launch {
            performDownload(song)
        }
    }

    private suspend fun performDownload(song: Song) {
        updateItem(song.id) {
            it.copy(status = DownloadStatus.DOWNLOADING, progress = 0f, errorMessage = null)
        }

        val urlResult = urlResolver(song)
        val downloadUrl = urlResult.getOrElse { err ->
            updateItem(song.id) {
                it.copy(
                    status = DownloadStatus.FAILED,
                    errorMessage = err.message ?: "无法获取下载地址"
                )
            }
            return
        }

        val safeName = "${song.name}_${song.artistNames}"
            .replace(Regex("[\\\\/:*?\"<>|]"), "_")
            .take(60)
        val ext = when {
            downloadUrl.contains(".flac", ignoreCase = true) -> "flac"
            downloadUrl.contains(".m4a", ignoreCase = true) -> "m4a"
            else -> "mp3"
        }
        val targetFile = File(downloadDir, "${safeName}_${song.id}.$ext")

        runCatching {
            val request = Request.Builder()
                .url(downloadUrl)
                .header("Referer", "https://music.163.com/")
                .header(
                    "User-Agent",
                    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/131.0.0.0 Safari/537.36"
                )
                .build()

            okHttpClient.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw IOException("下载失败 HTTP ${resp.code}")
                }
                val body = resp.body ?: throw IOException("响应体为空")
                val totalBytes = body.contentLength()
                var downloaded = 0L
                val buffer = ByteArray(16 * 1024)
                var lastReportProgress = -1

                FileOutputStream(targetFile).use { output ->
                    body.byteStream().use { input ->
                        while (true) {
                            val read = input.read(buffer)
                            if (read == -1) break
                            output.write(buffer, 0, read)
                            downloaded += read
                            if (totalBytes > 0) {
                                val pct = ((downloaded * 100) / totalBytes).toInt()
                                if (pct != lastReportProgress) {
                                    lastReportProgress = pct
                                    updateItem(song.id, persist = false) {
                                        it.copy(
                                            progress = (downloaded.toFloat() / totalBytes).coerceIn(0f, 1f),
                                            downloadedBytes = downloaded,
                                            totalBytes = totalBytes
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                val offlineSong = song.copy(
                    sourceType = SongSourceType.DOWNLOADED,
                    localPath = targetFile.absolutePath,
                    localUri = targetFile.toURI().toString()
                )
                updateItem(song.id) {
                    it.copy(
                        song = offlineSong,
                        status = DownloadStatus.COMPLETED,
                        progress = 1f,
                        downloadedBytes = downloaded,
                        totalBytes = totalBytes.takeIf { t -> t > 0 } ?: downloaded,
                        filePath = targetFile.absolutePath,
                        errorMessage = null
                    )
                }
            }
        }.onFailure { err ->
            if (targetFile.exists()) targetFile.delete()
            updateItem(song.id) {
                it.copy(
                    status = DownloadStatus.FAILED,
                    errorMessage = err.message ?: "下载出错"
                )
            }
        }
    }

    fun deleteDownload(songId: Long) {
        val target = _items.value.firstOrNull { it.song.id == songId }
        target?.filePath?.let { path ->
            runCatching { File(path).delete() }
        }
        _items.update { list -> list.filterNot { it.song.id == songId } }
        persistIndex()
    }

    private fun updateItem(
        songId: Long,
        persist: Boolean = true,
        transform: (DownloadItem) -> DownloadItem
    ) {
        _items.update { list ->
            list.map { item -> if (item.song.id == songId) transform(item) else item }
        }
        if (persist) persistIndex()
    }
}
