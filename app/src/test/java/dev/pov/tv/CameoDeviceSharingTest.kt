package dev.pov.tv

import dev.pov.tv.data.PlaybackIdentity
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.Inet4Address
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class CameoDeviceSharingTest {
    private val secret = ByteArray(16) { (it + 19).toByte() }
    private val privateAddress = InetAddress.getByAddress(byteArrayOf(192.toByte(), 168.toByte(), 1, 40)) as Inet4Address
    private val movie = PlaybackIdentity("tt3646944", "movie", "Crimson Bow and Arrow")

    @Test fun inviteIsPrivateAndSpecificToItsPurpose() {
        val original = CameoLanLink.Invite(CameoLanLink.Purpose.LIBRARY, privateAddress, 28_420, secret)
        val parsed = CameoLanLink.parse(original.code().lowercase(), CameoLanLink.Purpose.LIBRARY)
        assertEquals(original.port, parsed.port)
        assertEquals(original.address, parsed.address)
        assertArrayEquals(secret, parsed.secret)
        assertThrows(IllegalArgumentException::class.java) {
            CameoLanLink.parse(original.code(), CameoLanLink.Purpose.ROOM)
        }
        val public = original.copy(address = InetAddress.getByAddress(byteArrayOf(1, 1, 1, 1)) as Inet4Address)
        assertThrows(IllegalArgumentException::class.java) {
            CameoLanLink.parse(public.code(), CameoLanLink.Purpose.LIBRARY)
        }
    }

    @Test fun peersWithSameSecretUseDirectionalEncryptedTransport() {
        val worker = Executors.newSingleThreadExecutor()
        val address = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
        try {
            ServerSocket(0, 1, address).use { listener ->
                val invite = CameoLanLink.Invite(CameoLanLink.Purpose.ROOM, privateAddress, listener.localPort, secret)
                val host = worker.submit {
                    listener.accept().use { socket ->
                        CameoLanLink.negotiate(socket, invite, host = true).use { peer ->
                            assertArrayEquals("client message".toByteArray(), peer.read())
                            peer.send("host reply".toByteArray())
                        }
                    }
                }
                Socket(address, listener.localPort).use { socket ->
                    CameoLanLink.negotiate(socket, invite, host = false).use { peer ->
                        peer.send("client message".toByteArray())
                        assertArrayEquals("host reply".toByteArray(), peer.read())
                    }
                }
                host.get(5, TimeUnit.SECONDS)
            }
        } finally { worker.shutdownNow() }
    }

    @Test fun differentSecretsCannotCompleteHandshake() {
        val worker = Executors.newSingleThreadExecutor()
        val address = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
        try {
            ServerSocket(0, 1, address).use { listener ->
                val invite = CameoLanLink.Invite(CameoLanLink.Purpose.LIBRARY, privateAddress, listener.localPort, secret)
                val host = worker.submit<Boolean> {
                    listener.accept().use { socket ->
                        runCatching { CameoLanLink.negotiate(socket, invite, host = true) }.isFailure
                    }
                }
                val wrong = invite.copy(secret = ByteArray(16) { 12 })
                Socket(address, listener.localPort).use { socket ->
                    assertTrue(runCatching { CameoLanLink.negotiate(socket, wrong, host = false) }.isFailure)
                }
                assertTrue(host.get(5, TimeUnit.SECONDS))
            }
        } finally { worker.shutdownNow() }
    }

    @Test fun portableCatalogRoundTripExcludesPrivateFieldsAndKeepsDeletion() {
        val media = movie.toJson().put("url", "https://example.invalid/private-url").put("token", "fixture-secret")
        val writer = "0040506e-62ac-45f5-8a27-fdd6878ffcde"
        val top = CameoSharedCatalog.Record(CameoSharedCatalog.Kind.WATCHLIST, CameoSharedCatalog.key(movie), 4, writer, media)
        val checked = CameoSharedCatalog.parse(CameoSharedCatalog.encode(listOf(top))).single()
        val value = requireNotNull(checked.value)
        assertFalse(value.has("url"))
        assertFalse(value.has("token"))
        assertEquals(movie, CameoSharedCatalog.identity(value))
        val deletion = top.copy(clock = 5, value = null)
        assertNull(CameoSharedCatalog.merge(listOf(checked), listOf(deletion)).single().value)
        assertNull(CameoSharedCatalog.identity(movie.copy(catalogNamespace = "independent-addon")))
        assertNull(CameoSharedCatalog.playlist(CameoPlaylist(writer, "Files", listOf(
            CameoLibraryEntry("local:fixture", "fixture", "local", "content://fixture/file"),
        ))))
        assertThrows(IllegalArgumentException::class.java) {
            CameoSharedCatalog.readObject(("{\"value\":" + "[".repeat(30) + "0" + "]".repeat(30) + "}").toByteArray())
        }
    }

    @Test fun profileOnlySyncCannotChangeSharedHouseholdPlaylists() {
        class Memory : CameoLibraryStorage {
            var data = "{}"
            override fun read() = data
            override fun write(value: String) { data = value }
        }
        val household = Memory()
        val default = CameoLibraryStore(household)
        val other = CameoLibraryStore(household, Memory())
        val playlist = default.createPlaylist("Household playlist")
        default.addToPlaylist(playlist, CameoSharedCatalog.entry(movie))
        other.applyPeerCatalog(listOf(movie), null)

        assertEquals(playlist, other.playlists().single().id)
        assertEquals(movie, other.playlists().single().entries.single().identity)
        assertEquals(movie, other.watchlist().single().identity)
        assertTrue(default.watchlist().isEmpty())
    }

    @Test fun relayInviteRoundTripRequiresAnHttpsOrigin() {
        val endpoint = "https://relay.example.invalid:8443"
        val room = "x".repeat(22)
        val guest = "y".repeat(43)
        val invite = CameoWatchRelay.Invitation(endpoint, room, guest, secret)
        val parsed = CameoWatchRelay.parse(invite.code())
        assertEquals(endpoint, parsed.endpoint)
        assertEquals(room, parsed.room)
        assertEquals(guest, parsed.guestToken)
        assertArrayEquals(secret, parsed.secret)
        listOf("http://relay.example.invalid", "https://person@relay.example.invalid",
            "https://relay.example.invalid/?token=fixture", "https://relay.example.invalid/path").forEach { invalid ->
            assertThrows(IllegalArgumentException::class.java) { CameoWatchRelay.origin(invalid) }
        }
    }

    @Test fun packetTransportKeepsRoomTextEncryptedBetweenBothPeers() {
        val worker = Executors.newSingleThreadExecutor()
        val forward = java.util.concurrent.ArrayBlockingQueue<ByteArray>(8)
        val reverse = java.util.concurrent.ArrayBlockingQueue<ByteArray>(8)
        val observed = java.util.concurrent.CopyOnWriteArrayList<ByteArray>()
        fun pipe(
            outgoing: java.util.concurrent.BlockingQueue<ByteArray>,
            incoming: java.util.concurrent.BlockingQueue<ByteArray>,
        ) = object : CameoLanLink.PacketTransport {
            override fun writeHello(bytes: ByteArray) = writePacket(bytes)
            override fun readHello(size: Int) = readPacket().also { assertEquals(size, it.size) }
            override fun writePacket(bytes: ByteArray) {
                observed.add(bytes.copyOf())
                assertTrue(outgoing.offer(bytes, 3, TimeUnit.SECONDS))
            }
            override fun readPacket(): ByteArray = requireNotNull(incoming.poll(3, TimeUnit.SECONDS))
            override fun setReadTimeout(ms: Int) = Unit
            override fun close() = Unit
        }
        val roomText = "Fixture room: a private title"
        try {
            val host = worker.submit {
                val transport = pipe(reverse, forward)
                CameoLanLink.negotiate(transport, CameoLanLink.Purpose.ROOM, secret, host = true).use { channel ->
                    assertEquals(roomText, String(channel.read(), Charsets.UTF_8))
                    channel.send("clock:14000".toByteArray())
                }
            }
            val guest = pipe(forward, reverse)
            CameoLanLink.negotiate(guest, CameoLanLink.Purpose.ROOM, secret, host = false).use { channel ->
                channel.send(roomText.toByteArray())
                assertEquals("clock:14000", String(channel.read(), Charsets.UTF_8))
            }
            host.get(5, TimeUnit.SECONDS)
            assertTrue(observed.none { String(it, Charsets.UTF_8).contains(roomText) })
            assertTrue(observed.none { String(it, Charsets.UTF_8).contains("clock:14000") })
        } finally {
            worker.shutdownNow()
        }
    }

    @Test fun roomChecksExactEpisodeAndComparableRuntime() {
        val first = PlaybackIdentity("tt3333456", "series", "Fixture Show", 1, 2)
        assertTrue(CameoSharedCatalog.same(first, first.copy(title = "Translated title")))
        assertFalse(CameoSharedCatalog.same(first, first.copy(episode = 3)))
        assertFalse(CameoSharedCatalog.same(first, first.copy(catalogNamespace = "another-addon")))
        assertTrue(CameoWatchRoom.canFollow(90_000L, 90_600L))
        assertFalse(CameoWatchRoom.canFollow(600_000L, 620_000L))
        assertFalse(CameoWatchRoom.canFollow(90_000L, -1))
    }
}
