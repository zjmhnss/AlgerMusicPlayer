package com.alger.music.data.repository

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.alger.music.data.model.AppSettings
import com.alger.music.data.model.Song
import com.alger.music.data.model.UserProfile
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "alger_music_prefs")

class SettingsRepository(
    private val context: Context,
    private val json: Json = Json { ignoreUnknownKeys = true; isLenient = true }
) {
    private object Keys {
        val SETTINGS = stringPreferencesKey("app_settings")
        val COOKIE = stringPreferencesKey("netease_cookie")
        val USER_PROFILE = stringPreferencesKey("user_profile")
        val RECENT_SONGS = stringPreferencesKey("recent_songs")
        val FAVORITE_SONGS = stringPreferencesKey("favorite_songs")
    }

    val settingsFlow: Flow<AppSettings> = context.dataStore.data.map { prefs ->
        prefs[Keys.SETTINGS]?.let { raw ->
            runCatching { json.decodeFromString<AppSettings>(raw) }.getOrNull()
        } ?: AppSettings()
    }

    val cookieFlow: Flow<String> = context.dataStore.data.map { prefs ->
        prefs[Keys.COOKIE].orEmpty()
    }

    val userProfileFlow: Flow<UserProfile?> = context.dataStore.data.map { prefs ->
        prefs[Keys.USER_PROFILE]?.let { raw ->
            runCatching { json.decodeFromString<UserProfile>(raw) }.getOrNull()
        }
    }

    val recentSongsFlow: Flow<List<Song>> = context.dataStore.data.map { prefs ->
        prefs[Keys.RECENT_SONGS]?.let { raw ->
            runCatching { json.decodeFromString<List<Song>>(raw) }.getOrNull()
        }.orEmpty()
    }

    val favoriteSongsFlow: Flow<List<Song>> = context.dataStore.data.map { prefs ->
        prefs[Keys.FAVORITE_SONGS]?.let { raw ->
            runCatching { json.decodeFromString<List<Song>>(raw) }.getOrNull()
        }.orEmpty()
    }

    suspend fun getSettings(): AppSettings = settingsFlow.first()

    suspend fun getCookie(): String = cookieFlow.first()

    suspend fun updateSettings(transform: (AppSettings) -> AppSettings) {
        context.dataStore.edit { prefs ->
            val current = prefs[Keys.SETTINGS]?.let {
                runCatching { json.decodeFromString<AppSettings>(it) }.getOrNull()
            } ?: AppSettings()
            prefs[Keys.SETTINGS] = json.encodeToString(transform(current))
        }
    }

    suspend fun saveSession(cookie: String, profile: UserProfile) {
        context.dataStore.edit { prefs ->
            prefs[Keys.COOKIE] = cookie
            prefs[Keys.USER_PROFILE] = json.encodeToString(profile)
        }
    }

    suspend fun clearSession() {
        context.dataStore.edit { prefs ->
            prefs.remove(Keys.COOKIE)
            prefs.remove(Keys.USER_PROFILE)
        }
    }

    suspend fun addRecentSong(song: Song) {
        context.dataStore.edit { prefs ->
            val current = prefs[Keys.RECENT_SONGS]?.let {
                runCatching { json.decodeFromString<List<Song>>(it) }.getOrNull()
            }.orEmpty().toMutableList()
            current.removeAll { it.id == song.id && it.sourceType == song.sourceType }
            current.add(0, song)
            if (current.size > 100) {
                current.subList(100, current.size).clear()
            }
            prefs[Keys.RECENT_SONGS] = json.encodeToString(current)
        }
    }

    suspend fun clearRecentSongs() {
        context.dataStore.edit { it.remove(Keys.RECENT_SONGS) }
    }

    suspend fun toggleFavorite(song: Song): Boolean {
        var added = false
        context.dataStore.edit { prefs ->
            val current = prefs[Keys.FAVORITE_SONGS]?.let {
                runCatching { json.decodeFromString<List<Song>>(it) }.getOrNull()
            }.orEmpty().toMutableList()
            val idx = current.indexOfFirst { it.id == song.id }
            if (idx >= 0) {
                current.removeAt(idx)
                added = false
            } else {
                current.add(0, song)
                added = true
            }
            prefs[Keys.FAVORITE_SONGS] = json.encodeToString(current)
        }
        return added
    }
}
