package com.va.voiceassistant.orchestration

import com.va.voiceassistant.asr.AsrResult
import com.va.voiceassistant.asr.SpeechRecognizerEngine
import com.va.voiceassistant.audio.*
import com.va.voiceassistant.data.AssistantSettings
import com.va.voiceassistant.kws.WakeWordEngine
import com.va.voiceassistant.llm.*
import com.va.voiceassistant.music.*
import com.va.voiceassistant.tts.*
import com.va.voiceassistant.vad.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

@OptIn(ExperimentalCoroutinesApi::class)
class VoiceOrchestratorTest {
    @Test fun `repeated cancellation is harmless and cannot resume a paused microphone`() = runTest {
        val f = Fixture(backgroundScope)
        try {
            startListening(f)
            f.voice.cancelSession()
            f.voice.cancelSession()
            runCurrent()
            assertEquals(VoiceState.IDLE_KWS, f.voice.state.value)
            assertEquals(2, f.audio.starts)
            f.voice.cancelSession()
            runCurrent()
            assertEquals(2, f.audio.starts)
            f.voice.pause()
            f.voice.cancelSession()
            runCurrent()
            assertEquals(VoiceState.PAUSED, f.voice.state.value)
            assertFalse(f.audio.running)
            f.voice.resume()
            runCurrent()
            assertEquals(VoiceState.IDLE_KWS, f.voice.state.value)
        } finally { dispose(f) }
    }

    /** 系統辨識場景以真實時間驅動（與 verifyDecodeShutdown 同模式）：引擎 finish 會在真實執行緒阻塞，
     *  runTest 的虛擬排程接不到從其他執行緒回來的 resume，因此改用真實 scope 與狀態輪詢。 */
    @Test
    fun `system recognizer hears a transcript while our microphone is handed over`() = runBlocking {
        val engine = FakeTakeoverAsr("解釋天空的顏色", gated = true)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val f = Fixture(
            scope,
            chunks = flow {
                emit(LlmChunk("回答。"))
                awaitCancellation()
            },
            customAsr = engine,
        )
        try {
            f.voice.start()
            awaitState(f, VoiceState.IDLE_KWS)
            f.audio.feed(9, 0)
            awaitState(f, VoiceState.LISTENING)
            // 系統引擎聆聽中：共用麥克風已交棒給系統服務。
            assertFalse(f.audio.running)
            awaitBlocked(engine)
            engine.release()
            // 整句結果直接從 LISTENING 交逐字稿，未經本機 VAD 端點。
            awaitState(f, VoiceState.SPEAKING)
            assertTrue(f.audio.running)
            assertTrue("系統辨識應於喚醒回覆期間預先準備", engine.prepareCalls >= 1)
            assertEquals("解釋天空的顏色", f.provider.requests.single().messages.last().content)
        } finally { disposeBlocking(f, scope) }
    }

    @Test
    fun `system recognizer prestarts during wake ack and preserves session across listening handoff`() = runBlocking {
        val ackGate = CompletableDeferred<Unit>()
        val engine = FakeTakeoverAsr("明天台北天氣", gated = true, prestartDelayMs = 0L)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val f = Fixture(
            scope,
            chunks = flowOf(LlmChunk("多雲。")),
            customAsr = engine,
            ackGate = ackGate,
        )
        try {
            f.voice.start()
            awaitState(f, VoiceState.IDLE_KWS)
            f.audio.feed(9, 0)
            awaitState(f, VoiceState.WAKE_ACK)

            // 「我在」仍在播報時，共用麥克風已停且系統辨識已提早 prestartListening。
            assertTrue("應於「我在」播報期間提早呼叫 prestartListening", engine.prestartedLatch.await(2, TimeUnit.SECONDS))
            assertFalse("提早啟動系統辨識前共用麥克風必須已釋放", f.audio.running)
            assertEquals(1, engine.prestartCalls)
            assertEquals(0, engine.ackCompletedCalls)
            val cancelsBeforeHandoff = engine.cancelRequests

            // 「我在」播完後應解鎖通知引擎，且 WAKE_ACK -> LISTENING 交棒不可取消已預啟動的 session。
            ackGate.complete(Unit)
            awaitState(f, VoiceState.LISTENING)
            awaitBlocked(engine)
            assertEquals(1, engine.ackCompletedCalls)
            assertEquals("正常交棒 LISTENING 不應取消已預啟動的系統辨識", cancelsBeforeHandoff, engine.cancelRequests)

            engine.release()
            awaitRequests(f, 1)
            assertEquals("明天台北天氣", f.provider.requests.single().messages.last().content)
        } finally { disposeBlocking(f, scope) }
    }

    @Test
    fun `cancel during wake acknowledgement cancels prestarted system recognizer`() = runBlocking {
        val ackGate = CompletableDeferred<Unit>()
        val engine = FakeTakeoverAsr("不應送出", gated = true, prestartDelayMs = 0L)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val f = Fixture(scope, customAsr = engine, ackGate = ackGate)
        try {
            f.voice.start()
            awaitState(f, VoiceState.IDLE_KWS)
            f.audio.feed(9, 0)
            awaitState(f, VoiceState.WAKE_ACK)
            assertTrue(engine.prestartedLatch.await(2, TimeUnit.SECONDS))

            // 播報「我在」途中取消：必須立刻清掉預啟動的系統辨識並恢復待命。
            val cancelsBeforeCancel = engine.cancelRequests
            f.voice.cancelSession()
            awaitState(f, VoiceState.IDLE_KWS)
            assertTrue(f.audio.running)
            assertTrue("WAKE_ACK 取消應呼叫 cancelActiveRequest 釋放預啟動辨識器", engine.cancelRequests > cancelsBeforeCancel)
            assertTrue(f.provider.requests.isEmpty())
        } finally { disposeBlocking(f, scope) }
    }

    @Test
    fun `wake prestart waits for music pause before starting system recognizer`() = runBlocking {
        val ackGate = CompletableDeferred<Unit>()
        val pauseGate = CompletableDeferred<Unit>()
        val music = FakeMusic(pauseResult = true, activeExternalMedia = true).apply {
            this.pauseGate = pauseGate
        }
        val engine = FakeTakeoverAsr("下一首", gated = true, prestartDelayMs = 0L)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val f = Fixture(scope, music = music, customAsr = engine, ackGate = ackGate)
        try {
            f.voice.start()
            awaitState(f, VoiceState.IDLE_KWS)
            f.audio.feed(9, 0)
            awaitState(f, VoiceState.WAKE_ACK)

            // 音樂尚未完成暫停前，不可提早啟動系統辨識（避免把音樂錄進 ASR）。
            assertFalse(
                "音樂暫停尚未完成不應提早啟動系統辨識",
                engine.prestartedLatch.await(150, TimeUnit.MILLISECONDS),
            )
            assertEquals(0, engine.prestartCalls)

            // 音樂一暫停完成，即使「我在」仍在播報也應立刻預啟動系統辨識。
            pauseGate.complete(Unit)
            assertTrue(engine.prestartedLatch.await(2, TimeUnit.SECONDS))
            assertEquals(1, engine.prestartCalls)
            val cancelsBeforeHandoff = engine.cancelRequests

            ackGate.complete(Unit)
            awaitState(f, VoiceState.LISTENING)
            awaitBlocked(engine)
            assertEquals(cancelsBeforeHandoff, engine.cancelRequests)
        } finally { disposeBlocking(f, scope) }
    }

