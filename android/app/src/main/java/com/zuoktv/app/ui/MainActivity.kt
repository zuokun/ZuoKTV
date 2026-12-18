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
 * The TV app: a native screen for a KTVibes server running on a PC. The PC downloads songs, removes vocals and
 * times the lyrics; this app plays the stems and video and draws the lyrics, and phones use the PC's remote page.
 *
 * Remote keys: OK / Play-Pause pauses, ▲ cycles the pronunciation guide, Next/Fast-forward skips, ▼ or Menu opens settings.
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
                "menu" -> Menu()
                else -> StageScreen(client, stage)
            }
        }
    }

    /** Settings, at half the size of the stage text so it covers less of the screen. */
    @Composable
    private fun Menu() {
        val focus = remember { FocusRequester() }
        LaunchedEffect(Unit) { focus.requestFocus() }
        val state by client.state.collectAsState()
        val update by updater.status.collectAsState()
        Box(Modifier.fillMaxSize().background(Color(0xC0111313)), contentAlignment = Alignment.Center) {
            Column(Modifier.width(IntrinsicSize.Max).background(Color(0xFF1B1E1D), RoundedCornerShape(12.dp)).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("ZuoKTV ${BuildConfig.VERSION_NAME}", style = TextStyle(fontSize = 18.sp, fontWeight = FontWeight.Bold, color = Ink))
                Text("PC: ${client.server}", style = TextStyle(fontSize = 11.sp, color = Lime))
                Text("Phone remote: ${client.remoteUrl.value}", style = TextStyle(fontSize = 10.sp, color = Muted))
                Spacer(Modifier.height(4.dp))
                MenuButton("Back to the stage", Modifier.focusRequester(focus)) { screen.value = "stage" }
                MenuButton("Cycle pronunciation guide") { client.send("guide") { put("value", "cycle") } }
                MenuButton("Lyrics: ${state?.lyricMode ?: ""} (change)") { client.send("lyric_mode") { put("value", "cycle") } }
                MenuButton("Video: ${state?.videoMode ?: ""} (change)") { client.send("video_mode") { put("value", "cycle") } }
                MenuButton("Skip song") { client.send("skip"); screen.value = "stage" }
                MenuButton("Reconnect") { client.connect(); screen.value = "stage" }
                MenuButton("Change PC") { client.disconnect(); screen.value = "setup" }
                MenuButton("Update app") { updater.run() }
                if (update.isNotEmpty()) Text(update, style = TextStyle(fontSize = 10.sp, color = Lime), modifier = Modifier.widthIn(max = 260.dp))
            }
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (screen.value != "stage") {
            if (keyCode == KeyEvent.KEYCODE_BACK && screen.value == "menu") { screen.value = "stage"; return true }
            return super.onKeyDown(keyCode, event)
        }
        val s = client.state.value
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_SPACE -> {
                if (client.link.value == Link.TAKEN_OVER) { client.connect(); return true }
                if (s?.current != null) client.send(if (s.playing) "pause" else "play")
                return true
            }
            KeyEvent.KEYCODE_MEDIA_PLAY -> { client.send("play"); return true }
            KeyEvent.KEYCODE_MEDIA_PAUSE -> { client.send("pause"); return true }
            KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> { client.send("skip"); return true }
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_G -> { client.send("guide") { put("value", "cycle") }; return true }
            KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_MENU -> { screen.value = if (s == null) "setup" else "menu"; return true }
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onDestroy() {
        client.disconnect()
        stage.release()
        updater.release()
        super.onDestroy()
    }
}
