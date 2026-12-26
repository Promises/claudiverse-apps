package dev.claudiverse.app.ui

import android.content.ContentValues
import android.content.Context
import android.graphics.SurfaceTexture
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Build
import android.provider.MediaStore
import android.view.Surface as VideoSurface
import android.view.TextureView
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.Lifecycle
import dev.claudiverse.app.seat.LocalVideo
import dev.claudiverse.app.seat.VideoRef
import dev.claudiverse.app.seat.VideoState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The videos a message names, under its text: a row to tap, then a picture
 * of the video. [onLoad] fetches one, [onOpen] plays one that is here.
 */
@Composable
fun VideoThumbs(named: List<VideoRef>, state: (VideoRef) -> VideoState?, onLoad: (VideoRef) -> Unit, onOpen: (VideoRef) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        named.forEach { ref ->
            val s = state(ref)
            // Asked for by a tap here: it plays as soon as it has come.
            var wanted by remember(ref) { mutableStateOf(false) }
            LaunchedEffect(s) {
                if (wanted && s is VideoState.Ready) { wanted = false; onOpen(ref) }
                if (s is VideoState.Failed) wanted = false
            }
            val tap = { if (s is VideoState.Ready && s.video.isHere) onOpen(ref) else { wanted = true; onLoad(ref) } }
            val name = ref.path.substringAfterLast('/')
            val thumb = (s as? VideoState.Ready)?.video?.thumb
            if (thumb != null) Box(contentAlignment = Alignment.Center, modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClickLabel = "Play", onClick = tap)) {
                Image(thumb.asImageBitmap(), contentDescription = "Video $name", contentScale = ContentScale.Fit, modifier = Modifier.heightIn(max = 220.dp).widthIn(max = 260.dp))
                Icon(Icons.Filled.PlayArrow, contentDescription = null, tint = Color.White, modifier = Modifier.size(48.dp).background(Color.Black.copy(alpha = 0.55f), CircleShape).padding(8.dp))
            } else VideoRow(name, s, tap)
        }
    }
}

