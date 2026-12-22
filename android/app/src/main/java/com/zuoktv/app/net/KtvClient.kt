package com.zuoktv.app.net

import android.content.Context
import android.util.Log
import com.zuoktv.app.core.Line
import com.zuoktv.app.core.RoomState
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.IOException
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.concurrent.TimeUnit

enum class Link { IDLE, CONNECTING, CONNECTED, LOST, TAKEN_OVER }

/** A message the server sends the TV besides state: a cheer, keypad digits, a reservation, or an error. */
data class TvEvent(val type: String, val value: String)

/**
 * The TV's connection to a ZuoKTV server on the PC: it joins the WebSocket as role=tv (the player), gets every
 * state broadcast, and sends back progress, "ended", and its own settings, as static/tv.js does in a browser.
 */
class KtvClient(context: Context, private val scope: CoroutineScope) {
    private val prefs = context.getSharedPreferences("zuoktv", Context.MODE_PRIVATE)
    val http: OkHttpClient = OkHttpClient.Builder().connectTimeout(5, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS)
        .pingInterval(15, TimeUnit.SECONDS).build()
    private val stemRoot = File(context.cacheDir, "stems")

    val state = MutableStateFlow<RoomState?>(null)
    val link = MutableStateFlow(Link.IDLE)
    val events = MutableSharedFlow<TvEvent>(extraBufferCapacity = 32)
    val error = MutableStateFlow("")
    /** The current song's lyrics: the server sends them once per song (and again when a remote picks other lyrics). */
    val lyrics = MutableStateFlow<Pair<String, List<Line>>?>(null)
    val remoteUrl = MutableStateFlow("")

    private var socket: WebSocket? = null
    private var generation = 0
    private var restoring = false

    var server: String?
        get() = prefs.getString("server", null)
        set(v) = prefs.edit().putString("server", v).apply()

    fun base() = "http://${server}"

