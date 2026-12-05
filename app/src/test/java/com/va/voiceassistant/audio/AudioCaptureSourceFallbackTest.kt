package com.va.voiceassistant.audio

import org.junit.Assert.assertEquals
import org.junit.Test

class AudioCaptureSourceFallbackTest {
    @Test
    fun `mic prefers MIC then falls back to VOICE_RECOGNITION`() {
        assertEquals(
            listOf(AudioCaptureEngine.SOURCE_MIC, AudioCaptureEngine.SOURCE_VOICE_RECOGNITION),
            AudioCaptureEngine.resolveCandidateSourceNames(AudioCaptureEngine.SOURCE_MIC),
        )
    }

    @Test
    fun `voice recognition prefers VOICE_RECOGNITION then falls back to MIC`() {
        assertEquals(
            listOf(AudioCaptureEngine.SOURCE_VOICE_RECOGNITION, AudioCaptureEngine.SOURCE_MIC),
            AudioCaptureEngine.resolveCandidateSourceNames(AudioCaptureEngine.SOURCE_VOICE_RECOGNITION),
        )
    }

    @Test
    fun `unprocessed falls back through MIC then VOICE_RECOGNITION`() {
        assertEquals(
            listOf(
                AudioCaptureEngine.SOURCE_UNPROCESSED,
                AudioCaptureEngine.SOURCE_MIC,
                AudioCaptureEngine.SOURCE_VOICE_RECOGNITION,
            ),
            AudioCaptureEngine.resolveCandidateSourceNames(AudioCaptureEngine.SOURCE_UNPROCESSED),
        )
    }

    @Test
    fun `unknown source defaults to MIC fallback order`() {
        assertEquals(
            listOf(AudioCaptureEngine.SOURCE_MIC, AudioCaptureEngine.SOURCE_VOICE_RECOGNITION),
            AudioCaptureEngine.resolveCandidateSourceNames("UNKNOWN"),
        )
    }
}
