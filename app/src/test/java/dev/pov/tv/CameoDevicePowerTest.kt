package dev.pov.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CameoDevicePowerTest {
    private val mb = 1024 * 1024
    private val gb = 1024L * mb

    @Test fun `the living-room TVs keep exactly the limits they had`() {
        // The Hisense: four cores, 3 GB. The Sony: two cores, 1.5 GB.
        for ((cores, memory) in listOf(4 to 3 * gb, 2 to 3 * gb / 2)) {
            assertFalse(CameoDevicePower.strong(television = true, memoryBytes = memory, cores = cores, lowMemoryDevice = false))
            assertEquals(3, CameoDevicePower.pictureThreads(cores))
            assertEquals(4, CameoDevicePower.workThreads(cores))
            assertEquals(40 * mb, CameoDevicePower.pictureCacheBytes(television = true, strong = false, appMemoryBytes = 256L * mb))
            assertNull(CameoDevicePower.readAheadKiB(strong = false, memoryBytes = memory))
        }
        // Even a TV with a strong chip is still a TV.
        assertFalse(CameoDevicePower.strong(television = true, memoryBytes = 16 * gb, cores = 8, lowMemoryDevice = false))
    }

    @Test fun `a small or older phone keeps the phone limits it had`() {
        assertFalse(CameoDevicePower.strong(television = false, memoryBytes = 4 * gb, cores = 8, lowMemoryDevice = false))
        assertFalse(CameoDevicePower.strong(television = false, memoryBytes = 8 * gb, cores = 4, lowMemoryDevice = false))
        assertFalse(CameoDevicePower.strong(television = false, memoryBytes = 8 * gb, cores = 8, lowMemoryDevice = true))
        assertEquals(18 * mb, CameoDevicePower.pictureCacheBytes(television = false, strong = false, appMemoryBytes = 512L * mb))
    }

    @Test fun `a current flagship is used for what it has`() {
        assertTrue(CameoDevicePower.strong(television = false, memoryBytes = 12 * gb, cores = 8, lowMemoryDevice = false))
        // A fifth of the app's own memory in pictures, never more than 160 MB.
        assertEquals(102 * mb + (2 * mb) / 5, CameoDevicePower.pictureCacheBytes(television = false, strong = true, appMemoryBytes = 512L * mb))
        assertEquals(160 * mb, CameoDevicePower.pictureCacheBytes(television = false, strong = true, appMemoryBytes = 2048L * mb))
        assertEquals(6, CameoDevicePower.pictureThreads(8))
        assertEquals(4, CameoDevicePower.pictureThreads(6))
        assertEquals(6, CameoDevicePower.workThreads(8))
        // 128 MiB read ahead from 8 GB of memory, 64 MiB under that.
        assertEquals(128 * 1024, CameoDevicePower.readAheadKiB(strong = true, memoryBytes = 12 * gb))
        assertEquals(64 * 1024, CameoDevicePower.readAheadKiB(strong = true, memoryBytes = 6 * gb))
    }
}
