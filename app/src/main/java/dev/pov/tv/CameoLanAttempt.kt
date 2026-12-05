package dev.pov.tv

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.net.ServerSocket
import java.net.SocketTimeoutException

/** One user-initiated exchange. Cancelling closes the listener and any authenticated peer. */
internal class CameoLanAttempt(
    context: Context,
    private val purpose: CameoLanLink.Purpose,
) {
    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var closed = false
    @Volatile private var listener: ServerSocket? = null
    @Volatile private var channel: CameoLanLink.Channel? = null
    @Volatile private var worker: Thread? = null
    @Volatile private var pendingTransport: CameoLanLink.PacketTransport? = null
    @Volatile private var usingRelay = false

    fun host(
        onInvite: (String) -> Unit,
        connected: (CameoLanLink.Channel) -> Unit,
        failed: (String) -> Unit,
        relay: CameoWatchRelay.Configuration? = null,
    ) = launch(connected, failed) {
        if (relay != null) {
            require(purpose == CameoLanLink.Purpose.ROOM)
            usingRelay = true
            val hosted = CameoWatchRelay.host(relay)
            main.post { if (!closed) onInvite(hosted.invitation.code()) }
            return@launch authenticateRelay(hosted.transport, hosted.invitation.secret, host = true)
        }
        val (socket, invite) = CameoLanLink.bind(app, purpose)
        listener = socket
        if (closed) { socket.close(); throw InterruptedException() }
        main.post { if (!closed) onInvite(invite.code()) }
        val deadline = SystemClock.elapsedRealtime() + 120_000L
        var failedHandshakes = 0
        try {
            while (!closed && SystemClock.elapsedRealtime() < deadline) {
                try {
                    return@launch CameoLanLink.accept(socket, invite)
                } catch (_: SocketTimeoutException) {
                    if (closed) throw InterruptedException()
                } catch (_: Exception) {
                    failedHandshakes++
                    if (failedHandshakes >= 8) throw IllegalStateException("Too many invalid connection attempts. Open a new invite.")
                }
            }
            throw IllegalStateException("The invite expired. Open a new one to connect.")
        } finally {
            socket.close()
            listener = null
        }
    }

    fun join(code: String, connected: (CameoLanLink.Channel) -> Unit, failed: (String) -> Unit) =
        launch(connected, failed) {
            if (purpose == CameoLanLink.Purpose.ROOM && CameoWatchRelay.isInvite(code)) {
                usingRelay = true
                val invitation = CameoWatchRelay.parse(code)
                authenticateRelay(CameoWatchRelay.join(invitation), invitation.secret, host = false)
            } else CameoLanLink.connect(CameoLanLink.parse(code, purpose))
        }

    private fun authenticateRelay(
        carrier: CameoLanLink.PacketTransport, secret: ByteArray, host: Boolean,
    ): CameoLanLink.Channel {
        pendingTransport = carrier
        return try {
            if (closed) throw InterruptedException()
            CameoLanLink.negotiate(carrier, CameoLanLink.Purpose.ROOM, secret, host).apply {
                setReadTimeout(16_000)
            }
        } catch (error: Exception) {
            carrier.close()
            throw error
        } finally {
            pendingTransport = null
        }
    }

    private fun launch(
        connected: (CameoLanLink.Channel) -> Unit,
        failed: (String) -> Unit,
        establish: () -> CameoLanLink.Channel,
    ) {
        check(worker == null)
        worker = Thread({
            try {
                establish().use { peer ->
                    channel = peer
                    if (!closed) connected(peer)
                }
            } catch (error: Exception) {
                val message = when (error) {
                    is IllegalStateException -> error.message?.take(200) ?: "The devices could not finish connecting."
                    is IllegalArgumentException -> if (usingRelay) "Check the relay invite code." else "Check the invite code and use the same local network."
                    else -> "The other device did not respond or the connection ended."
                }
                main.post { if (!closed) failed(message) }
            } finally {
                channel = null
            }
        }, "Cameo private device connection").apply { isDaemon = true; start() }
    }

    fun close() {
        closed = true
        runCatching { listener?.close() }
        runCatching { channel?.close() }
        runCatching { pendingTransport?.close() }
        worker?.interrupt()
    }

    fun isClosed(): Boolean = closed
}
