package com.va.voiceassistant.asr

import org.junit.Assert.assertEquals
import org.junit.Test

class SystemSpeechRecognizerWatchdogTest {
    @Test
    fun `short follow up budget caps initial wait so delayed ready times out accurately`() {
        // 模擬預設情境：waitForSpeechMs=5000ms、followUpSeconds=3s (3000ms)，onReadyForSpeech 在 t=300ms 觸發。
        val coldStart = 5_000L
        val followUpBudget = 3_000L
        val maxUtterance = 20_000L

        // t=0 尚未 ready：單次最多睡 3000ms（不可睡滿 5000ms 導致 3 秒追問被撐成 5 秒）。
        val firstSleep = SystemSpeechRecognizerEngine.computeWatchdogWaitMs(
            nowMs = 0L,
            startedMs = 0L,
            readyMs = -1L,
            speechStartMs = -1L,
            coldStartTimeoutMs = coldStart,
            waitForSpeechBudgetMs = followUpBudget,
            maxUtteranceMs = maxUtterance,
        )
        assertEquals(3_000L, firstSleep)

        // t=3000 醒來時發現 t=300 已就緒：剩下精準 300ms（deadline = 300 + 3000 = 3300）。
        val secondSleep = SystemSpeechRecognizerEngine.computeWatchdogWaitMs(
            nowMs = 3_000L,
            startedMs = 0L,
            readyMs = 300L,
            speechStartMs = -1L,
            coldStartTimeoutMs = coldStart,
            waitForSpeechBudgetMs = followUpBudget,
            maxUtteranceMs = maxUtterance,
        )
        assertEquals(300L, secondSleep)

        // t=3300 精準到期。
        val expired = SystemSpeechRecognizerEngine.computeWatchdogWaitMs(
            nowMs = 3_300L,
            startedMs = 0L,
            readyMs = 300L,
            speechStartMs = -1L,
            coldStartTimeoutMs = coldStart,
            waitForSpeechBudgetMs = followUpBudget,
            maxUtteranceMs = maxUtterance,
        )
        assertEquals(0L, expired)
    }

    @Test
    fun `frozen recognizer without onReadyForSpeech still times out at coldStartTimeoutMs`() {
        // 長追問視窗（30 秒）不應把冷啟動卡死保護拉長到 30 秒，仍於 waitForSpeechMs（5 秒）逾時。
        val firstSleep = SystemSpeechRecognizerEngine.computeWatchdogWaitMs(
            nowMs = 0L,
            startedMs = 0L,
            readyMs = -1L,
            speechStartMs = -1L,
            coldStartTimeoutMs = 5_000L,
            waitForSpeechBudgetMs = 30_000L,
            maxUtteranceMs = 20_000L,
        )
        assertEquals(5_000L, firstSleep)

        val timedOut = SystemSpeechRecognizerEngine.computeWatchdogWaitMs(
            nowMs = 5_000L,
            startedMs = 0L,
            readyMs = -1L,
            speechStartMs = -1L,
            coldStartTimeoutMs = 5_000L,
            waitForSpeechBudgetMs = 30_000L,
            maxUtteranceMs = 20_000L,
        )
        assertEquals(0L, timedOut)
    }

    @Test
    fun `long follow up window switches to full budget once ready`() {
        // 30 秒追問於 t=400 就緒：第一次醒在 t=5000，重算剩餘 30000 - (5000 - 400) = 25400ms。
        val afterReady = SystemSpeechRecognizerEngine.computeWatchdogWaitMs(
            nowMs = 5_000L,
            startedMs = 0L,
            readyMs = 400L,
            speechStartMs = -1L,
            coldStartTimeoutMs = 5_000L,
            waitForSpeechBudgetMs = 30_000L,
            maxUtteranceMs = 20_000L,
        )
        assertEquals(25_400L, afterReady)
    }

    @Test
    fun `very short 1s follow up still allows multi-step cold start up to waitForSpeechMs`() {
        // 1 秒追問配 10 秒 coldStartTimeout：t=0 睡 1s，t=1000 尚未 ready 仍繼續睡 1s，直到 t=10000 才判冷啟動逾時。
        assertEquals(
            1_000L,
            SystemSpeechRecognizerEngine.computeWatchdogWaitMs(
                nowMs = 0L,
                startedMs = 0L,
                readyMs = -1L,
                speechStartMs = -1L,
                coldStartTimeoutMs = 10_000L,
                waitForSpeechBudgetMs = 1_000L,
                maxUtteranceMs = 20_000L,
            ),
        )
        assertEquals(
            1_000L,
            SystemSpeechRecognizerEngine.computeWatchdogWaitMs(
                nowMs = 9_000L,
                startedMs = 0L,
                readyMs = -1L,
                speechStartMs = -1L,
                coldStartTimeoutMs = 10_000L,
                waitForSpeechBudgetMs = 1_000L,
                maxUtteranceMs = 20_000L,
            ),
        )
        assertEquals(
            0L,
            SystemSpeechRecognizerEngine.computeWatchdogWaitMs(
                nowMs = 10_000L,
                startedMs = 0L,
                readyMs = -1L,
                speechStartMs = -1L,
                coldStartTimeoutMs = 10_000L,
                waitForSpeechBudgetMs = 1_000L,
                maxUtteranceMs = 20_000L,
            ),
        )
    }

    @Test
    fun `speech onset switches anchor to maxUtteranceMs`() {
        val remaining = SystemSpeechRecognizerEngine.computeWatchdogWaitMs(
            nowMs = 3_000L,
            startedMs = 0L,
            readyMs = 200L,
            speechStartMs = 2_500L,
            coldStartTimeoutMs = 5_000L,
            waitForSpeechBudgetMs = 3_000L,
            maxUtteranceMs = 20_000L,
        )
        assertEquals(19_500L, remaining)
    }
}
