package dev.pov.tv

import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.os.Build
import dev.pov.tv.data.SourceItem
import kotlin.math.ceil

/**
 * What this device's own video hardware plays without dropping frames, read from its decoders, and whether a
 * version of a film asks for more than that.
 *
 * A version is judged by what its name says: its codec (x265/HEVC, x264/AVC, AV1, VP9), 10-bit colour (HDR, Dolby
 * Vision and Hi10P are 10-bit), its resolution and its frame rate. Where no hardware decoder keeps up at that size
 * and rate, or the device can only decode that codec or that colour depth on its processor, the film stutters
 * however fast it arrives: Play starts such a version only after every version the hardware plays. What a name does
 * not say is never held against a version, and a device that lists no hardware decoders is not judged at all.
 *
 * What the two devices Cameo is tuned for report (their own decoder tables, read 2026-12-06):
 * - the Meta Quest 3 (XR2 Gen 2): HEVC, AV1 and H.264 at 4K up to 240 frames a second, VP9 at 4K 60; HEVC and AV1
 *   up to 160 Mbps, H.264 220, VP9 100, which is more than any film is encoded at; Dolby Vision has its own decoder.
 * - the Hisense (MT9689): HEVC and AV1 at 4K 60, H.264 and VP9 only at 4K 30.
 */
internal object CameoVideoHardware {
    /** The codecs films come in, with the profiles that carry 10-bit pictures (Android's CodecProfileLevel values). */
    enum class Codec(val mime: String, val tenBitProfiles: Set<Int>) {
        // High 10.
        AVC("video/avc", setOf(0x10)),
        // Main 10, Main 10 HDR10, Main 10 HDR10+.
        HEVC("video/hevc", setOf(0x2, 0x1000, 0x2000)),
        // Main 10, Main 10 HDR10, Main 10 HDR10+.
        AV1("video/av01", setOf(0x2, 0x1000, 0x2000)),
        // Profile 2, 3, 2 HDR, 3 HDR, 2 HDR10+, 3 HDR10+.
        VP9("video/x-vnd.on2.vp9", setOf(0x4, 0x8, 0x1000, 0x2000, 0x4000, 0x8000)),
    }

    /** One hardware decoder: whether it takes 10-bit pictures, and the most frames a second it keeps up with at each height. */
    data class Decoder(val codec: Codec, val tenBit: Boolean, val fastest: Map<Int, Int>)

    /** What a version's name says about its picture. Null where it does not say. */
    data class Version(val codec: Codec?, val height: Int?, val fps: Int, val tenBit: Boolean)

    class Device(val decoders: List<Decoder>) {
        fun plays(source: SourceItem): Boolean? = plays(version(source))

        /** False when no hardware decoder here keeps up with [version]; null when its name does not say enough. */
        fun plays(version: Version): Boolean? {
            val codec = version.codec ?: return null
            val height = version.height ?: return null
            // A picture this small decodes on the processor where no hardware decoder takes it.
            if (height <= PROCESSOR_HEIGHT) return null
            return decoders.any { it.codec == codec && (!version.tenBit || it.tenBit) && (it.fastest[height] ?: 0) >= version.fps }
        }
    }

    /** The picture sizes a decoder is asked about, and the frame rates at each. */
    internal val sizes = linkedMapOf(2160 to 3840, 1080 to 1920, 720 to 1280)
    internal val rates = listOf(24, 30, 50, 60, 120)
    /** Films are 24 frames a second and series 24 to 30; a name that gives no rate is taken as 30. */
    internal const val USUAL_FPS = 30
    /** "HFR" films run at 48 or 60. */
    private const val HIGH_FRAME_RATE = 60
    private const val PROCESSOR_HEIGHT = 576

