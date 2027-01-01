package com.mediaviewer.ui.slideshow

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.Image
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.mediaviewer.data.fs.FolderListing
import com.mediaviewer.data.mtp.MtpPaths
import com.mediaviewer.data.settings.SlideshowSession
import com.mediaviewer.data.settings.Transition
import com.mediaviewer.data.thumbs.ThumbnailSource
import com.mediaviewer.domain.SlideTiming
import com.mediaviewer.domain.model.FileEntry
import com.mediaviewer.domain.model.MediaType
import com.mediaviewer.ui.AppViewModel
import com.mediaviewer.ui.LocalUiPlatform
import com.mediaviewer.ui.MouseBack
import kotlinx.coroutines.delay
import java.io.File
import com.mediaviewer.data.fs.Archives

@Composable
fun SlideshowScreen(vm: AppViewModel, listing: FolderListing, start: String, resume: SlideshowSession?) {
    val scope = rememberCoroutineScope()
    val c = remember { SlideshowController(vm, listing, start, resume, scope) }
    val settings by vm.settings.collectAsState()
    val platform = LocalSlideshowPlatform.current
    val ui = LocalUiPlatform.current
    val zoom = remember { ZoomState() }
    val focus = remember { FocusRequester() }
    var slideSize by remember { mutableStateOf(IntSize.Zero) }
    /** GIFs on screen (two during a transition), so the one being left can say where it was. */
    val gifs = remember { HashMap<String, SlideGif>() }
    val gifsAhead = remember { PreparedGifs(scope, platform::gifFrames) }
    // Silent until the mute setting is applied, so a video never blips sound on start.
    val players = remember { SlidePlayers(platform::newVideo) }
    val controls = remember { VideoControls() }

    // README §5.3: the screen stays on; immersive, black.
    platform.Immersive(settings.fullScreenSlideshow)
    DisposableEffect(Unit) {
        MouseBack.handler = {
            c.previous()
            true
        }
        c.positionOf = { e ->
            when (e.type) {
                MediaType.VIDEO -> players.playerFor(e.path)?.positionMs ?: 0L
                MediaType.ANIMATED, MediaType.IMAGE -> gifs[e.path]?.positionMs ?: 0L
                else -> 0L
            }
        }
        // Gets the target of a step ready before the slide changes (todo §11.1).
        c.prepare = { e, positionMs ->
            when (e.type) {
                // A device file is downloaded into the mirror first (todo §11.4).
                MediaType.IMAGE -> {
                    val file = c.localFile(e)
                    val size = slideSize
                    // An APNG (todo §13.1): its chunk scan, then up to the frame it starts on, like a GIF.
                    val apng = if (ThumbnailSource.mayBeApng(e)) vm.thumbnails.apngMeta(e.copy(path = file.path)) else null
                    when {
                        apng != null && e.size <= vm.thumbnails.largeGifBytes -> {
                            gifsAhead.prepare(e.path, file, positionMs) { ApngReaderFrames(it, platform::apngCanvas) }
                            null
                        }
                        size == IntSize.Zero -> null
                        else -> platform.preloadImage(file, size)
                    }
                }
                // The block scan reads the whole file; then the GIF is decoded up to the frame it
                // starts on, so its slide doesn't move in empty. A file that isn't a GIF inside
                // still has the platform decoder, so no failure here.
                MediaType.ANIMATED -> {
                    val file = c.localFile(e)
                    try {
                        vm.thumbnails.gifMeta(e.copy(path = file.path))
                    } catch (ex: kotlinx.coroutines.CancellationException) {
                        throw ex
                    } catch (ex: Exception) {
                    }
                    if (e.size <= vm.thumbnails.largeGifBytes) gifsAhead.prepare(e.path, file, positionMs)
                    null
                }
                MediaType.VIDEO -> players.prepare(c.videoSource(e), e.path, positionMs)
                else -> null
            }
        }
        onDispose {
            MouseBack.handler = null
            c.videoPositionMs = players.current.positionMs
            c.onLeave()
            players.release()
        }
    }
    platform.OnLifecycle(
        onPause = {
            c.videoPositionMs = players.current.positionMs
            c.saveSession(force = true)
        },
        // Hidden, not unfocused: in DeX and split screen a visible window without focus keeps its video playing (README §3.9).
        onVisible = { visible ->
            if (visible) {
                c.onVisible(true)
                if (c.current?.type == MediaType.VIDEO && !(c.longVideo && c.paused)) players.current.play()
            } else {
                players.all.forEach { it.pause() }
                c.onVisible(false)
            }
        },
    )

    ui.BackHandler(enabled = c.menuOpen) { c.closeMenu() }

    val current = c.current
    LaunchedEffect(c.generation) { zoom.reset() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    LaunchedEffect(c.menuOpen) { if (!c.menuOpen) focus.requestFocus() }

    // The item timer (README §5.1).
    LaunchedEffect(c.generation, c.timing, c.paused, c.menuOpen, c.starts, c.single, c.seeks) { c.tick() }

    // Video playback: the slide's player, or the spare one that prepared it (todo §11.1).
    LaunchedEffect(c.generation) {
        val e = current
        if (e == null || e.type != MediaType.VIDEO) {
            // The video being left stays on its frame while its slide moves out, then its player stops.
            players.current.pause()
            delay(TRANSITION_END_MS)
            players.stopCurrent()
            return@LaunchedEffect
        }
        // A device video streams, or plays from its mirror copy (todo §11.4).
        val source = try {
            c.videoSource(e)
        } catch (ex: java.io.IOException) {
            c.onFailed(e, ex.message ?: "read error")
            return@LaunchedEffect
        }
        val prepared = players.show(source, e.path, c.resumePositionMs)
        // A prepared player is READY already: no state change will report it.
        val p = players.current
        if (prepared && p.state == SlideVideo.State.READY) {
            val size = p.videoSize
            c.onReady(e, p.durationMs.takeIf { it > 0 }, size.width, size.height)
        }
        while (true) {
            delay(1000)
            c.videoPositionMs = players.current.positionMs
            c.saveSession()
        }
    }
    LaunchedEffect(settings.intervalSec) { c.onIntervalChanged() }
    LaunchedEffect(settings.muted) { players.all.forEach { it.setSound(!settings.muted) } }
    // Pause and the open menu only stop the timer: a video that plays once loops meanwhile, and goes on
    // when it next ends after the show runs again.
    LaunchedEffect(c.timing, c.single, c.generation, c.menuOpen, c.paused) {
        if (c.current?.type == MediaType.VIDEO) {
            players.current.loop = c.timing?.loop == true || c.single || c.menuOpen || c.paused
        }
    }
    // A long video's pause stops the video itself (README §5.2); a short one plays on.
    LaunchedEffect(c.generation, c.paused, c.longVideo) {
        if (!c.longVideo) return@LaunchedEffect
        if (c.paused) players.current.pause() else players.current.play()
    }
    DisposableEffect(players) {
        // Both players report, but only the slide's own player speaks for the item on screen.
        val removers = players.all.map { player ->
            player.listen(
                onState = state@{ state ->
                    val e = c.current ?: return@state
                    if (e.type != MediaType.VIDEO || player !== players.current) return@state
                    when (state) {
                        SlideVideo.State.READY -> {
                            val size = player.videoSize
                            c.onReady(e, player.durationMs.takeIf { it > 0 }, size.width, size.height)
                        }
                        SlideVideo.State.ENDED -> c.onPlaybackEnded(e)
                        else -> Unit
                    }
                },
                onError = error@{ code ->
                    if (player !== players.current) return@error
                    c.current?.let { c.onFailed(it, code) }
                },
            )
        }
        onDispose { removers.forEach { it() } }
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .onSizeChanged { slideSize = it }
            .onKeyEvent { ev ->
                (c.longVideo && !c.menuOpen && handleVideoKey(c, controls, players.current, ev.key, ev.type)) ||
                    handleKey(c, ev.key, ev.type, settings.invertSwipe) { vm.settingsStore.update { it.copy(fullScreenSlideshow = !it.fullScreenSlideshow) } }
            }
            .focusRequester(focus)
            .focusable()
            .slideGestures(
                zoom = zoom,
                isMenuOpen = { c.menuOpen },
                isInMenu = { p -> c.menuBounds?.contains(p) == true },
                onZone = { zone ->
                    when (zone) {
                        TapZone.LEFT -> c.previous()
                        TapZone.RIGHT -> c.next()
                        TapZone.CENTER -> if (c.longVideo) {
                            c.paused = !c.paused
                            controls.poke()
                        } else {
                            c.openMenu()
                        }
                    }
                },
                onHold = c::openMenu,
                isInControls = { p -> c.longVideo && controls.isIn(p) },
                onCloseMenu = c::closeMenu,
                onSwipe = { dx ->
                    // Original request: swipe left = previous, swipe right = next (README §5.2).
                    val forward = if (settings.invertSwipe) dx < 0 else dx > 0
                    if (forward) c.next() else c.previous()
                },
                onWheel = { forward -> if (forward) c.next() else c.previous() },
            ),
    ) {
        AnimatedContent(
            targetState = current,
            contentKey = { it?.path },
            transitionSpec = { transitionFor(settings.transition, c.direction) },
            label = "slide",
        ) { e ->
            // Always the full size, also before its picture is there: AnimatedContent animates its
            // size to the incoming slide's, and an empty one would squeeze the slide going out.
            Box(Modifier.fillMaxSize()) {
                // The image is decoded for the slide's size, so it waits for the first layout.
                if (e != null && slideSize != IntSize.Zero) Slide(e, c, players, zoom, gifs, gifsAhead, vm.thumbnails.largeGifBytes, slideSize)
            }
        }
        val t = c.timing
        if (t != null && !c.single && current != null && !(c.longVideo && controls.visible)) {
            ItemTimer(c, current, t, players)
        }
        PositionFlash(c)
        if (c.longVideo) LongVideoControls(controls, c, players)
        // A manual step waits for its target (todo §11.1): the slide stays, a small mark shows it.
        if (c.waiting) {
            CircularProgressIndicator(
                color = Color.White.copy(alpha = 0.85f),
                trackColor = Color.Black.copy(alpha = 0.35f),
                strokeWidth = 2.5.dp,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .windowInsetsPadding(WindowInsets.safeDrawing)
                    .padding(16.dp)
                    .size(22.dp),
            )
        }
        if (c.paused && !c.menuOpen && !c.longVideo) {
            Icon(
                Icons.Rounded.Pause,
                contentDescription = "Paused, tap to play",
                tint = Color.White.copy(alpha = 0.8f),
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .windowInsetsPadding(WindowInsets.safeDrawing)
                    .padding(16.dp)
                    .clip(CircleShape)
                    .clickable { c.paused = false }
                    .background(Color.Black.copy(alpha = 0.4f), CircleShape)
                    .padding(6.dp)
                    .size(28.dp),
            )
        }
        if (!settings.zonesHintShown) {
            ZonesHint { vm.settingsStore.update { it.copy(zonesHintShown = true) } }
        } else if (settings.fullScreenSlideshow && !settings.windowHintShown && platform.isWindowed()) {
            WindowHint { vm.settingsStore.update { it.copy(windowHintShown = true) } }
        }
        if (c.menuOpen) {
            SlideshowMenu(c, vm, Modifier.align(Alignment.BottomCenter))
        }
    }
}

/** After a manual step, the position (e.g. `12 / 29,102`) shows for a moment. */
@Composable
private fun androidx.compose.foundation.layout.BoxScope.PositionFlash(c: SlideshowController) {
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(c.generation) {
        if (c.reachedAutomatically || c.menuOpen || c.progress.second == 0) return@LaunchedEffect
        visible = true
        delay(1500)
        visible = false
    }
    androidx.compose.animation.AnimatedVisibility(
        visible && !c.menuOpen,
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = Modifier.align(Alignment.TopCenter).windowInsetsPadding(WindowInsets.safeDrawing).padding(top = 16.dp),
    ) {
        val (pos, total) = c.progress
        Text(
            "%,d / %,d".format(pos, total),
            color = Color.White,
            style = MaterialTheme.typography.labelLarge,
            modifier = Modifier
                .background(Color.Black.copy(alpha = 0.5f), androidx.compose.foundation.shape.RoundedCornerShape(12.dp))
                .padding(horizontal = 12.dp, vertical = 6.dp),
        )
    }
}

/**
 * One-time hint in a windowed slideshow (README §3.9): an app can't maximise its own window, so
 * full screen is the window's maximise button (DeX also starts the app full screen).
 */
@Composable
private fun androidx.compose.foundation.layout.BoxScope.WindowHint(onDone: () -> Unit) {
    LaunchedEffect(Unit) {
        delay(4000)
        onDone()
    }
    Text(
        "Maximise the window for full screen",
        color = Color.White,
        style = MaterialTheme.typography.labelLarge,
        modifier = Modifier
            .align(Alignment.BottomCenter)
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(bottom = 24.dp)
            .background(Color.Black.copy(alpha = 0.6f), androidx.compose.foundation.shape.RoundedCornerShape(12.dp))
            .padding(horizontal = 14.dp, vertical = 8.dp),
    )
}

/**
 * One-time overlay that explains the tap zones (README §5.2). Disappears on its own after a few
 * seconds or on the first touch, and is not shown again.
 */
@Composable
private fun ZonesHint(onDone: () -> Unit) {
    LaunchedEffect(Unit) {
        delay(4500)
        onDone()
    }
    Row(
        Modifier
            .fillMaxSize()
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    // The touch that dismisses the hint must not also navigate.
                    awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                    onDone()
                }
            },
    ) {
        listOf("‹  Previous", "Menu\n(tap, double tap or hold)", "Next  ›").forEachIndexed { i, label ->
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .background(Color.Black.copy(alpha = if (i == 1) 0.35f else 0.5f)),
                contentAlignment = Alignment.Center,
            ) {
                Text(label, color = Color.White, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
            }
        }
    }
}