    @Test
    fun `long custom wake acknowledgement skips prestart and falls back to prepareSession`() = runBlocking {
        val ackGate = CompletableDeferred<Unit>()
        val engine = FakeTakeoverAsr("今天新聞", gated = true, prestartDelayMs = 0L)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val f = Fixture(
            scope,
            customAsr = engine,
            ackGate = ackGate,
            wakeAcknowledgement = "你好請問需要什麼幫忙",
        )
        try {
            f.voice.start()
            awaitState(f, VoiceState.IDLE_KWS)
            f.audio.feed(9, 0)
            awaitState(f, VoiceState.WAKE_ACK)
            assertFalse("自訂長喚醒回覆不應提早啟動系統辨識", engine.prestartedLatch.await(150, TimeUnit.MILLISECONDS))
            ackGate.complete(Unit)
            awaitState(f, VoiceState.LISTENING)
            awaitBlocked(engine)
            assertEquals(0, engine.prestartCalls)
            assertTrue("長回覆略過預啟動時仍應走 prepareSession", engine.prepareCalls >= 1)
        } finally { disposeBlocking(f, scope) }
    }

    @Test
    fun `short acknowledgement wakes prestart immediately without waiting for full delay`() = runBlocking {
        // 即使引擎建議延遲 5000ms，若「我在」立刻播完也必須馬上醒來進 LISTENING，絕不傻等 5 秒。
        val engine = FakeTakeoverAsr("現在幾點", gated = true, prestartDelayMs = 5_000L)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val f = Fixture(scope, customAsr = engine)
        try {
            f.voice.start()
            awaitState(f, VoiceState.IDLE_KWS)
            val startedMs = System.nanoTime() / 1_000_000L
            f.audio.feed(9, 0)
            awaitState(f, VoiceState.LISTENING)
            awaitBlocked(engine)
            val elapsedMs = System.nanoTime() / 1_000_000L - startedMs
            assertTrue("播報結束應立刻喚醒預啟動而非苦等 5 秒，實際耗時 ${elapsedMs}ms", elapsedMs < 1_500L)
            assertEquals(1, engine.prestartCalls)
            assertEquals(1, engine.ackCompletedCalls)
        } finally { disposeBlocking(f, scope) }
    }

    @Test
    fun `prestart failure gracefully falls back to prepareSession and completes listening`() = runBlocking {
        val engine = FakeTakeoverAsr("明天氣溫", gated = true, prestartDelayMs = 0L, failPrestart = true)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val f = Fixture(scope, customAsr = engine)
        try {
            f.voice.start()
            awaitState(f, VoiceState.IDLE_KWS)
            f.audio.feed(9, 0)
            awaitState(f, VoiceState.LISTENING)
            awaitBlocked(engine)
            assertEquals(1, engine.prestartCalls)
            assertTrue("prestartListening 失敗時應退回 prepareSession", engine.prepareCalls >= 1)
            assertEquals(0, engine.ackCompletedCalls)
            engine.release()
            awaitRequests(f, 1)
            assertEquals("明天氣溫", f.provider.requests.single().messages.last().content)
        } finally { disposeBlocking(f, scope) }
    }

    @Test
    fun `wake skips music pause broadcast when no external media is active`() = runTest {
        val music = FakeMusic(pauseResult = true, activeExternalMedia = false)
        val f = Fixture(backgroundScope, music = music)
        try {
            startListening(f)
            assertEquals("沒有外部音樂播放時，喚醒不應送出音樂暫停廣播", 0, music.pauseCalls)
            f.voice.cancelSession()
            runCurrent()
            assertEquals(0, music.resumeCalls)
        } finally { dispose(f) }
    }

    @Test
    fun `system recognizer without result returns to idle and can listen again`() = runBlocking {
        val engine = FakeTakeoverAsr("", gated = true)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val f = Fixture(scope, customAsr = engine)
        try {
            f.voice.start()
            awaitState(f, VoiceState.IDLE_KWS)
            f.audio.feed(9, 0)
            awaitState(f, VoiceState.LISTENING)
            awaitBlocked(engine)
            engine.release()
            // 空白結果視為沒聽到，回到待喚醒且麥克風恢復。
            awaitState(f, VoiceState.IDLE_KWS)
            assertTrue(f.audio.running)
            assertTrue(f.provider.requests.isEmpty())
            // 驗證真的可以再聽：第二次喚醒重新交棒、收第二輪空白後再回待喚醒。
            f.audio.feed(9, 3_000)
            awaitState(f, VoiceState.LISTENING)
            assertFalse(f.audio.running)
            awaitBlocked(engine)
            engine.release()
            awaitState(f, VoiceState.IDLE_KWS)
            assertTrue(f.audio.running)
        } finally { disposeBlocking(f, scope) }
    }

    @Test
    fun `cancel during system recognizer listening releases the episode`() = runBlocking {
        val engine = FakeTakeoverAsr("解釋天空的顏色", gated = true)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val f = Fixture(scope, customAsr = engine)
        try {
            f.voice.start()
            awaitState(f, VoiceState.IDLE_KWS)
            f.audio.feed(9, 0)
            awaitState(f, VoiceState.LISTENING)
            assertFalse(f.audio.running)
            awaitBlocked(engine)
            f.voice.cancelSession()
            awaitState(f, VoiceState.IDLE_KWS)
            assertTrue(f.audio.running)
            assertTrue(f.provider.requests.isEmpty())
            assertTrue(engine.cancelRequests >= 1)
        } finally { disposeBlocking(f, scope) }
    }

