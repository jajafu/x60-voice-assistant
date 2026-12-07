package com.va.voiceassistant.music

/** The player is paused during a voice session, so the spoken reply may describe what will play next. */
object MusicReplyFormatter {
    fun currentTrack(title: String?, artist: String?): String {
        val song = title?.trim()?.takeIf(String::isNotEmpty)
            ?: return "播放器沒有提供這首歌的歌名。"
        val singer = artist?.trim()?.takeIf(String::isNotEmpty)
            ?: return "這首歌叫$song，但播放器沒有提供歌手。"
        return "這首歌是${singer}唱的${song}。"
    }

    fun confirmedPlayback(command: MusicCommand, title: String?, artist: String?): MusicActionResult {
        val track = title?.trim()?.takeIf(String::isNotEmpty)?.let { cleanTitle ->
            val cleanArtist = artist?.trim()?.takeIf(String::isNotEmpty)
            if (cleanArtist == null) "《$cleanTitle》" else "${cleanArtist}的《$cleanTitle》"
        }
        val immediate = when (command) {
            MusicCommand.Play, is MusicCommand.SearchAndPlay, is MusicCommand.PlayArtist ->
                if (track == null) "好的，音樂已開始播放。" else "好的，正在播放$track。"
            MusicCommand.ResumeMedia ->
                if (track == null) "好的，已繼續播放。" else "好的，繼續播放$track。"
            MusicCommand.PlayFavorites ->
                if (track == null) "好的，正在播放喜愛歌曲。" else "好的，正在播放喜愛歌曲：$track。"
            MusicCommand.Next ->
                if (track == null) "好的，已切到下一首。" else "好的，下一首是$track。"
            MusicCommand.Previous ->
                if (track == null) "好的，已切到上一首。" else "好的，上一首是$track。"
            MusicCommand.Pause, MusicCommand.Open, MusicCommand.NowPlaying,
            MusicCommand.RepeatOne, MusicCommand.RepeatOff, MusicCommand.RepeatAll,
            MusicCommand.RepeatState,
            MusicCommand.VolumeUp, MusicCommand.VolumeDown, is MusicCommand.VolumeSet,
            MusicCommand.VolumeGet,
            MusicCommand.SaveCurrent, MusicCommand.RemoveCurrent -> error("No confirmed playback for $command")
        }
        val deferred = when (command) {
            MusicCommand.Play, is MusicCommand.SearchAndPlay, is MusicCommand.PlayArtist ->
                if (track == null) "好的，準備播放音樂。" else "好的，準備播放$track。"
            MusicCommand.ResumeMedia ->
                if (track == null) "好的，繼續播放。" else "好的，繼續播放$track。"
            MusicCommand.PlayFavorites ->
                if (track == null) "好的，準備播放喜愛歌曲。" else "好的，準備播放喜愛歌曲：$track。"
            MusicCommand.Next ->
                if (track == null) "好的，已切到下一首，稍後播放。" else "好的，下一首是$track，稍後播放。"
            MusicCommand.Previous ->
                if (track == null) "好的，已切到上一首，稍後播放。" else "好的，上一首是$track，稍後播放。"
            MusicCommand.Pause, MusicCommand.Open, MusicCommand.NowPlaying,
            MusicCommand.RepeatOne, MusicCommand.RepeatOff, MusicCommand.RepeatAll,
            MusicCommand.RepeatState,
            MusicCommand.VolumeUp, MusicCommand.VolumeDown, is MusicCommand.VolumeSet,
            MusicCommand.VolumeGet,
            MusicCommand.SaveCurrent, MusicCommand.RemoveCurrent -> error("No deferred playback for $command")
        }
        return MusicActionResult(
            message = immediate,
            deferredMessage = deferred,
            confirmedPlayback = true,
            skipFollowUp = command == MusicCommand.ResumeMedia,
        )
    }

    /** 外部活躍媒體 App（如前景 YouTube）的確認回覆，避免強套「音樂／下一首」措辭。 */
    fun externalMediaResumed(title: String?): MusicActionResult {
        val label = title?.trim()?.takeIf { it.isNotEmpty() }?.let { "《$it》" }
        return MusicActionResult(
            message = if (label == null) "好的，已繼續播放。" else "好的，繼續播放$label。",
            deferredMessage = if (label == null) "好的，繼續播放。" else "好的，繼續播放$label。",
            confirmedPlayback = true,
            skipFollowUp = true,
        )
    }

    fun externalMediaSkipped(
        next: Boolean,
        title: String?,
        restartedCurrent: Boolean = false,
    ): MusicActionResult {
        if (!next && restartedCurrent) {
            return MusicActionResult(
                message = "好的，已回到開頭。",
                deferredMessage = "好的，已回到開頭，稍後播放。",
                confirmedPlayback = true,
            )
        }
        val direction = if (next) "下一個" else "上一個"
        val label = title?.trim()?.takeIf { it.isNotEmpty() }?.let { "《$it》" }
        return MusicActionResult(
            message = if (label == null) "好的，已切換$direction。" else "好的，${direction}是$label。",
            deferredMessage = if (label == null) {
                "好的，已切換$direction，稍後播放。"
            } else {
                "好的，${direction}是$label，稍後播放。"
            },
            confirmedPlayback = true,
        )
    }
}