/**
 * Keys of a long video (README §5.2), as on YouTube: ← / → (J / L) jump 10 s, stacked while pressed
 * in a row; Space / K pause. ↑ / ↓ and Page Up / Down step to the previous / next item instead.
 */
private fun handleVideoKey(c: SlideshowController, controls: VideoControls, player: SlideVideo, key: Key, type: KeyEventType): Boolean {
    if (type != KeyEventType.KeyDown) return false
    return when (key) {
        Key.DirectionLeft, Key.J -> controls.seekBy(false, c, player).let { true }
        Key.DirectionRight, Key.L -> controls.seekBy(true, c, player).let { true }
        Key.Spacebar, Key.K -> {
            c.paused = !c.paused
            controls.poke()
            true
        }
        Key.DirectionUp, Key.PageUp -> c.previous().let { true }
        Key.DirectionDown, Key.PageDown -> c.next().let { true }
        else -> false
    }
}

private fun handleKey(c: SlideshowController, key: Key, type: KeyEventType, invert: Boolean, toggleFullScreen: () -> Unit): Boolean {
    if (type != KeyEventType.KeyDown) return false
    if (c.menuOpen) {
        return when (key) {
            Key.Escape, Key.M, Key.Menu -> {
                c.closeMenu()
                true
            }
            else -> false
        }
    }
    return when (key) {
        Key.DirectionLeft, Key.MediaPrevious -> c.previous().let { true }
        Key.DirectionRight, Key.Spacebar, Key.MediaNext -> c.next().let { true }
        Key.M, Key.Menu, Key.Enter, Key.NumPadEnter, Key.DirectionCenter -> c.openMenu().let { true }
        Key.P, Key.MediaPlayPause, Key.MediaPlay, Key.MediaPause -> {
            c.paused = !c.paused
            true
        }
        Key.F, Key.F11 -> toggleFullScreen().let { true }
        Key.Escape, Key.Backspace -> c.close().let { true }
        else -> false
    }
}

