package dev.claudiverse.app.seat

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import dev.claudiverse.core.Api
import dev.claudiverse.core.ApiException
import dev.claudiverse.core.SeatMedia
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.io.asSink
import kotlinx.io.buffered
import java.io.File

/** A video a seat named, as far as it has come to this phone. */
sealed interface VideoState {
    /** [done] of [total] bytes; null while the machine still sends it to the server. */
    data class Loading(val done: Long?, val total: Long?) : VideoState
    data class Ready(val video: LocalVideo) : VideoState
    data class Failed(val why: String) : VideoState
}

/**
 * A video as one message names it. A seat that makes a clip anew under the
 * same name says so in a new message, and that one must not show the old clip.
 */
data class VideoRef(val seatId: Long, val messageKey: String, val path: String)

/** A video on this phone, with a picture of it when one could be made. */
class LocalVideo(val file: File, val name: String, val mediaType: String, val thumb: Bitmap?) {
    /** Android empties caches when the phone is short of space, also while the app runs: then it is fetched again. */
    val isHere: Boolean get() = file.isFile
}

/**
 * Videos that seats name in their messages. Nothing is fetched before the
 * operator asks for it: a clip is megabytes, and most are only mentioned.
 * Files are kept by the server's id, which is that of the content, in the
 * app's cache; the least recently opened go when they are too many.
 */
class SeatVideos(context: Context, private val api: Api, private val scope: CoroutineScope) {
    private val folder = File(context.cacheDir, "videos")
    private val states = MutableStateFlow<Map<VideoRef, VideoState>>(emptyMap())
    val all: StateFlow<Map<VideoRef, VideoState>> = states.asStateFlow()
    /** What is on its way; ended at a sign-out. */
    private var loads = SupervisorJob(scope.coroutineContext[Job])

    /** Fetch what is at the path now, on the seat's machine; bytes that are here already are not downloaded again. */
    fun load(ref: VideoRef) {
        if (states.value[ref] is VideoState.Loading) return
        val mine = loads
        fun show(s: VideoState) = states.update { if (mine.isActive) it + (ref to s) else it }
        show(VideoState.Loading(null, null))
        scope.launch(mine + Dispatchers.IO) {
            try {
                val media = api.seatMedia(ref.seatId, ref.path)
                if (!media.mediaType.startsWith("video/")) throw ApiException("It is not a video, but ${media.mediaType.ifEmpty { "something unknown" }}")
                val file = fetch(media) { done -> show(VideoState.Loading(done, media.size)) }
                show(VideoState.Ready(LocalVideo(file, media.name.ifBlank { ref.path.substringAfterLast('/') }, media.mediaType, picture(file))))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                show(VideoState.Failed(e.message?.substringAfter("HTTP ")?.replace(Regex("^\\d{3}: "), "") ?: "not loaded"))
            }
        }
    }

    /** Sign-out: whoever signs in next may be somebody else. */
    fun clear() {
        val before = loads
        loads = SupervisorJob(scope.coroutineContext[Job])
        before.cancel()
        states.value = emptyMap()
        // Once the last of them has let go of its file, or it would leave one behind.
        scope.launch(Dispatchers.IO) { before.join(); folder.listFiles()?.forEach { it.delete() } }
    }

    private suspend fun fetch(media: SeatMedia, progress: (Long) -> Unit): File {
        folder.mkdirs()
        val file = File(folder, media.url.substringAfterLast('/').filter { it.isLetterOrDigit() || it == '-' || it == '_' })
        if (file.isFile && (media.size == null || file.length() == media.size)) return file.also { it.setLastModified(System.currentTimeMillis()) }
        // Under another name until it is whole: a broken download must not pass for the video.
        val part = File.createTempFile("part", null, folder)
        try {
            var shown = 0L
            part.outputStream().asSink().buffered().use { sink ->
                api.download(media.url, sink) { done -> if (done - shown >= PROGRESS_STEP) { shown = done; progress(done) } }
            }
            if (media.size != null && part.length() != media.size) throw ApiException("The download was cut off")
            if (!part.renameTo(file)) throw ApiException("The video could not be kept on this phone")
        } finally {
            part.delete()
        }
        videosToDrop(folder.listFiles().orEmpty().filter { it != file }.map { Triple(it, it.length(), it.lastModified()) }, MAX_BYTES - file.length()).forEach { it.delete() }
        return file
    }

    /**
     * From the middle: the first picture of a recording is often blank. Of a
     * webm Android gives only key frames, seconds apart, whichever it is asked
     * for (measured on Android 16), so a short clip still shows its first.
     */
    private fun picture(file: File): Bitmap? = runCatching {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(file.path)
            val middle = (r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0) * 1_000 / 2
            val full = r.getFrameAtTime(middle) ?: r.getFrameAtTime(0) ?: return null
            val scale = THUMB_SIDE.toFloat() / maxOf(full.width, full.height)
            if (scale >= 1f) full else Bitmap.createScaledBitmap(full, (full.width * scale).toInt().coerceAtLeast(1), (full.height * scale).toInt().coerceAtLeast(1), true)
        } finally {
            r.release()
        }
    }.getOrNull()

    private companion object {
        const val PROGRESS_STEP = 128 * 1024L
        const val MAX_BYTES = 200L * 1024 * 1024
        const val THUMB_SIDE = 720
    }
}

/** Of files with their size and when they were last opened, the oldest to delete so that the rest is within [limit]. */
internal fun <T> videosToDrop(files: List<Triple<T, Long, Long>>, limit: Long): List<T> {
    var left = limit
    return files.sortedByDescending { it.third }.mapNotNull { (file, size, _) ->
        left -= size
        file.takeIf { left < 0 }
    }
}