    fun connect() {
        val host = server ?: return
        generation++
        val mine = generation
        socket?.cancel()
        link.value = Link.CONNECTING
        val request = Request.Builder().url("ws://$host/ws?role=tv").build()
        socket = http.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (mine != generation) return
                link.value = Link.CONNECTED
                error.value = ""
                restoring = true
                send(buildJsonObject { put("action", "audio"); put("value", true) })
                scope.launch(Dispatchers.IO) { loadConfig() }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (mine != generation) return
                val data = try { Json.parseToJsonElement(text).jsonObject } catch (e: Exception) { return }
                when (val type = data["type"]?.jsonPrimitive?.contentOrNull) {
                    "state" -> {
                        val s = RoomState.fromJson(data, System.currentTimeMillis() / 1000.0)
                        s.current?.lyrics?.let { lyrics.value = s.current.key to it }
                        if (s.current == null) lyrics.value = null
                        if (restoring) { restoring = false; restore(s) } else remember(s)
                        state.value = s
                    }
                    "error" -> error.value = data["message"]?.jsonPrimitive?.contentOrNull ?: ""
                    null -> {}
                    else -> {
                        val value = data["value"]?.jsonPrimitive?.contentOrNull ?: data["digits"]?.jsonPrimitive?.contentOrNull
                            ?: data["number"]?.jsonPrimitive?.contentOrNull ?: ""
                        events.tryEmit(TvEvent(type, value))
                    }
                }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = closed(mine, code)
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(1000, null) }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                Log.w("KtvClient", "Connection failed", t)
                closed(mine, -1)
            }
        })
    }

    private fun closed(mine: Int, code: Int) {
        if (mine != generation) return
        // 4001: a browser TV took over playback; don't fight it.
        if (code == 4001) { link.value = Link.TAKEN_OVER; return }
        link.value = Link.LOST
        scope.launch { delay(1500); if (mine == generation) connect() }
    }

    fun disconnect() { generation++; socket?.close(1000, null); socket = null; link.value = Link.IDLE }

    fun send(message: JsonObject) { socket?.send(message.toString()) }
    fun send(action: String, build: JsonObjectBuilder.() -> Unit = {}) = send(buildJsonObject { put("action", action); build() })

    private fun loadConfig() {
        try {
            http.newCall(Request.Builder().url("${base()}/api/config").build()).execute().use { r ->
                remoteUrl.value = Json.parseToJsonElement(r.body!!.string()).jsonObject["remote_url"]?.jsonPrimitive?.contentOrNull ?: ""
            }
        } catch (e: Exception) { Log.w("KtvClient", "No config", e) }
    }

    // Like the web TV's localStorage: this screen's display settings come back each time it connects.
    private val settingKeys = listOf("lyric_scale", "vocal", "guide", "video_mode", "lyric_mode", "chinese")
    private fun valueOf(s: RoomState, key: String): JsonPrimitive = when (key) {
        "lyric_scale" -> JsonPrimitive(s.lyricScale); "vocal" -> JsonPrimitive(s.vocal); "guide" -> JsonPrimitive(s.guide)
        "video_mode" -> JsonPrimitive(s.videoMode); "chinese" -> JsonPrimitive(s.chinese); else -> JsonPrimitive(s.lyricMode)
    }
    private fun remember(s: RoomState) {
        val e = prefs.edit()
        for (k in settingKeys) e.putString("tv.$k", valueOf(s, k).toString())
        e.apply()
    }
    private fun restore(s: RoomState) {
        for (k in settingKeys) {
            val saved = prefs.getString("tv.$k", null) ?: continue
            val value = try { Json.parseToJsonElement(saved) } catch (e: Exception) { continue }
            if (value != valueOf(s, k)) send(buildJsonObject { put("action", k); put("value", value) })
        }
    }

    // ---- media ----

    fun videoUrl(id: String) = "${base()}/media/$id/video.mp4"

    /** Settings › Update PC server: the PC pulls the latest version and restarts into it (or says why not). */
    suspend fun updateServer(): String = withContext(Dispatchers.IO) {
        val slow = http.newBuilder().readTimeout(200, TimeUnit.SECONDS).build()
        val request = okhttp3.Request.Builder().url("${base()}/api/update").post(ByteArray(0).toRequestBody()).build()
        try {
            slow.newCall(request).execute().use { r ->
                val body = r.body?.string().orEmpty()
                val o = runCatching { Json.parseToJsonElement(body).jsonObject }.getOrNull()
                when {
                    r.code == 404 -> "This PC's version has no update button yet. Run zuoktv update on the PC once."
                    o == null -> "Update failed (HTTP ${r.code})"
                    else -> (o["message"] ?: o["detail"])?.jsonPrimitive?.content ?: "Update failed (HTTP ${r.code})"
                }
            }
        } catch (e: Exception) { "Couldn't reach the PC: ${e.message}" }
    }

    /** Copy a song's two stems to local storage (a few MB each over Wi-Fi), so playback can seek freely. */
    suspend fun stems(id: String): Pair<File, File> = withContext(Dispatchers.IO) {
        val folder = File(stemRoot, id).apply { mkdirs() }
        folder.setLastModified(System.currentTimeMillis())
        val files = listOf("vocals", "no_vocals").map { name -> fetchStem(id, name, folder) }
        prune()
        files[0] to files[1]
    }

    private fun fetchStem(id: String, name: String, folder: File): File {
        // Re-download each time a song is queued: the server may have re-prepared or converted it.
        val request = Request.Builder().url("${base()}/media/$id/$name").build()
        http.newCall(request).execute().use { r ->
            if (!r.isSuccessful) throw IOException("The PC has no $name track for this song (HTTP ${r.code})")
            val type = r.header("Content-Type") ?: ""
            val ext = when { "ogg" in type -> "opus"; "flac" in type -> "flac"; "wav" in type -> "wav"; else -> "bin" }
            val file = File(folder, "$name.$ext")
            val tmp = File(folder, "$name.part")
            r.body!!.byteStream().use { input -> tmp.outputStream().use { input.copyTo(it) } }
            folder.listFiles { f -> f.name.startsWith("$name.") && f.name != tmp.name }?.forEach { it.delete() }
            if (!tmp.renameTo(file)) throw IOException("Could not save $name")
            return file
        }
    }

    /** Keep the stems of the last 12 songs. */
    private fun prune() {
        val folders = stemRoot.listFiles()?.filter { it.isDirectory }?.sortedByDescending { it.lastModified() } ?: return
        folders.drop(12).forEach { it.deleteRecursively() }
    }

    suspend fun ambient(): List<String> = withContext(Dispatchers.IO) {
        try {
            http.newCall(Request.Builder().url("${base()}/api/ambient").build()).execute().use { r ->
                Json.parseToJsonElement(r.body!!.string()).jsonArray.map { it.jsonPrimitive.content }
            }
        } catch (e: Exception) { emptyList() }
    }

    companion object {
        /** Find ZuoKTV servers on this network: ask every address of the local /24 on ports 8765-8767. */
        suspend fun discover(): List<String> = coroutineScope {
            val client = OkHttpClient.Builder().connectTimeout(700, TimeUnit.MILLISECONDS).readTimeout(1500, TimeUnit.MILLISECONDS).build()
            val prefixes = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty().filter { it.isUp && !it.isLoopback }
                .flatMap { it.inetAddresses.toList() }.filterIsInstance<Inet4Address>().filter { it.isSiteLocalAddress }
                .map { it.hostAddress!!.substringBeforeLast('.') }.distinct()
            val semaphore = kotlinx.coroutines.sync.Semaphore(48)
            prefixes.flatMap { prefix -> (1..254).flatMap { n -> (8765..8767).map { port -> "$prefix.$n:$port" } } }.map { host ->
                async(Dispatchers.IO) {
                    semaphore.acquire()
                    try {
                        client.newCall(Request.Builder().url("http://$host/api/state").build()).execute().use { r ->
                            if (r.isSuccessful && Json.parseToJsonElement(r.body!!.string()).jsonObject.containsKey("upcoming")) host else null
                        }
                    } catch (e: Exception) { null } finally { semaphore.release() }
                }
            }.awaitAll().filterNotNull()
        }
    }
}
