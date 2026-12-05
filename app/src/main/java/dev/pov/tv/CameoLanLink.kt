package dev.pov.tv

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** An invitation is a disposable 128-bit secret, not an account password or playback URL. */
internal object CameoLanLink {
    enum class Purpose(val code: String, val wire: Int) { LIBRARY("CS1", 1), ROOM("CW1", 2) }

    data class Invite(val purpose: Purpose, val address: Inet4Address, val port: Int, val secret: ByteArray) {
        fun code(): String {
            val payload = ByteBuffer.allocate(22).put(address.address).putShort(port.toShort()).put(secret).array()
            return purpose.code + "-" + encode(payload).chunked(4).joinToString("-")
        }
    }

    private val random = SecureRandom()
    private val protocol = "CAMEO-LAN-1".toByteArray(Charsets.US_ASCII)
    private const val alphabet = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"
    internal const val MAX_MESSAGE = 262_144

    fun parse(raw: String, purpose: Purpose): Invite {
        require(raw.length <= 120)
        val normalized = raw.uppercase(Locale.ROOT).filterNot { it == '-' || it.isWhitespace() }
        require(normalized.startsWith(purpose.code) && normalized.length == 39) { "Enter a valid Cameo invite code." }
        val values = decode(normalized.drop(3))
        val input = ByteBuffer.wrap(values)
        val address = ByteArray(4).also { input.get(it) }
        val port = input.short.toInt() and 0xffff
        val secret = ByteArray(16).also { input.get(it) }
        require(privateAddress(address) && port in 1024..65535) { "This invite does not point to a private local network." }
        return Invite(purpose, InetAddress.getByAddress(address) as Inet4Address, port, secret)
    }

