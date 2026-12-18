package com.zuoktv.app

import com.zuoktv.app.core.RoomState
import com.zuoktv.app.ui.Sheet
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.*
import org.junit.Test

/** A state message produced by the Python server's own State class (see the fixture's generator in the commit). */
class ProtocolTest {
    private val message = Json.parseToJsonElement(javaClass.getResource("/state.json")!!.readText()).jsonObject
    private val state = RoomState.fromJson(message, 0.0)

    @Test fun parsesState() {
        val c = state.current!!
        assertEquals("dQw4w9WgXcQ", c.id)
        assertEquals(1.4, c.gain, 1e-9)
        assertEquals(10001, c.number)
        assertEquals(190.0, c.musicEnd!!, 1e-9)
        assertTrue(c.video)
        assertEquals(1, state.upcoming.size)
        assertEquals("queued", state.upcoming[0].status)
        assertEquals(listOf("off", "latin"), state.guides)
        val first = c.lyrics!![0].units!!
        assertEquals("晴", first[0].text)
        assertEquals("qíng", first[0].latin)
        assertEquals("", first[0].hangul)
    }

    @Test fun twoLinesFollowTheSong() {
        val sheet = Sheet(state.current!!.lyrics!!)
        assertEquals(5, sheet.lines.size) // the empty break line is dropped
        assertEquals(listOf(0, 1), sheet.twoLines(sheet.index(0.0), 0.0))
        assertEquals(0, sheet.index(6.0))
        assertEquals(listOf(0, 1), sheet.twoLines(0, 6.0))
        // While line 1 is sung, the next line (after a 7 s break) isn't shown with it.
        assertEquals(1, sheet.index(10.0))
        assertTrue(sheet.breakAfter(1))
        assertEquals(listOf(0, 1), sheet.twoLines(1, 10.0))
        // Over the break the screen clears, then the next two lines come up together for the count-in.
        assertEquals(emptyList<Int>(), sheet.twoLines(1, 14.5))
        assertEquals(listOf(2, 3), sheet.twoLines(1, 17.0))
        // Top/bottom slots restart after a break.
        assertEquals(0, sheet.slots[2]); assertEquals(1, sheet.slots[3])
    }
}