    @Test
    fun `system recognizer fatal error raises session error`() = runBlocking {
        val engine = FakeTakeoverAsr(
            listOf("解釋天空的顏色"),
            gated = true,
            error = IllegalStateException("system-asr-error:8"),
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val f = Fixture(scope, customAsr = engine)
        try {
            f.voice.start()
            awaitState(f, VoiceState.IDLE_KWS)
            f.audio.feed(9, 0)
            awaitState(f, VoiceState.LISTENING)
            awaitBlocked(engine)
            engine.release()
            // 忙線類錯誤不可重試：服務報 ASR_RUNTIME_FAILED，與「沒聽到回到待喚醒」不同。
            awaitState(f, VoiceState.ERROR)
            assertTrue(f.provider.requests.isEmpty())
        } finally { disposeBlocking(f, scope) }
    }

    @Test
    fun `system recognizer follow up hands over directly with ready cue and timeout`() = runBlocking {
        val engine = FakeTakeoverAsr(listOf("解釋天空的顏色", "那第二首呢"), gated = true)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val f = Fixture(
            scope,
            chunks = flowOf(LlmChunk("回答。")),
            customAsr = engine,
            followUpSeconds = 3,
        )
        try {
            f.voice.start()
            awaitState(f, VoiceState.IDLE_KWS)
            f.audio.feed(9, 0)
            awaitState(f, VoiceState.LISTENING)
            awaitBlocked(engine)
            assertEquals(listOf(true), engine.readyCueHistory)
            assertEquals(listOf<Long?>(null), engine.waitForSpeechTimeoutHistory)
            engine.release()
            awaitState(f, VoiceState.SPEAKING)

            // 第一輪回答播完進入 Follow Up：系統辨識直接接手麥克風、開啟提示音並套用 followUpSeconds。
            awaitState(f, VoiceState.FOLLOW_UP)
            assertFalse(f.audio.running)
            awaitBlocked(engine)
            assertTrue("進入追問視窗前應再次預熱系統辨識器", engine.prepareCalls >= 2)
            assertEquals(listOf(true, true), engine.readyCueHistory)
            assertEquals(listOf<Long?>(null, 3_000L), engine.waitForSpeechTimeoutHistory)

            // 追問命中：系統引擎直接交第二句逐字稿並保留上一輪上下文，同時輪換 sessionId。
            engine.release()
            awaitState(f, VoiceState.SPEAKING)
            awaitRequests(f, 2)
            assertNotEquals(f.provider.requests[0].requestId, f.provider.requests[1].requestId)
            assertEquals(
                listOf("system", "user", "assistant", "user"),
                f.provider.requests[1].messages.map { it.role },
            )
            assertEquals(
                listOf("解釋天空的顏色", "回答。", "那第二首呢"),
                f.provider.requests[1].messages.drop(1).map { it.content },
            )
        } finally { disposeBlocking(f, scope) }
    }

    @Test
    fun `system recognizer follow up blank result times out cleanly and next wake resets timeout`() = runBlocking {
        val engine = FakeTakeoverAsr(listOf("解釋天空的顏色", "", "明天台北天氣"), gated = true)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val f = Fixture(
            scope,
            chunks = flowOf(LlmChunk("回答。")),
            customAsr = engine,
            followUpSeconds = 4,
        )
        try {
            f.voice.start()
            awaitState(f, VoiceState.IDLE_KWS)
            f.audio.feed(9, 0)
            awaitState(f, VoiceState.LISTENING)
            awaitBlocked(engine)
            engine.release()
            awaitState(f, VoiceState.FOLLOW_UP)
            awaitBlocked(engine)
            assertEquals(listOf<Long?>(null, 4_000L), engine.waitForSpeechTimeoutHistory)
            // 使用者未追問：系統辨識回空白結果應自然結束追問並回待喚醒。
            engine.release()
            awaitState(f, VoiceState.IDLE_KWS)
            assertTrue(f.audio.running)
            assertEquals(1, f.provider.requests.size)

            // 下一輪重新喚醒時，waitForSpeechTimeoutMs 必須重置回 null（引擎預設等待開口時間）。
            f.audio.feed(9, 6_000)
            awaitState(f, VoiceState.LISTENING)
            awaitBlocked(engine)
            assertEquals(listOf<Long?>(null, 4_000L, null), engine.waitForSpeechTimeoutHistory)
            assertEquals(listOf(true, true, true), engine.readyCueHistory)
            engine.release()
            awaitRequests(f, 2)
            assertEquals(listOf("system", "user"), f.provider.requests[1].messages.map { it.role })
        } finally { disposeBlocking(f, scope) }
    }

    @Test
    fun `pause during system recognizer follow up cancels recognizer and resumes music`() = runBlocking {
        val engine = FakeTakeoverAsr(listOf("解釋天空的顏色", "那第二首呢"), gated = true)
        val resumed = CountDownLatch(1)
        val music = FakeMusic(pauseResult = true, activeExternalMedia = true).apply {
            onResume = { resumed.countDown() }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val f = Fixture(
            scope,
            chunks = flowOf(LlmChunk("回答。")),
            music = music,
            customAsr = engine,
            followUpSeconds = 5,
        )
        try {
            f.voice.start()
            awaitState(f, VoiceState.IDLE_KWS)
            f.audio.feed(9, 0)
            awaitState(f, VoiceState.LISTENING)
            awaitBlocked(engine)
            engine.release()
            awaitState(f, VoiceState.FOLLOW_UP)
            assertFalse(f.audio.running)
            awaitBlocked(engine)
            f.voice.pause()
            awaitState(f, VoiceState.PAUSED)
            assertFalse(f.audio.running)
            assertTrue(engine.cancelCalls >= 1)
            assertTrue("暫停追問後應恢復本輪暫停的音樂", resumed.await(2, TimeUnit.SECONDS))
            assertEquals(1, music.resumeCalls)
        } finally { disposeBlocking(f, scope) }
    }

    @Test
    fun `cancel during system recognizer follow up releases microphone and returns to idle`() = runBlocking {
        val engine = FakeTakeoverAsr(listOf("解釋天空的顏色", "那第二首呢"), gated = true)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val f = Fixture(
            scope,
            chunks = flowOf(LlmChunk("回答。")),
            customAsr = engine,
            followUpSeconds = 5,
        )
        try {
            f.voice.start()
            awaitState(f, VoiceState.IDLE_KWS)
            f.audio.feed(9, 0)
            awaitState(f, VoiceState.LISTENING)
            awaitBlocked(engine)
            engine.release()
            awaitState(f, VoiceState.FOLLOW_UP)
            assertFalse(f.audio.running)
            awaitBlocked(engine)
            f.voice.cancelSession()
            awaitState(f, VoiceState.IDLE_KWS)
            assertTrue(f.audio.running)
            assertEquals(1, f.provider.requests.size)
            assertTrue(engine.cancelRequests >= 1)
        } finally { disposeBlocking(f, scope) }
    }

    @Test fun `first sentence plays before SSE completion and long answers drain fully`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val expected = (1..30).map { "第${it}句。" }
        val f = Fixture(backgroundScope, chunks = flow {
            emit(LlmChunk(expected.first()))
            gate.await()
            expected.drop(1).forEach { emit(LlmChunk(it)) }
        })
        try {
            startListening(f)
            f.utterance()
            runCurrent()
            assertEquals(VoiceState.SPEAKING, f.voice.state.value)
            assertEquals(listOf(expected.first()), f.output.spoken)
            assertTrue(f.audio.running)
            gate.complete(Unit)
            runCurrent()
            assertEquals(expected, f.output.spoken)
            assertEquals(VoiceState.IDLE_KWS, f.voice.state.value)
        } finally { dispose(f) }
    }

    @Test fun `cancel during streaming drops pending text and permits a fresh session`() = runTest {
        var upstreamCancelled = false
        val f = Fixture(backgroundScope, chunks = flow {
            try {
                emit(LlmChunk("第一句。"))
                awaitCancellation()
            } finally { upstreamCancelled = true }
        })
        try {
            startListening(f)
            f.utterance()
            runCurrent()
            f.voice.cancelSession()
            f.voice.cancelSession()
            runCurrent()
            assertTrue(upstreamCancelled)
            assertEquals(listOf("第一句。"), f.output.spoken)
            assertEquals(VoiceState.IDLE_KWS, f.voice.state.value)
            f.audio.feed(9, 3_000)
            runCurrent()
            assertEquals(VoiceState.LISTENING, f.voice.state.value)
        } finally { dispose(f) }
    }

    @Test fun `wake word during answer cancels it acknowledges and listens again`() = runTest {
        var upstreamCancelled = false
        val music = FakeMusic(pauseResult = true)
        val f = Fixture(backgroundScope, chunks = flow {
            try {
                emit(LlmChunk("第一句。"))
                awaitCancellation()
            } finally {
                upstreamCancelled = true
            }
        }, music = music)
        try {
            startListening(f)
            assertEquals(1, music.pauseCalls)
            assertEquals(listOf("我在"), f.acknowledgements)

            f.utterance()
            runCurrent()
            assertEquals(VoiceState.SPEAKING, f.voice.state.value)
            assertTrue(f.audio.running)

            f.audio.feed(9, 3_000)
            runCurrent()

            assertTrue(upstreamCancelled)
            assertEquals(VoiceState.LISTENING, f.voice.state.value)
            assertEquals(listOf("我在", "我在"), f.acknowledgements)
            assertEquals(1, music.pauseCalls)
            assertEquals(0, music.resumeCalls)

            f.voice.cancelSession()
            runCurrent()
            assertEquals(VoiceState.IDLE_KWS, f.voice.state.value)
            assertEquals(1, music.resumeCalls)
        } finally { dispose(f) }
    }

    @Test fun `wake word while waiting for first token starts a new question`() = runTest {
        var upstreamCancelled = false
        val f = Fixture(backgroundScope, chunks = flow {
            try {
                awaitCancellation()
            } finally {
                upstreamCancelled = true
            }
        })
        try {
            startListening(f)
            f.utterance()
            runCurrent()
            assertEquals(VoiceState.THINKING, f.voice.state.value)
            assertTrue(f.audio.running)

            f.audio.feed(9, 3_000)
            runCurrent()

            assertTrue(upstreamCancelled)
            assertEquals(VoiceState.LISTENING, f.voice.state.value)
            assertEquals(listOf("我在", "我在"), f.acknowledgements)
            assertTrue(f.output.spoken.isEmpty())
        } finally { dispose(f) }
    }

    @Test fun `completed answer reuses interrupt recorder for follow up`() = runTest {
        val f = Fixture(backgroundScope, followUpSeconds = 10)
        try {
            startListening(f)
            f.utterance()
            runCurrent()

            assertEquals(VoiceState.FOLLOW_UP, f.voice.state.value)
            assertTrue(f.audio.running)
            assertEquals(2, f.audio.starts)
        } finally { dispose(f) }
    }

    @Test fun `completion queued behind cancellation cannot reenter speaking or add history`() = runTest {
        val f = Fixture(backgroundScope)
        f.output.onSpeak = { f.voice.cancelSession() }
        try {
            startListening(f)
            f.utterance()
            runCurrent()
            assertEquals(VoiceState.IDLE_KWS, f.voice.state.value)
            f.output.onSpeak = {}
            f.audio.feed(9, 3_000)
            runCurrent()
            f.utterance(4_000)
            runCurrent()
            assertEquals(2, f.provider.requests.size)
            assertEquals(listOf("system", "user"), f.provider.requests.last().messages.map { it.role })
            assertEquals(VoiceState.IDLE_KWS, f.voice.state.value)
        } finally { dispose(f) }
    }

    @Test fun `a new wake word starts a new topic but a follow up keeps the last turn`() = runTest {
        val f = Fixture(backgroundScope, followUpSeconds = 10)
        try {
            // 第一輪由喚醒詞開啟。
            startListening(f)
            f.utterance()
            runCurrent()
            assertEquals(VoiceState.FOLLOW_UP, f.voice.state.value)
            assertEquals(listOf("system", "user"), f.provider.requests[0].messages.map { it.role })

            // 同一輪的 Follow Up 視窗內直接追問，帶著上一輪的上下文。
            f.audio.feed(1, 3_000)
            runCurrent()
            assertEquals(VoiceState.LISTENING, f.voice.state.value)
            f.stdAsr.text = "那第二首呢"
            f.utterance(3_500)
            runCurrent()

            assertEquals(2, f.provider.requests.size)
            assertEquals(
                listOf("system", "user", "assistant", "user"),
                f.provider.requests[1].messages.map { it.role },
            )
            assertEquals(
                listOf("解釋天空的顏色", "回答。", "那第二首呢"),
                f.provider.requests[1].messages.drop(1).map { it.content },
            )

            // 新的喚醒詞是新話題的邊界，不帶入任何舊輪次。
            f.voice.cancelSession()
            runCurrent()
            assertEquals(VoiceState.IDLE_KWS, f.voice.state.value)
            f.audio.feed(9, 10_000)
            runCurrent()
            f.stdAsr.text = "明天台北天氣如何"
            f.utterance(11_000)
            runCurrent()

            assertEquals(3, f.provider.requests.size)
            assertEquals(listOf("system", "user"), f.provider.requests[2].messages.map { it.role })
            assertEquals(
                listOf("明天台北天氣如何"),
                f.provider.requests[2].messages.drop(1).map { it.content },
            )
        } finally { dispose(f) }
    }

    /**
     * 朗讀到一半時發生音訊失敗，恢復被暫停的音樂必須排在停掉 TTS 之後，
     * 否則會先傳出音樂、才補上舊回答的最後一句。
     */
    @Test fun `audio failure stops speech before held music resumes`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val music = FakeMusic(pauseResult = true)
        val f = Fixture(backgroundScope, chunks = flow {
            emit(LlmChunk("第一句。"))
            gate.await()
        }, music = music)
        var ttsStopsWhenMusicResumed = -1
        var stopsBeforeSpeaking = -1
        music.onResume = { ttsStopsWhenMusicResumed = f.output.stops }
        f.output.onSpeak = { stopsBeforeSpeaking = f.output.stops }
        try {
            startListening(f)
            f.utterance()
            runCurrent()
            assertEquals(VoiceState.SPEAKING, f.voice.state.value)
            assertEquals(listOf("第一句。"), f.output.spoken)
            assertEquals(1, music.pauseCalls)
            assertTrue(stopsBeforeSpeaking >= 0)

            f.voice.onAudioFailure(com.va.voiceassistant.diagnostics.VoiceErrorCode.AUDIO_READ_STALLED, "test")
            runCurrent()

            assertEquals(1, music.resumeCalls)
            assertTrue(
                "恢復音樂時 TTS 尚未停止（朗讀前=$stopsBeforeSpeaking，恢復時=$ttsStopsWhenMusicResumed）",
                ttsStopsWhenMusicResumed > stopsBeforeSpeaking,
            )
        } finally {
            gate.complete(Unit)
            dispose(f)
        }
    }

