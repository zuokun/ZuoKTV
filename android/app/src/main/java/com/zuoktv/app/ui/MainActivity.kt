package com.zuoktv.app.ui

import android.os.Bundle
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import com.zuoktv.app.BuildConfig
import com.zuoktv.app.net.KtvClient
import com.zuoktv.app.net.Link
import com.zuoktv.app.net.Updater
import com.zuoktv.app.player.Stage
import kotlinx.coroutines.launch
import kotlinx.serialization.json.put

/**
 * The TV app: a native screen for a ZuoKTV server running on a PC. The PC downloads songs, removes vocals and
 * times the lyrics; this app plays the stems and video and draws the lyrics, and phones use the PC's remote page.
 *
 * Remote keys: OK / Play-Pause pauses, ▶ steps the vocals 100% → 50% → 0%, ◀ cycles the pronunciation guides then lyrics off, ▲/▼ change
 * the volume, Next/Fast-forward skips, and Back, Menu or holding OK opens settings at the side of the screen.
 */
class MainActivity : ComponentActivity() {
    private lateinit var client: KtvClient
    private lateinit var stage: Stage
    private lateinit var updater: Updater
    private val screen = mutableStateOf("stage")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        client = KtvClient(applicationContext, lifecycleScope)
        stage = Stage(this, client, lifecycleScope)
        updater = Updater(applicationContext, lifecycleScope)
        lifecycleScope.launch { client.state.collect { s -> if (s != null) stage.onState(s) } }
        if (client.server == null) screen.value = "setup" else client.connect()
        setContent {
            when (screen.value) {
                "setup" -> SetupScreen(client.server, onPick = { host ->
                    client.server = host
                    client.connect()
                    screen.value = "stage"
                }, onCancel = if (client.server != null) ({ screen.value = "stage" }) else null)
                else -> Box(Modifier.fillMaxSize()) {
                    StageScreen(client, stage, settingsOpen = screen.value == "menu")
                    if (screen.value == "menu") Menu(Modifier.align(Alignment.CenterEnd))
                }
            }
        }
    }

    /** Settings, as a compact panel on the right: the song keeps playing beside it, so people can keep singing. */
    @Composable
    private fun Menu(modifier: Modifier) {
        val focus = remember { FocusRequester() }
        LaunchedEffect(Unit) { focus.requestFocus() }
        val state by client.state.collectAsState()
        val update by updater.status.collectAsState()
        var serverUpdate by remember { mutableStateOf("") }
        Box(modifier.padding(end = 20.dp)) {
            Column(Modifier.width(250.dp).background(Color(0xE61B1E1D), RoundedCornerShape(12.dp)).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("ZuoKTV ${BuildConfig.VERSION_NAME}", style = TextStyle(fontSize = 18.sp, fontWeight = FontWeight.Bold, color = Ink))
                Text("PC: ${client.server}", style = TextStyle(fontSize = 11.sp, color = Lime))
                Text("Phone remote: ${client.remoteUrl.value}", style = TextStyle(fontSize = 10.sp, color = Muted))
                Spacer(Modifier.height(4.dp))
                MenuButton("Back to the stage", Modifier.focusRequester(focus)) { screen.value = "stage" }
                MenuButton("Cycle pronunciation guide") { client.send("guide") { put("value", "cycle") } }
                MenuButton("Lyrics: ${state?.lyricMode ?: ""} (change)") { client.send("lyric_mode") { put("value", "cycle") } }
                MenuButton("Video: ${state?.videoMode ?: ""} (change)") { client.send("video_mode") { put("value", "cycle") } }
                MenuButton("Chinese: ${CHINESE_NAMES[state?.chinese] ?: "Original"} (change)") { client.send("chinese") { put("value", "cycle") } }
                MenuButton("Skip song") { client.send("skip"); screen.value = "stage" }
                MenuButton("Reconnect") { client.connect(); screen.value = "stage" }
                MenuButton("Change PC") { client.disconnect(); screen.value = "setup" }
                MenuButton("Update app") { updater.run() }
                if (update.isNotEmpty()) Text(update, style = TextStyle(fontSize = 10.sp, color = Lime), modifier = Modifier.fillMaxWidth())
                MenuButton("Update PC server") {
                    if (serverUpdate != "Updating the PC…") {
                        serverUpdate = "Updating the PC…"
                        lifecycleScope.launch { serverUpdate = client.updateServer() }
                    }
                }
                if (serverUpdate.isNotEmpty()) Text(serverUpdate, style = TextStyle(fontSize = 10.sp, color = Lime), modifier = Modifier.fillMaxWidth())
            }
        }
    }

    private var heldOk = false

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (screen.value != "stage") {
            if (screen.value == "menu" && keyCode in listOf(KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_MENU)) { screen.value = "stage"; return true }
            return super.onKeyDown(keyCode, event)
        }
        val s = client.state.value
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                // A press pauses or plays when released; holding it opens settings instead.
                if (event.repeatCount == 0) { heldOk = false; event.startTracking() }
                return true
            }
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_SPACE -> { togglePlay(); return true }
            KeyEvent.KEYCODE_MEDIA_PLAY -> { client.send("play"); return true }
            KeyEvent.KEYCODE_MEDIA_PAUSE -> { client.send("pause"); return true }
            KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> { client.send("skip"); return true }
            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                // Vocals 100% → 50% → 0% → back to 100%.
                val v = s?.vocal ?: 1.0
                val next = if (v > 0.75) 0.5 else if (v > 0.25) 0.0 else 1.0
                client.send("vocal") { put("value", next) }
                return true
            }
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_G -> { cycleGuide(); return true }
            KeyEvent.KEYCODE_DPAD_UP -> { stage.changeVolume(10); return true }
            KeyEvent.KEYCODE_DPAD_DOWN -> { stage.changeVolume(-10); return true }
            KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_MENU -> { openSettings(); return true }
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyLongPress(keyCode: Int, event: KeyEvent): Boolean {
        if (screen.value == "stage" && (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER)) {
            heldOk = true
            openSettings()
            return true
        }
        return super.onKeyLongPress(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (screen.value == "stage" && (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER)) {
            if (!heldOk && event.isTracking && !event.isCanceled) togglePlay()
            heldOk = false
            return true
        }
        return super.onKeyUp(keyCode, event)
    }

    private var lyricsBefore = "two"

    /** ◀: each pronunciation guide in turn, then lyrics off, then lyrics back on with no guide. */
    private fun cycleGuide() {
        val s = client.state.value ?: return
        when {
            s.lyricMode == "off" -> {
                client.send("lyric_mode") { put("value", lyricsBefore) }
                client.send("guide") { put("value", "off") }
            }
            s.theme != "classic" && (s.guides.size <= 1 || s.guide == s.guides.last()) -> {
                lyricsBefore = s.lyricMode
                client.send("lyric_mode") { put("value", "off") }
            }
            else -> client.send("guide") { put("value", "cycle") }
        }
    }

    private fun togglePlay() {
        if (client.link.value == Link.TAKEN_OVER) { client.connect(); return }
        val s = client.state.value
        if (s?.current != null) client.send(if (s.playing) "pause" else "play")
    }

    private fun openSettings() { screen.value = if (client.state.value == null) "setup" else "menu" }

    override fun onDestroy() {
        client.disconnect()
        stage.release()
        updater.release()
        super.onDestroy()
    }
}

private val CHINESE_NAMES = mapOf("original" to "Original", "simplified" to "简体 Simplified", "traditional" to "繁體 Traditional")
