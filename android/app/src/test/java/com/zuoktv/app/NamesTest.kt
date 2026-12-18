package com.zuoktv.app

import com.zuoktv.app.core.Names
import org.junit.Assert.assertEquals
import org.junit.Test

class NamesTest {
    @Test fun dropsUploadExtras() {
        assertEquals("EN", Names.clean("EN【拼音 Pinyin Lyrics】"))
        assertEquals("EN", Names.clean("EN 拼音"))
        assertEquals("嚣张 Xiao Zhang", Names.clean("嚣张 Xiao Zhang"))
        assertEquals("晴天 Sunny Day", Names.clean("《晴天 Sunny Day》 動態歌詞"))
        assertEquals("Numb", Names.clean("Numb (Official Music Video) [4K]"))
        assertEquals("人生起起落落落落落我好嗎", Names.clean("人生起起落落落落落我好嗎「動態歌詞Lyrics」♪"))
        assertEquals("Shape of You", Names.clean("Shape of You | 高音質 🎵"))
        assertEquals("Love Story Taylor's Version", Names.clean("Love Story (Taylor's Version)"))
        assertEquals("拼音", Names.clean("拼音"))
    }
}