    /** 音樂 App 音量指令必須在本機完成並送到音樂執行器，不經過 LLM。 */
    @Test fun `music volume commands run locally through the music executor`() = runTest {
        val music = FakeMusic()
        val f = Fixture(backgroundScope, text = "聲音小一點", music = music)
        try {
            startListening(f)
            f.utterance()
            runCurrent()
            assertEquals(listOf(MusicCommand.VolumeDown), music.commands)
            assertEquals(listOf("本機播放結果。"), f.output.spoken)
            assertTrue(f.provider.requests.isEmpty())
        } finally { dispose(f) }
    }

    /** 「音量調到50」帶數字，必須確認不會被更前面的提醒路由吞掉。 */
    @Test fun `a percentage music volume request is routed locally`() = runTest {
        val music = FakeMusic()
        val f = Fixture(backgroundScope, text = "音量調到50", music = music)
        try {
            startListening(f)
            f.utterance()
            runCurrent()
            assertEquals(listOf(MusicCommand.VolumeSet(50)), music.commands)
            assertTrue(f.provider.requests.isEmpty())
        } finally { dispose(f) }
    }

    /** 「現在音量多少」是查詢，也要在本機處理，不送 LLM。 */
    @Test fun `a music volume query is routed locally`() = runTest {
        val music = FakeMusic()
        val f = Fixture(backgroundScope, text = "現在音量多少", music = music)
        try {
            startListening(f)
            f.utterance()
            runCurrent()
            assertEquals(listOf(MusicCommand.VolumeGet), music.commands)
            assertTrue(f.provider.requests.isEmpty())
        } finally { dispose(f) }
    }

