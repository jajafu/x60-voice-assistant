package com.va.voiceassistant.music

sealed interface MusicCommand {
    data object Open : MusicCommand
    /** 明確指向設定中音樂 App 的播放（例如「播放音樂」「放歌」「在 MusicCabin 播放」）。 */
    data object Play : MusicCommand
    /** 通用恢復播放（「播放／撥放／繼續播放／繼續撥放」），優先恢復最近活躍的媒體 App（如前景 YouTube）。 */
    data object ResumeMedia : MusicCommand
    data object Pause : MusicCommand
    data object Next : MusicCommand
    data object Previous : MusicCommand
    data object NowPlaying : MusicCommand
    data object RepeatOne : MusicCommand
    data object RepeatOff : MusicCommand
    data object RepeatAll : MusicCommand
    data object RepeatState : MusicCommand
    data object SaveCurrent : MusicCommand
    data object RemoveCurrent : MusicCommand
    data object PlayFavorites : MusicCommand
    data class SearchAndPlay(val query: String) : MusicCommand
    data class PlayArtist(val artist: String) : MusicCommand
    /** 音樂 App 自己的音量大聲一點。 */
    data object VolumeUp : MusicCommand
    /** 音樂 App 自己的音量小聲一點。 */
    data object VolumeDown : MusicCommand
    /** 把音樂 App 自己的音量設成 [percent]（0–100）。 */
    data class VolumeSet(val percent: Int) : MusicCommand
    /** 查詢音樂 App 目前的音量，不改變。 */
    data object VolumeGet : MusicCommand
}

/** Only explicit, low-risk requests for the selected music app are handled locally. */
object MusicCommandRouter {
    private val politePrefix = Regex("^(?:(?:(?:請問|请问|請|请|麻煩|麻烦)(?:你)?|幫我|帮我|給我|给我|替我)\\s*)+")
    private val punctuation = Regex("[，。！!？?、,]")
    private val nowPlayingQuestions = setOf(
        "這是什麼歌", "這首是什麼歌", "這首什麼歌", "這首歌是什麼歌", "這首歌是什麼",
        "這首歌叫什麼", "這首歌叫什麼名字", "這首歌的名字是什麼",
        "這首歌的歌名是什麼", "這歌叫什麼名字",
        "現在播的是什麼歌", "現在播放的是什麼歌", "現在在放什麼歌",
        "現在播什麼歌", "目前播的是什麼歌", "目前播放的是什麼歌",
        "目前在播什麼歌", "現在這首歌叫什麼", "現在這首歌叫什麼名字",
        "這首歌是誰唱的", "這首歌誰唱的", "這首歌的歌手是誰",
        "這首歌歌手是誰", "這歌誰唱的", "這是誰唱的", "誰唱這首歌",
    )
    private val repeatOneRequests = setOf(
        "單曲循環", "單曲循環播放", "播放單曲循環", "開啟單曲循環", "設定單曲循環",
        "設為單曲循環", "把這首歌設為單曲循環", "把這首歌設成單曲循環",
        "這首歌單曲循環", "單曲重播", "循環這首歌", "重複這首歌",
        "重複播放這首歌", "這首歌一直重播",
    )
    private val repeatOffRequests = setOf(
        "取消單曲循環", "關閉單曲循環", "關掉單曲循環", "停止單曲循環",
        "停止單曲循環播放", "不要單曲循環", "不要再單曲循環",
        "取消這首歌的循環", "取消循環播放這首歌",
        "不要重複播放這首歌", "恢復正常播放",
        "關閉循環", "关闭循环", "取消循環", "取消循环", "不要循環", "不要循环",
    )
    private val repeatAllRequests = setOf(
        "全部循環", "全部循环", "開啟全部循環", "开启全部循环",
        "設成全部循環", "设成全部循环", "設為全部循環", "设为全部循环",
        "循環播放全部", "循环播放全部", "全部重播", "全部重複播放",
    )
    private val repeatStateRequests = setOf(
        "循環模式是什麼", "循环模式是什么", "現在是什麼循環模式", "现在是什么循环模式",
        "目前循環模式", "目前循环模式", "查詢循環模式", "查询循环模式",
        "循環狀態", "循环状态",
    )
    private val songPrefixes = listOf(
        "我想要聽", "我想要听", "我想聽", "我想听", "我要聽", "我要听",
        "我想放", "我要放", "想聽", "想听", "想放",
        "放一首", "放首", "來一首", "来一首", "來首", "来首",
        "播放", "撥放", "拨放", "播", "放", "聽", "听",
    )
    /** 常見以「詞＋的＋歌名」開頭的歌名首詞（非歌手名），遇到時保留「的」且不對調。 */
    private val nonArtistTitlePrefixes = setOf(
        "我們", "我们", "你們", "你们", "妳們", "他們", "他们", "她們", "她们", "它們", "它们",
        "大家", "自己", "別人", "别人",
        "親愛", "亲爱", "心愛", "心爱", "最愛", "最爱", "可愛", "可爱",
        "最初", "最後", "最后", "最美", "最長", "最长", "最好", "最大", "最小",
        "黑色", "白色", "藍色", "蓝色", "紅色", "红色", "金色", "銀色", "银色", "粉紅", "粉红",
        "愛情", "爱情", "寂寞", "孤單", "孤单", "溫柔", "温柔", "幸福", "快樂", "快乐",
        "美麗", "美丽", "永遠", "永远", "曾經", "曾经", "遺失", "遗失", "遙遠", "遥远",
        "挪威", "台北", "臺北", "北京", "東京", "东京", "巴黎",
        "世界", "時間", "时间", "生命", "回憶", "回忆", "記憶", "记忆", "青春",
        "夏天", "冬天", "秋天", "春天",
        "輕輕", "轻轻", "靜靜", "静静", "慢慢", "悄悄", "偷偷", "默默", "傻傻", "遠遠", "远远", "深深", "甜甜",
    )

