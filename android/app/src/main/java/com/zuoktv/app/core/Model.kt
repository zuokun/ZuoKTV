package com.zuoktv.app.core

import kotlinx.serialization.json.*

/** One timed character or word: [text, from, to, latin, hangul, jyutping, kana, kana group, taigi], as the Python server stores it. */
class LUnit(var text: String, var from: Double, var to: Double) {
    var latin = ""
    var hangul = ""
    var jyutping = ""
    var kana = ""
    var taigi = ""
    var group: Int? = null

    fun copy() = LUnit(text, from, to).also { it.latin = latin; it.hangul = hangul; it.jyutping = jyutping; it.kana = kana; it.group = group; it.taigi = taigi }

    /** The guide text for a slot name used by the remote ("latin", "hangul", "jyutping", "taigi", "kana"). */
    fun guide(mode: String) = when (mode) { "latin" -> latin; "hangul" -> hangul; "jyutping" -> jyutping; "taigi" -> taigi; "kana" -> kana; else -> "" }

    fun toJson() = buildJsonArray {
        add(text); add(r2(from)); add(r2(to)); add(latin); add(hangul); add(jyutping); add(kana)
        if (group == null) add(JsonNull) else add(group)
        add(taigi)
    }

    companion object {
        fun fromJson(a: JsonArray): LUnit {
            val u = LUnit(a[0].jsonPrimitive.content, a[1].jsonPrimitive.double, a[2].jsonPrimitive.double)
            fun s(i: Int) = a.getOrNull(i)?.let { if (it is JsonNull) "" else it.jsonPrimitive.content } ?: ""
            u.latin = s(3); u.hangul = s(4); u.jyutping = s(5); u.kana = s(6); u.taigi = s(8)
            u.group = a.getOrNull(7)?.let { if (it is JsonNull) null else it.jsonPrimitive.intOrNull }
            return u
        }
    }
}

class Line(var t: Double, var text: String) {
    var voice: String? = null
    var units: MutableList<LUnit>? = null
    var exact = false
    var start: Double? = null
    var over: Int? = null
    var lang: String? = null

    fun copy() = Line(t, text).also { l ->
        l.voice = voice; l.units = units?.map { it.copy() }?.toMutableList(); l.exact = exact; l.start = start; l.over = over; l.lang = lang
    }

    fun toJson() = buildJsonObject {
        put("t", r2(t)); put("text", text)
        voice?.let { put("voice", it) }
        units?.let { u -> put("units", JsonArray(u.map { it.toJson() })) }
        if (exact) put("exact", true)
        start?.let { put("start", r2(it)) }
        over?.let { put("over", it) }
        lang?.let { put("lang", it) }
    }

    companion object {
        fun fromJson(o: JsonObject): Line {
            val l = Line(o["t"]!!.jsonPrimitive.double, o["text"]?.jsonPrimitive?.content ?: "")
            l.voice = o["voice"]?.jsonPrimitive?.contentOrNull
            l.units = (o["units"] as? JsonArray)?.map { LUnit.fromJson(it.jsonArray) }?.toMutableList()
            l.exact = o["exact"]?.jsonPrimitive?.booleanOrNull ?: false
            l.start = o["start"]?.jsonPrimitive?.doubleOrNull
            l.over = o["over"]?.jsonPrimitive?.intOrNull
            l.lang = o["lang"]?.jsonPrimitive?.contentOrNull
            return l
        }
    }
}

fun r2(v: Double) = Math.round(v * 100) / 100.0

private fun JsonObject.s(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull
private fun JsonObject.d(k: String) = (this[k] as? JsonPrimitive)?.doubleOrNull
private fun JsonObject.i(k: String) = (this[k] as? JsonPrimitive)?.intOrNull
private fun JsonObject.b(k: String) = (this[k] as? JsonPrimitive)?.booleanOrNull

/** A queue entry, as the ZuoKTV server sends it. [lyrics] is null when the message left them out. */
data class Item(
    val key: String, val id: String, val artist: String, val title: String, val status: String, val duration: Double,
    val error: String?, val step: String?, val progress: Double?, val video: Boolean, val musicEnd: Double?, val gain: Double,
    val number: Int?, val lyricsRev: Int, val lyrics: List<Line>?,
    /** A live performance or event the server found in the YouTube title: "Live", "2023 跨年演唱會". */
    val event: String? = null,
) {
    companion object {
        fun fromJson(o: JsonObject) = Item(
            o.s("key") ?: "", o.s("id") ?: "", Names.clean(o.s("artist") ?: ""), Names.clean(o.s("title") ?: ""), o.s("status") ?: "queued", o.d("duration") ?: 0.0,
            o.s("error"), o.s("step"), o.d("progress"), o.b("video") ?: false, o.d("music_end"), o.d("gain") ?: 1.0, o.i("number"),
            o.i("lyrics_rev") ?: 0, (o["lyrics"] as? JsonArray)?.map { Line.fromJson(it.jsonObject) },
            o.s("event")?.trim()?.takeIf { it.isNotEmpty() },
        )
    }
}

/** One state broadcast from the server (see State.snapshot in ktvibes/queue.py). */
data class RoomState(
    val current: Item?, val upcoming: List<Item>, val playing: Boolean, val offset: Double, val vocal: Double, val music: Double,
    val guide: String, val guides: List<String>, val lyricScale: Double, val videoMode: String, val lyricMode: String, val theme: String,
    val roomEnds: Double?, val timeUp: Boolean, val speed: Double, val key: Int, val seekId: Int, val position: Double,
    val transitionUntil: Double, val serverTime: Double, val revision: Int, val receivedAt: Double,
    val chinese: String = "original",  // original | simplified | traditional; the server already converts what it sends
) {
    companion object {
        fun fromJson(o: JsonObject, now: Double) = RoomState(
            (o["current"] as? JsonObject)?.let(Item::fromJson), (o["upcoming"] as? JsonArray).orEmpty().map { Item.fromJson(it.jsonObject) },
            o.b("playing") ?: true, o.d("offset") ?: 0.0, o.d("vocal") ?: 0.1, o.d("music") ?: 1.0, o.s("guide") ?: "latin",
            (o["guides"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }, o.d("lyric_scale") ?: 1.5,
            o.s("video_mode") ?: "show", o.s("lyric_mode") ?: "two", o.s("theme") ?: "default", o.d("room_ends"), o.b("time_up") ?: false,
            o.d("speed") ?: 1.0, o.i("key") ?: 0, o.i("seek_id") ?: 0, o.d("position") ?: 0.0, o.d("transition_until") ?: 0.0,
            o.d("server_time") ?: now, o.i("revision") ?: 0, now, o.s("chinese") ?: "original",
        )
    }
}
