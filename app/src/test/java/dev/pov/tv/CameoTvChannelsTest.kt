package dev.pov.tv

import dev.pov.tv.data.MediaItemData
import dev.pov.tv.data.PlaybackIdentity
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class CameoTvChannelsTest {
    private class Memory : CameoLibraryStorage {
        var value = "[]"
        override fun read() = value
        override fun write(value: String) { this.value = value }
    }
    private val first = CameoLibraryEntry.catalog(MediaItemData("tt1234501", "movie", "Film one", runtime = "90 min"))
    private val episode = CameoLibraryEntry.catalog(MediaItemData("tt1234502", "series", "Series"), PlaybackIdentity("tt1234502", "series", "Series", 2, 3))
    private val playlist = CameoPlaylist("manual-list", "Evening films", listOf(first, episode))

    @Test fun `schedule uses real slot boundaries and loops without changing entry order`() {
        val store = CameoTvChannelStore(Memory())
        val channel = store.create(playlist, unknownMinutes = 30, nowMs = 1_000)
        assertEquals(listOf(90 * 60_000L, 30 * 60_000L), channel.durationsMs)
        val schedule = CameoTvChannelSchedule(channel, playlist)
        val before = schedule.programmes(1_000 + 90 * 60_000L - 1)
        assertEquals(first.id, before.first().entry.id)
        val boundary = 1_000 + 90 * 60_000L
        val programmes = schedule.programmes(boundary, 4)
        assertEquals(listOf(episode.id, first.id, episode.id, first.id), programmes.map { it.entry.id })
        assertEquals(boundary, programmes.first().startMs)
        assertEquals(0L, programmes.first().elapsed(boundary))
        assertEquals(programmes[0].endMs, programmes[1].startMs)
        assertEquals(first.id, schedule.programmes(1_000 + 120 * 60_000L, 1).single().entry.id)
    }

    @Test fun `join live is evaluated at launch and never seeks another episode profile or changed playlist`() {
        val store = CameoTvChannelStore(Memory())
        val channel = store.create(playlist, 30, nowMs = 0)
        val schedule = CameoTvChannelSchedule(channel, playlist)
        val start = 90 * 60_000L
        val live = schedule.tune(start + 10_000, true, "default")
        val identity = requireNotNull(episode.identity)
        assertEquals(25_000L, live.positionForPlayback("resolved-source", identity, "default", playlist, start + 25_000))
        assertNull(live.positionForPlayback("resolved-source", identity.copy(episode = 4), "default", playlist, start + 25_000))
        assertThrows(IllegalStateException::class.java) { live.positionForPlayback("source", identity, "other", playlist, start + 25_000) }
        assertThrows(IllegalStateException::class.java) { live.positionForPlayback("source", identity, "default", playlist.copy(entries = playlist.entries.reversed()), start + 25_000) }
        assertThrows(IllegalStateException::class.java) { live.positionForPlayback("source", identity, "default", playlist, start + 30 * 60_000L) }
        val beginning = schedule.tune(start + 10_000, false, "default")
        assertEquals(0L, beginning.positionForPlayback("source", identity, "default", playlist, start + 20_000))
    }

    @Test fun `channel references persist without copying file addresses and stale playlist schedules require rebuilding`() {
        val memory = Memory()
        val store = CameoTvChannelStore(memory)
        val local = CameoLibraryEntry("local:fixture", "Local film", "local", "content://private.provider/private-path")
        val source = playlist.copy(entries = listOf(local))
        val channel = store.create(source, 60, nowMs = 1_000)
        assertFalse(memory.value.contains("content://"))
        assertFalse(memory.value.contains("private-path"))
        assertEquals(listOf(channel), CameoTvChannelStore(memory).list())
        val tune = CameoTvChannelSchedule(channel, source).tune(2_000, true, "default")
        assertNull(tune.positionForPlayback("local:other", null, "default", source, 3_000))
        assertEquals(2_000L, tune.positionForPlayback(local.id, null, "default", source, 3_000))
        val changed = source.copy(entries = listOf(local, local.copy(id = "local:second")))
        assertThrows(IllegalArgumentException::class.java) { CameoTvChannelSchedule(channel, changed) }
        store.rebuild(channel.id, changed, 30, 10_000)
        assertEquals(2, CameoTvChannelSchedule(store.list().single(), changed).programmes(10_000, 2).size)
        store.remove(channel.id)
        assertTrue(store.list().isEmpty())
    }

    @Test fun `whole shows and damaged schedules are rejected and runtime parsing stays explicit`() {
        val memory = Memory()
        val store = CameoTvChannelStore(memory)
        val wholeShow = CameoLibraryEntry.catalog(MediaItemData("tt1234503", "series", "Whole show"))
        assertThrows(IllegalArgumentException::class.java) { store.create(playlist.copy(entries = listOf(wholeShow)), 30) }
        assertEquals(120 * 60_000L, CameoTvChannelSchedule.runtimeMs("120 minutes"))
        assertNull(CameoTvChannelSchedule.runtimeMs("unknown"))
        assertNull(CameoTvChannelSchedule.runtimeMs("2h 10m"))
        memory.value = "broken"
        assertThrows(IllegalStateException::class.java) { store.list() }
        assertEquals("broken", memory.value)
    }
}
