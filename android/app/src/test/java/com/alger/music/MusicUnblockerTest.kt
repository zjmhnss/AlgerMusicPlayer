package com.alger.music

import com.alger.music.data.model.Artist
import com.alger.music.data.model.Song
import com.alger.music.data.network.MusicUnblocker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class MusicUnblockerTest {
    @Test
    fun parsesKuwoSingleQuotePseudoJsonWithHtmlEntities() {
        val raw = "{'HIT':'2','abslist':[{'AARTIST':'Jay&nbsp;Chou','ARTIST':'周杰伦&amp;朋友','DURATION':'269','MUSICRID':'MUSIC_51685512','SONGNAME':'晴天'},{'ARTIST':'翻唱歌手','DURATION':'200','MUSICRID':'MUSIC_999999','SONGNAME':'晴天 (Cover)'}]}"
        val candidates = MusicUnblocker.parseKuwoSearchCandidates(raw)
        assertEquals(2, candidates.size)
        assertEquals("51685512", candidates[0].rid)
        assertEquals("晴天", candidates[0].name)
        assertEquals("周杰伦&朋友", candidates[0].artist)
        assertEquals(269, candidates[0].durationSec)
    }

    @Test
    fun pickBestKuwoCandidateMatchesOriginalArtistAndRejectsCover() {
        val raw = "{'abslist':[{'ARTIST':'某翻唱达人','DURATION':'268','MUSICRID':'MUSIC_111111','SONGNAME':'晴天'},{'ARTIST':'周杰伦','DURATION':'269','MUSICRID':'MUSIC_51685512','SONGNAME':'晴天'}]}"
        val candidates = MusicUnblocker.parseKuwoSearchCandidates(raw)
        val song = Song(
            id = 186016L,
            name = "晴天",
            artists = listOf(Artist(name = "周杰伦")),
            durationMs = 269_000L
        )
        val best = MusicUnblocker.pickBestKuwoCandidate(candidates, song)
        assertNotNull(best)
        assertEquals("51685512", best!!.rid)

        val mismatchSong = Song(
            id = 1L,
            name = "晴天",
            artists = listOf(Artist(name = "完全不存在的歌手")),
            durationMs = 269_000L
        )
        assertNull(MusicUnblocker.pickBestKuwoCandidate(candidates, mismatchSong))
    }

    @Test
    fun parsesNestedPayInfoAndEscapedUnicodeInRealKuwoResponse() {
        val raw = "{'HIT':'250','abslist':[" +
            "{'ARTIST':'那英\\\\u0026草蜢','DURATION':'235','MUSICRID':'MUSIC_683494880','NAME':'半点心','SONGNAME':'半点心&nbsp;(2026现场)','audiobookpayinfo':{'download':'0','play':'0'},'mvpayinfo':{'down':'0','vid':'0'},'payInfo':{'feeType':{'album':'0','song':'0'},'paytagindex':{'AR501':8}}}," +
            "{'ARTIST':'草蜢','DURATION':'170','MUSICRID':'MUSIC_488970370','NAME':'半点心','SONGNAME':'半点心&nbsp;(DJ版)','payInfo':{'feeType':{'vip':'0'}}}" +
            "],'searchgroup':'englishcorrect'}"

        val candidates = MusicUnblocker.parseKuwoSearchCandidates(raw)
        assertEquals(2, candidates.size)
        assertEquals("683494880", candidates[0].rid)
        assertEquals("那英&草蜢", candidates[0].artist)
        assertEquals(235, candidates[0].durationSec)
        assertEquals("488970370", candidates[1].rid)

        val song = Song(
            id = 285240L,
            name = "半点心",
            artists = listOf(Artist(name = "草蜢")),
            durationMs = 235_000L
        )
        val best = MusicUnblocker.pickBestKuwoCandidate(candidates, song)
        assertNotNull(best)
        assertEquals("683494880", best!!.rid)
    }

    @Test
    fun prefersStudioVersionOverLiveDjAndInstrumental() {
        val raw = "{'abslist':[" +
            "{'ARTIST':'那英\\\\u0026草蜢','DURATION':'235','MUSICRID':'MUSIC_1','SONGNAME':'半点心 (2026演唱会现场)'}," +
            "{'ARTIST':'草蜢','DURATION':'235','MUSICRID':'MUSIC_2','SONGNAME':'半点心 (DJ 阿树版)'}," +
            "{'ARTIST':'草蜢','DURATION':'235','MUSICRID':'MUSIC_3','SONGNAME':'半点心 (伴奏)'}," +
            "{'ARTIST':'迷鹿','DURATION':'235','MUSICRID':'MUSIC_4','SONGNAME':'半点心 (cover: 草蜢)'}," +
            "{'ARTIST':'草蜢','DURATION':'236','MUSICRID':'MUSIC_5','SONGNAME':'半点心'}" +
            "]}"
        val candidates = MusicUnblocker.parseKuwoSearchCandidates(raw)
        val song = Song(
            id = 285240L,
            name = "半点心",
            artists = listOf(Artist(name = "草蜢")),
            durationMs = 235_000L
        )
        val best = MusicUnblocker.pickBestKuwoCandidate(candidates, song)
        assertNotNull(best)
        assertEquals("MUSIC_5".removePrefix("MUSIC_"), best!!.rid)
    }

    @Test
    fun parsesMiguSearchAndPrefersStudioOriginal() {
        val raw = """
            {"code":"000000","songResultData":{"result":[
              {"id":"2001","name":"半点心 (Live)","singers":[{"name":"那英"},{"name":"草蜢"}]},
              {"id":"1003157791","name":"半点心","singers":[{"name":"草蜢"}]}
            ]}}
        """.trimIndent()
        val candidates = MusicUnblocker.parseMiguSearchCandidates(raw)
        assertEquals(2, candidates.size)
        val song = Song(
            id = 285240L,
            name = "半点心",
            artists = listOf(Artist(name = "草蜢")),
            durationMs = 232_000L
        )
        val ranked = MusicUnblocker.rankMiguCandidates(candidates, song)
        assertEquals("1003157791", ranked.first().id)
    }
}
