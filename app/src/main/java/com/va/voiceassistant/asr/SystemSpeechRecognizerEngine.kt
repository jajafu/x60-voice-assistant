package com.va.voiceassistant.asr

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import com.va.voiceassistant.audio.AudioFrame
import com.va.voiceassistant.diagnostics.M1DiagnosticsRepository
import com.va.voiceassistant.orchestration.AndroidMonotonicClock
import com.va.voiceassistant.orchestration.MonotonicClock
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 系統語音辨識服務的整句引擎（探測通過才會被選用，見 `SystemSpeechRecognizerSupport`）。
 *
 * 系統服務不接受外部 PCM，只能自己開麥收音，因此 [takesOverMicrophone] 為真：
 * 進入聆聽前由 `VoiceOrchestrator` 先停掉共用 AudioRecord，再由本引擎交棒給系統；
 * 結束等待（含取消）時會**等主執行緒 destroy 完成**才返回，避免 orchestrator
 * 重新開啟共用 AudioRecord 時系統 recognizer 還在聽。
 * 沒聽到、系統逾時、網路與音訊類錯誤回傳空白結果（軟路徑，orchestrator 記
 * `ASR_NO_RESULT` 並回到待喚醒）；忙線、權限與 client 錯誤才拋出例外，
 * 由 orchestrator 記 `ASR_RUNTIME_FAILED`。
 */
