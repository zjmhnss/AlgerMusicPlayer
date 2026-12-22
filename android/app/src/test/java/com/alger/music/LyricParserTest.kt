package com.alger.music

import com.alger.music.data.repository.LyricParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricParserTest {
    @Test
    fun parsesMultiTagAndMergesTranslation() {
        val lrc = """
            [ti:测试歌曲]
            [ar:测试歌手]
            [00:10.50][00:30.200]Hello world
            [00:15.00]Second line
        """.trimIndent()
        val tlrc = """
            [00:10.50]你好世界
            [00:30.20]你好世界
        """.trimIndent()

        val result = LyricParser.parse(lrc, tlrc)
        assertFalse(result.isInstrumental)
        assertEquals(3, result.lines.size)

        assertEquals(10_500L, result.lines[0].timeMs)
        assertEquals("Hello world", result.lines[0].text)
        assertEquals("你好世界", result.lines[0].translation)

        assertEquals(15_000L, result.lines[1].timeMs)
        assertEquals("Second line", result.lines[1].text)
        assertNull(result.lines[1].translation)

        assertEquals(30_200L, result.lines[2].timeMs)
        assertEquals("你好世界", result.lines[2].translation)
    }

    @Test
    fun findsActiveLineIndexCorrectly() {
        val lrc = """
            [00:05.00]Line 1
            [00:12.00]Line 2
            [00:20.00]Line 3
        """.trimIndent()
        val lines = LyricParser.parse(lrc).lines
        assertEquals(0, LyricParser.findActiveLineIndex(lines, 1_000L))
        assertEquals(0, LyricParser.findActiveLineIndex(lines, 5_000L))
        assertEquals(1, LyricParser.findActiveLineIndex(lines, 12_500L))
        assertEquals(2, LyricParser.findActiveLineIndex(lines, 25_000L))
    }

    @Test
    fun emptyLyricReturnsInstrumental() {
        val result = LyricParser.parse("")
        assertTrue(result.isInstrumental)
        assertTrue(result.lines.isEmpty())
        assertEquals(-1, LyricParser.findActiveLineIndex(result.lines, 0L))
    }
}
