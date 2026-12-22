package com.alger.music.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.alger.music.BuildConfig
import com.alger.music.data.model.ApiMode
import com.alger.music.data.model.AppSettings
import com.alger.music.data.model.AudioQuality
import com.alger.music.data.model.ThemeMode
import kotlinx.coroutines.launch

@Composable
fun SettingsScreen(
    settings: AppSettings,
    onUpdateSettings: ((AppSettings) -> AppSettings) -> Unit,
    onTestRemoteServer: suspend (String) -> Result<String>,
    onClearCache: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var remoteUrlDraft by remember(settings.remoteApiUrl) { mutableStateOf(settings.remoteApiUrl) }
    var resolveUrlDraft by remember(settings.customResolveUrl) { mutableStateOf(settings.customResolveUrl) }
    var isTesting by remember { mutableStateOf(false) }
    var testResultText by remember { mutableStateOf<String?>(null) }
    var testSuccess by remember { mutableStateOf(false) }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
        contentPadding = PaddingValues(16.dp, 14.dp, 16.dp, 120.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Text(
                text = "设置",
                style = MaterialTheme.typography.headlineSmall
            )
        }

        item {
            SettingsCard(title = "API 与音源服务", icon = Icons.Rounded.Cloud) {
                Text(
                    text = "选择请求模式",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                ApiModeOption(
                    title = "混合模式（推荐）",
                    desc = "已配置远程地址时优先走远程，失败自动回退直连",
                    selected = settings.apiMode == ApiMode.HYBRID,
                    onClick = { onUpdateSettings { it.copy(apiMode = ApiMode.HYBRID) } }
                )
                ApiModeOption(
                    title = "纯客户端直连",
                    desc = "内置 WEAPI / EAPI 加密直接请求网易云官方接口",
                    selected = settings.apiMode == ApiMode.DIRECT,
                    onClick = { onUpdateSettings { it.copy(apiMode = ApiMode.DIRECT) } }
                )
                ApiModeOption(
                    title = "仅远程服务",
                    desc = "连接自建 NeteaseCloudMusicApi 或桌面端局域网服务",
                    selected = settings.apiMode == ApiMode.REMOTE,
                    onClick = { onUpdateSettings { it.copy(apiMode = ApiMode.REMOTE) } }
                )

                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = remoteUrlDraft,
                    onValueChange = { remoteUrlDraft = it },
                    label = { Text("远程 API 服务地址（可选）") },
                    placeholder = { Text("例如 http://192.168.1.10:30488") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = resolveUrlDraft,
                    onValueChange = { resolveUrlDraft = it },
                    label = { Text("自定义音源解析接口（可选）") },
                    placeholder = { Text("支持 {id} 占位符或 ?id= 参数") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = {
                            onUpdateSettings {
                                it.copy(
                                    remoteApiUrl = remoteUrlDraft.trim(),
                                    customResolveUrl = resolveUrlDraft.trim()
                                )
                            }
                            testResultText = "配置已保存"
                            testSuccess = true
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("保存配置")
                    }
                    OutlinedButton(
                        enabled = !isTesting && remoteUrlDraft.isNotBlank(),
                        onClick = {
                            scope.launch {
                                isTesting = true
                                testResultText = null
                                val res = onTestRemoteServer(remoteUrlDraft.trim())
                                isTesting = false
                                res.onSuccess {
                                    testSuccess = true
                                    testResultText = it
                                }.onFailure {
                                    testSuccess = false
                                    testResultText = "连接失败：${it.message}"
                                }
                            }
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        if (isTesting) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        } else {
                            Text("测试连接")
                        }
                    }
                }
                testResultText?.let { msg ->
                    Spacer(Modifier.height(6.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (testSuccess) {
                            Icon(
                                Icons.Rounded.CheckCircle,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(4.dp))
                        }
                        Text(
                            text = msg,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (testSuccess) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                        )
                    }
                }
            }
        }

        item {
            SettingsCard(title = "播放音质偏好", icon = Icons.Rounded.GraphicEq) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AudioQuality.entries.forEach { quality ->
                        FilterChip(
                            selected = settings.audioQuality == quality,
                            onClick = { onUpdateSettings { it.copy(audioQuality = quality) } },
                            label = { Text(quality.label) }
                        )
                    }
                }
            }
        }

        item {
            SettingsCard(title = "外观主题", icon = Icons.Rounded.Palette) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ThemeMode.entries.forEach { mode ->
                        FilterChip(
                            selected = settings.themeMode == mode,
                            onClick = { onUpdateSettings { it.copy(themeMode = mode) } },
                            label = { Text(mode.label) }
                        )
                    }
                }
            }
        }

        item {
            SettingsCard(title = "缓存与关于", icon = Icons.Rounded.CleaningServices) {
                OutlinedButton(
                    onClick = onClearCache,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("清除歌词与最近播放缓存")
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "Alger Music Player Android v${BuildConfig.VERSION_NAME}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = "基于 Kotlin + Jetpack Compose + Media3 原生构建",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun SettingsCard(
    title: String,
    icon: ImageVector,
    content: @Composable () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(8.dp))
                Text(title, style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold))
            }
            Spacer(Modifier.height(4.dp))
            content()
        }
    }
}

@Composable
private fun ApiModeOption(
    title: String,
    desc: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RadioButton(selected = selected, onClick = onClick)
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            Text(
                desc,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
