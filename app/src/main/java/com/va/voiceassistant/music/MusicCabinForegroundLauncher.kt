package com.va.voiceassistant.music

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings
import kotlinx.coroutines.delay

/**
 * 將 MusicCabin 帶到前景以完成冷啟動與播放服務初始化。
 *
 * - **電視（`isTv = true`）**：優先開啟 `TvActivity` → Leanback launcher → 一般入口。
 * - **手機（`isTv = false`）**：直接走一般啟動入口 `getLaunchIntentForPackage`，避免在手機誤開電視橫向介面。
 *
 * 背景啟動限制：Android 10+ 原則上不准背景 App 啟動別的畫面。小助手在前景，
 * 或已取得「顯示在其他應用程式上層」（SYSTEM_ALERT_WINDOW）時才確定可開；
 * 兩者皆無時仍先嘗試，開不起來回傳 `false` 由呼叫端降級處理。
 */
class MusicCabinForegroundLauncher(
    context: Context,
    private val musicPackageName: String,
    private val isTv: Boolean = true,
) {
    private val appContext = context.applicationContext

    /**
     * Android 10+ 背景啟動 Activity 會被靜默攔截而不拋例外；
     * 僅當小助手本身在前景或已取得「顯示在其他應用程式上層」時才可確定拉起前景。
     */
    fun canBringToForegroundNow(): Boolean =
        AssistantUiVisibility.isVisible || Settings.canDrawOverlays(appContext)

    /** 把 MusicCabin 畫面叫到前景並等待服務初始化；回傳是否成功送出啟動。 */
    suspend fun bringToForeground(): Boolean {
        val launched = if (isTv) {
            launchTvActivity() || launchByLeanback() || launchByPackage()
        } else {
            launchByPackage()
        }
        if (launched) delay(if (isTv) TV_FOREGROUND_SETTLE_MS else PHONE_FOREGROUND_SETTLE_MS)
        return launched
    }

    /** 明確指定 MusicCabin 的電視 Activity，最精準。 */
    private fun launchTvActivity(): Boolean {
        val intent = Intent(Intent.ACTION_MAIN).apply {
            component = ComponentName(musicPackageName, TV_ACTIVITY)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        }
        return start(intent)
    }

    /** 退路一：電視桌面入口（leanback launcher）。 */
    private fun launchByLeanback(): Boolean {
        val intent = appContext.packageManager.getLeanbackLaunchIntentForPackage(musicPackageName)
            ?: return false
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        return start(intent)
    }

    /** 手機主入口／電視退路二：一般啟動入口。 */
    private fun launchByPackage(): Boolean {
        val intent = appContext.packageManager.getLaunchIntentForPackage(musicPackageName)
            ?: return false
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        return start(intent)
    }

    private fun start(intent: Intent): Boolean =
        runCatching { appContext.startActivity(intent) }.isSuccess

    companion object {
        /**
         * MusicCabin 的電視 Activity 類名，與預設套件 `com.jajafu.musiccabin` 綁定。
         * 使用者改選其他音樂 App 時，這條明確指向的路徑會對不上並自然失效，
         * 落到 [launchByLeanback] → [launchByPackage] 兩層退路，不會讓播放失敗。
         */
        const val TV_ACTIVITY = "com.metrolist.music.tv.TvActivity"
        private const val TV_FOREGROUND_SETTLE_MS = 1_200L
        private const val PHONE_FOREGROUND_SETTLE_MS = 1_500L
    }
}