@Composable
private fun VideoRow(name: String, s: VideoState?, onTap: () -> Unit) {
    val loading = s as? VideoState.Loading
    Row(
        Modifier.clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceVariant)
            .clickable(enabled = loading == null, onClickLabel = "Play", onClick = onTap).padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        val total = loading?.total
        val done = loading?.done
        when {
            loading == null -> Icon(Icons.Filled.Movie, contentDescription = null, modifier = Modifier.size(22.dp))
            done != null && total != null && total > 0 -> CircularProgressIndicator({ done.toFloat() / total }, Modifier.size(22.dp), strokeWidth = 2.dp)
            else -> CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
        }
        Column {
            Text(name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
            Text(
                when (s) {
                    is VideoState.Loading -> if (done == null) "Getting it from the machine…" else "Downloading…"
                    is VideoState.Failed -> "Not loaded: ${s.why}. Tap to try again"
                    is VideoState.Ready, null -> "Tap to play"
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (s is VideoState.Failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * One video over the screen, on the image viewer's backdrop. It starts by
 * itself; a tap on it pauses and goes on. The close button or Back closes it.
 */
@Composable
fun VideoViewer(video: LocalVideo, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // Turning the phone makes all this anew: it goes on where it was.
    var at by rememberSaveable { mutableIntStateOf(0) }
    var paused by rememberSaveable { mutableStateOf(false) }
    val player = remember(video) { VideoPlayer(context, video.file.path, at, paused) }
    LaunchedEffect(player.position, player.playing, player.ready) { if (player.ready) { at = player.position; paused = !player.playing } }
    DisposableEffect(player) { onDispose { player.release() } }
    // Out of sight it stops; but not for good when the phone is only being turned.
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { player.pause() }
    LaunchedEffect(player.playing) {
        while (player.playing) { player.tick(); delay(100) }
    }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Box(
            Modifier.fillMaxSize().background(Color.Black)
                .clickable(remember { MutableInteractionSource() }, indication = null, onClickLabel = if (player.playing) "Pause" else "Play") { player.toggle() },
            contentAlignment = Alignment.Center,
        ) {
            val error = player.error
            if (error != null) Text(error, color = Color.White, modifier = Modifier.padding(24.dp))
            else AndroidView(
                factory = { c -> TextureView(c).also { it.surfaceTextureListener = player } },
                update = { it.keepScreenOn = player.playing },
                modifier = if (player.ratio > 0f) Modifier.aspectRatio(player.ratio) else Modifier.fillMaxSize(),
            )
            if (!player.playing && player.ready) Icon(
                Icons.Filled.PlayArrow, contentDescription = null, tint = Color.White,
                modifier = Modifier.size(72.dp).background(Color.Black.copy(alpha = 0.55f), CircleShape).padding(12.dp),
            )
            Row(
                Modifier.align(Alignment.TopCenter).fillMaxWidth().background(Color.Black.copy(alpha = 0.55f)).statusBarsPadding().padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onClose) { Icon(Icons.Filled.Close, contentDescription = "Close", tint = Color.White) }
                Text(video.name, color = Color.White, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.MiddleEllipsis, modifier = Modifier.weight(1f))
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) IconButton(onClick = {
                    scope.launch {
                        val saved = withContext(Dispatchers.IO) { saveVideo(context, video) }
                        Toast.makeText(context, if (saved) "Saved to Movies" else "Not saved", Toast.LENGTH_SHORT).show()
                    }
                }) { Icon(Icons.Filled.Download, contentDescription = "Save", tint = Color.White) }
            }
            if (player.ready) Row(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Color.Black.copy(alpha = 0.55f)).navigationBarsPadding().padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = player::toggle) {
                    Icon(if (player.playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, contentDescription = if (player.playing) "Pause" else "Play", tint = Color.White)
                }
                // A recording that was streamed to its file does not say how long it is, and cannot be searched.
                if (player.length > 0) {
                    var drag by remember { mutableFloatStateOf(-1f) }
                    Slider(
                        value = if (drag >= 0f) drag else player.position.toFloat().coerceAtMost(player.length.toFloat()),
                        onValueChange = { drag = it },
                        onValueChangeFinished = { player.seek(drag.toInt()); drag = -1f },
                        valueRange = 0f..player.length.toFloat(),
                        modifier = Modifier.weight(1f).padding(horizontal = 4.dp),
                    )
                    Text("${clock(if (drag >= 0f) drag.toInt() else player.position)} / ${clock(player.length)}", color = Color.White, style = MaterialTheme.typography.labelMedium)
                } else Text(clock(player.position), color = Color.White, style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

/** 75_300 ms is "1:15". */
internal fun clock(ms: Int): String = "%d:%02d".format(ms / 60_000, ms / 1_000 % 60)

/**
 * Android's own player, for one file on this phone. It decodes webm (VP8, VP9,
 * with Vorbis or Opus) by itself, so no player library is needed. All on the
 * main thread, where Compose reads it.
 */
private class VideoPlayer(context: Context, private val path: String, private val startAt: Int, startPaused: Boolean) : TextureView.SurfaceTextureListener {
    private val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    /** Another app took the sound, a call for example. */
    private val focus = AudioManager.OnAudioFocusChangeListener { if (it == AudioManager.AUDIOFOCUS_LOSS || it == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) pause() }
    private var hasSound = false
    /** Not to begin when it is ready: it was paused before the phone was turned, or the app was left meanwhile. */
    private var held = startPaused
    private val media = MediaPlayer()
    private var surface: VideoSurface? = null
    private var started = false
    private var released = false

    var ready by mutableStateOf(false)
        private set
    var playing by mutableStateOf(false)
        private set
    var position by mutableIntStateOf(0)
        private set
    /** 0 when the file does not say. */
    var length by mutableIntStateOf(0)
        private set
    /** Width by height, 0 until known. */
    var ratio by mutableFloatStateOf(0f)
        private set
    var error by mutableStateOf<String?>(null)
        private set

    private fun start() {
        started = true
        try {
            media.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build())
            media.setOnVideoSizeChangedListener { _, w, h -> if (w > 0 && h > 0) ratio = w.toFloat() / h }
            media.setOnPreparedListener {
                ready = true
                length = it.duration.coerceAtLeast(0)
                hasSound = runCatching { it.trackInfo.any { t -> t.trackType == MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_AUDIO } }.getOrDefault(true)
                if (startAt in 1 until length) seek(startAt)
                if (!held) play()
            }
            media.setOnCompletionListener { stopped(); if (length > 0) position = length }
            media.setOnErrorListener { _, _, _ -> fail(); true }
            media.setDataSource(path)
            media.prepareAsync()
        } catch (_: Exception) {
            fail()
        }
    }

    private fun fail() {
        stopped()
        ready = false
        error = "This phone cannot play this video. You can still save it."
    }

    /** Music in another app stops while a clip with sound plays, and goes on after it. A silent clip leaves it alone. During a call the sound is not given: then it plays without. */
    @Suppress("DEPRECATION") // The newer calls need Android 8.
    private fun play() {
        val given = !hasSound || audio.requestAudioFocus(focus, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        val volume = if (given) 1f else 0f
        media.setVolume(volume, volume)
        media.start()
        playing = true
    }

    @Suppress("DEPRECATION")
    private fun stopped() {
        playing = false
        audio.abandonAudioFocus(focus)
    }

    fun pause() {
        held = true
        if (playing) { media.pause(); stopped() }
    }
    /** From its end it starts over: that is what the player's start does then. */
    fun toggle() { if (ready) { if (playing) pause() else play() } }
    fun seek(ms: Int) { if (ready) { media.seekTo(ms); position = ms } }
    fun tick() { if (ready && playing) position = media.currentPosition }
    fun release() { if (!released) { released = true; ready = false; stopped(); media.release(); surface?.release() } }

    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
        if (released) return
        surface?.release()
        surface = VideoSurface(texture).also(media::setSurface)
        if (!started) start()
    }

    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) = Unit
    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
        if (!released) media.setSurface(null)
        return true
    }
    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit
}

/** Into Movies/Claudiverse through MediaStore, as it is: no storage permission needed from Android 10. */
private fun saveVideo(context: Context, video: LocalVideo): Boolean = runCatching {
    val values = ContentValues().apply {
        put(MediaStore.Video.Media.DISPLAY_NAME, video.name)
        put(MediaStore.Video.Media.MIME_TYPE, video.mediaType)
        put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/Claudiverse")
    }
    val uri = context.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values) ?: return false
    val written = runCatching { context.contentResolver.openOutputStream(uri)!!.use { out -> video.file.inputStream().use { it.copyTo(out) } } }
    // Not half a video, nor an empty one, in the gallery.
    if (written.isFailure) context.contentResolver.delete(uri, null, null)
    written.isSuccess
}.getOrDefault(false)
