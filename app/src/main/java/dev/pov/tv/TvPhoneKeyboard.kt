package dev.pov.tv

import android.os.SystemClock
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Collections
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/** A short-lived local input session. This endpoint has no access to media, accounts or playback. */
internal class TvPhoneKeyboard(
    address: InetAddress,
    private val paired: () -> Unit,
    private val input: (text: String, submit: Boolean) -> Unit,
    private val expired: () -> Unit,
) : AutoCloseable {
    private val random = SecureRandom()
    private val live = AtomicBoolean(true)
    private val session = ServerSocket(0, 4, address).apply { soTimeout = 850 }
    private val expiry = SystemClock.elapsedRealtime() + TimeUnit.MINUTES.toMillis(5)
    val code: String = String.format(Locale.ROOT, "%08d", random.nextInt(100_000_000))
    private val host = "${address.hostAddress}:${session.localPort}"
    val url = "http://$host"
    @Volatile private var client: Socket? = null
    @Volatile private var pairedToken: String? = null
    private var attempts = 0

    fun start() {
        thread(name = "cameo-phone-input", isDaemon = true) {
            while (live.get() && SystemClock.elapsedRealtime() < expiry) {
                try {
                    session.accept().use { socket ->
                        client = socket
                        if (live.get()) serve(socket)
                    }
                } catch (_: SocketTimeoutException) {
                    // Wake periodically to retire the code.
                } catch (_: java.io.IOException) {
                    // A closed or incomplete incoming connection has no effect.
                } finally {
                    client = null
                }
            }
            if (live.get()) {
                close()
                expired()
            }
        }
    }

    val isPaired get() = pairedToken != null

    override fun close() {
        if (!live.getAndSet(false)) return
        runCatching { session.close() }
        runCatching { client?.close() }
    }

    private fun serve(socket: Socket) {
        socket.soTimeout = 1_500
        val stream = socket.getInputStream().buffered()
        val request = stream.line(220)?.split(' ') ?: return
        if (request.size != 3 || request[2] != "HTTP/1.1") return
        val headers = mutableMapOf<String, String>()
        repeat(28) {
            val line = stream.line(2_000) ?: return
            if (line.isEmpty()) {
                if (!headers["host"].equals(host, ignoreCase = true)) {
                    send(socket, 400)
                    return
                }
                route(socket, stream, request[0], request[1], headers)
                return
            }
            val field = line.substringBefore(':').lowercase(Locale.ROOT)
            if (headers.put(field, line.substringAfter(':').trim()) != null) return
        }
    }

    private fun route(socket: Socket, stream: BufferedInputStream, method: String, path: String, headers: Map<String, String>) {
        if (method == "GET" && path == "/") {
            val token = pairedToken
            val authorized = token != null && authenticates(headers, token)
            send(socket, 200, PAGE.replace("__PAIRED__", authorized.toString()), "text/html; charset=utf-8")
            return
        }
        if (method != "POST" || headers["origin"] != url || headers.containsKey("transfer-encoding")) {
            send(socket, 403)
            return
        }
        val length = headers["content-length"]?.toIntOrNull()?.takeIf { it in 0..900 }
        if (length == null || !headers["content-type"].orEmpty().startsWith("text/plain")) {
            send(socket, 400)
            return
        }
        val body = ByteArray(length)
        var offset = 0
        while (offset < length) {
            val count = stream.read(body, offset, length - offset)
            if (count <= 0) return
            offset += count
        }
        if (!live.get() || SystemClock.elapsedRealtime() >= expiry) {
            send(socket, 403)
            return
        }
        val text = String(body, StandardCharsets.UTF_8)
        if (path == "/pair") {
            if (pairedToken != null || attempts >= 6) {
                send(socket, 409)
            } else if (!MessageDigest.isEqual(body, code.toByteArray(StandardCharsets.US_ASCII))) {
                attempts++
                send(socket, 403)
            } else {
                val cookie = ByteArray(24).also(random::nextBytes).joinToString("") {
                    (it.toInt() and 255).toString(16).padStart(2, '0')
                }
                pairedToken = cookie
                send(socket, 200, cookie = cookie)
                paired()
            }
            return
        }
        val token = pairedToken
        if (token == null || !authenticates(headers, token) || path !in setOf("/input", "/search")) {
            send(socket, 403)
            return
        }
        if (text.length > 200 || text.any { it.isISOControl() }) {
            send(socket, 400)
            return
        }
        input(text, path == "/search")
        send(socket, 200)
    }

    private fun authenticates(headers: Map<String, String>, token: String): Boolean {
        val supplied = headers["cookie"]?.split(';')?.firstOrNull { it.trimStart().startsWith("cameo_input=") }
            ?.substringAfter('=') ?: return false
        return MessageDigest.isEqual(supplied.toByteArray(), token.toByteArray())
    }

    private fun send(socket: Socket, status: Int, value: String = "", type: String = "text/plain; charset=utf-8", cookie: String? = null) {
        val bytes = value.toByteArray(StandardCharsets.UTF_8)
        val header = buildString {
            val phrase = when (status) {
                200 -> "OK"
                403 -> "Forbidden"
                409 -> "Conflict"
                else -> "Bad Request"
            }
            append("HTTP/1.1 $status $phrase\r\nContent-Type: $type\r\nContent-Length: ${bytes.size}\r\n")
            append("Cache-Control: no-store\r\nConnection: close\r\nX-Content-Type-Options: nosniff\r\n")
            append("Content-Security-Policy: default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; connect-src 'self'; frame-ancestors 'none'\r\n")
            cookie?.let { append("Set-Cookie: cameo_input=$it; Path=/; HttpOnly; SameSite=Strict; Max-Age=300\r\n") }
            append("\r\n")
        }
        socket.getOutputStream().apply {
            write(header.toByteArray(StandardCharsets.US_ASCII))
            write(bytes)
            flush()
        }
    }

    private fun BufferedInputStream.line(limit: Int): String? {
        val result = ByteArrayOutputStream()
        repeat(limit + 1) {
            val byte = read()
            if (byte == -1) return null
            if (byte == 10) return result.toString("US-ASCII").removeSuffix("\r")
            result.write(byte)
        }
        return null
    }

    companion object {
        fun localAddress(): InetAddress? = runCatching {
            Collections.list(NetworkInterface.getNetworkInterfaces()).asSequence()
                .filter { it.isUp && !it.isLoopback }
                .flatMap { Collections.list(it.inetAddresses).asSequence() }
                .filterIsInstance<Inet4Address>()
                .firstOrNull { it.isSiteLocalAddress }
        }.getOrNull()

        private val PAGE = """
            <!doctype html><html lang="en"><meta name="viewport" content="width=device-width,initial-scale=1">
            <meta charset="utf-8"><title>Cameo TV Search</title>
            <style>
            :root{color-scheme:dark;font:17px system-ui;background:#141418;color:#fff7ed}
            body{max-width:30rem;margin:14vh auto 0;padding:0 24px}h1{font-size:2.25rem;letter-spacing:-.04em;margin:0 0 14px}
            p{color:#c8bfb7}label{display:block;margin:26px 0 8px}
            input,button{box-sizing:border-box;width:100%;padding:14px 16px;border-radius:14px;font:inherit}
            input{background:#222228;border:1px solid #57525b;color:inherit}
            button{margin-top:12px;border:0;background:#f7e6cc;color:#242024;font-weight:650}
            #status{min-height:2em}
            </style>
            <body><h1>Cameo TV Search</h1>
            <div id="pair"><label for="code">Code on your TV</label><input id="code" inputmode="numeric" maxlength="8" autocomplete="off">
            <button id="connect">Connect</button></div>
            <div id="search" hidden><label for="query">Movie, show, or anime</label>
            <input id="query" type="search" maxlength="200" autocomplete="off"><button id="submit">Show results on TV</button></div>
            <p id="status" role="status"></p>
            <script>
            const code=document.getElementById('code'), query=document.getElementById('query'), status=document.getElementById('status');
            const search=document.getElementById('search'), pair=document.getElementById('pair');
            function connected(){pair.hidden=true;search.hidden=false;query.focus();status.textContent='Connected to Cameo TV.';}
            async function post(path, text){
            try{return await fetch(path,{method:'POST',headers:{'Content-Type':'text/plain'},body:text});}
            catch(error){status.textContent='Connection ended. Open Type on phone on your TV again.';return null;}
            }
            let connecting=false;
            document.getElementById('connect').onclick=async()=>{
            if(connecting||code.value.length!==8)return;
            connecting=true;const response=await post('/pair',code.value);connecting=false;
            if(response?.ok){code.value='';connected();}
            else if(response)status.textContent=response.status===409?'Start a new connection on the TV.':'Check the code shown on the TV.';
            };
            let timer, sending=Promise.resolve();
            function queue(path, text){
            sending=sending.then(async()=>{const response=await post(path,text);
            if(response&&!response.ok)status.textContent='Connection ended. Open Type on phone on your TV again.';});
            }
            query.oninput=()=>{clearTimeout(timer);timer=setTimeout(()=>queue('/input',query.value),180);};
            function submit(){clearTimeout(timer);queue('/search',query.value);}
            query.onkeydown=event=>{if(event.key==='Enter')submit();};
            document.getElementById('submit').onclick=submit;
            if(__PAIRED__)connected();
            </script></body></html>
        """.trimIndent()
    }
}
