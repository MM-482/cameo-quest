package dev.pov.tv

import android.content.Context
import android.os.SystemClock
import dev.pov.tv.data.SecureStore
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.SocketTimeoutException
import java.net.URI
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.HttpsURLConnection

/** A configured relay carries packets. It never receives the separate invite encryption secret. */
internal object CameoWatchRelay {
    class Configuration private constructor(val endpoint: String, val creationToken: String) {
        companion object {
            fun create(endpoint: String, creationToken: String): Configuration {
                require(creationToken.matches(Regex("[A-Za-z0-9_-]{32,256}"))) {
                    "Enter your relay's creation token."
                }
                return Configuration(origin(endpoint), creationToken)
            }
        }
    }

    class Invitation internal constructor(
        val endpoint: String,
        val room: String,
        val guestToken: String,
        val secret: ByteArray,
    ) {
        fun code(): String = PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(
            JSONObject().put("endpoint", endpoint).put("room", room).put("guest", guestToken)
                .put("key", Base64.getUrlEncoder().withoutPadding().encodeToString(secret))
                .toString().toByteArray(Charsets.UTF_8),
        )
    }

    class Hosted(val invitation: Invitation, val transport: CameoLanLink.PacketTransport)

    private const val PREFIX = "CR1-"
    private const val MAX_PACKET = 8_192
    private val idPattern = Regex("[A-Za-z0-9_-]{22}")
    private val tokenPattern = Regex("[A-Za-z0-9_-]{43}")
    private val random = SecureRandom()

    fun origin(value: String): String {
        val trimmed = value.trim()
        val uri = runCatching { URI(trimmed) }.getOrNull()
        require(trimmed.length in 9..512 && uri != null && uri.scheme.equals("https", ignoreCase = true) &&
            !uri.host.isNullOrBlank() && uri.rawUserInfo == null && uri.rawFragment == null && uri.rawQuery == null &&
            uri.rawPath.orEmpty() in setOf("", "/") && (uri.port == -1 || uri.port in 1..65535)) {
            "Enter a trusted HTTPS relay address without a path, query, or credentials."
        }
        return URI("https", null, uri.host, uri.port, null, null, null).toASCIIString()
    }

    fun verify(endpoint: String) {
        val response = request(origin(endpoint), "/v1/status", "GET")
        check(response.status == 200 && CameoSharedCatalog.readObject(response.bytes, 256).optInt("protocol") == 1) {
            "This address is not a compatible Cameo HTTPS relay."
        }
    }

    fun configuration(context: Context, profile: String): Configuration? {
        val store = SecureStore(context)
        val host = CameoProfiles.scopedKey("cameo.watch.relay.endpoint", profile)
        val token = CameoProfiles.scopedKey("cameo.watch.relay.creation", profile)
        val values = store.getAll(listOf(host, token))
        val base = values[host].orEmpty()
        val key = values[token].orEmpty()
        return if (base.isBlank() || key.isBlank()) null else Configuration.create(base, key)
    }

    fun save(context: Context, profile: String, configuration: Configuration?) {
        val keys = mapOf(
            CameoProfiles.scopedKey("cameo.watch.relay.endpoint", profile) to configuration?.endpoint.orEmpty(),
            CameoProfiles.scopedKey("cameo.watch.relay.creation", profile) to configuration?.creationToken.orEmpty(),
        )
        SecureStore(context).putAll(keys)
    }

    fun isInvite(code: String) = code.trimStart().startsWith(PREFIX)

    fun parse(code: String): Invitation {
        require(code.length <= 1_500)
        val normalized = code.filterNot(Char::isWhitespace)
        require(normalized.startsWith(PREFIX))
        val raw = Base64.getUrlDecoder().decode(normalized.removePrefix(PREFIX))
        val body = CameoSharedCatalog.readObject(raw, 1_024)
        val base = origin(body.getString("endpoint"))
        val room = body.getString("room").also { require(idPattern.matches(it)) }
        val token = body.getString("guest").also { require(tokenPattern.matches(it)) }
        val secret = Base64.getUrlDecoder().decode(body.getString("key")).also { require(it.size == 16) }
        return Invitation(base, room, token, secret)
    }

    fun host(configuration: Configuration): Hosted {
        val response = request(configuration.endpoint, "/v1/rooms", "POST", configuration.creationToken, body = ByteArray(0))
        check(response.status != 403) { "The relay rejected its creation token. Check the relay settings." }
        check(response.status == 201) { "The relay could not create a new room." }
        val body = CameoSharedCatalog.readObject(response.bytes, 1_024)
        val room = body.getString("id").also { require(idPattern.matches(it)) }
        val hostToken = body.getString("host").also { require(tokenPattern.matches(it)) }
        val guestToken = body.getString("guest").also { require(tokenPattern.matches(it) && it != hostToken) }
        val invitation = Invitation(configuration.endpoint, room, guestToken, ByteArray(16).also(random::nextBytes))
        return Hosted(invitation, Carrier(invitation.endpoint, room, hostToken))
    }

