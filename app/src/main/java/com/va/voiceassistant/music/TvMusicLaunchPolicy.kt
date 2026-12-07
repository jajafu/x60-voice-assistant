package com.va.voiceassistant.music

/**
 * 音樂 App 語音指令的前景喚起策略。
 *
 * - **電視（`isTv = true`）**：系統更積極清掉背景 App，播放起始指令一律先把 MusicCabin
 *   電視畫面帶到前景暖機再送出廣播。
 * - **手機（`isTv = false`）**：不預先搶佔前景（MusicCabin 已在背景時可直接靜默播放）；
 *   只在冷啟動且首次廣播無回應／逾時（白名單 `timeout`、`no_result` 且無明確錯誤訊息）時，
 *   透過 [shouldRetryAfterForegroundLaunch] 喚起手機版 MusicCabin 到前景暖機後重送一次。
 */
object TvMusicLaunchPolicy {
    private val COLD_LAUNCH_RETRY_STATUSES = setOf(
        "timeout",
        "no_result",
    )

    fun shouldBringToForeground(isTv: Boolean, command: MusicCommand): Boolean =
        isTv && isPlaybackStart(command)

    /**
     * 手機情境下，播放起始指令首次廣播失敗時是否應自動將音樂 App 帶到前景暖機後重試。
     * 採嚴格白名單：排除已在播／剛暫停過的熱機情境、排除已附具體錯誤訊息或業務拒絕（denied／not_found／no_receiver／error）。
     */
    fun shouldRetryAfterForegroundLaunch(
        isTv: Boolean,
        command: MusicCommand,
        result: VoiceControlResult,
        wasActiveOrWarm: Boolean = false,
    ): Boolean = !isTv &&
        !wasActiveOrWarm &&
        isPlaybackStart(command) &&
        !result.ok &&
        result.message.isBlank() &&
        result.status in COLD_LAUNCH_RETRY_STATUSES

    fun isPlaybackStart(command: MusicCommand): Boolean = when (command) {
        MusicCommand.Play,
        MusicCommand.ResumeMedia,
        MusicCommand.PlayFavorites,
        is MusicCommand.SearchAndPlay,
        is MusicCommand.PlayArtist -> true
        else -> false
    }

    /** 不需網路搜尋的快速本機播放指令，冷啟動探測可用較短逾時。 */
    fun supportsFastColdProbe(command: MusicCommand): Boolean =
        command == MusicCommand.Play ||
            command == MusicCommand.ResumeMedia ||
            command == MusicCommand.PlayFavorites
}
