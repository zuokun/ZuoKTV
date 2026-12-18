package com.zuoktv.app.ui

import android.view.TextureView
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.ExoPlayer
import kotlin.math.max

/**
 * The music video, filling the screen (cropped, not letterboxed). Blur renders it at a tenth of the size and
 * scales it up, which smooths it like a blur on Android TV versions without a blur effect.
 */
@Composable
fun VideoLayer(player: ExoPlayer, blur: Boolean, modifier: Modifier = Modifier) {
    var aspect by remember { mutableFloatStateOf(16f / 9f) }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) aspect = videoSize.width * videoSize.pixelWidthHeightRatio / videoSize.height
            }
        }
        player.addListener(listener)
        onDispose { player.removeListener(listener) }
    }
    BoxWithConstraints(modifier.fillMaxSize()) {
        val screen = maxWidth / maxHeight
        // Cover: the video's box is at least as wide and as tall as the screen.
        val w = if (aspect > screen) maxHeight * aspect else maxWidth
        val h = if (aspect > screen) maxHeight else maxWidth / aspect
        val factor = if (blur) 12f else 1f
        val density = LocalDensity.current
        val wPx = with(density) { w.toPx() }; val hPx = with(density) { h.toPx() }
        val sw = with(density) { maxWidth.toPx() }; val sh = with(density) { maxHeight.toPx() }
        AndroidView(
            factory = { context -> TextureView(context).also { player.setVideoTextureView(it) } },
            update = { player.setVideoTextureView(it) },
            modifier = Modifier
                .layout { measurable, _ ->
                    val cw = max(1, (wPx / factor).toInt()); val ch = max(1, (hPx / factor).toInt())
                    val placeable = measurable.measure(Constraints.fixed(cw, ch))
                    layout(sw.toInt(), sh.toInt()) { placeable.placeWithLayer(((sw - wPx) / 2).toInt(), ((sh - hPx) / 2).toInt()) {
                        transformOrigin = TransformOrigin(0f, 0f); scaleX = factor; scaleY = factor } }
                }
        )
    }
}
