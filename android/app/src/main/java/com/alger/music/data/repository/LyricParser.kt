package com.alger.music.data.repository

import com.alger.music.data.model.LyricLine
import com.alger.music.data.model.LyricsData

/**
 * LRC 歌词与双语翻译对齐解析器。
 */
object LyricParser {
    private val TIME_TAG_REGEX = Regex("\\[(\\d{1,3}):(\\d{1,2})(?:[.:](\\d{1,3}))?\\]")
    private val META_TAG_REGEX = Regex("^\\[(ti|ar|al|by|offset|re|ve):.*\\]$", RegexOption.IGNORE_CASE)

    fun parse(rawLyric: String?, rawTranslation: String? = null): LyricsData {
        if (rawLyric.isNullOrBlank()) {
            return LyricsData(emptyList(), isInstrumental = true)
        }

        val mainEntries = parseLines(rawLyric)
        if (mainEntries.isEmpty()) {
            return LyricsData(emptyList(), isInstrumental = true)
        }

        val translationMap = parseLines(rawTranslation.orEmpty())
            .associateBy({ it.first }, { it.second })

        val merged = mainEntries.map { (timeMs, text) ->
            val matchedTranslation = translationMap[timeMs]
                ?: translationMap.entries.minByOrNull { kotlin.math.abs(it.key - timeMs) }
                    ?.takeIf { kotlin.math.abs(it.key - timeMs) <= 300L }
                    ?.value
            LyricLine(
                timeMs = timeMs,
                text = text,
                translation = matchedTranslation?.takeIf { it.isNotBlank() && it != text }
            )
        }

        val instrumental = merged.size == 1 &&
            (merged.first().text.contains("纯音乐") || merged.first().text.contains("暂无歌词"))
        return LyricsData(lines = merged, isInstrumental = instrumental)
    }

    fun findActiveLineIndex(lines: List<LyricLine>, positionMs: Long): Int {
        if (lines.isEmpty()) return -1
        var result = 0
        for (i in lines.indices) {
            if (lines[i].timeMs <= positionMs + 120L) {
                result = i
            } else {
                break
            }
        }
        return result
    }

    private fun parseLines(raw: String): List<Pair<Long, String>> {
        val entries = mutableListOf<Pair<Long, String>>()
        raw.lineSequence().forEach { originalLine ->
            val line = originalLine.trim()
            if (line.isEmpty() || META_TAG_REGEX.matches(line)) return@forEach

            val matches = TIME_TAG_REGEX.findAll(line).toList()
            if (matches.isEmpty()) return@forEach

            val text = line.replace(TIME_TAG_REGEX, "").trim()
            if (text.isEmpty()) return@forEach

            for (match in matches) {
                val minutes = match.groupValues[1].toLongOrNull() ?: continue
                val seconds = match.groupValues[2].toLongOrNull() ?: continue
                val fractionStr = match.groupValues[3]
                val millis = when (fractionStr.length) {
                    0 -> 0L
                    1 -> (fractionStr.toLongOrNull() ?: 0L) * 100L
                    2 -> (fractionStr.toLongOrNull() ?: 0L) * 10L
                    else -> fractionStr.take(3).toLongOrNull() ?: 0L
                }
                val totalMs = minutes * 60_000L + seconds * 1_000L + millis
                entries.add(totalMs to text)
            }
        }
        return entries.sortedBy { it.first }
    }
}