/** Transitions take up to 300 ms; a video slide going out keeps its player until then. */
private const val TRANSITION_END_MS = 400L

private fun transitionFor(t: Transition, dir: Int): ContentTransform = when (t) {
    Transition.NONE -> EnterTransition.None togetherWith ExitTransition.None
    Transition.FADE -> fadeIn(tween(250)) togetherWith fadeOut(tween(250))
    Transition.SLIDE -> slideInHorizontally(tween(300)) { w -> w * dir } togetherWith
        slideOutHorizontally(tween(300)) { w -> -w * dir }
}

@Composable
private fun Slide(
    e: FileEntry,
    c: SlideshowController,
    players: SlidePlayers,
    zoom: ZoomState,
    gifs: MutableMap<String, SlideGif>,
    gifsAhead: PreparedGifs,
    largeGifBytes: Long,
    size: IntSize,
) {
    val platform = LocalSlideshowPlatform.current
    val zoomMod = Modifier
        .fillMaxSize()
        .graphicsLayer {
            scaleX = zoom.scale
            scaleY = zoom.scale
            translationX = zoom.offset.x
            translationY = zoom.offset.y
        }
    when (e.type) {
        MediaType.VIDEO -> {
            // The player that holds this video: it may change hands while the slide is on screen.
            val player = players.playerFor(e.path)
            platform.VideoSurface(player, zoomMod)
        }
        MediaType.IMAGE, MediaType.ANIMATED -> {
            // A device file's mirror copy (todo §11.4), or a file unpacked from an archive (todo §14.1): normally there already, prepared before the step.
            val local = MtpPaths.isMtp(e.path) || Archives.isInside(e.path)
            val file by produceState(if (local) null else File(e.path), e.path) {
                if (local) {
                    value = try {
                        c.localFile(e)
                    } catch (ex: java.io.IOException) {
                        c.onFailed(e, ex.message ?: "read error")
                        null
                    }
                }
            }
            val f = file ?: return
            // A PNG may be an APNG: its chunk scan decides, usually cached by the step's preparation.
            val maybeApng = ThumbnailSource.mayBeApng(e) && e.size <= largeGifBytes
            val apng by produceState<Boolean?>(if (maybeApng) null else false, e.path, f) {
                if (maybeApng) value = c.isApng(e, f)
            }
            val isApng = apng ?: return
            // GIFs and APNGs play with the app's own decoder, which can start where they were left
            // and pause on a frame; very large ones, and files that aren't GIFs inside, use the
            // platform's. One got ready for the step is already on its first frame.
            val gif = remember(e.path, f, isApng) {
                when {
                    e.type == MediaType.ANIMATED && e.size <= largeGifBytes ->
                        gifsAhead.take(e.path, f, c.resumePositionMs) ?: SlideGif(f, c.resumePositionMs, platform.gifFrames())
                    isApng -> gifsAhead.take(e.path, f, c.resumePositionMs)
                        ?: SlideGif(f, c.resumePositionMs, platform.gifFrames()) { ApngReaderFrames(it, platform::apngCanvas) }
                    else -> null
                }
            }
            if (gif != null && gif.state != SlideGif.State.UNSUPPORTED) {
                PlayedGif(e, gif, c, gifs, zoomMod)
            } else {
                var loaded by remember(e.path, f) { mutableStateOf<IntSize?>(null) }
                // A slide brought back while it was still moving out doesn't load again: it reports what it has.
                LaunchedEffect(loaded, c.generation) { loaded?.let { c.onReady(e, null, it.width, it.height) } }
                platform.SlideImage(f, size, e.name, zoomMod, onLoaded = { loaded = it }, onError = { c.onFailed(e, it) })
            }
        }
        else -> Unit
    }
}