    fun parse(transcript: String, selectedAppName: String = "MusicCabin"): MusicCommand? {
        val phrase = transcript.trim().replace(punctuation, "").replace(politePrefix, "").trim()
        if (phrase.isBlank()) return null

        val selectedNamePattern = selectedAppName.trim().takeIf { it.isNotBlank() }?.let(Regex::escape)
        val aliases = listOfNotNull("music\\s*cabin", "音樂小屋", "音乐小屋", "音樂App", "音乐App", "音樂程式", "音乐程序", "播放器", selectedNamePattern)
            .distinct().joinToString("|")
        val appName = Regex("(?:$aliases)", RegexOption.IGNORE_CASE)
        val mentionedMusicApp = appName.containsMatchIn(phrase)
        val normalized = phrase.replace(appName, "MusicApp").trim()
        if (normalized.matches(Regex("^(打開|打开|開啟|开启|啟動|启动)\\s*MusicApp$", RegexOption.IGNORE_CASE))) {
            return MusicCommand.Open
        }
        val withoutApp = normalized.replace(Regex("(?i)(?:在\\s*)?MusicApp(?:裡|里|上)?\\s*"), "")
            .replace(politePrefix, "").trim()
        val question = withoutApp.replace(Regex("\\s+"), "")
            .replace('这', '這').replace('么', '麼').replace('现', '現').replace('谁', '誰')
            .replace("甚麼", "什麼")
            .removeSuffix("呢").removeSuffix("啊").removeSuffix("呀")
        if (question in nowPlayingQuestions) return MusicCommand.NowPlaying
        val repeatRequest = withoutApp.replace(Regex("\\s+"), "")
            .replace('这', '這').replace('单', '單').replace('环', '環')
            .replace('开', '開').replace('启', '啟').replace('设', '設')
            .replace('关', '關').replace('复', '復').replace('么', '麼')
            .replace('询', '詢').replace('态', '態')
        if (repeatRequest in repeatOneRequests) return MusicCommand.RepeatOne
        if (repeatRequest in repeatOffRequests) return MusicCommand.RepeatOff
        if (repeatRequest in repeatAllRequests) return MusicCommand.RepeatAll
        if (repeatRequest in repeatStateRequests) return MusicCommand.RepeatState
        if (withoutApp.contains("不要") || withoutApp.contains("別") ||
            withoutApp.contains("别")
        ) return null
        if (withoutApp.endsWith("嗎") || withoutApp.endsWith("吗")) return null
        return when (withoutApp) {
            "取消收藏", "取消收藏這首歌", "取消收藏这首歌", "取消這首歌的收藏", "取消这首歌的收藏",
            "移除收藏", "把這首歌取消收藏", "把这首歌取消收藏" -> MusicCommand.RemoveCurrent
            "收藏", "收藏這首歌", "收藏这首歌", "收藏目前這首歌", "收藏目前这首歌",
            "把這首歌收藏", "把这首歌收藏", "將這首歌加入收藏", "将这首歌加入收藏" -> MusicCommand.SaveCurrent
            "播放音樂收藏", "撥放音樂收藏", "播放音乐收藏", "播放收藏", "撥放收藏",
            "播放收藏歌曲", "播放收藏的歌", "播放喜愛", "播放喜爱", "播放喜愛歌曲", "撥放喜愛歌曲",
            "播放喜歡的歌", "播放喜欢的歌" -> MusicCommand.PlayFavorites
            "播放", "撥放", "拨放",
            "繼續播放", "继续播放", "繼續撥放", "继续拨放",
            "恢復播放", "恢复播放", "恢復撥放", "恢复拨放",
            "繼續播", "继续播", "繼續放", "继续放" ->
                if (mentionedMusicApp) MusicCommand.Play else MusicCommand.ResumeMedia
            "播放音樂", "播放音乐", "撥放音樂", "拨放音乐",
            "播音樂", "播音乐", "放音樂", "放音乐", "放歌", "聽歌", "听歌",
            "聽音樂", "听音乐", "想聽音樂", "想听音乐", "我想聽音樂", "我想听音乐",
            "我要聽音樂", "我要听音乐", "放一首歌", "放首歌", "來首歌", "来首歌" -> MusicCommand.Play
            "暫停", "暂停", "暫停音樂", "暂停音乐", "暫停播放", "暂停播放",
            "暫停撥放", "暂停拨放",
            "停止音樂", "停止音乐", "停止播放", "停止撥放", "停止拨放",
            "關掉音樂", "关掉音乐", "關閉音樂", "关闭音乐", "把音樂關掉", "把音乐关掉",
            "先暫停", "先暂停", "停一下" -> MusicCommand.Pause
            "下一首", "下一首歌", "切下一首", "切到下一首", "換下一首", "换下一首",
            "跳下一首",
            "下一個", "下一个", "下一個影片", "下一个影片", "下一個視頻", "下一个视频",
            "下一部", "下一部影片", "下一集",
            "切下一個", "切下一个", "切到下一個", "切到下一个",
            "換下一個", "换下一个", "跳下一個", "跳下一个", "跳到下一個", "跳到下一个",
            "換下一部", "换下一部", "切下一部", "切下一部" -> MusicCommand.Next
            "上一首", "上一首歌", "切上一首", "切到上一首", "回上一首",
            "換上一首", "换上一首",
            "上一個", "上一个", "上一個影片", "上一个影片", "上一個視頻", "上一个视频",
            "上一部", "上一部影片", "上一集",
            "切上一個", "切上一个", "切到上一個", "切到上一个",
            "回上一個", "回上一个", "換上一個", "换上一个",
            "換上一部", "换上一部", "回上一部", "回上一部" -> MusicCommand.Previous
            else -> searchCommand(withoutApp)
        }
    }

