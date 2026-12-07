package com.va.voiceassistant.orchestration

import com.va.voiceassistant.music.MusicCommand

internal object MusicHoldPolicy {
    fun shouldPauseAfterAction(
        command: MusicCommand,
        musicAlreadyHeld: Boolean,
    ): Boolean = when (command) {
        MusicCommand.Pause, MusicCommand.Open -> false
        // 「繼續播放／繼續撥放」會略過 Follow Up 立刻回到播放：
        // 若本輪喚醒時已暫停則維持按住到話音結束才放開；原本未按住時不再二次暫停。
        MusicCommand.ResumeMedia -> musicAlreadyHeld
        MusicCommand.Play, MusicCommand.PlayFavorites, MusicCommand.Next, MusicCommand.Previous,
        is MusicCommand.SearchAndPlay, is MusicCommand.PlayArtist -> true
        else -> musicAlreadyHeld
    }
}
