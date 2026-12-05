package com.va.voiceassistant.kws

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WakePhraseCompilerTest {
    private val vocabulary = setOf("x", "iǎo", "zh", "ù", "sh", "ǒu", "n", "ǐ", "h", "ǎo", "uǒ", "j", "ì", "ī")

    @Test
    fun `tokenizes tonal pinyin into model tokens`() {
        assertEquals(
            listOf("x", "iǎo", "zh", "ù", "sh", "ǒu"),
            WakePhraseCompiler.tokenizeRomanization("xiǎo zhù shǒu", vocabulary),
        )
    }

    @Test
    fun `rejects pronunciation missing from model vocabulary`() {
        assertNull(WakePhraseCompiler.tokenizeRomanization("wǒ shì ai", vocabulary))
    }

    @Test
    fun `validates and splits multiple wake phrases with common separators`() {
        assertEquals(
            listOf("夥計", "伙計", "火雞"),
            WakePhraseCompiler.validateAndSplit("夥計、伙計, 火雞"),
        )
        assertEquals(
            listOf("夥計", "火雞"),
            WakePhraseCompiler.validateAndSplit("夥計/火雞／夥計 "),
        )
    }

    @Test(expected = WakePhraseException::class)
    fun `rejects more than maximum wake phrase count`() {
        WakePhraseCompiler.validateAndSplit("夥計、伙計、火雞、小助手、老夥計、小幫手")
    }

    @Test(expected = WakePhraseException::class)
    fun `rejects non-chinese characters inside multi-phrase list`() {
        WakePhraseCompiler.validateAndSplit("夥計、hello")
    }

    @Test
    fun `compiles multiple phrases joined by slash and deduplicates identical pinyin`() {
        val romanizations = mapOf(
            "夥計" to "huǒ jì",
            "伙計" to "huǒ jì",
            "火雞" to "huǒ jī",
        )
        val compiled = WakePhraseCompiler.buildCompiledSpecs(
            phrases = listOf("夥計", "伙計", "火雞"),
        ) { phrase ->
            romanizations[phrase]?.let { WakePhraseCompiler.tokenizeRomanization(it, vocabulary) }
        }

        assertEquals(
            "h uǒ j ì @夥計/h uǒ j ī @火雞",
            compiled.keywordSpec,
        )
        assertEquals(setOf("夥計", "火雞"), compiled.acceptedKeywords)
    }

    @Test
    fun `uses built-in spec when default phrase is included among multiple phrases`() {
        val compiled = WakePhraseCompiler.buildCompiledSpecs(
            phrases = listOf("夥計", "小助手"),
        ) { phrase ->
            if (phrase == "夥計") listOf("h", "uǒ", "j", "ì") else null
        }

        assertEquals(
            "h uǒ j ì @夥計/${KwsModelPack.DEFAULT_KEYWORD_SPEC}",
            compiled.keywordSpec,
        )
        assertEquals(setOf("夥計", "小助手"), compiled.acceptedKeywords)
    }
}
