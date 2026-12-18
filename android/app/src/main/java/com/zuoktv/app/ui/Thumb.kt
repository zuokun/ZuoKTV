package com.zuoktv.app.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.URL

private val thumbs = HashMap<String, ImageBitmap>()

/** A YouTube thumbnail for a song card. */
@Composable
fun Thumb(id: String, modifier: Modifier = Modifier) {
    var image by remember(id) { mutableStateOf(thumbs[id]) }
    LaunchedEffect(id) {
        if (image == null) image = withContext(Dispatchers.IO) {
            try { URL("https://i.ytimg.com/vi/$id/hqdefault.jpg").openStream().use { BitmapFactory.decodeStream(it) }?.asImageBitmap()?.also { thumbs[id] = it } } catch (e: Exception) { null }
        }
    }
    image?.let { Image(it, null, modifier, contentScale = ContentScale.Crop) }
}
