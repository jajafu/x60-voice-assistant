package com.va.voiceassistant.music

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TvMusicLaunchPolicyTest {

    @Test
    fun `電視上播放類指令要先把 MusicCabin 叫到前景`() {
        assertTrue(TvMusicLaunchPolicy.shouldBringToForeground(isTv = true, MusicCommand.Play))
        assertTrue(TvMusicLaunchPolicy.shouldBringToForeground(isTv = true, MusicCommand.PlayFavorites))
        assertTrue(TvMusicLaunchPolicy.shouldBringToForeground(isTv = true, MusicCommand.SearchAndPlay("晴天")))
        assertTrue(TvMusicLaunchPolicy.shouldBringToForeground(isTv = true, MusicCommand.PlayArtist("周杰倫")))
    }

    @Test
    fun `電視上非播放起始指令不需要叫前景`() {
        assertFalse(TvMusicLaunchPolicy.shouldBringToForeground(isTv = true, MusicCommand.Pause))
        assertFalse(TvMusicLaunchPolicy.shouldBringToForeground(isTv = true, MusicCommand.Next))
        assertFalse(TvMusicLaunchPolicy.shouldBringToForeground(isTv = true, MusicCommand.Previous))
        assertFalse(TvMusicLaunchPolicy.shouldBringToForeground(isTv = true, MusicCommand.VolumeUp))
        assertFalse(TvMusicLaunchPolicy.shouldBringToForeground(isTv = true, MusicCommand.SaveCurrent))
        assertFalse(TvMusicLaunchPolicy.shouldBringToForeground(isTv = true, MusicCommand.NowPlaying))
    }

    @Test
    fun `手機上不預先搶前景`() {
        assertFalse(TvMusicLaunchPolicy.shouldBringToForeground(isTv = false, MusicCommand.Play))
        assertFalse(TvMusicLaunchPolicy.shouldBringToForeground(isTv = false, MusicCommand.PlayFavorites))
        assertFalse(TvMusicLaunchPolicy.shouldBringToForeground(isTv = false, MusicCommand.SearchAndPlay("晴天")))
        assertFalse(TvMusicLaunchPolicy.shouldBringToForeground(isTv = false, MusicCommand.PlayArtist("周杰倫")))
    }

    @Test
    fun `手機上播放起始指令僅在冷啟動無回應或逾時白名單才喚起前景重試`() {
        val timeout = VoiceControlResult(false, "timeout", null, null, null, "")
        val noResult = VoiceControlResult(false, "no_result", null, null, null, "")
        val error = VoiceControlResult(false, "error", null, null, null, "")
        val errorWithMsg = VoiceControlResult(false, "timeout", null, null, null, "網路連線失敗")
        val denied = VoiceControlResult(false, "denied", null, null, null, "")
        val noReceiver = VoiceControlResult(false, "no_receiver", null, null, null, "")
        val notFound = VoiceControlResult(false, "not_found", null, null, null, "找不到")
        val ok = VoiceControlResult(true, "played", "晴天", "周杰倫", null, "")

        // 冷啟動 + 白名單狀態 + 無具體訊息 -> 應拉起前景重試
        assertTrue(TvMusicLaunchPolicy.shouldRetryAfterForegroundLaunch(false, MusicCommand.Play, timeout, wasActiveOrWarm = false))
        assertTrue(TvMusicLaunchPolicy.shouldRetryAfterForegroundLaunch(false, MusicCommand.SearchAndPlay("晴天"), noResult, wasActiveOrWarm = false))

        // 熱機／剛暫停過 -> 不拉前景重試
        assertFalse(TvMusicLaunchPolicy.shouldRetryAfterForegroundLaunch(false, MusicCommand.Play, timeout, wasActiveOrWarm = true))
        // 非白名單或已附具體錯誤訊息 -> 不拉前景重試
        assertFalse(TvMusicLaunchPolicy.shouldRetryAfterForegroundLaunch(false, MusicCommand.PlayFavorites, error, wasActiveOrWarm = false))
        assertFalse(TvMusicLaunchPolicy.shouldRetryAfterForegroundLaunch(false, MusicCommand.Play, errorWithMsg, wasActiveOrWarm = false))
        assertFalse(TvMusicLaunchPolicy.shouldRetryAfterForegroundLaunch(false, MusicCommand.Play, denied, wasActiveOrWarm = false))
        assertFalse(TvMusicLaunchPolicy.shouldRetryAfterForegroundLaunch(false, MusicCommand.Play, noReceiver, wasActiveOrWarm = false))
        assertFalse(TvMusicLaunchPolicy.shouldRetryAfterForegroundLaunch(false, MusicCommand.SearchAndPlay("晴天"), notFound, wasActiveOrWarm = false))
        assertFalse(TvMusicLaunchPolicy.shouldRetryAfterForegroundLaunch(false, MusicCommand.Play, ok, wasActiveOrWarm = false))
        assertFalse(TvMusicLaunchPolicy.shouldRetryAfterForegroundLaunch(false, MusicCommand.Next, timeout, wasActiveOrWarm = false))
        assertFalse(TvMusicLaunchPolicy.shouldRetryAfterForegroundLaunch(true, MusicCommand.Play, timeout, wasActiveOrWarm = false))
    }

    @Test
    fun `只有純本機起播才適用快速冷啟動探測逾時`() {
        assertTrue(TvMusicLaunchPolicy.supportsFastColdProbe(MusicCommand.Play))
        assertTrue(TvMusicLaunchPolicy.supportsFastColdProbe(MusicCommand.PlayFavorites))
        assertFalse(TvMusicLaunchPolicy.supportsFastColdProbe(MusicCommand.SearchAndPlay("晴天")))
        assertFalse(TvMusicLaunchPolicy.supportsFastColdProbe(MusicCommand.PlayArtist("周杰倫")))
    }
}
