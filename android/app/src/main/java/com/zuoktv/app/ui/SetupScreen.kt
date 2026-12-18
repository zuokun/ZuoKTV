package com.zuoktv.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.zuoktv.app.net.KtvClient

/** First run (or Settings): find the PC running KTVibes on this network, or type its address. */
@Composable
fun SetupScreen(current: String?, onPick: (String) -> Unit, onCancel: (() -> Unit)?) {
    var found by remember { mutableStateOf<List<String>?>(null) }
    var scan by remember { mutableIntStateOf(0) }
    var typed by remember { mutableStateOf(current ?: "") }
    LaunchedEffect(scan) { found = null; found = KtvClient.discover() }
    val first = remember { FocusRequester() }
    LaunchedEffect(found) { try { first.requestFocus() } catch (_: Exception) {} }

    Box(Modifier.fillMaxSize().background(Color(0xFF111313)), contentAlignment = Alignment.Center) {
        Column(Modifier.widthIn(max = 900.dp).padding(40.dp)) {
            Text("Connect to your PC", style = TextStyle(fontSize = 52.sp, fontWeight = FontWeight.Bold, color = Ink))
            Text("Start KTVibes on the PC (it prepares the songs), then pick it here. Phones keep using the PC's remote page.",
                style = TextStyle(fontSize = 20.sp, color = Muted), modifier = Modifier.padding(top = 10.dp, bottom = 30.dp))
            val list = found
            when {
                list == null -> Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(color = Lime, modifier = Modifier.size(28.dp))
                    Text("  Looking for KTVibes on this network…", style = TextStyle(fontSize = 22.sp, color = Ink))
                }
                list.isEmpty() -> Text("No KTVibes server found. Check it is running on the PC and that Windows Firewall allows it, or type its address below.",
                    style = TextStyle(fontSize = 20.sp, color = Color(0xFFFFD2CC)))
                else -> list.forEachIndexed { n, host ->
                    TvButton("KTVibes at $host", Modifier.padding(vertical = 6.dp).then(if (n == 0) Modifier.focusRequester(first) else Modifier)) { onPick(host) }
                }
            }
            Spacer(Modifier.height(30.dp))
            Text("PC address (IP:port)", style = TextStyle(fontSize = 18.sp, color = Muted))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                OutlinedTextField(typed, { typed = it.trim() }, singleLine = true, placeholder = { Text("192.168.1.20:8765") },
                    textStyle = TextStyle(fontSize = 24.sp, color = Ink),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                    keyboardActions = KeyboardActions(onGo = { if (typed.isNotBlank()) onPick(normalize(typed)) }),
                    modifier = Modifier.width(420.dp).then(if (list != null && list.isEmpty()) Modifier.focusRequester(first) else Modifier))
                TvButton("Connect") { if (typed.isNotBlank()) onPick(normalize(typed)) }
                TvButton("Search again") { scan++ }
                if (onCancel != null) TvButton("Back") { onCancel() }
            }
        }
    }
}

private fun normalize(s: String): String {
    val host = s.removePrefix("http://").removePrefix("https://").trimEnd('/').removeSuffix("/remote")
    return if (':' in host) host else "$host:8765"
}

/** A button that shows D-pad focus clearly. */
@Composable
fun TvButton(label: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Button(onClick, modifier.onFocusChanged { focused = it.isFocused },
        colors = ButtonDefaults.buttonColors(containerColor = if (focused) Lime else Color(0xFF292E2A), contentColor = if (focused) Color(0xFF111313) else Ink),
        shape = RoundedCornerShape(12.dp)) {
        Text(label, style = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.Bold), modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp))
    }
}

/** A compact button for the settings menu: half the size of [TvButton], with the same clear focus. */
@Composable
fun MenuButton(label: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Box(modifier.fillMaxWidth().onFocusChanged { focused = it.isFocused }
        .background(if (focused) Lime else Color(0xFF292E2A), RoundedCornerShape(6.dp))
        .clickable(onClick = onClick).padding(horizontal = 10.dp, vertical = 6.dp)) {
        Text(label, style = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Bold, color = if (focused) Color(0xFF111313) else Ink))
    }
}
