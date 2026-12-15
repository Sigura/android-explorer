package com.mediaviewer.ui.slideshow

import android.content.Context
import android.view.Gravity
import android.view.TextureView
import android.widget.FrameLayout
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.ui.AspectRatioFrameLayout

/**
 * A video slide's picture. A TextureView, not the SurfaceView of PlayerView: a SurfaceView is a
 * separate window surface, so the slide or fade transition doesn't move or fade it with the slide;
 * it lags behind and flashes black on every step. The video is fitted and centred in the slide.
 */
class SlideVideoView(context: Context) : FrameLayout(context), Player.Listener {
    private val texture = TextureView(context)
    private val frame = AspectRatioFrameLayout(context).apply {
        setResizeMode(AspectRatioFrameLayout.RESIZE_MODE_FIT)
        addView(texture, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    /** The player drawing into this slide; it may hand the video over to another slide's view. */
    var player: Player? = null
        set(p) {
            if (field === p) return
            field?.let { old ->
                old.removeListener(this)
                // Only lets go of the player if it still draws here, not into the slide it moved to.
                old.clearVideoTextureView(texture)
            }
            field = p
            p?.let {
                it.setVideoTextureView(texture)
                it.addListener(this)
                onVideoSizeChanged(it.shownVideoSize())
            }
        }

    init {
        addView(frame, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT, Gravity.CENTER))
    }

    override fun onVideoSizeChanged(videoSize: VideoSize) {
        if (videoSize.width > 0 && videoSize.height > 0) {
            frame.setAspectRatio(videoSize.width * videoSize.pixelWidthHeightRatio / videoSize.height)
        }
    }

    override fun onTracksChanged(tracks: Tracks) {
        player?.let { onVideoSizeChanged(it.shownVideoSize()) }
    }
}

/**
 * The size the video is shown at. The player reports its video size only once a frame is drawn on
 * a surface, so a video prepared ahead without one (the spare player) has none yet; until then the
 * selected video track's size is used, or the slide would show the first frame stretched.
 */
fun Player.shownVideoSize(): VideoSize {
    if (videoSize.width > 0 && videoSize.height > 0) return videoSize
    val group = currentTracks.groups.firstOrNull { it.type == C.TRACK_TYPE_VIDEO && it.isSelected } ?: return videoSize
    val f = (0 until group.length).firstOrNull(group::isTrackSelected)?.let(group::getTrackFormat) ?: return videoSize
    if (f.width <= 0 || f.height <= 0) return videoSize
    // The track's size is before rotation; the player's video size is as shown.
    return if (f.rotationDegrees % 180 == 90) VideoSize(f.height, f.width, 1f / f.pixelWidthHeightRatio)
    else VideoSize(f.width, f.height, f.pixelWidthHeightRatio)
}
