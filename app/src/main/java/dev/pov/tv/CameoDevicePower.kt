package dev.pov.tv

import android.app.ActivityManager
import android.content.Context

/**
 * How much the device Cameo runs on can be asked to do.
 *
 * The living-room TVs are modest (four slow cores or fewer, 2 to 3 GB of memory, a busy graphics chip), and
 * Cameo's limits were set for them. A current phone has several times the memory and cores: there Cameo keeps
 * more pictures decoded, loads them on more threads and reads further ahead in a video, instead of holding back
 * for hardware it is not running on. A TV, and any phone no stronger than one, keeps the limits it always had.
 */
internal object CameoDevicePower {
    private const val MB = 1024 * 1024
    private const val GB = 1024L * MB

    /** Decoded pictures kept in memory, as before: a phone's 18 MB and a TV's 40 MB. */
    internal const val PHONE_PICTURES = 18 * MB
    internal const val TV_PICTURES = 40 * MB
    /** A TV with the memory and cores of a current set (the Hisense's MT9689: 4 cores, 2.4 GB) keeps 80 MB. */
    internal const val CAPABLE_TV_PICTURES = 80 * MB
    internal const val MOST_PICTURES = 160 * MB

    private val cores: Int get() = Runtime.getRuntime().availableProcessors()

    /** Threads that fetch and decode artwork. Three, as before, unless the processor has cores to spare. */
    fun pictureThreads(cores: Int = this.cores): Int = if (cores >= 6) (cores - 2).coerceAtMost(6) else 3

    /** Threads for catalogue and account requests. Four, as before, unless the processor has cores to spare. */
    fun workThreads(cores: Int = this.cores): Int = if (cores >= 6) 6 else 4

    /** A phone or tablet with the memory and cores of a current flagship. Never a TV. */
    fun strong(television: Boolean, memoryBytes: Long, cores: Int, lowMemoryDevice: Boolean): Boolean =
        !television && !lowMemoryDevice && memoryBytes >= 6 * GB && cores >= 6

    /**
     * A current TV: at least 2 GB of memory and four cores, not marked as a low-memory device. Cameo does not hold
     * back on it: pictures stay decoded (they live outside the app's own heap) and VLC reads well ahead.
     */
    fun capableTelevision(television: Boolean, memoryBytes: Long, cores: Int, lowMemoryDevice: Boolean): Boolean =
        television && !lowMemoryDevice && memoryBytes >= 2 * GB && cores >= 4

    /** A fifth of what the app may hold on a strong device, within 18 to 160 MB; the old sizes everywhere else. */
    fun pictureCacheBytes(television: Boolean, strong: Boolean, appMemoryBytes: Long, capableTv: Boolean = false): Int = when {
        television && capableTv -> CAPABLE_TV_PICTURES
        television -> TV_PICTURES
        strong -> (appMemoryBytes / 5).coerceIn(PHONE_PICTURES.toLong(), MOST_PICTURES.toLong()).toInt()
        else -> PHONE_PICTURES
    }

    /**
     * How far VLC reads ahead of the picture, in KiB, or null for its own 16 MiB. A strong device keeps 64 MiB
     * ahead, and 128 MiB from 8 GB of memory: seconds of a heavy 4K film, so a dip in the connection is ridden out.
     * A current TV keeps 64 MiB, and 128 MiB from 6 GB (the Meta Quest 3 has 8).
     */
    fun readAheadKiB(strong: Boolean, memoryBytes: Long, capableTv: Boolean = false): Int? = when {
        capableTv -> if (memoryBytes >= 6 * GB) 128 * 1024 else 64 * 1024
        !strong -> null
        memoryBytes >= 8 * GB -> 128 * 1024
        else -> 64 * 1024
    }

    private fun memory(context: Context): Pair<Long, Boolean> = runCatching {
        val manager = context.getSystemService(ActivityManager::class.java)
        val info = ActivityManager.MemoryInfo().also { manager.getMemoryInfo(it) }
        info.totalMem to manager.isLowRamDevice
    }.getOrDefault(0L to true)

    fun strong(context: Context): Boolean {
        val (bytes, low) = memory(context)
        return strong(CameoDevice.isTelevision(context), bytes, cores, low)
    }

    fun capableTelevision(context: Context): Boolean {
        val (bytes, low) = memory(context)
        return capableTelevision(CameoDevice.isTelevision(context), bytes, cores, low)
    }

    fun pictureCacheBytes(context: Context): Int =
        pictureCacheBytes(CameoDevice.isTelevision(context), strong(context), Runtime.getRuntime().maxMemory(), capableTelevision(context))

    /**
     * How much of a film Media3 holds ahead of the picture, in bytes, or null for its own (about 140 MB: some 14
     * seconds of a 4K remux). Where Cameo may hold 448 MB or more (the Meta Quest 3 gives it 512 MB), half of that,
     * up to 256 MB: half a minute of a 4K remux, more than a minute of a 4K encode, so a dip in the Wi-Fi is ridden
     * out instead of pausing the film. Media3 keeps what it reads ahead in the app's own memory, hence the limit.
     */
    fun media3BufferBytes(appMemoryBytes: Long): Int? =
        if (appMemoryBytes < 448L * MB) null else (appMemoryBytes / 2).coerceAtMost(256L * MB).toInt()

    /** How many seconds ahead Media3 reads at most where it holds more ([media3BufferBytes]): its own is 50. */
    internal const val LONG_READ_AHEAD_MS = 120_000

    /** VLC's options: the ones every device gets, and the read-ahead a strong one can afford. */
    fun vlcOptions(context: Context): ArrayList<String> = ArrayList(BASE_VLC).apply {
        readAheadKiB(strong(context), memory(context).first, capableTelevision(context))?.let { add("--prefetch-buffer-size=$it") }
    }

    val BASE_VLC = listOf("--quiet", "--no-video-title-show", "--network-caching=1500")
}
