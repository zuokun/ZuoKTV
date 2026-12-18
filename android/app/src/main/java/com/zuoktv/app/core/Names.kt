package com.zuoktv.app.core

/**
 * Tidies a song's title or artist for the screen. Many YouTube uploads carry extras such as
 * "【動態歌詞 Pinyin Lyrics】", "(Official MV)" or "| 高音質": those go, and so do brackets and decorative
 * symbols, leaving just the name.
 */
object Names {
    private const val NOISE_WORDS = "official|music\\s*video|lyric\\s*video|lyrics?|pinyin|karaoke|ktv|m/?v|audio|video|visualizer|" +
        "4k|hd|hq|hi-?res|eng(?:lish)?\\s*sub|subs?|vietsub|chinese|english"
    private const val NOISE_CJK = "拼音|動態歌詞|动态歌词|歌詞版|歌词版|歌詞|歌词|字幕|中字|中英|伴奏|純音樂|纯音乐|高音質|高音质|無損|无损|" +
        "完整版|抖音|熱門|热门|官方|首播|原唱|뮤직비디오|가사"
    private val noisy = Regex("(?i)(?:\\b(?:$NOISE_WORDS)\\b|$NOISE_CJK)")
    private val bracketed = Regex("[\\[(（【「『《〈<{]([^\\])）】」』》〉>}]*)[\\])）】」』》〉>}]")
    private val standalone = Regex("(?i)(?:\\b(?:official\\s+)?(?:$NOISE_WORDS)\\b|$NOISE_CJK)")
    private val symbols = Regex("[\\[\\]()（）【】「」『』《》〈〉<>{}|｜/\\\\~～★☆♪♫♬♩#＃*•●◆◇■□▶►、,，;；\"“”‘’+]" +
        "|[\\x{1F000}-\\x{1FAFF}\\x{2600}-\\x{27BF}\\x{FE0F}]")
    private val edges = Regex("^[\\s\\-–—:：.。!！]+|[\\s\\-–—:：.。]+$")

    fun clean(raw: String): String {
        var s = bracketed.replace(raw) { m -> if (noisy.containsMatchIn(m.groupValues[1])) " " else " ${m.groupValues[1]} " }
        s = standalone.replace(s, " ")
        s = symbols.replace(s, " ")
        s = s.replace(Regex("\\s+[-–—]\\s+(?=[-–—]|$)"), " ").replace(Regex("\\s+"), " ")
        s = edges.replace(s, "").trim()
        return s.ifEmpty { raw.trim() }
    }
}
