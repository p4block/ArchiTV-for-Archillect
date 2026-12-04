package space.linuxct.architv

import android.graphics.Color
import android.service.dreams.DreamService
import android.widget.FrameLayout

class ArchiDream : DreamService() {
    private var channel: ChannelView? = null

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        isInteractive = false
        isFullscreen = true
    }

    override fun onDreamingStarted() {
        super.onDreamingStarted()
        val artwork = ChannelView(this, soundtrack = false) { state ->
            if (state == ChannelState.UNAVAILABLE || state == ChannelState.WEBVIEW_UNAVAILABLE) {
                finish()
            }
        }
        channel = artwork
        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(artwork, FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
        }
        setContentView(root)
        artwork.start()
    }

    override fun onDreamingStopped() {
        releaseChannel()
        super.onDreamingStopped()
    }

    override fun onDetachedFromWindow() {
        releaseChannel()
        super.onDetachedFromWindow()
    }

    private fun releaseChannel() {
        channel?.close()
        channel = null
    }
}