    private fun word(value: String) = Regex("(?<![A-Za-z0-9])(?:$value)(?![A-Za-z0-9])", RegexOption.IGNORE_CASE)
    private val av1 = word("av1")
    private val hevc = word("x265|h[ ._-]?265|hevc")
    private val vp9 = word("vp9")
    private val avc = word("x264|h[ ._-]?264|avc")
    private val tenBit = word("10[ ._-]?bits?|hi10p?|main10|hdr|hdr10|hdr10\\+|hdr10plus|hlg|dv|dovi|dolby[ ._-]?vision")
    private val framesPerSecond = Regex("(?<![0-9])([0-9]{2,3})[ ._-]?fps(?![A-Za-z0-9])", RegexOption.IGNORE_CASE)
    private val highFrameRate = word("hfr")
    private val heights = mapOf("4K" to 2160, "1080p" to 1080, "720p" to 720, "576p" to 576, "480p" to 480, "360p" to 360, "240p" to 240)

    fun version(source: SourceItem): Version {
        val text = source.title + " " + source.detail
        val codec = when {
            av1.containsMatchIn(text) -> Codec.AV1
            hevc.containsMatchIn(text) -> Codec.HEVC
            vp9.containsMatchIn(text) -> Codec.VP9
            avc.containsMatchIn(text) -> Codec.AVC
            else -> null
        }
        val fps = framesPerSecond.find(text)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it in 10..240 }
            ?: if (highFrameRate.containsMatchIn(text)) HIGH_FRAME_RATE else USUAL_FPS
        return Version(codec, heights[CameoSourceQuality.label(source)], fps, tenBit.containsMatchIn(text))
    }

    /** This device's hardware decoders. Null where it lists none (an emulator, a test), so nothing is judged. */
    val device: Device? by lazy { runCatching { read() }.getOrNull()?.takeIf { it.decoders.isNotEmpty() } }

    private fun read(): Device = Device(MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.flatMap { info ->
        // Protected-content decoders are for streaming services' films, never for a file.
        if (info.isEncoder || !hardware(info) || info.name.endsWith(".secure")) return@flatMap emptyList()
        Codec.entries.mapNotNull { codec ->
            val type = info.supportedTypes.firstOrNull { it.equals(codec.mime, ignoreCase = true) } ?: return@mapNotNull null
            val capabilities = runCatching { info.getCapabilitiesForType(type) }.getOrNull() ?: return@mapNotNull null
            val video = capabilities.videoCapabilities ?: return@mapNotNull null
            Decoder(codec, capabilities.profileLevels.any { it.profile in codec.tenBitProfiles },
                sizes.mapValues { (height, width) -> rates.filter { keepsUp(video, width, height, it) }.maxOrNull() ?: 0 })
        }
    })

    private fun hardware(info: MediaCodecInfo): Boolean =
        if (Build.VERSION.SDK_INT >= 29) info.isHardwareAccelerated && !info.isSoftwareOnly
        else !info.name.startsWith("OMX.google.") && !info.name.startsWith("c2.android.")

    /**
     * Whether a decoder keeps up with [width] x [height] at [fps]. Where it publishes measured performance points
     * (Android 10 on) those decide: a point that covers the picture, or the same number of pixels a second at 4K
     * (a decoder measured at 4K 30 plays 1080p at 60). Older devices answer from their declared limits.
     */
    private fun keepsUp(video: MediaCodecInfo.VideoCapabilities, width: Int, height: Int, fps: Int): Boolean {
        if (Build.VERSION.SDK_INT >= 29) {
            val points = video.supportedPerformancePoints
            if (!points.isNullOrEmpty()) {
                val asked = MediaCodecInfo.VideoCapabilities.PerformancePoint(width, height, fps)
                val atFourK = MediaCodecInfo.VideoCapabilities.PerformancePoint(3840, 2160,
                    ceil(fps.toDouble() * width * height / (3840 * 2160)).toInt().coerceAtLeast(1))
                return points.any { it.covers(asked) || it.covers(atFourK) }
            }
        }
        return runCatching { video.areSizeAndRateSupported(width, height, fps.toDouble()) }.getOrDefault(false)
    }
}