    /** 沒有音樂執行器（未設定音樂 App）時，音量指令回到一般問答而不是默默執行。 */
    @Test fun `music volume commands fall back to the llm when the executor is absent`() = runTest {
        val f = Fixture(backgroundScope, text = "音量調到50", music = null)
        try {
            startListening(f)
            f.utterance()
            runCurrent()
            assertEquals(1, f.provider.requests.size)
        } finally { dispose(f) }
    }

    /** 音樂執行器丟出例外時必須明說失敗，不得把未發生的調整講成已調整。 */
    @Test fun `a failing music executor is reported as a failure`() = runTest {
        val music = FakeMusic(failure = SecurityException("boom"))
        val f = Fixture(backgroundScope, text = "音量調到50", music = music)
        try {
            startListening(f)
            f.utterance()
            runCurrent()
            assertEquals(listOf(MusicCommand.VolumeSet(50)), music.commands)
            assertEquals(listOf("音樂操作失敗，請再試一次。"), f.output.spoken)
        } finally { dispose(f) }
    }

    /** 喚醒暫停外部媒體後說「繼續撥放」：簡短確認後略過 Follow Up，立刻回到待命並恢復播放。 */
    @Test fun `confirmed resume media skips follow up and immediately resumes held playback`() = runTest {
        val music = FakeMusic(
            pauseResult = true,
            executeResult = MusicActionResult(
                message = "好的，已繼續播放。",
                deferredMessage = "好的，繼續播放。",
                confirmedPlayback = true,
                skipFollowUp = true,
            ),
        )
        val f = Fixture(backgroundScope, text = "繼續撥放", followUpSeconds = 5, music = music)
        try {
            startListening(f)
            f.utterance()
            runCurrent()
            assertEquals(listOf(MusicCommand.ResumeMedia), music.commands)
            assertEquals(listOf("好的，繼續播放。"), f.output.spoken)
            // 直接回 IDLE_KWS（未進 Follow Up），並立即呼叫 resumeAfterVoice 恢復播放。
            assertEquals(VoiceState.IDLE_KWS, f.voice.state.value)
            assertEquals(1, music.resumeCalls)
        } finally { dispose(f) }
    }

    /** 原本已手動暫停時說「繼續撥放」：不再二次暫停，簡短確認後略過 Follow Up 直接回到待命。 */
    @Test fun `confirmed resume media without existing hold skips follow up without re-pausing`() = runTest {
        val music = FakeMusic(
            pauseResult = false,
            activeExternalMedia = false,
            executeResult = MusicActionResult(
                message = "好的，已繼續播放。",
                deferredMessage = "好的，繼續播放。",
                confirmedPlayback = true,
                skipFollowUp = true,
            ),
        )
        val f = Fixture(backgroundScope, text = "繼續撥放", followUpSeconds = 5, music = music)
        try {
            startListening(f)
            f.utterance()
            runCurrent()
            assertEquals(listOf(MusicCommand.ResumeMedia), music.commands)
            assertEquals(0, music.pauseCalls)
            assertEquals(0, music.resumeCalls)
            assertEquals(VoiceState.IDLE_KWS, f.voice.state.value)
        } finally { dispose(f) }
    }

    /** 繼續播放未確認成功（例如沒開權限或無活躍媒體）時，保留 Follow Up 方便使用者接續下指令。 */
    @Test fun `unconfirmed resume media keeps follow up active`() = runTest {
        val music = FakeMusic(
            pauseResult = false,
            activeExternalMedia = false,
            executeResult = MusicActionResult("目前沒有正在播放或可控制的媒體。", confirmedPlayback = false),
        )
        val f = Fixture(backgroundScope, text = "繼續撥放", followUpSeconds = 5, music = music)
        try {
            startListening(f)
            f.utterance()
            runCurrent()
            assertEquals(listOf(MusicCommand.ResumeMedia), music.commands)
            assertEquals(VoiceState.FOLLOW_UP, f.voice.state.value)
        } finally { dispose(f) }
    }

    /** 音量指令不該動到音樂的暫停狀態，因為它不是播放控制。 */
    @Test fun `music volume commands do not disturb the music hold state`() = runTest {
        val music = FakeMusic()
        val f = Fixture(backgroundScope, text = "聲音小一點", music = music)
        try {
            startListening(f)
            f.utterance()
            runCurrent()
            // 喚醒時暫停一次；音量指令本身不再另外暫停，也不是播放控制。
            assertEquals(1, music.pauseCalls)
            assertEquals(listOf(MusicCommand.VolumeDown), music.commands)
        } finally { dispose(f) }
    }

