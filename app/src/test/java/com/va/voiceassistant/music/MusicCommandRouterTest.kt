package com.va.voiceassistant.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MusicCommandRouterTest {
    @Test fun `routes selected music app name`() {
        assertEquals(MusicCommand.Open, MusicCommandRouter.parse("打開 Spotify", "Spotify"))
    }

    @Test fun `routes direct MusicCabin controls`() {
        assertEquals(MusicCommand.Open, MusicCommandRouter.parse("請打開 MusicCabin"))
        assertEquals(MusicCommand.Play, MusicCommandRouter.parse("播放音樂"))
        assertEquals(MusicCommand.Pause, MusicCommandRouter.parse("暫停音樂"))
        assertEquals(MusicCommand.Next, MusicCommandRouter.parse("下一首"))
        assertEquals(MusicCommand.Previous, MusicCommandRouter.parse("上一首歌"))
    }

    @Test fun `extracts a song request without sending it to the LLM`() {
        assertEquals(
            MusicCommand.SearchAndPlay("晴天 周杰倫"),
            MusicCommandRouter.parse("請在 MusicCabin 播放周杰倫的晴天"),
        )
    }

    @Test fun `understands common spoken requests for a song`() {
        val requests = listOf(
            "幫我放晴天",
            "請幫我放晴天",
            "麻煩你放一下晴天",
            "給我播晴天",
            "我要聽晴天",
            "想聽晴天",
            "我想聽晴天",
            "我想聽一下晴天",
            "放一首晴天",
            "來首晴天",
            "聽晴天",
            "幫我撥放晴天",
            "請在 MusicCabin 幫我放晴天這首歌",
        )
        requests.forEach { request ->
            assertEquals(request, MusicCommand.SearchAndPlay("晴天"), MusicCommandRouter.parse(request))
        }
        assertEquals(
            MusicCommand.SearchAndPlay("晴天 周杰倫"),
            MusicCommandRouter.parse("請幫我播放一下周杰倫的晴天"),
        )
        assertEquals(
            MusicCommand.SearchAndPlay("如果有一天 梁靜茹"),
            MusicCommandRouter.parse("我要聽梁靜茹的如果有一天"),
        )
        assertEquals(
            MusicCommand.SearchAndPlay("挪威的森林 伍佰"),
            MusicCommandRouter.parse("我要聽伍佰的挪威的森林"),
        )
        // 歌名本身包含「的」且前面不是歌手名時，必須保留原文不對調。
        assertEquals(
            MusicCommand.SearchAndPlay("我的未來不是夢"),
            MusicCommandRouter.parse("我要聽我的未來不是夢"),
        )
        assertEquals(
            MusicCommand.SearchAndPlay("我們的愛"),
            MusicCommandRouter.parse("我要聽我們的愛"),
        )
        assertEquals(
            MusicCommand.SearchAndPlay("挪威的森林"),
            MusicCommandRouter.parse("我要聽挪威的森林"),
        )
    }

    @Test fun `understands spoken media controls`() {
        assertEquals(MusicCommand.Play, MusicCommandRouter.parse("幫我放一首歌"))
        assertEquals(MusicCommand.Play, MusicCommandRouter.parse("我想聽音樂"))
        assertEquals(MusicCommand.Pause, MusicCommandRouter.parse("麻煩你停一下"))
        assertEquals(MusicCommand.Pause, MusicCommandRouter.parse("把音樂關掉"))
        assertEquals(MusicCommand.Pause, MusicCommandRouter.parse("關閉音樂"))
        assertEquals(MusicCommand.Next, MusicCommandRouter.parse("幫我換下一首"))
        assertEquals(MusicCommand.Previous, MusicCommandRouter.parse("請回上一首"))
    }

    @Test fun `routes generic resume and video skip phrases separately from music app play`() {
        listOf(
            "播放", "撥放", "繼續播放", "繼續撥放", "恢復播放", "恢復撥放", "繼續播", "請幫我繼續撥放",
        ).forEach { phrase ->
            assertEquals(phrase, MusicCommand.ResumeMedia, MusicCommandRouter.parse(phrase))
        }
        // 明確點名音樂 App 或說聽歌／放歌／播放音樂時維持走設定的音樂 App（Play）。
        listOf(
            "播放音樂", "放歌", "聽歌", "MusicCabin 繼續播放", "在 MusicCabin 播放",
        ).forEach { phrase ->
            assertEquals(phrase, MusicCommand.Play, MusicCommandRouter.parse(phrase))
        }
        assertEquals(MusicCommand.Pause, MusicCommandRouter.parse("暫停撥放"))
        listOf(
            "下一個", "下一个", "下一個影片", "下一部", "換下一個", "切到下一個", "跳下一個", "下一集",
        ).forEach { phrase ->
            assertEquals(phrase, MusicCommand.Next, MusicCommandRouter.parse(phrase))
        }
        listOf(
            "上一個", "上一个", "上一個影片", "上一部", "回上一個", "切到上一個", "換上一個", "上一集",
        ).forEach { phrase ->
            assertEquals(phrase, MusicCommand.Previous, MusicCommandRouter.parse(phrase))
        }
        // 一般對話不可誤觸切換或續播。
        assertNull(MusicCommandRouter.parse("下一個問題是什麼"))
        assertNull(MusicCommandRouter.parse("不要下一個"))
        assertNull(MusicCommandRouter.parse("可以繼續播放嗎"))
    }

    @Test fun `routes MusicCabin favorite requests without treating them as song searches`() {
        assertEquals(MusicCommand.SaveCurrent, MusicCommandRouter.parse("收藏"))
        assertEquals(MusicCommand.SaveCurrent, MusicCommandRouter.parse("請收藏這首歌"))
        assertEquals(MusicCommand.PlayFavorites, MusicCommandRouter.parse("播放音樂收藏"))
        assertEquals(MusicCommand.PlayFavorites, MusicCommandRouter.parse("請撥放音樂收藏"))
        assertEquals(MusicCommand.PlayFavorites, MusicCommandRouter.parse("播放喜歡的歌"))
        assertEquals(MusicCommand.PlayFavorites, MusicCommandRouter.parse("撥放喜愛歌曲"))
        assertEquals(MusicCommand.RemoveCurrent, MusicCommandRouter.parse("取消收藏"))
        assertEquals(MusicCommand.RemoveCurrent, MusicCommandRouter.parse("請取消這首歌的收藏"))
    }

    @Test fun `rejects questions and negated requests`() {
        assertNull(MusicCommandRouter.parse("不要播放音樂"))
        assertNull(MusicCommandRouter.parse("為什麼要播放音樂"))
        assertNull(MusicCommandRouter.parse("可以播放音樂嗎？"))
        assertNull(MusicCommandRouter.parse("MusicCabin 是什麼？"))
    }

    @Test fun `routes current song questions to local metadata lookup`() {
        val questions = listOf(
            "這是什麼歌？", "這首什麼歌？", "這首甚麼歌？",
            "這首歌叫什麼名字？", "這首歌的歌手是誰？",
            "請問現在播放的是什麼歌？", "这首歌叫什么名字", "這首歌叫什麼名字呢",
            "MusicCabin 這首歌的歌名是什麼呀", "誰唱這首歌？",
        )
        questions.forEach { question ->
            assertEquals(question, MusicCommand.NowPlaying, MusicCommandRouter.parse(question))
        }
        assertNull(MusicCommandRouter.parse("這首歌為什麼好聽？"))
    }

    @Test fun `routes artist only requests to play artist`() {
        assertEquals(MusicCommand.PlayArtist("周杰倫"), MusicCommandRouter.parse("想聽周杰倫的歌"))
        assertEquals(MusicCommand.PlayArtist("周杰倫"), MusicCommandRouter.parse("放周杰倫的歌"))
        assertEquals(MusicCommand.PlayArtist("周杰倫"), MusicCommandRouter.parse("請播放周杰倫的歌曲"))
        assertEquals(
            MusicCommand.SearchAndPlay("晴天 周杰倫"),
            MusicCommandRouter.parse("播放周杰倫的晴天"),
        )
        assertEquals(MusicCommand.PlayFavorites, MusicCommandRouter.parse("播放喜歡的歌"))
    }

    @Test fun `routes repeat all state and plain off requests`() {
        assertEquals(MusicCommand.RepeatAll, MusicCommandRouter.parse("全部循環"))
        assertEquals(MusicCommand.RepeatAll, MusicCommandRouter.parse("開啟全部循環"))
        assertEquals(MusicCommand.RepeatState, MusicCommandRouter.parse("循環模式是什麼"))
        assertEquals(MusicCommand.RepeatState, MusicCommandRouter.parse("現在是什麼循環模式"))
        assertEquals(MusicCommand.RepeatOff, MusicCommandRouter.parse("關閉循環"))
    }

    @Test fun `routes single song repeat commands without treating them as song searches`() {
        val enable = listOf(
            "單曲循環", "請幫我開啟單曲循環", "重複播放這首歌",
            "MusicCabin 把這首歌設成單曲循環", "单曲循环",
        )
        enable.forEach { request ->
            assertEquals(request, MusicCommand.RepeatOne, MusicCommandRouter.parse(request))
        }
        val disable = listOf(
            "取消單曲循環", "請不要單曲循環", "關掉單曲循環",
            "不要重複播放這首歌", "取消单曲循环",
        )
        disable.forEach { request ->
            assertEquals(request, MusicCommand.RepeatOff, MusicCommandRouter.parse(request))
        }
        assertNull(MusicCommandRouter.parse("可以單曲循環嗎？"))
    }
}