    fun join(invitation: Invitation): CameoLanLink.PacketTransport =
        Carrier(invitation.endpoint, invitation.room, invitation.guestToken)

    private class Carrier(
        private val endpoint: String,
        room: String,
        private val token: String,
    ) : CameoLanLink.PacketTransport {
        private val root = "/v1/rooms/" + room
        private val link = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(16).also(random::nextBytes))
        private val closed = AtomicBoolean(false)
        private val active = ConcurrentHashMap.newKeySet<HttpsURLConnection>()
        @Volatile private var readBudget = 122_000

        override fun writeHello(bytes: ByteArray) = writePacket(bytes)
        override fun readHello(size: Int): ByteArray = readPacket().also { require(it.size == size) }

        override fun writePacket(bytes: ByteArray) {
            require(bytes.size in 1..MAX_PACKET)
            if (!closed.get()) {
                val response = call(root + "/packets", "POST", bytes)
                checkResponse(response.status)
                check(response.status == 204)
            } else throw InterruptedException()
        }

        override fun readPacket(): ByteArray {
            val deadline = SystemClock.elapsedRealtime() + readBudget
            while (!closed.get() && SystemClock.elapsedRealtime() < deadline) {
                val reply = call(root + "/packets", "GET")
                checkResponse(reply.status)
                if (reply.status == 200) return reply.bytes.also { require(it.isNotEmpty()) }
                check(reply.status == 204)
            }
            throw SocketTimeoutException("The relay did not send another packet.")
        }

        override fun setReadTimeout(ms: Int) { readBudget = ms.coerceIn(12_000, 122_000) }

        override fun close() {
            if (!closed.compareAndSet(false, true)) return
            // Called from Dialog dismissal as well as the worker; network cleanup must stay off the UI thread.
            Thread({
                active.forEach { connection -> connection.disconnect() }
                runCatching { request(endpoint, root, "DELETE", token, link) }
            }, "Cameo relay cleanup").apply { isDaemon = true; start() }
        }

        private fun call(path: String, method: String, body: ByteArray? = null): Reply =
            request(endpoint, path, method, token, link, body, active, closed)

        private fun checkResponse(status: Int) {
            when (status) {
                404 -> error("The relay room ended or its invite expired.")
                409 -> error("A viewer has already claimed this relay seat.")
                429 -> error("The relay cannot keep up with the connection. Open a new room.")
                in 400..599 -> error("The HTTPS relay could not deliver a room packet.")
            }
        }
    }

    private data class Reply(val status: Int, val bytes: ByteArray)

    private fun request(
        endpoint: String,
        path: String,
        method: String,
        token: String? = null,
        link: String? = null,
        body: ByteArray? = null,
        active: MutableSet<HttpsURLConnection>? = null,
        closed: AtomicBoolean? = null,
    ): Reply {
        val connection = URI(endpoint + path).toURL().openConnection() as HttpsURLConnection
        active?.add(connection)
        try {
            if (closed?.get() == true) throw InterruptedException()
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.connectTimeout = 4_000
            connection.readTimeout = 12_000
            connection.requestMethod = method
            connection.setRequestProperty("Accept", "application/octet-stream, application/json")
            if (token != null) connection.setRequestProperty("Authorization", "Bearer " + token)
            if (link != null) connection.setRequestProperty("X-Cameo-Link", link)
            if (body != null) {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/octet-stream")
                connection.setFixedLengthStreamingMode(body.size)
                connection.outputStream.use { it.write(body) }
            }
            val response = connection.responseCode
            check(response !in 300..399) { "Relay redirects are unsupported. Use the final HTTPS address." }
            if (response !in listOf(200, 201)) return Reply(response, ByteArray(0))
            require(connection.contentLength <= MAX_PACKET)
            val bytes = connection.inputStream.use { input ->
                val value = ByteArrayOutputStream()
                val block = ByteArray(2_048)
                while (true) {
                    val count = input.read(block)
                    if (count < 0) break
                    require(value.size() + count <= MAX_PACKET)
                    value.write(block, 0, count)
                }
                value.toByteArray()
            }
            return Reply(response, bytes)
        } finally {
            active?.remove(connection)
            connection.disconnect()
        }
    }
}