    @Test fun `music refusal is buffered and only local recovery result is spoken`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val f = Fixture(backgroundScope, text = "搜尋周杰倫的歌曲", chunks = flow {
            emit(LlmChunk("我無法播放音樂。"))
            gate.await()
            emit(LlmChunk("你可以搜尋《晴天》。"))
        }, music = FakeMusic())
        try {
            startListening(f)
            f.utterance()
            runCurrent()
            assertEquals(1, f.provider.requests.size)
            assertTrue(f.output.spoken.isEmpty())
            gate.complete(Unit)
            runCurrent()
            assertEquals(listOf(MusicCommand.SearchAndPlay("晴天")), f.music!!.commands)
            assertEquals(listOf("本機播放結果。"), f.output.spoken)
        } finally { dispose(f) }
    }

    @Test fun `transcript correction routes music search when direct parse misses`() = runTest {
        val f = Fixture(
            backgroundScope,
            text = "晴天很好聽嗎",
            music = FakeMusic(),
            corrector = FakeCorrector(CorrectedTranscript("播放晴天", CorrectedIntent.MUSIC_SEARCH, query = "晴天")),
        )
        try {
            startListening(f)
            f.utterance()
            runCurrent()
            assertEquals(listOf(MusicCommand.SearchAndPlay("晴天")), f.music!!.commands)
            assertEquals(listOf("本機播放結果。"), f.output.spoken)
        } finally { dispose(f) }
    }

    @Test fun `transcript correction falls back to QA with corrected text`() = runTest {
        val f = Fixture(
            backgroundScope,
            text = "長根醫院在哪裡",
            corrector = FakeCorrector(CorrectedTranscript("長庚醫院在哪裡", CorrectedIntent.CHAT)),
        )
        try {
            startListening(f)
            f.utterance()
            runCurrent()
            assertEquals(1, f.provider.requests.size)
            assertEquals("長庚醫院在哪裡", f.provider.requests.single().messages.last().content)
            assertEquals(listOf("回答。"), f.output.spoken)
        } finally { dispose(f) }
    }

    @Test fun `cancelling during transcript correction does not block command loop`() = runTest {
        val gate = CompletableDeferred<CorrectedTranscript?>()
        val f = Fixture(
            backgroundScope,
            text = "長根醫院在哪裡",
            corrector = object : TranscriptCorrector {
                override suspend fun correct(transcript: String, requestId: String) = gate.await()
            },
        )
        try {
            startListening(f)
            f.utterance()
            runCurrent()
            assertEquals(VoiceState.ROUTING, f.voice.state.value)

            f.voice.cancelSession()
            runCurrent()
            assertEquals(VoiceState.IDLE_KWS, f.voice.state.value)
            assertTrue(f.provider.requests.isEmpty())
        } finally { dispose(f) }
    }

    @Test fun `disabling barge-in skips microphone restart while speaking and balances focus sessions`() = runTest {
        val f = Fixture(
            backgroundScope,
            chunks = flowOf(LlmChunk("第一句。"), LlmChunk("第二句。")),
            bargeInEnabled = false,
        )
        f.output.speakGate = CompletableDeferred()
        try {
            startListening(f)
            f.utterance()
            runCurrent()
            assertEquals(VoiceState.SPEAKING, f.voice.state.value)
            assertFalse("關閉插話監聽時朗讀期間不應重啟麥克風", f.audio.running)
            assertEquals(1, f.output.sessionStarts)
            assertEquals(0, f.output.sessionEnds)

            f.output.speakGate!!.complete(Unit)
            runCurrent()
            assertEquals(listOf("第一句。", "第二句。"), f.output.spoken)
            assertEquals(1, f.output.sessionStarts)
            assertEquals(1, f.output.sessionEnds)
        } finally { dispose(f) }
    }

    @Test fun `close waits for non cancellable native decode without blocking caller`() = runBlocking {
        verifyDecodeShutdown(cancelParent = false)
    }

    @Test fun `service scope cancellation also waits for native decode before release`() = runBlocking {
        verifyDecodeShutdown(cancelParent = true)
    }

    @Test fun `audio reopen failure schedules another recovery attempt`() = runTest {
        val f = Fixture(backgroundScope)
        try {
            f.voice.start()
            runCurrent()
            assertEquals(VoiceState.IDLE_KWS, f.voice.state.value)
            f.audio.failStarts = 1

            f.voice.onAudioFailure(com.va.voiceassistant.diagnostics.VoiceErrorCode.AUDIO_READ_FAILED, "test")
            runCurrent()

            assertEquals(VoiceState.RECOVERING, f.voice.state.value)
            advanceTimeBy(1_000)
            runCurrent()
            assertEquals(VoiceState.IDLE_KWS, f.voice.state.value)
            assertTrue(f.audio.running)
        } finally { dispose(f) }
    }

    @Test fun `pause during recovery is safe and resume restarts listening`() = runTest {
        val f = Fixture(backgroundScope)
        try {
            f.voice.start()
            runCurrent()
            f.voice.onAudioFailure(com.va.voiceassistant.diagnostics.VoiceErrorCode.AUDIO_READ_FAILED, "first")
            runCurrent()
            assertEquals(VoiceState.IDLE_KWS, f.voice.state.value)

            f.voice.onAudioFailure(com.va.voiceassistant.diagnostics.VoiceErrorCode.AUDIO_READ_FAILED, "second")
            runCurrent()
            assertEquals(VoiceState.RECOVERING, f.voice.state.value)

            f.voice.pause()
            runCurrent()
            assertEquals(VoiceState.PAUSED, f.voice.state.value)
            assertFalse(f.audio.running)

            f.voice.resume()
            runCurrent()
            assertEquals(VoiceState.IDLE_KWS, f.voice.state.value)
            assertTrue(f.audio.running)
        } finally { dispose(f) }
    }

    @Test fun `audio start failure while resuming from pause enters recovery`() = runTest {
        val f = Fixture(backgroundScope)
        try {
            f.voice.start()
            runCurrent()
            f.voice.pause()
            runCurrent()
            assertEquals(VoiceState.PAUSED, f.voice.state.value)
            f.audio.failStarts = 1

            f.voice.resume()
            runCurrent()

            assertEquals(VoiceState.IDLE_KWS, f.voice.state.value)
            assertTrue(f.audio.running)
            assertEquals(2, f.audio.starts)
        } finally { dispose(f) }
    }

    private suspend fun verifyDecodeShutdown(cancelParent: Boolean) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val entered = CountDownLatch(1)
        val exit = CountDownLatch(1)
        val f = Fixture(scope, decode = {
            entered.countDown()
            check(exit.await(10, TimeUnit.SECONDS))
        })
        try {
            f.voice.start()
            withTimeout(5_000) { f.voice.state.first { it == VoiceState.IDLE_KWS } }
            f.audio.feed(9, 0)
            withTimeout(5_000) { f.voice.state.first { it == VoiceState.LISTENING } }
            f.utterance()
            assertTrue(withContext(Dispatchers.IO) { entered.await(5, TimeUnit.SECONDS) })
            if (cancelParent) scope.cancel() else f.voice.close()
            // close() has returned while the fake native call is still using its model.
            assertEquals(0, f.stdAsr.closes)
            assertFalse(f.stdAsr.cancelledDuringDecode)
            exit.countDown()
            withTimeout(5_000) { f.voice.awaitClosed() }
            assertEquals(1, f.stdAsr.closes)
            assertFalse(f.stdAsr.cancelledDuringDecode)
            assertTrue(f.provider.requests.isEmpty())
            assertFalse(f.audio.running)
        } finally {
            exit.countDown()
            f.voice.close()
            scope.cancel()
            withTimeout(5_000) { f.voice.awaitClosed() }
        }
    }

    private fun TestScope.startListening(f: Fixture) {
        f.voice.start()
        runCurrent()
        assertEquals(VoiceState.IDLE_KWS, f.voice.state.value)
        f.audio.feed(9, 0)
        runCurrent()
        assertEquals(VoiceState.LISTENING, f.voice.state.value)
    }

    /** 等系統引擎替身的 worker 真的擋上閘門（IO 執行緒內），之後 release／取消才不會錯過。 */
    private suspend fun awaitBlocked(engine: FakeTakeoverAsr) {
        withContext(Dispatchers.IO) {
            repeat(500) {
                if (engine.isAwaitingGate()) return@withContext
                Thread.sleep(10)
            }
        }
        check(engine.isAwaitingGate()) { "fake takeover engine never entered the gate" }
    }

    /** 真時間等待狀態轉換（供 runBlocking 場景使用；超時即失敗以免整個測試掛住）。 */
    private suspend fun awaitState(f: Fixture, expected: VoiceState) {
        withTimeout(10_000) { f.voice.state.first { it == expected } }
    }

    private suspend fun awaitRequests(f: Fixture, count: Int) {
        withTimeout(10_000) {
            while (f.provider.requests.size < count) delay(50)
        }
    }

    /** runBlocking 場景收尾：先解除閘門避免 worker 卡住，再關閉 orchestrator 與 scope。 */
    private suspend fun disposeBlocking(f: Fixture, scope: CoroutineScope) {
        f.voice.close()
        scope.cancel()
        withTimeout(5_000) { f.voice.awaitClosed() }
    }

    private suspend fun TestScope.dispose(f: Fixture) {
        f.voice.close()
        runCurrent()
        withContext(Dispatchers.IO) { withTimeout(5_000) { f.voice.awaitClosed() } }
    }

    @Test
    fun `injects current device time and tool executor into llm chat request and closes tool executor`() = runTest {
        var toolClosed = false
        val toolExecutor = object : LlmToolExecutor, AutoCloseable {
            override val definitions = listOf(
                ToolDefinition(
                    name = "get_weather",
                    description = "weather",
                    parameters = buildJsonObject { put("type", "object") },
                ),
            )
            override suspend fun execute(call: ToolCall): String = "ok"
            override fun close() { toolClosed = true }
        }
        val fixedNow = ZonedDateTime.of(2026, 12, 3, 8, 30, 0, 0, ZoneId.of("Asia/Taipei"))
        val f = Fixture(
            backgroundScope,
            text = "今天幾月幾號",
            toolExecutor = toolExecutor,
            nowProvider = { fixedNow },
        )
        try {
            startListening(f)
            f.utterance()
            runCurrent()
            val req = f.provider.requests.single()
            assertEquals(toolExecutor, req.toolExecutor)
            val systemPrompt = req.messages.first().content
            assertTrue(systemPrompt.contains("2026-12-03 08:30（星期四）"))
            assertTrue(systemPrompt.contains("Asia/Taipei"))
            assertTrue(systemPrompt.contains("get_weather"))
        } finally {
            dispose(f)
        }
        assertTrue("VoiceOrchestrator.close 應一併釋放 toolExecutor", toolClosed)
    }

    private class Fixture(
        scope: CoroutineScope,
        text: String = "解釋天空的顏色",
        chunks: Flow<LlmChunk> = flowOf(LlmChunk("回答。")),
        val music: FakeMusic? = null,
        decode: () -> Unit = {},
        followUpSeconds: Int = 0,
        corrector: TranscriptCorrector? = null,
        customAsr: SpeechRecognizerEngine? = null,
        bargeInEnabled: Boolean = true,
        toolExecutor: LlmToolExecutor? = null,
        nowProvider: () -> ZonedDateTime = ZonedDateTime::now,
        ackGate: CompletableDeferred<Unit>? = null,
        wakeAcknowledgement: String = AssistantSettings.DEFAULT_WAKE_ACKNOWLEDGEMENT,
    ) {
        val audio = FakeAudio()
        val output = FakeOutput()
        val asr = customAsr ?: FakeAsr(text, decode)
        /** 需要操控 FakeAsr 既有欄位的測試使用；customAsr 時不可用。 */
        val stdAsr: FakeAsr
            get() = asr as FakeAsr
        val provider = FakeProvider(chunks)
        val acknowledgements = mutableListOf<String>()
        val voice = VoiceOrchestrator(
            scope, audio,
            kws = object : WakeWordEngine {
                override fun accept(frame: AudioFrame) = frame.samples.first() == 9.toShort()
                override fun reset() = Unit
                override fun close() = Unit
            },
            vad = object : VadEngine {
                override fun accept(frame: AudioFrame) = VadObservation(frame.samples.first() > 0)
                override fun reset() = Unit
                override fun close() = Unit
            },
            asr = asr,
            acknowledgementPlayer = object : WakeAcknowledgement {
                override suspend fun playAndAwait(speechOutput: SpeechOutputEngine?, response: String) {
                    acknowledgements += response
                    ackGate?.await()
                }
                override fun release() = Unit
            },
            endpointDetector = SpeechEndpointDetector(SpeechEndpointConfig()),
            convertText = { it },
            settings = AssistantSettings(
                wakeAcknowledgement = wakeAcknowledgement,
                baseUrl = "https://example.invalid",
                model = "test",
                followUpSeconds = followUpSeconds,
                bargeInEnabled = bargeInEnabled,
            ),
            llm = provider,
            llmToolExecutor = toolExecutor,
            musicExecutor = music,
            transcriptCorrector = corrector,
            speechOutput = output,
            clock = MonotonicClock { audio.now },
            nowProvider = nowProvider,
            audioResumeDelayMs = 0,
        )

        fun utterance(start: Long = 1_000) {
            audio.feed(1, start)
            audio.feed(1, start + 300)
            audio.feed(0, start + 1_200)
        }
    }

    private class FakeAudio : AudioInputEngine {
        override val frameQueue = BoundedAudioFrameQueue(50)
        private val frames = Channel<AudioFrame>(Channel.UNLIMITED)
        @Volatile var now = 0L
        @Volatile var running = false
        var starts = 0
        var failStarts = 0
        override fun start(): String {
            if (failStarts > 0) {
                failStarts--
                error("injected audio start failure")
            }
            check(!running)
            running = true
            starts++
            return "fake"
        }
        override fun stop() { running = false; while (frames.tryReceive().isSuccess) Unit }
        override fun isRunning() = running
        override suspend fun nextFrame(timeoutMs: Long): AudioFrame? = withTimeoutOrNull(timeoutMs) {
            frames.receive().also { now = it.elapsedRealtimeNanos / 1_000_000 }
        }
        fun feed(value: Int, timeMs: Long) {
            check(frames.trySend(AudioFrame(shortArrayOf(value.toShort()), timeMs * 1_000_000)).isSuccess)
        }
    }

    private class FakeAsr(text: String, private val decode: () -> Unit) : SpeechRecognizerEngine {
        /** 可改寫，讓連續兩輪的逐字稿不同，用來驗證歷史有沒有被帶進下一次請求。 */
        var text = text
        override val modelId = "fake"
        @Volatile private var decoding = false
        @Volatile var closes = 0
        @Volatile var cancelledDuringDecode = false
        override fun beginSession() = Unit
        override fun accept(frame: AudioFrame): String? = null
        override fun finish(): AsrResult {
            decoding = true
            try { decode(); return AsrResult(text, 1_000, 1, 0.001, 1) }
            finally { decoding = false }
        }
        override fun cancel() { if (decoding) cancelledDuringDecode = true }
        override fun close() { check(!decoding); closes++ }
    }

    /** 系統引擎替身：takesOverMicrophone 為真；每輪 finish() 可各給一筆文字、擋在閘門上或直接拋錯。 */
    private class FakeTakeoverAsr(
        texts: List<String>,
        private val gated: Boolean = false,
        private val error: Throwable? = null,
        private val prestartDelayMs: Long? = null,
        private val failPrestart: Boolean = false,
    ) : SpeechRecognizerEngine {
        constructor(
            text: String,
            gated: Boolean = false,
            prestartDelayMs: Long? = null,
            failPrestart: Boolean = false,
        ) : this(listOf(text), gated, prestartDelayMs = prestartDelayMs, failPrestart = failPrestart)

        override val modelId = "system/fake"
        override val takesOverMicrophone: Boolean get() = true
        private val gateLock = Any()
        private var nextGate: CountDownLatch? = null
        private val results = texts.toMutableList()

        /** finish() 真的返回時（IO 執行緒已出 blocker），讓測試等它完成再 runCurrent。 */
        var finished = CountDownLatch(1)
            private set
        var prestartedLatch = CountDownLatch(1)
            private set
        @Volatile var cancelRequests = 0
            private set
        @Volatile var cancelCalls = 0
            private set
        @Volatile var prepareCalls = 0
            private set
        @Volatile var prestartCalls = 0
            private set
        @Volatile var ackCompletedCalls = 0
            private set
        @Volatile private var nextPlayReadyCue = true
        @Volatile private var nextWaitForSpeechTimeoutMs: Long? = null
        val readyCueHistory = java.util.Collections.synchronizedList(mutableListOf<Boolean>())
        val waitForSpeechTimeoutHistory = java.util.Collections.synchronizedList(mutableListOf<Long?>())

        override fun prepareSession() {
            prepareCalls += 1
        }
        override fun recommendedPrestartDelayMs(): Long? = prestartDelayMs
        override fun prestartListening(playReadyCue: Boolean, waitForSpeechTimeoutMs: Long?): Boolean {
            if (prestartDelayMs == null) return false
            prestartCalls += 1
            if (failPrestart) return false
            nextPlayReadyCue = playReadyCue
            nextWaitForSpeechTimeoutMs = waitForSpeechTimeoutMs
            prestartedLatch.countDown()
            return true
        }
        override fun onAcknowledgementCompleted() {
            ackCompletedCalls += 1
        }
        override fun setPlayReadyCue(enabled: Boolean) {
            nextPlayReadyCue = enabled
        }
        override fun setWaitForSpeechTimeoutMs(timeoutMs: Long?) {
            nextWaitForSpeechTimeoutMs = timeoutMs
        }
        override fun beginSession() {
            readyCueHistory += nextPlayReadyCue
            waitForSpeechTimeoutHistory += nextWaitForSpeechTimeoutMs
        }
        override fun accept(frame: AudioFrame): String? = null
        override fun finish(): AsrResult {
            val gate = synchronized(gateLock) {
                nextGate = if (gated) CountDownLatch(1) else null
                finished = CountDownLatch(1)
                nextGate
            }
            gate?.await(10, TimeUnit.SECONDS)
            val text = synchronized(gateLock) { results.removeFirstOrNull() ?: "" }
            try {
                error?.let { throw it }
                return AsrResult(text, 0, 1, 0.0, 1)
            } finally {
                finished.countDown()
            }
        }

        /** 模擬系統服務回報整句結果（只作用于當前阻塞中的那一輪）。 */
        fun release() = synchronized(gateLock) { nextGate?.countDown() }

        /** worker 已進入 finish() 且真的擋在閘門上；release／取消要先等到這一刻才不會錯過。 */
        fun isAwaitingGate(): Boolean = synchronized(gateLock) { nextGate?.count ?: 0 > 0 }

        override fun cancelActiveRequest() {
            cancelRequests += 1
            release()
        }
        override fun cancel() {
            cancelCalls += 1
            release()
        }
        override fun close() = Unit
    }

    private class FakeOutput : SpeechOutputEngine {
        val spoken = mutableListOf<String>()
        var stops = 0
        var sessionStarts = 0
        var sessionEnds = 0
        var onSpeak: () -> Unit = {}
        /** 讓 speak 停在朗讀中，用來觀察音樂恢復與 TTS 停止的先後。 */
        var speakGate: CompletableDeferred<Unit>? = null
        override suspend fun initialize() = TtsStatus(true)
        override fun beginSpeakingSession() { sessionStarts++ }
        override fun endSpeakingSession() { sessionEnds++ }
        override suspend fun speak(text: String) {
            spoken += text
            onSpeak()
            speakGate?.await()
        }
        override fun stop() { stops++ }
        override fun close() = Unit
    }

    private class FakeProvider(private val chunks: Flow<LlmChunk>) : LlmProvider {
        val requests = mutableListOf<ChatRequest>()
        override suspend fun healthCheck() = ProviderHealth(true, "test", latencyMs = 0, message = "")
        override fun streamChat(request: ChatRequest): Flow<LlmChunk> { requests += request; return chunks }
        override fun cancel() = Unit
        override fun close() = Unit
    }

    private class FakeCorrector(private val result: CorrectedTranscript?) : TranscriptCorrector {
        override suspend fun correct(transcript: String, requestId: String) = result
    }

    private class FakeMusic(
        private val pauseResult: Boolean = false,
        private val failure: Throwable? = null,
        private val activeExternalMedia: Boolean = true,
        private val executeResult: MusicActionResult = MusicActionResult("本機播放結果。"),
    ) : MusicActionExecutor {
        val commands = mutableListOf<MusicCommand>()
        @Volatile var pauseCalls = 0
        @Volatile var resumeCalls = 0
        /** 在恢復音樂的當下取樣，用來檢查 TTS 是否已經先被停止。 */
        @Volatile var onResume: () -> Unit = {}
        @Volatile var pauseGate: CompletableDeferred<Unit>? = null
        override fun hasActiveExternalMedia(): Boolean = activeExternalMedia
        override suspend fun execute(command: MusicCommand): MusicActionResult {
            commands += command
            failure?.let { throw it }
            return executeResult
        }
        override suspend fun pauseForVoice(): Boolean {
            pauseCalls++
            pauseGate?.await()
            return pauseResult
        }
        override suspend fun resumeAfterVoice(): Boolean {
            resumeCalls++
            onResume()
            return true
        }
        override suspend fun stopForClose() = false
    }
}
