package space.linuxct.architv

import android.app.UiModeManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.provider.Settings
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.view.accessibility.AccessibilityManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MusicOff
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.doOnAttach
import androidx.tv.material3.Button
import androidx.tv.material3.ButtonDefaults
import kotlinx.coroutines.delay

class MainActivity : ComponentActivity() {
    private var playing by mutableStateOf(true)
    private var channelState by mutableStateOf(ChannelState.LOADING)
    private var channelRequest by mutableStateOf<ChannelRequest?>(null)
    private var mountedChannel: ChannelView? = null
    private var foreground by mutableStateOf(false)
    private var resumed = false
    private var controlsVisible by mutableStateOf(false)
    private var controlsActivity by mutableIntStateOf(0)
    private var handledSurfaceKey = KeyEvent.KEYCODE_UNKNOWN
    private var notice by mutableIntStateOf(0)
    private var soundtrackOn by mutableStateOf(true)
    private var postIndex by mutableStateOf("")
    private var lastBackPress = 0L
    private val accessibility by lazy { getSystemService(ACCESSIBILITY_SERVICE) as AccessibilityManager }
    private val tv by lazy {
        (getSystemService(UI_MODE_SERVICE) as UiModeManager).currentModeType == Configuration.UI_MODE_TYPE_TELEVISION
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        playing = savedInstanceState?.getBoolean("playing") ?: true
        controlsVisible = savedInstanceState?.getBoolean("controlsVisible") ?: false
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        val callback = window.callback
        window.callback = object : Window.Callback by callback {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean =
                handlePlaybackKey(event) || callback.dispatchKeyEvent(event)
        }
        setContent { MaterialTheme(colorScheme = PlaybackColors) { Player() } }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("playing", playing)
        outState.putBoolean("controlsVisible", controlsVisible)
        super.onSaveInstanceState(outState)
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        updateForeground()
    }

    override fun onPause() {
        resumed = false
        updateForeground()
        super.onPause()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        updateForeground()
    }

    private fun updateForeground() {
        val active = resumed && hasWindowFocus()
        if (foreground == active) return
        foreground = active
        if (active) {
            if (playing) joinChannel()
        } else {
            handledSurfaceKey = KeyEvent.KEYCODE_UNKNOWN
            stopChannel()
        }
    }

