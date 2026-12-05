package com.va.voiceassistant.kws

import android.content.res.AssetManager
import android.icu.text.Transliterator
import android.os.Build
import com.va.voiceassistant.data.AssistantSettings
import java.text.Normalizer
import java.util.Locale

data class CompiledWakePhrases(
    val keywordSpec: String,
    val acceptedKeywords: Set<String>,
)

object WakePhraseCompiler {
    fun compile(assetManager: AssetManager, value: String): String =
        compileAll(assetManager, value).keywordSpec

    fun compileAll(assetManager: AssetManager, value: String): CompiledWakePhrases {
        val phrases = validateAndSplit(value)
        if (phrases.size == 1 && phrases.first() == AssistantSettings.DEFAULT_WAKE_PHRASE) {
            return CompiledWakePhrases(
                keywordSpec = KwsModelPack.DEFAULT_KEYWORD_SPEC,
                acceptedKeywords = setOf(AssistantSettings.DEFAULT_WAKE_PHRASE),
            )
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            throw WakePhraseException("自訂喚醒詞需要 Android 10 以上版本")
        }

        val tokenVocabulary = assetManager.open(KwsModelPack.TOKENS).bufferedReader(Charsets.UTF_8).useLines { lines ->
            lines.map { it.substringBefore(' ').trim() }
                .filter { it.isNotEmpty() && !it.startsWith('<') }
                .toSet()
        }
        val transliterator = Transliterator.getInstance("Han-Latin")
        return buildCompiledSpecs(phrases) { phrase ->
            val romanized = Normalizer.normalize(
                transliterator.transliterate(phrase).lowercase(Locale.ROOT),
                Normalizer.Form.NFC,
            )
            tokenizeRomanization(romanized, tokenVocabulary)
        }
    }

    internal fun validateAndSplit(value: String): List<String> {
        val phrases = AssistantSettings.parseWakePhrases(value)
        if (phrases.isEmpty()) {
            throw WakePhraseException("喚醒詞請輸入 2–${AssistantSettings.MAX_WAKE_PHRASE_LENGTH} 個中文字")
        }
        if (phrases.size > AssistantSettings.MAX_WAKE_PHRASE_COUNT) {
            throw WakePhraseException("最多可設定 ${AssistantSettings.MAX_WAKE_PHRASE_COUNT} 組喚醒詞")
        }
        for (phrase in phrases) {
            validateCharacters(phrase)
        }
        return phrases
    }

    internal fun buildCompiledSpecs(
        phrases: List<String>,
        tokenize: (String) -> List<String>?,
    ): CompiledWakePhrases {
        val seenPronunciations = LinkedHashSet<String>()
        val specs = ArrayList<String>(phrases.size)
        val accepted = LinkedHashSet<String>(phrases.size)

        for (phrase in phrases) {
            val tokenKey: String
            val spec: String
            if (phrase == AssistantSettings.DEFAULT_WAKE_PHRASE) {
                spec = KwsModelPack.DEFAULT_KEYWORD_SPEC
                tokenKey = spec.substringBefore('@').trim()
            } else {
                val tokens = tokenize(phrase)
                    ?: throw WakePhraseException("無法建立「$phrase」的喚醒發音，請換一個常用中文詞")
                tokenKey = tokens.joinToString(" ")
                spec = "$tokenKey @$phrase"
            }
            // 同音不同字（例如「夥計」與「伙計」）拼音完全相同，只註冊一次避免 KWS 重複路徑。
            if (seenPronunciations.add(tokenKey)) {
                specs += spec
                accepted += phrase
            }
        }

        return CompiledWakePhrases(
            keywordSpec = specs.joinToString("/"),
            acceptedKeywords = accepted,
        )
    }

    internal fun tokenizeRomanization(romanized: String, vocabulary: Set<String>): List<String>? {
        val syllables = PINYIN_SYLLABLE.findAll(romanized).map { it.value }.toList()
        if (syllables.isEmpty()) return null
        val result = ArrayList<String>()
        for (syllable in syllables) {
            val pieces = tokenizeSyllable(syllable, vocabulary) ?: return null
            result += pieces
        }
        return result
    }

    private fun tokenizeSyllable(syllable: String, vocabulary: Set<String>): List<String>? {
        val candidates = vocabulary.filter { token -> token.all { it.isLowerCase() || it in PINYIN_MARKS } }
            .sortedWith(compareByDescending<String> { it.length }.thenBy { it })
        val memo = HashMap<Int, List<String>?>()

        fun solve(index: Int): List<String>? {
            if (index == syllable.length) return emptyList()
            if (memo.containsKey(index)) return memo[index]
            for (token in candidates) {
                if (syllable.startsWith(token, index)) {
                    val suffix = solve(index + token.length)
                    if (suffix != null) return (listOf(token) + suffix).also { memo[index] = it }
                }
            }
            memo[index] = null
            return null
        }

        return solve(0)
    }

    private fun validateCharacters(phrase: String) {
        val count = phrase.codePointCount(0, phrase.length)
        if (count !in 2..AssistantSettings.MAX_WAKE_PHRASE_LENGTH) {
            throw WakePhraseException("每個喚醒詞請輸入 2–${AssistantSettings.MAX_WAKE_PHRASE_LENGTH} 個中文字")
        }
        if (phrase.codePoints().anyMatch { codePoint ->
                Character.UnicodeScript.of(codePoint) != Character.UnicodeScript.HAN
            }
        ) {
            throw WakePhraseException("目前喚醒模型只支援中文喚醒詞（可用頓號或逗號分隔多個）")
        }
    }

    private val PINYIN_SYLLABLE = Regex("[a-züāáǎàēéěèīíǐìōóǒòūúǔùǖǘǚǜńňǹḿ]+")
    private val PINYIN_MARKS = setOf('ü', 'ā', 'á', 'ǎ', 'à', 'ē', 'é', 'ě', 'è', 'ī', 'í', 'ǐ', 'ì', 'ō', 'ó', 'ǒ', 'ò', 'ū', 'ú', 'ǔ', 'ù', 'ǖ', 'ǘ', 'ǚ', 'ǜ', 'ń', 'ň', 'ǹ', 'ḿ')
}

class WakePhraseException(message: String) : IllegalArgumentException(message)