class SystemSpeechRecognizerEngine(
    private val context: Context,
    /** 進入聆聽到開口之間的等待，沿用 VAD「等待說話」設定（毫秒）。 */
    private val waitForSpeechMs: Long,
    /** 開口後的整句上限，沿用 VAD「單句最長」設定（毫秒）。 */
    private val maxUtteranceMs: Long,
    /** 探測確認支援、由支援清單挑出的中文語言標籤（如 zh-TW／zh-CN）。 */
    private val language: String,
    /** 系統語音服務真正準備好收音（`onReadyForSpeech`）時的單次通知，用來播放開始聆聽提示音。 */
    private val onReadyForSpeech: () -> Unit = {},
    private val clock: MonotonicClock = AndroidMonotonicClock,
    private val mainHandler: Handler = Handler(Looper.getMainLooper()),
) : SpeechRecognizerEngine {
    init {
        require(language.isNotBlank()) { "system language must be resolved by the probe" }
    }

    override val modelId = SystemSpeechRecognizerSupport.MODEL_ID
    override val takesOverMicrophone: Boolean get() = true

    private val lock = Any()

    /** 當前整句等待；在 worker 執行緒建立，回呼在主執行緒交付一次。 */
    @Volatile private var episode: Episode? = null
    @Volatile private var playReadyCueForNextSession = true
    @Volatile private var waitForSpeechTimeoutOverrideMs: Long? = null
    /** 近期實測系統辨識冷啟動耗時（startListening → onReadyForSpeech），用於自適應預啟動延遲。 */
    private var lastObservedColdStartMs: Long? = null
    /** 預啟動期間偵測到播報自錄的累計次數；達上限後停用預啟動，避免極快機型反覆重啟。 */
    private var ackPollutedCount = 0
    private val closed = AtomicBoolean(false)

    /** 只在主執行緒存取；`SpeechRecognizer` 的建立與 destroy 都必須在主執行緒。 */
    private var recognizer: SpeechRecognizer? = null

    override fun setPlayReadyCue(enabled: Boolean) {
        playReadyCueForNextSession = enabled
    }

    override fun setWaitForSpeechTimeoutMs(timeoutMs: Long?) {
        waitForSpeechTimeoutOverrideMs = timeoutMs?.takeIf { it > 0L }
    }

    override fun prepareSession() {
        if (closed.get()) return
        if (Looper.myLooper() == Looper.getMainLooper()) {
            prepareOnMainThread()
            return
        }
        val ready = CountDownLatch(1)
        mainHandler.post {
            runCatching { prepareOnMainThread() }
            ready.countDown()
        }
        ready.await(PREPARE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
    }

    private fun prepareOnMainThread() {
        if (closed.get()) return
        if (synchronized(lock) { episode != null }) return
        if (recognizer == null) {
            recognizer = SpeechRecognizer.createSpeechRecognizer(context)
        }
    }

    override fun recommendedPrestartDelayMs(): Long? = synchronized(lock) {
        resolvePrestartDelayMs(lastObservedColdStartMs, ackPollutedCount)
    }

    override fun prestartListening(playReadyCue: Boolean, waitForSpeechTimeoutMs: Long?): Boolean {
        if (closed.get()) return false
        val startedMs = clock.elapsedRealtimeMs()
        val current = synchronized(lock) {
            if (episode != null) return false
            Episode(
                playReadyCue = playReadyCue,
                waitForSpeechBudgetMs = waitForSpeechTimeoutMs?.takeIf { it > 0L } ?: waitForSpeechMs,
                startedMs = startedMs,
                prestarted = true,
            ).also { episode = it }
        }
        if (!startOnMainThread(current)) {
            synchronized(lock) { if (episode === current) episode = null }
            return false
        }
        return true
    }

    override fun onAcknowledgementCompleted() {
        val now = clock.elapsedRealtimeMs()
        var discardReason: String? = null
        var readyToCue: Triple<Episode, Long, Long>? = null
        synchronized(lock) {
            val ep = episode ?: return
            if (!ep.prestarted) return
            ep.ackCompletedMs = now
            ep.ackCompleted = true
            if (ep.pollutedByAck || ep.isDelivered) {
                ep.pollutedByAck = true
                episode = null
                ackPollutedCount += 1
                discardReason = if (ep.speechStartMs >= 0L) "speech-during-ack" else "ended-during-ack"
            } else if (ep.readyMs >= 0L) {
                val earlyReadyMs = (now - ep.readyMs).coerceAtLeast(0L)
                if (isEarlyReadyPolluted(earlyReadyMs)) {
                    // 播報結束前麥克風已過早開啟（超過安全重疊上限），即便系統 VAD 尚未回呼
                    // onBeginningOfSpeech 仍可能已收進尾音，主動視為疑似自錄作廢重啟。
                    ep.pollutedByAck = true
                    episode = null
                    ackPollutedCount += 1
                    discardReason = "early-ready-${earlyReadyMs}ms"
                } else {
                    val coldStartMs = (ep.readyMs - ep.startedMs).coerceAtLeast(0L)
                    // 播報剛結束時辨識已就緒：開口倒數自此刻起算並立即播提示音，Ring Log 記負值表提前毫秒。
                    ep.readyMs = now
                    readyToCue = Triple(ep, coldStartMs, -earlyReadyMs)
                }
            }
        }
        discardReason?.let { reason ->
            runCatching { M1DiagnosticsRepository.recordAsrPrestartRestart(reason) }
            stopAndDestroyRecognition()
            return
        }
        readyToCue?.let { (ep, coldStartMs, sinceAckMs) ->
            triggerReadyCueOnce(ep, coldStartMs, sinceAckMs)
        }
    }

    private fun Episode.isReusableForListening(): Boolean {
        if (!prestarted || pollutedByAck) return false
        if (!isDelivered) return true
        // 交棒窗口內（ackCompleted 後）若已收到使用者的有效逐字稿，保留讓 finish() 直接回傳；
        // 若收到的是錯誤或空白結果則不沿用，改先銷毀舊 recognizer 再乾淨重啟。
        return ackCompleted && pendingError == null && !text.isNullOrBlank()
    }

    override fun beginSession() {
        val needDestroy = synchronized(lock) {
            val existing = episode
            if (existing == null || existing.isReusableForListening()) {
                false
            } else {
                episode = null
                true
            }
        }
        if (needDestroy) {
            stopAndDestroyRecognition()
        }
    }

    /** 本引擎不收共用麥克風的音框；收音完全由系統服務負責。 */
    override fun accept(frame: AudioFrame): String? = null

    override fun finish(): AsrResult {
        val finishEnteredMs = clock.elapsedRealtimeMs()
        // 若交棒窗口內有非乾淨的殘留 episode（例如剛報錯或被汙染），先銷毀舊 recognizer 再開新一輪。
        val needCleanupBeforeStart = synchronized(lock) {
            val existing = episode
            if (existing != null && !existing.isReusableForListening()) {
                episode = null
                true
            } else {
                false
            }
        }
        if (needCleanupBeforeStart) {
            stopAndDestroyRecognition()
        }

        var reusedPrestart = false
        var readyToCue: Triple<Episode, Long, Long>? = null
        val current = synchronized(lock) {
            val existing = episode
            if (existing != null && existing.isReusableForListening()) {
                reusedPrestart = true
                if (!existing.ackCompleted) {
                    existing.ackCompleted = true
                    existing.ackCompletedMs = finishEnteredMs
                    if (existing.readyMs >= 0L) {
                        val coldStartMs = (existing.readyMs - existing.startedMs).coerceAtLeast(0L)
                        val earlyReadyMs = (finishEnteredMs - existing.readyMs).coerceAtLeast(0L)
                        existing.readyMs = finishEnteredMs
                        readyToCue = Triple(existing, coldStartMs, -earlyReadyMs)
                    }
                }
                existing
            } else {
                Episode(
                    playReadyCue = playReadyCueForNextSession,
                    waitForSpeechBudgetMs = waitForSpeechTimeoutOverrideMs ?: waitForSpeechMs,
                    startedMs = finishEnteredMs,
                    prestarted = false,
                ).also { episode = it }
            }
        }
        readyToCue?.let { (ep, coldStartMs, sinceAckMs) ->
            triggerReadyCueOnce(ep, coldStartMs, sinceAckMs)
        }
        try {
            if (!reusedPrestart && !startOnMainThread(current)) {
                throw IllegalStateException(current.pendingError ?: "system-asr-error:start-failed")
            }
            val text = awaitWithWatchdog(current, current.startedMs)
            val recognitionMs = clock.elapsedRealtimeMs() - finishEnteredMs
            return AsrResult(
                text = text.orEmpty(),
                audioDurationMs = 0,
                recognitionDurationMs = recognitionMs,
                realTimeFactor = 0.0,
                finalLatencyMs = recognitionMs,
            )
        } finally {
            // 等待結束（含啟動失敗與取消路徑）後清除 episode 並等主執行緒收掉系統 recognizer，
            // 麥克風才算交還共用 AudioRecord，且後續 prepareSession() 不會誤認仍有進行中請求。
            synchronized(lock) { if (episode === current) episode = null }
            stopAndDestroyRecognition()
        }
    }

    /** 只取消進行中的聆聽；沒有進行中請求時保留 prepareSession() 預建的 recognizer，避免狀態切換前被提前銷毀。 */
    override fun cancelActiveRequest() {
        val hadActive = synchronized(lock) {
            val active = episode
            if (active != null) {
                active.deliverText(null)
                episode = null
                true
            } else {
                false
            }
        }
        if (hadActive) {
            stopAndDestroyRecognition()
        }
    }

    override fun cancel() {
        synchronized(lock) {
            episode?.deliverText(null)
            episode = null
        }
        stopAndDestroyRecognition()
    }

    override fun close() {
        closed.set(true)
        cancel()
    }

    private fun startOnMainThread(current: Episode): Boolean {
        val started = CountDownLatch(1)
        var startError: Throwable? = null
        mainHandler.post {
            // 逾時／取消後才執行到這個 post 的情況（episode 已被清掉、換新或已交付取消）：
            // 不建立 recognizer，避免洩漏一個仍在收音、卻沒人負責收掉的服務綁定。
            if (closed.get() || synchronized(lock) { episode !== current || current.isDelivered }) {
                started.countDown()
                return@post
            }
            try {
                val created = recognizer ?: SpeechRecognizer.createSpeechRecognizer(context).also { recognizer = it }
                created.setRecognitionListener(buildListener(current))
                created.startListening(buildIntent())
            } catch (error: Throwable) {
                startError = error
                current.deliverError(error.message ?: error.javaClass.simpleName)
            } finally {
                started.countDown()
            }
        }
        if (!started.await(MAIN_START_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
            current.deliverError("system-asr-error:main-thread-unavailable")
            stopAndDestroyRecognition()
            return false
        }
        startError ?: return true
        stopAndDestroyRecognition()
        return false
    }

    /**
     * 阻塞等待整句結果。預算兩段式錨點：等開口的 `waitForSpeechMs` 從 `onReadyForSpeech` 起算
     * （尚未收到 ready 時退回 finish 進入點，避免卡死的引擎無界等）、開口後的 `maxUtteranceMs`
     * 從 `onBeginningOfSpeech` 起算；錨點在等待期間翻轉時，迴圈會依新的上限繼續等。
     * 逾時回傳 `null`＝沒聽到（軟路徑）。啟動 recognizer 的冷啟動時間不計入使用者的開口預算。
     */
    private fun awaitWithWatchdog(current: Episode, startedMs: Long): String? {
        while (true) {
            val now = clock.elapsedRealtimeMs()
            val sleepMs = computeWatchdogWaitMs(
                nowMs = now,
                startedMs = startedMs,
                readyMs = current.readyMs,
                speechStartMs = current.speechStartMs,
                coldStartTimeoutMs = waitForSpeechMs,
                waitForSpeechBudgetMs = current.waitForSpeechBudgetMs,
                maxUtteranceMs = maxUtteranceMs,
            )
            if (sleepMs <= 0L) return null
            if (current.latch.await(sleepMs, TimeUnit.MILLISECONDS)) {
                current.pendingError?.let { throw IllegalStateException(it) }
                return current.text
            }
            // 未在剩餘上限內完成：ready／開口可能在等待中翻轉，回算新的上限。
        }
    }

    private fun stopAndDestroyRecognition() {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            destroyNow()
            return
        }
        val done = CountDownLatch(1)
        mainHandler.post {
            runCatching { destroyNow() }
            done.countDown()
        }
        // 主執行緒突發忙碌時不無限等；destroy 已排入，最壞情況晚一點完成。
        done.await(DESTROY_TIMEOUT_MS, TimeUnit.MILLISECONDS)
    }

    private fun destroyNow() {
        runCatching { recognizer?.stopListening() }
        runCatching { recognizer?.destroy() }
        recognizer = null
    }

    private fun buildIntent(): Intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
        putExtra(RecognizerIntent.EXTRA_LANGUAGE, language)
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
        putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
    }

    private fun buildListener(current: Episode): RecognitionListener = object : RecognitionListener {
        override fun onResults(results: Bundle) {
            val target = synchronized(lock) {
                episode?.takeIf { it === current }?.also { ep ->
                    if (!ep.ackCompleted) ep.pollutedByAck = true
                }
            }
            target?.deliverText(
                results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull(),
            )
        }

        /** 忙線（8）、權限（9）、client（5）不可重試，交給 orchestrator 記 `ASR_RUNTIME_FAILED`。 */
        override fun onError(error: Int) {
            val target = synchronized(lock) {
                episode?.takeIf { it === current }?.also { ep ->
                    if (!ep.ackCompleted) ep.pollutedByAck = true
                }
            }
            target?.let {
                if (error in SOFT_ERRORS) it.deliverText(null) else it.deliverError("system-asr-error:$error")
            }
        }

        override fun onBeginningOfSpeech() {
            val now = clock.elapsedRealtimeMs()
            synchronized(lock) {
                episode?.takeIf { it === current }?.let { ep ->
                    ep.speechStartMs = now
                    if (!ep.ackCompleted) ep.pollutedByAck = true
                }
            }
        }

        override fun onReadyForSpeech(params: Bundle?) {
            val now = clock.elapsedRealtimeMs()
            val readyToCue = synchronized(lock) {
                val ep = episode?.takeIf { it === current } ?: return
                val coldStartMs = (now - ep.startedMs).coerceAtLeast(0L)
                lastObservedColdStartMs = coldStartMs
                ep.readyMs = now
                if (ep.ackCompleted && !ep.pollutedByAck) {
                    val sinceAckMs = (now - ep.ackCompletedMs).coerceAtLeast(0L)
                    Triple(ep, coldStartMs, sinceAckMs)
                } else {
                    null
                }
            }
            readyToCue?.let { (ep, coldStartMs, sinceAckMs) ->
                triggerReadyCueOnce(ep, coldStartMs, sinceAckMs)
            }
        }
        override fun onRmsChanged(rmsdB: Float) = Unit
        override fun onBufferReceived(buffer: ByteArray?) = Unit
        override fun onEndOfSpeech() = Unit
        override fun onPartialResults(partialResults: Bundle?) = Unit
        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    }

    private fun triggerReadyCueOnce(ep: Episode, coldStartMs: Long, sinceAckMs: Long) {
        if (!ep.readyCuePlayed.compareAndSet(false, true)) return
        runCatching { M1DiagnosticsRepository.recordAsrReadyTiming(coldStartMs, sinceAckMs, ep.prestarted) }
        if (ep.playReadyCue) {
            runCatching { onReadyForSpeech() }
        }
    }

    /**
     * 一次整句等待的結果信箱：主執行緒交付一次，worker 執行緒阻塞讀取。
     * ready／開口綁定本 Episode，舊 recognizer 的 callback 進不了新一輪的 timeout 計算。
     */
    private class Episode(
        val playReadyCue: Boolean = true,
        val waitForSpeechBudgetMs: Long,
        val startedMs: Long,
        val prestarted: Boolean = false,
    ) {
        val latch = CountDownLatch(1)

        /** watchdog 預算錨點：ready 與開口的主執行緒時間戳（-1 表示尚未發生）。 */
        @Volatile var readyMs = -1L
        @Volatile var speechStartMs = -1L
        @Volatile var ackCompleted = !prestarted
        @Volatile var ackCompletedMs = if (prestarted) -1L else startedMs
        @Volatile var pollutedByAck = false
        val readyCuePlayed = AtomicBoolean(false)
        @Volatile var text: String? = null
            private set
        @Volatile var pendingError: String? = null
            private set
        private val delivered = AtomicBoolean(false)
        val isDelivered: Boolean get() = delivered.get()

        /** 逾時／軟失敗／結果共用同一信箱；先到者終局，後到忽略。 */
        fun deliverText(value: String?) {
            if (!delivered.compareAndSet(false, true)) return
            text = value
            latch.countDown()
        }

        fun deliverError(detail: String) {
            if (!delivered.compareAndSet(false, true)) return
            pendingError = detail
            latch.countDown()
        }
    }

    companion object {
        /** SpeechRecognizer：1 NETWORK_TIMEOUT、2 NETWORK、3 AUDIO、4 SERVER、6 SPEECH_TIMEOUT、7 NO_MATCH。 */
        private val SOFT_ERRORS = setOf(1, 2, 3, 4, 6, 7)

        /** 主執行緒預建 recognizer 的等待上限；逾時不阻擋喚醒播報，真正啟動時再建立。 */
        private const val PREPARE_TIMEOUT_MS = 500L

        /** 主執行緒建立 recognizer 的等待上限；主執行緒被佔住即視為啟動失敗。 */
        private const val MAIN_START_TIMEOUT_MS = 3_000L

        /** 主執行緒 destroy 的等待上限；逾時不無限等，仍會返回。 */
        private const val DESTROY_TIMEOUT_MS = 2_000L

        /** 中等冷啟動速度（300–499 ms）之保守提前延遲。 */
        internal const val MODERATE_PRESTART_DELAY_MS = 100L

        /** 系統辨識低於此門檻已足夠快，不再提前啟動以徹底杜絕自錄。 */
        internal const val FAST_COLD_START_THRESHOLD_MS = 300L

        /** 系統辨識高於此門檻屬明顯冷啟動，釋放麥克風後立即啟動以最大化重疊節省。 */
        internal const val SLOW_COLD_START_THRESHOLD_MS = 500L

        /** 預啟動期間累計偵測到自錄達此次數後，本行程停用提前啟動。 */
        internal const val MAX_ACK_POLLUTION_BEFORE_DISABLE = 2

        /** 播報結束前麥克風最長允許的提前就緒時間（毫秒）；超過視為疑似自錄尾音，主動重啟。 */
        internal const val MAX_SAFE_EARLY_READY_MS = 100L

        internal fun isEarlyReadyPolluted(earlyReadyMs: Long): Boolean =
            earlyReadyMs > MAX_SAFE_EARLY_READY_MS

        /**
         * 依實測系統辨識冷啟動耗時與自錄次數決定提前啟動延遲（`null` 表示不提前啟動）：
         * - 曾多次於「我在」播報期間自錄：停用提前啟動。
         * - 尚未量測（首次喚醒）：先安全量測一次真實冷啟動速度，避免系統辨識極快的裝置（如 < 100 ms）
         *   在首次喚醒時提早搶佔 AudioFocus 切斷「我在」或造成自錄。
         * - 冷啟動 < 300 ms（快機）：不提前，既無需重疊又徹底杜絕搶焦點與自錄。
         * - 冷啟動 >= 500 ms（慢啟動裝置）：0 ms 立刻啟動，最大化重疊「我在」播報期間。
         * - 其餘（300–499 ms）：延遲 100 ms。
         */
        internal fun resolvePrestartDelayMs(
            lastColdStartMs: Long?,
            ackPollutedCount: Int,
        ): Long? = when {
            ackPollutedCount >= MAX_ACK_POLLUTION_BEFORE_DISABLE -> null
            lastColdStartMs == null -> null
            lastColdStartMs < FAST_COLD_START_THRESHOLD_MS -> null
            lastColdStartMs >= SLOW_COLD_START_THRESHOLD_MS -> 0L
            else -> MODERATE_PRESTART_DELAY_MS
        }

        /**
         * 計算 watchdog 單次 `latch.await(...)` 應等待的毫秒數（回傳 `<= 0` 表示已逾時）：
         * - 已開口（`speechStartMs >= 0`）：以 `maxUtteranceMs` 從開口起算。
         * - 已就緒（`readyMs >= 0`）：以 `waitForSpeechBudgetMs`（預設或追問 `followUpSeconds`）從就緒起算。
         * - 尚未就緒：冷啟動總保護上限維持 `coldStartTimeoutMs`（不隨長追問視窗拉長卡死時間），
         *   單次 await 上限夾在 `waitForSpeechBudgetMs`，確保就緒後（即便未喚醒 latch）仍能在
         *   `readyMs + waitForSpeechBudgetMs` 精準喚醒並結束。
         */
        internal fun computeWatchdogWaitMs(
            nowMs: Long,
            startedMs: Long,
            readyMs: Long,
            speechStartMs: Long,
            coldStartTimeoutMs: Long,
            waitForSpeechBudgetMs: Long,
            maxUtteranceMs: Long,
        ): Long = when {
            speechStartMs >= 0L -> maxUtteranceMs - (nowMs - speechStartMs)
            readyMs >= 0L -> waitForSpeechBudgetMs - (nowMs - readyMs)
            else -> {
                val coldRemaining = coldStartTimeoutMs - (nowMs - startedMs)
                if (coldRemaining <= 0L) 0L else minOf(coldRemaining, waitForSpeechBudgetMs)
            }
        }
    }
}
