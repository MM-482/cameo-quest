package dev.pov.tv

import android.content.res.AssetFileDescriptor
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import android.view.View
import java.io.FileDescriptor
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

/** Shares one decoder between the seek bar and filmstrip and only opens local video descriptors. */
internal class CameoLocalPreviewFrames(private val host: View) {
    private val app = host.context.applicationContext
    @Volatile private var revision = 0L

    fun cancel() { revision++ }

    fun request(uri: Uri, positions: List<Long>, width: Int, receive: (Long, Bitmap?) -> Unit) {
        val times = positions.distinct().take(MAX_FRAMES)
        if (times.isEmpty() || !allowsSource(uri)) return
        val ticket = ++revision
        val frameWidth = width.coerceIn(1, MAX_FRAME_WIDTH)
        fun current() = ticket == revision
        fun post(time: Long, frame: Bitmap?) {
            if (!current()) {
                frame?.recycle()
                return
            }
            main.post {
                if (current() && host.isAttachedToWindow) receive(time, frame) else frame?.recycle()
            }
        }

        decoder.execute {
            if (!current()) return@execute
            val deadline = SystemClock.elapsedRealtime() + MAX_JOB_MS
            var index = 0
            val reader = MediaMetadataRetriever()
            try {
                app.contentResolver.openAssetFileDescriptor(uri, "r")?.use { asset ->
                    if (!current() || !setLocalVideo(reader, asset)) return@use
                    while (index < times.size && current() && SystemClock.elapsedRealtime() < deadline) {
                        val time = times[index++]
                        post(time, runCatching { decode(reader, time, frameWidth) }.getOrNull())
                    }
                }
            } catch (_: Exception) {
                // A missing, unsupported or unreadable file still has a time-only preview.
            } finally {
                runCatching { reader.release() }
            }
            while (index < times.size && current()) post(times[index++], null)
        }
    }

    companion object {
        private const val MAX_FRAMES = 5
        private const val MAX_FRAME_WIDTH = 384
        private const val MAX_JOB_MS = 2_000L
        private const val MAX_INPUT_PIXELS = 2_073_600L
        private val localDocumentAuthorities = setOf("com.android.externalstorage.documents", "com.android.providers.media.documents")
        private val mediaCollections = setOf("video", "file", "downloads")
        private val mediaVolumes = setOf("internal", "external", "external_primary")
        private val removableVolume = Regex("[A-Fa-f0-9]{4}-[A-Fa-f0-9]{4}")
        private val main = Handler(Looper.getMainLooper())
        private val decoder = ThreadPoolExecutor(1, 1, 10, TimeUnit.SECONDS, ArrayBlockingQueue(1),
            { work -> Thread(work, "Cameo local previews").apply { isDaemon = true } },
            ThreadPoolExecutor.DiscardOldestPolicy(),
        ).apply { allowCoreThreadTimeOut(true) }

        internal fun allowsSource(uri: Uri): Boolean {
            if (!uri.isHierarchical) return false
            return when (uri.scheme) {
                "file" -> uri.authority.isNullOrEmpty() && uri.path?.startsWith('/') == true
                "content" -> uri.authority in localDocumentAuthorities || isLocalMediaStoreItem(uri)
                else -> false
            }
        }

        private fun isLocalMediaStoreItem(uri: Uri): Boolean {
            if (uri.authority != "media") return false
            val path = uri.pathSegments
            if (path.size < 3 || path[1] !in mediaCollections) return false
            return path[0] in mediaVolumes || removableVolume.matches(path[0])
        }

        private fun setLocalVideo(reader: MediaMetadataRetriever, asset: AssetFileDescriptor): Boolean {
            val fd = asset.fileDescriptor
            val stat = Os.fstat(fd)
            val offset = asset.startOffset
            if (!OsConstants.S_ISREG(stat.st_mode) || offset < 0L || stat.st_size - offset < 12L) return false
            val length = if (asset.declaredLength == AssetFileDescriptor.UNKNOWN_LENGTH) stat.st_size - offset
                else asset.declaredLength
            if (length !in 12L..(stat.st_size - offset) || !isVideoContainer(fd, offset)) return false
            reader.setDataSource(fd, offset, length)
            val width = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toLongOrNull() ?: return false
            val height = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toLongOrNull() ?: return false
            return width > 0L && height > 0L && width <= MAX_INPUT_PIXELS / height
        }

        private fun isVideoContainer(fd: FileDescriptor, offset: Long): Boolean {
            val header = ByteArray(12)
            if (Os.pread(fd, header, 0, header.size, offset) != header.size) return false
            fun fourcc(at: Int) = String(header, at, 4, Charsets.US_ASCII)
            return fourcc(4) in setOf("ftyp", "moov", "mdat", "wide") ||
                (header[0] == 0x1A.toByte() && header[1] == 0x45.toByte() &&
                    header[2] == 0xDF.toByte() && header[3] == 0xA3.toByte()) ||
                (fourcc(0) == "RIFF" && fourcc(8) == "AVI ") || fourcc(0) == "OggS"
        }

        private fun decode(reader: MediaMetadataRetriever, timeMs: Long, width: Int): Bitmap? {
            val timeUs = timeMs.coerceIn(0L, Long.MAX_VALUE / 1_000L) * 1_000L
            val height = (width * 9 / 16).coerceAtLeast(1)
            if (Build.VERSION.SDK_INT >= 27) {
                return reader.getScaledFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, width, height)
            }
            val frame = reader.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC) ?: return null
            val shrink = minOf(1.0, width.toDouble() / frame.width, height.toDouble() / frame.height)
            if (shrink == 1.0) return frame
            val scaledWidth = (frame.width * shrink).roundToInt().coerceAtLeast(1)
            val scaledHeight = (frame.height * shrink).roundToInt().coerceAtLeast(1)
            return Bitmap.createScaledBitmap(frame, scaledWidth, scaledHeight, true).also { if (it !== frame) frame.recycle() }
        }
    }
}