    fun bind(context: Context, purpose: Purpose): Pair<ServerSocket, Invite> {
        val manager = requireNotNull(context.getSystemService(ConnectivityManager::class.java))
        @Suppress("DEPRECATION")
        val address = (sequenceOf(manager.activeNetwork).filterNotNull() + manager.allNetworks.asSequence()).distinct()
            .filter { network -> manager.getNetworkCapabilities(network)?.let {
                !it.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
                    (it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || it.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
            } == true }
            .flatMap { network -> manager.getLinkProperties(network)?.linkAddresses.orEmpty().asSequence() }
            .map { it.address }.filterIsInstance<Inet4Address>()
            .firstOrNull { privateAddress(it.address) }
            ?: throw IllegalStateException("Connect this device to a private Wi-Fi or Ethernet network first.")
        val listener = ServerSocket()
        return try {
            listener.reuseAddress = false
            listener.bind(InetSocketAddress(address, 0), 3)
            listener.soTimeout = 1_000
            listener to Invite(purpose, address, listener.localPort, randomBytes(16))
        } catch (error: Exception) {
            listener.close()
            throw error
        }
    }

    fun connect(invite: Invite): Channel {
        require(privateAddress(invite.address.address))
        val socket = Socket()
        return try {
            socket.connect(InetSocketAddress(invite.address, invite.port), 4_000)
            negotiate(socket, invite, host = false)
        } catch (error: Exception) {
            socket.close()
            throw error
        }
    }

    fun accept(listener: ServerSocket, invite: Invite): Channel {
        val socket = listener.accept()
        return try {
            require(privateAddress(socket.inetAddress.address))
            negotiate(socket, invite, host = true)
        } catch (error: Exception) {
            socket.close()
            throw error
        }
    }

    internal interface PacketTransport : Closeable {
        fun writeHello(bytes: ByteArray)
        fun readHello(size: Int): ByteArray
        fun writePacket(bytes: ByteArray)
        fun readPacket(): ByteArray
        fun setReadTimeout(ms: Int)
    }

    internal fun negotiate(socket: Socket, invite: Invite, host: Boolean): Channel {
        socket.soTimeout = 4_000
        socket.tcpNoDelay = true
        val input = DataInputStream(socket.getInputStream())
        val output = DataOutputStream(socket.getOutputStream())
        val framed = object : PacketTransport {
            override fun writeHello(bytes: ByteArray) { output.write(bytes); output.flush() }
            override fun readHello(size: Int) = ByteArray(size).also(input::readFully)
            override fun writePacket(bytes: ByteArray) {
                output.writeInt(bytes.size); output.write(bytes); output.flush()
            }
            override fun readPacket(): ByteArray {
                val size = input.readInt()
                if (size !in 17..MAX_MESSAGE + 16) throw EOFException("Invalid Cameo packet.")
                return ByteArray(size).also(input::readFully)
            }
            override fun setReadTimeout(ms: Int) { socket.soTimeout = ms }
            override fun close() { socket.close() }
        }
        return negotiate(framed, invite.purpose, invite.secret, host)
    }

    internal fun negotiate(transport: PacketTransport, purpose: Purpose, secret: ByteArray, host: Boolean): Channel {
        require(secret.size == 16)
        val mine = randomBytes(16)
        val mode = protocol + byteArrayOf(purpose.wire.toByte())
        fun sendHello() = transport.writeHello(mode + mine)
        fun readHello(): ByteArray {
            val response = transport.readHello(mode.size + mine.size)
            require(response.size == mode.size + mine.size && response.copyOfRange(0, mode.size).contentEquals(mode))
            return response.copyOfRange(mode.size, response.size)
        }
        val theirs = if (host) readHello().also { sendHello() } else { sendHello(); readHello() }
        val transcript = mode + (if (host) theirs + mine else mine + theirs)
        val extracted = hmac(protocol, secret)
        val clientKey = hmac(extracted, transcript + byteArrayOf(1, 1))
        val serverKey = hmac(extracted, transcript + byteArrayOf(2, 1))
        val channel = Channel(transport, if (host) serverKey else clientKey, if (host) clientKey else serverKey)
        if (host) {
            require(channel.read().contentEquals(byteArrayOf(1)))
            channel.send(byteArrayOf(2))
        } else {
            channel.send(byteArrayOf(1))
            require(channel.read().contentEquals(byteArrayOf(2)))
        }
        return channel
    }

    internal class Channel(
        private val transport: PacketTransport,
        private val outgoingKey: ByteArray,
        private val incomingKey: ByteArray,
    ) : Closeable {
        private var sent = 0L
        private var received = 0L
        private val writeLock = Any()

        fun setReadTimeout(ms: Int) = transport.setReadTimeout(ms)

        fun send(clear: ByteArray) = synchronized(writeLock) {
            require(clear.size in 1..MAX_MESSAGE && sent < Long.MAX_VALUE)
            transport.writePacket(cipher(Cipher.ENCRYPT_MODE, outgoingKey, sent++).doFinal(clear))
        }

        fun read(): ByteArray {
            val data = transport.readPacket()
            if (data.size !in 17..MAX_MESSAGE + 16 || received == Long.MAX_VALUE) throw EOFException("Invalid Cameo packet.")
            return cipher(Cipher.DECRYPT_MODE, incomingKey, received++).doFinal(data)
        }

        override fun close() = transport.close()

        private fun cipher(mode: Int, key: ByteArray, count: Long): Cipher =
            Cipher.getInstance("AES/GCM/NoPadding").apply {
                val nonce = ByteBuffer.allocate(12).putInt(0).putLong(count).array()
                init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
            }
    }

    internal fun privateAddress(bytes: ByteArray): Boolean {
        if (bytes.size != 4) return false
        val a = bytes[0].toInt() and 255
        val b = bytes[1].toInt() and 255
        return a == 10 || a == 172 && b in 16..31 || a == 192 && b == 168
    }

    private fun randomBytes(size: Int) = ByteArray(size).also(random::nextBytes)

    private fun hmac(key: ByteArray, data: ByteArray): ByteArray = Mac.getInstance("HmacSHA256").run {
        init(SecretKeySpec(key, algorithm)); doFinal(data)
    }

    private fun encode(input: ByteArray): String {
        var bits = 0
        var buffer = 0
        return buildString {
            input.forEach { value ->
                buffer = (buffer shl 8) or (value.toInt() and 255)
                bits += 8
                while (bits >= 5) { bits -= 5; append(alphabet[(buffer shr bits) and 31]) }
            }
            if (bits != 0) append(alphabet[(buffer shl (5 - bits)) and 31])
        }
    }

    private fun decode(input: String): ByteArray {
        var bits = 0
        var buffer = 0
        var index = 0
        val output = ByteArray(22)
        for (character in input) {
            val digit = alphabet.indexOf(character)
            require(digit >= 0) { "The Cameo code has an invalid character." }
            buffer = (buffer shl 5) or digit
            bits += 5
            if (bits >= 8) { bits -= 8; output[index++] = ((buffer shr bits) and 255).toByte() }
        }
        require(index == output.size && buffer and ((1 shl bits) - 1) == 0) { "The Cameo code is incomplete." }
        return output
    }
}
