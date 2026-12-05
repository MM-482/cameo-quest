package dev.pov.tv

import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class TvPhoneKeyboardTest {
    @Test fun pairedBrowserCanTypeAndSubmitButWrongOriginAndCodeCannot() {
        val letters = LinkedBlockingQueue<Pair<String, Boolean>>()
        TvPhoneKeyboard(InetAddress.getByName("127.0.0.1"), {}, { text, submit ->
            letters.offer(text to submit)
        }, {}).use { keyboard ->
            keyboard.start()
            assertEquals(403, post(keyboard, "/input", "Unknown"))
            val last = if (keyboard.code.last() == '0') '1' else '0'
            assertEquals(403, post(keyboard, "/pair", keyboard.code.dropLast(1) + last))
            assertEquals(403, post(keyboard, "/pair", keyboard.code, origin = "http://elsewhere.test"))
            val response = request(keyboard, "/pair", keyboard.code)
            assertTrue(response.startsWith("HTTP/1.1 200"))
            val cookie = response.lineSequence().first { it.startsWith("Set-Cookie: ") }
                .removePrefix("Set-Cookie: ").substringBefore(';')
            assertTrue(cookie.startsWith("cameo_input="))
            assertFalse(cookie.contains(keyboard.code))
            assertEquals(409, post(keyboard, "/pair", keyboard.code))
            assertEquals(200, post(keyboard, "/input", "夜の列車", cookie))
            assertEquals(200, post(keyboard, "/search", "Night Train", cookie))
            assertEquals("夜の列車" to false, letters.poll(1, TimeUnit.SECONDS))
            assertEquals("Night Train" to true, letters.poll(1, TimeUnit.SECONDS))
        }
    }

    private fun post(keyboard: TvPhoneKeyboard, path: String, text: String, cookie: String? = null,
        origin: String = keyboard.url) = request(keyboard, path, text, cookie, origin).substring(9, 12).toInt()

    private fun request(keyboard: TvPhoneKeyboard, path: String, text: String, cookie: String? = null,
        origin: String = keyboard.url): String {
        val address = URI(keyboard.url)
        return Socket().use { socket ->
            socket.soTimeout = 1_800
            socket.connect(InetSocketAddress(address.host, address.port), 1_500)
            val payload = text.toByteArray(Charsets.UTF_8)
            val headers = buildString {
                append("POST $path HTTP/1.1\r\nHost: ${address.authority}\r\nOrigin: $origin\r\n")
                append("Content-Type: text/plain\r\nContent-Length: ${payload.size}\r\n")
                cookie?.let { append("Cookie: $it\r\n") }
                append("\r\n")
            }
            socket.getOutputStream().apply { write(headers.toByteArray()); write(payload); flush() }
            socket.getInputStream().readBytes().toString(Charsets.UTF_8)
        }
    }
}