    private fun handlePlaybackKey(event: KeyEvent): Boolean {
        if (!foreground || isFinishing) return false
        val code = event.keyCode
        val firstDown = event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0
        when (code) {
            KeyEvent.KEYCODE_MEDIA_PLAY -> {
                if (firstDown && !playing) {
                    playing = true
                    resumePlayback()
                }
                return true
            }
            KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                if (firstDown && playing) {
                    playing = false
                    pausePlayback()
                }
                return true
            }
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                if (firstDown) {
                    if (playing) {
                        playing = false
                        pausePlayback()
                    } else {
                        playing = true
                        resumePlayback()
                    }
                }
                return true
            }
        }
        if (code != KeyEvent.KEYCODE_UNKNOWN && code == handledSurfaceKey) {
            if (event.action == KeyEvent.ACTION_UP) handledSurfaceKey = KeyEvent.KEYCODE_UNKNOWN
            return true
        }
        val select = code == KeyEvent.KEYCODE_DPAD_CENTER ||
            code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_NUMPAD_ENTER
        if (event.action == KeyEvent.ACTION_DOWN &&
            (select || code in KeyEvent.KEYCODE_DPAD_UP..KeyEvent.KEYCODE_DPAD_RIGHT)
        ) {
            if (!controlsVisible) {
                handledSurfaceKey = code
                if (select && playing && channelState == ChannelState.LIVE) pausePlayback() else showControls()
                return true
            }
            controlsActivity++
        }
        return false
    }

    private fun resumePlayback() {
        notice = 0
        joinChannel()
    }

    private fun pausePlayback() {
        hideControls()
        notice = 0
        stopChannel()
    }

    private fun joinChannel() {
        stopChannel()
        postIndex = ""
        if (foreground) channelRequest = ChannelRequest(soundtrack = soundtrackOn)
    }

    private fun stopChannel() {
        channelRequest = null
        val previous = mountedChannel
        mountedChannel = null
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        previous?.close()
    }

    private fun createChannel(context: Context, request: ChannelRequest): ChannelView {
        return ChannelView(
            context = context,
            soundtrack = request.soundtrack,
            onPostIndex = { index -> postIndex = index },
        ) { state ->
            if (channelRequest === request) {
                channelState = state
                when {
                    state.isFailure -> {
                        stopChannel()
                        showControls()
                    }
                    state == ChannelState.LIVE -> window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    else -> window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
            }
        }.apply {
            isFocusable = false
            descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            mountedChannel = this
            doOnAttach { if (channelRequest === request) start() }
        }
    }

    private fun releaseChannel(view: ChannelView) {
        if (mountedChannel === view) mountedChannel = null
        view.close()
    }

    private fun showControls() {
        controlsVisible = true
        controlsActivity++
    }

    private fun hideControls() {
        controlsVisible = false
    }

    private fun toggleSoundtrack() {
        showControls()
        notice = 0
        soundtrackOn = !soundtrackOn
        mountedChannel?.setAudioMuted(!soundtrackOn)
    }

    private fun openSettings() {
        try {
            startActivity(Intent(Settings.ACTION_SETTINGS))
        } catch (_: ActivityNotFoundException) {
            notice = R.string.playback_settings_unavailable
        }
    }

    private fun handleBackPress() {
        if (!foreground || !playing) { finish(); return }
        val now = System.currentTimeMillis()
        if (now - lastBackPress < 1500) {
            playing = false
            stopChannel()
            finish()
        } else {
            lastBackPress = now
            if (controlsVisible) hideControls() else showControls()
        }
    }

    @Composable
    private fun Player() {
        val failed = channelState.isFailure
        val live = playing && !failed && channelState == ChannelState.LIVE
        val showControls = controlsVisible || failed || !playing
        val immersive = foreground && live && !controlsVisible
        BackHandler { handleBackPress() }
        LaunchedEffect(immersive) {
            val controller = WindowCompat.getInsetsController(window, window.decorView)
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            val bars = WindowInsetsCompat.Type.systemBars()
            if (immersive) controller.hide(bars) else controller.show(bars)
        }
        LaunchedEffect(foreground && live && controlsVisible, controlsActivity) {
            if (foreground && live && controlsVisible && !accessibility.isEnabled) {
                delay(CONTROL_TIMEOUT_MS)
                if (!accessibility.isEnabled) hideControls()
            }
        }

        Box(Modifier.fillMaxSize().background(Color.Black)) {
            channelRequest?.let { request ->
                key(request) {
                    AndroidView(
                        modifier = Modifier.matchParentSize().focusProperties { canFocus = false },
                        factory = { createChannel(it, request) },
                        onRelease = ::releaseChannel,
                    )
                }
            }

            if (live) {
                Box(
                    Modifier
                        .matchParentSize()
                        .focusProperties { canFocus = false }
                        .pointerInput(foreground) {
                            if (foreground) detectTapGestures(onTap = {
                                if (controlsVisible) hideControls() else showControls()
                            })
                        },
                )
            }

            if (live && postIndex.isNotEmpty()) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(horizontal = 28.dp, vertical = 20.dp)
                        .background(Color(0x99000000), RoundedCornerShape(8.dp))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    Text(
                        "#$postIndex",
                        color = Color.White,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.semantics { contentDescription = "Artwork $postIndex" },
                    )
                }
            }

            if (showControls) {
                val focusControls = foreground &&
                    (tv || LocalInputModeManager.current.inputMode == InputMode.Keyboard)
                PlayerBar(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .windowInsetsPadding(WindowInsets.safeDrawing),
                    live = live,
                    failed = failed,
                    tv = tv,
                    focusControls = focusControls,
                )
            }
        }
    }

    @Composable
    private fun PlayerBar(
        modifier: Modifier,
        live: Boolean,
        failed: Boolean,
        tv: Boolean,
        focusControls: Boolean,
    ) {
        val activate by rememberUpdatedState(this@MainActivity.playing)
        Surface(
            modifier = modifier.fillMaxWidth(),
            color = Color(0x99000000),
            tonalElevation = 0.dp,
        ) {
            Column(
                Modifier.padding(
                    horizontal = if (tv) 32.dp else 16.dp,
                    vertical = if (tv) 14.dp else 10.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(if (tv) 8.dp else 6.dp),
            ) {
                if (failed) {
                    Text(
                        stringResource(R.string.playback_error_title),
                        color = Color.White,
                        style = MaterialTheme.typography.titleLarge,
                    )
                    if (notice != 0) {
                        Text(
                            stringResource(notice),
                            color = Color(0xFFBDBDBD),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        PlaybackButton(R.string.playback_retry, tv, Modifier.weight(1f)) {
                            joinChannel()
                        }
                        if (channelState == ChannelState.WEBVIEW_UNAVAILABLE) {
                            PlaybackButton(R.string.playback_settings, tv, Modifier.weight(1f), onClick = ::openSettings)
                        }
                    }
                } else {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val playPauseInteraction = remember { MutableInteractionSource() }
                        val playPauseFocused by playPauseInteraction.collectIsFocusedAsState()
                        val playPauseHovered by playPauseInteraction.collectIsHoveredAsState()
                        IconButton(
                            onClick = {
                                if (this@MainActivity.playing) {
                                    this@MainActivity.playing = false
                                    pausePlayback()
                                } else {
                                    this@MainActivity.playing = true
                                    resumePlayback()
                                }
                            },
                            modifier = Modifier
                                .size(if (tv) 52.dp else 44.dp)
                                .focusable(interactionSource = playPauseInteraction)
                                .border(
                                    width = if (playPauseFocused || playPauseHovered) 3.dp else 0.dp,
                                    color = if (playPauseFocused || playPauseHovered) Color(0xFFAAAAAA) else Color.Transparent,
                                    shape = RoundedCornerShape(50),
                                ),
                            interactionSource = playPauseInteraction,
                        ) {
                            Icon(
                                if (this@MainActivity.playing) Icons.Default.Pause else Icons.Default.PlayArrow,
                                contentDescription = if (this@MainActivity.playing) "Pause" else "Play",
                                tint = Color.White,
                                modifier = Modifier.size(if (tv) 32.dp else 28.dp),
                            )
                        }
                        val muteInteraction = remember { MutableInteractionSource() }
                        val muteFocused by muteInteraction.collectIsFocusedAsState()
                        val muteHovered by muteInteraction.collectIsHoveredAsState()
                        IconButton(
                            onClick = ::toggleSoundtrack,
                            modifier = Modifier
                                .size(if (tv) 52.dp else 44.dp)
                                .focusable(interactionSource = muteInteraction)
                                .border(
                                    width = if (muteFocused || muteHovered) 3.dp else 0.dp,
                                    color = if (muteFocused || muteHovered) Color(0xFFAAAAAA) else Color.Transparent,
                                    shape = RoundedCornerShape(50),
                                ),
                            interactionSource = muteInteraction,
                        ) {
                            Icon(
                                if (soundtrackOn) Icons.Default.MusicNote else Icons.Default.MusicOff,
                                contentDescription = if (soundtrackOn) "Mute" else "Unmute",
                                tint = if (soundtrackOn) Color(0xFFFFD700) else Color(0xFF9E9E9E),
                                modifier = Modifier.size(if (tv) 28.dp else 24.dp),
                            )
                        }
                        if (notice != 0) {
                            Text(
                                stringResource(notice),
                                color = Color(0xFFBDBDBD),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                        Spacer(Modifier.weight(1f))
                        if (postIndex.isNotEmpty()) {
                            Text(
                                "#$postIndex",
                                color = Color(0xFFBDBDBD),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun PlaybackButton(
        label: Int,
        tv: Boolean,
        modifier: Modifier = Modifier,
        enabled: Boolean = true,
        onClick: () -> Unit,
    ) {
        val interaction = remember { MutableInteractionSource() }
        val hovered by interaction.collectIsHoveredAsState()
        val activate by rememberUpdatedState(onClick)
        val pointer = if (enabled) {
            Modifier.hoverable(interaction).pointerInput(interaction) {
                detectTapGestures(
                    onPress = { position ->
                        val press = PressInteraction.Press(position)
                        interaction.emit(press)
                        interaction.emit(if (tryAwaitRelease()) PressInteraction.Release(press) else PressInteraction.Cancel(press))
                    },
                    onTap = { activate() },
                )
            }
        } else {
            Modifier
        }
        Button(
            onClick = onClick,
            modifier = modifier.heightIn(min = if (tv) 52.dp else 48.dp).then(pointer),
            enabled = enabled,
            interactionSource = interaction,
            colors = ButtonDefaults.colors(
                containerColor = if (hovered) Color(0xFF666666) else Color(0xFF333439),
                contentColor = Color.White,
                focusedContainerColor = Color(0xFF888888),
                focusedContentColor = Color.White,
                pressedContainerColor = Color(0xFFAAAAAA),
            ),
            scale = ButtonDefaults.scale(focusedScale = 1f),
        ) {
            Text(stringResource(label), style = if (tv) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleMedium)
        }
    }
}

private class ChannelRequest(val soundtrack: Boolean)

private val ChannelState.isFailure: Boolean
    get() = this == ChannelState.UNAVAILABLE || this == ChannelState.WEBVIEW_UNAVAILABLE

private enum class PlaybackPanel(val title: Int) {
    LIVE(R.string.playback_live_title),
    PAUSED(R.string.playback_paused_title),
    UNAVAILABLE(R.string.playback_error_title),
    WEBVIEW_UNAVAILABLE(R.string.playback_webview_title),
}

private const val CONTROL_TIMEOUT_MS = 8_000L
private val PlaybackColors = darkColorScheme()