@Composable
private fun PlayedGif(e: FileEntry, gif: SlideGif, c: SlideshowController, gifs: MutableMap<String, SlideGif>, modifier: Modifier) {
    val scope = rememberCoroutineScope()
    DisposableEffect(gif) {
        gifs[e.path] = gif
        gif.start(scope)
        onDispose {
            gif.stop()
            if (gifs[e.path] === gif) gifs.remove(e.path)
        }
    }
    // A prepared GIF waits on its first frame until its slide shows it.
    LaunchedEffect(gif) { gif.running.value = true }
    // Also when the slide is brought back while it was still moving out: it isn't started again.
    LaunchedEffect(gif.state, c.generation) {
        when (gif.state) {
            SlideGif.State.PLAYING -> gif.frame?.let { c.onReady(e, null, it.width, it.height) }
            SlideGif.State.FAILED -> c.onFailed(e, gif.error ?: "can't decode")
            else -> Unit
        }
    }
    gif.frame?.let { Image(it, contentDescription = e.name, contentScale = ContentScale.Fit, modifier = modifier) }
}

/**
 * Thin timer bar at the bottom (README §5.1): how much of the item's time has passed. It follows
 * the controller's clock, so it stops while paused or in the menu and ends when the item does.
 * A video that plays once follows the player instead.
 */
@Composable
private fun androidx.compose.foundation.layout.BoxScope.ItemTimer(c: SlideshowController, e: FileEntry, t: SlideTiming, players: SlidePlayers) {
    var progress by remember(c.generation) { mutableFloatStateOf(0f) }
    LaunchedEffect(c.generation, t) {
        while (true) {
            val player = players.current
            progress = if (e.type == MediaType.VIDEO && !t.loop) {
                player.positionMs.toFloat() / player.durationMs.coerceAtLeast(1)
            } else {
                c.shownMs().toFloat() / t.showMs.coerceAtLeast(1)
            }.coerceIn(0f, 1f)
            delay(100)
        }
    }
    LinearProgressIndicator(
        progress = { progress },
        modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(2.dp),
        color = Color.White.copy(alpha = 0.7f),
        trackColor = Color.Transparent,
    )
}