    private fun searchCommand(phrase: String): MusicCommand? {
        val prefix = songPrefixes.firstOrNull(phrase::startsWith) ?: return null
        val query = phrase.removePrefix(prefix).trim()
            .removePrefix("一下").removePrefix("一首").trim()
            .removeSuffix("這首歌").removeSuffix("这首歌").trim()
        artistOnly(query)?.let { return MusicCommand.PlayArtist(it) }
        if (query.length !in 2..100 || query.contains("怎麼") || query.contains("怎么") ||
            query.contains("為什麼") || query.contains("为什么")
        ) return null
        return MusicCommand.SearchAndPlay(formatSearchQuery(query))
    }

    /**
     * 將「歌手的歌名」轉為「歌名 歌手」（對齊 MusicCabin `play_query` 範例 `"夜曲 周杰倫"`），
     * 降低歌手名排在前面時被 YouTube Music 導向該歌手其他熱門曲的機率。
     * 若「的」前面只有 1 字（如「我的未來不是夢」）或屬常見歌名開頭詞（如「我們的愛」「挪威的森林」），
     * 則視為歌名本身的一部分，保留原文不對調。
     */
    private fun formatSearchQuery(rawQuery: String): String {
        val separatorIndex = rawQuery.indexOf('的')
        if (separatorIndex < 0) return rawQuery.trim()
        val before = rawQuery.substring(0, separatorIndex).trim()
        val after = rawQuery.substring(separatorIndex + 1).trim()
        if (after.isEmpty()) return before.ifEmpty { rawQuery.trim() }
        val looksLikeArtist = before.length in 2..20 && before !in nonArtistTitlePrefixes
        return if (looksLikeArtist) "$after $before" else rawQuery.trim()
    }

    /**
     * 「想聽周杰倫的歌」這類只講歌手的要求：結尾是「的歌／的歌曲」且前面是短名字，
     * 就照歌手播，不當成歌名找。結尾是歌名（例如「周杰倫的晴天」）的不受影響。
     */
    private fun artistOnly(query: String): String? {
        val artist = when {
            query.endsWith("的歌曲") -> query.dropLast(3)
            query.endsWith("的歌") -> query.dropLast(2)
            else -> return null
        }.trim()
        if (artist.length !in 2..30 || artist.contains("收藏") || artist.contains("喜愛") ||
            artist.contains("喜歡") || artist.contains("音乐") || artist.contains("音樂") ||
            artist.contains("歌曲")
        ) return null
        return artist
    }
}
