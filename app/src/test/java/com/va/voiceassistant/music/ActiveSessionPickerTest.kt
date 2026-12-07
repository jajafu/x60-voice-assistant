package com.va.voiceassistant.music

import android.media.session.PlaybackState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ActiveSessionPickerTest {
    @Test
    fun `playing session wins over paused and buffering ones`() {
        val sessions = listOf(
            ActiveSessionSnapshot("paused.app", PlaybackState.STATE_PAUSED),
            ActiveSessionSnapshot("buffering.app", PlaybackState.STATE_BUFFERING),
            ActiveSessionSnapshot("playing.app", PlaybackState.STATE_PLAYING),
        )

        assertEquals("playing.app", ActiveSessionPicker.playing(sessions)?.packageName)
    }

    @Test
    fun `buffering is used only when nothing is playing`() {
        val sessions = listOf(
            ActiveSessionSnapshot("paused.app", PlaybackState.STATE_PAUSED),
            ActiveSessionSnapshot("buffering.app", PlaybackState.STATE_BUFFERING),
        )

        assertEquals("buffering.app", ActiveSessionPicker.playing(sessions)?.packageName)
    }

    @Test
    fun `paused stopped or unknown sessions are left alone`() {
        val sessions = listOf(
            ActiveSessionSnapshot("paused.app", PlaybackState.STATE_PAUSED),
            ActiveSessionSnapshot("stopped.app", PlaybackState.STATE_STOPPED),
            ActiveSessionSnapshot("none.app", PlaybackState.STATE_NONE),
        )

        assertNull(ActiveSessionPicker.playing(sessions))
        assertNull(ActiveSessionPicker.playing(emptyList()))
    }

    @Test
    fun `hasPlaying is true only for playing or buffering`() {
        assertEquals(
            true,
            ActiveSessionPicker.hasPlaying(
                listOf(
                    ActiveSessionSnapshot("held.app", PlaybackState.STATE_PAUSED),
                    ActiveSessionSnapshot("other.app", PlaybackState.STATE_PLAYING),
                ),
            ),
        )
        assertEquals(
            true,
            ActiveSessionPicker.hasPlaying(
                listOf(ActiveSessionSnapshot("other.app", PlaybackState.STATE_BUFFERING)),
            ),
        )
        assertEquals(
            false,
            ActiveSessionPicker.hasPlaying(
                listOf(ActiveSessionSnapshot("held.app", PlaybackState.STATE_PAUSED)),
            ),
        )
        assertEquals(false, ActiveSessionPicker.hasPlaying(emptyList()))
    }

    @Test
    fun `playingIndex points at the playing session when one package has two sessions`() {
        val sessions = listOf(
            ActiveSessionSnapshot("same.app", PlaybackState.STATE_PAUSED),
            ActiveSessionSnapshot("same.app", PlaybackState.STATE_PLAYING),
        )

        assertEquals(1, ActiveSessionPicker.playingIndex(sessions))
        assertEquals(PlaybackState.STATE_PLAYING, ActiveSessionPicker.playing(sessions)?.state)
        assertNull(ActiveSessionPicker.playingIndex(emptyList()))
    }

    @Test
    fun `externalPlayingIndex picks playing YouTube and skips configured MusicCabin`() {
        val ytPlaying = listOf(
            ActiveSessionSnapshot("com.jajafu.musiccabin", PlaybackState.STATE_PAUSED),
            ActiveSessionSnapshot("com.google.android.youtube", PlaybackState.STATE_PLAYING),
        )
        assertEquals(
            1,
            ActiveSessionPicker.externalPlayingIndex(
                ytPlaying,
                selfPackageName = "com.va.voiceassistant",
                configuredMusicPackage = "com.jajafu.musiccabin",
            ),
        )

        val mcPlaying = listOf(
            ActiveSessionSnapshot("com.jajafu.musiccabin", PlaybackState.STATE_PLAYING),
            ActiveSessionSnapshot("com.google.android.youtube", PlaybackState.STATE_PAUSED),
        )
        assertNull(
            ActiveSessionPicker.externalPlayingIndex(
                mcPlaying,
                selfPackageName = "com.va.voiceassistant",
                configuredMusicPackage = "com.jajafu.musiccabin",
            ),
        )
    }

    @Test
    fun `externalControlIndex prefers active playing app and falls back to most recently active paused session`() {
        val self = "com.va.voiceassistant"
        val mc = "com.jajafu.musiccabin"
        val yt = "com.google.android.youtube"

        // YouTube 播放中、MusicCabin 暫停中 → 控制 YouTube。
        assertEquals(
            1,
            ActiveSessionPicker.externalControlIndex(
                listOf(
                    ActiveSessionSnapshot(mc, PlaybackState.STATE_PAUSED),
                    ActiveSessionSnapshot(yt, PlaybackState.STATE_PLAYING),
                ),
                selfPackageName = self,
                configuredMusicPackage = mc,
            ),
        )

        // MusicCabin 播放中、YouTube 暫停中 → 回 null 交給 MusicCabin。
        assertNull(
            ActiveSessionPicker.externalControlIndex(
                listOf(
                    ActiveSessionSnapshot(yt, PlaybackState.STATE_PAUSED),
                    ActiveSessionSnapshot(mc, PlaybackState.STATE_PLAYING),
                ),
                selfPackageName = self,
                configuredMusicPackage = mc,
            ),
        )

        // 兩個都暫停，YouTube 排在最前面（最後取得媒體控制權）→ 控制 YouTube。
        assertEquals(
            0,
            ActiveSessionPicker.externalControlIndex(
                listOf(
                    ActiveSessionSnapshot(yt, PlaybackState.STATE_PAUSED),
                    ActiveSessionSnapshot(mc, PlaybackState.STATE_PAUSED),
                ),
                selfPackageName = self,
                configuredMusicPackage = mc,
            ),
        )

        // 兩個都暫停，MusicCabin 排在最前面 → 回 null 交給 MusicCabin。
        assertNull(
            ActiveSessionPicker.externalControlIndex(
                listOf(
                    ActiveSessionSnapshot(mc, PlaybackState.STATE_PAUSED),
                    ActiveSessionSnapshot(yt, PlaybackState.STATE_PAUSED),
                ),
                selfPackageName = self,
                configuredMusicPackage = mc,
            ),
        )

        // 未設定音樂 App 時，即使只有暫停中的 YouTube 也能控制；忽略本 App 與 STOPPED。
        assertEquals(
            2,
            ActiveSessionPicker.externalControlIndex(
                listOf(
                    ActiveSessionSnapshot(self, PlaybackState.STATE_PLAYING),
                    ActiveSessionSnapshot("stopped.app", PlaybackState.STATE_STOPPED),
                    ActiveSessionSnapshot(yt, PlaybackState.STATE_PAUSED),
                ),
                selfPackageName = self,
                configuredMusicPackage = null,
            ),
        )
    }
}
