package com.va.voiceassistant.music

import android.media.session.PlaybackState

/**
 * 系統活躍媒體 session 的最小描述。
 *
 * 除了車機原生播放器（不公開 `MediaBrowserService`）的喚醒暫停備援外，
 * 也用於辨識目前取得系統媒體控制權的前景／最近活躍 App（如 YouTube），
 * 讓通用媒體指令（暫停、繼續播放、下一個、上一個）直接送往該 App。
 * 只帶套件名與狀態，不持有 framework 物件，方便 JVM 單元測試。
 */
data class ActiveSessionSnapshot(
    val packageName: String,
    val state: Int,
)

/** 從使用中的 sessions 選出控制目標（列表順序由 Android MediaSessionManager 依最近活躍排序）。 */
object ActiveSessionPicker {
    fun playing(sessions: List<ActiveSessionSnapshot>): ActiveSessionSnapshot? =
        playingIndex(sessions)?.let(sessions::get)

    /**
     * 被選中 session 的索引，而非只回套件名。
     *
     * 同一套件可能有多個 session（例如一個已暫停、一個在播）；只回套件名，
     * 呼叫端再用套件名取第一個 token 會拿到錯誤的那一個。回索引可讓呼叫端
     * 直接對同一位置的 framework session 取 token，保證暫停與恢復的是同一台。
     */
    fun playingIndex(
        sessions: List<ActiveSessionSnapshot>,
        excludedPackages: Set<String> = emptySet(),
    ): Int? =
        sessions.indexOfFirst {
            it.packageName !in excludedPackages && it.state == PlaybackState.STATE_PLAYING
        }.takeIf { it >= 0 }
            ?: sessions.indexOfFirst {
                it.packageName !in excludedPackages && it.state == PlaybackState.STATE_BUFFERING
            }.takeIf { it >= 0 }

    /**
     * 喚醒當下用來找「正在播放中的外部 App（非本 App、非設定中的音樂 App）」。
     * 命中代表目前是外部 App（如 YouTube）在播，可直接暫停它而不必先發音樂 App 廣播。
     */
    fun externalPlayingIndex(
        sessions: List<ActiveSessionSnapshot>,
        selfPackageName: String,
        configuredMusicPackage: String? = null,
    ): Int? {
        val excluded = buildSet {
            if (selfPackageName.isNotBlank()) add(selfPackageName)
            configuredMusicPackage?.takeIf { it.isNotBlank() }?.let(::add)
        }
        return playingIndex(sessions, excludedPackages = excluded)
    }

    /**
     * 通用媒體控制指令（暫停／繼續播放／下一個／上一個）的外部目標選取：
     * 1. 若系統中有 session 正在 `PLAYING`／`BUFFERING`：
     *    - 若它就是設定的音樂 App，回 `null`（交回音樂 App 專屬通道處理）；
     *    - 否則回該外部 session 索引。
     * 2. 若全部都在暫停（沒有正在播放者）：
     *    - 依 `MediaSessionManager` 排序（最後取得媒體控制權者排最前）取第一個 `PAUSED` session；
     *    - 若它就是設定的音樂 App，回 `null`；否則回該外部 session 索引。
     * 3. 其餘狀態（`STOPPED`／`NONE`／空列表）不動，回 `null`。
     */
    fun externalControlIndex(
        sessions: List<ActiveSessionSnapshot>,
        selfPackageName: String,
        configuredMusicPackage: String? = null,
    ): Int? {
        val selfExcluded = if (selfPackageName.isNotBlank()) setOf(selfPackageName) else emptySet()
        val configured = configuredMusicPackage?.takeIf { it.isNotBlank() }

        val activePlaying = playingIndex(sessions, excludedPackages = selfExcluded)
        if (activePlaying != null) {
            val pkg = sessions[activePlaying].packageName
            return if (configured != null && pkg == configured) null else activePlaying
        }

        val recentPaused = sessions.indexOfFirst {
            it.packageName !in selfExcluded && it.state == PlaybackState.STATE_PAUSED
        }.takeIf { it >= 0 } ?: return null
        val pkg = sessions[recentPaused].packageName
        return if (configured != null && pkg == configured) null else recentPaused
    }

    /**
     * 是否有其他正在播放的 session。
     *
     * 呼叫端僅在已持有的 fallback 為 PAUSED 時使用，因此任何 PLAYING／BUFFERING
     * 必然屬於另一個 session／播放器；此時不得自動恢復舊的那一台，避免兩台疊播。
     */
    fun hasPlaying(sessions: List<ActiveSessionSnapshot>): Boolean =
        sessions.any { it.state == PlaybackState.STATE_PLAYING || it.state == PlaybackState.STATE_BUFFERING }
}
