package dev.pov.tv.data

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class RealDebridSignInTest {
    private data class Request(val url: String, val method: String, val headers: Map<String, String>, val fields: Map<String, String>)
    private class FakeRealDebrid(private val answer: (Request) -> String) : ProviderTransport {
        val requests = mutableListOf<Request>()
        override fun request(url: String, method: String, headers: Map<String, String>, fields: List<Pair<String, String>>?, json: JSONObject?): String {
            val request = Request(url, method, headers, fields.orEmpty().toMap())
            requests += request
            return answer(request)
        }
    }
    private class MemoryCredentials : ProviderCredentials {
        private val values = mutableMapOf<String, String>()
        @Synchronized override fun get(key: String) = values[key].orEmpty()
        @Synchronized override fun putAll(values: Map<String, String>) { this.values.putAll(values) }
    }

    @Test fun `sign-in asks for a short code with the open-source client`() {
        val http = FakeRealDebrid { request ->
            assertEquals("https://api.real-debrid.com/oauth/v2/device/code?client_id=X245A4XAIBGVM&new_credentials=yes", request.url)
            """{"device_code":"DEVICE1","user_code":"ABCD1234","interval":5,"expires_in":1800,"verification_url":"https://real-debrid.com/device"}"""
        }
        val auth = RealDebridSignIn(http).start()
        assertEquals("ABCD1234", auth.userCode)
        assertEquals("https://real-debrid.com/device", auth.verificationUrl)
        assertEquals(5, auth.intervalSeconds)
    }

    @Test fun `waiting for approval reports nothing yet, then a lasting credential`() {
        var approved = false
        val http = FakeRealDebrid { request -> when {
            "/device/credentials" in request.url ->
                if (!approved) throw ApiException(403, "Pending") else """{"client_id":"USERCLIENT","client_secret":"SECRET"}"""
            request.url.endsWith("/oauth/v2/token") -> {
                assertEquals("POST", request.method)
                assertEquals("DEVICE1", request.fields["code"])
                assertEquals("http://oauth.net/grant_type/device/1.0", request.fields["grant_type"])
                """{"access_token":"ACCESS1","expires_in":3600,"token_type":"Bearer","refresh_token":"REFRESH1"}"""
            }
            else -> fail("Unexpected ${request.url}").let { "" }
        } }
        val signIn = RealDebridSignIn(http)
        val auth = DeviceAuth("DEVICE1", "ABCD1234", "https://real-debrid.com/device", 5, 1800)
        assertNull(signIn.credential(auth))
        approved = true
        val credential = signIn.credential(auth)!!
        assertTrue(RealDebridTokens.isSignIn(credential))
        assertFalse("ACCESS1" in credential)
        // The fresh access token is reused without another token request.
        assertEquals("ACCESS1", RealDebridTokens.bearer(http, credential))
        assertEquals(1, http.requests.count { it.url.endsWith("/oauth/v2/token") })
    }

    @Test fun `an expired access token is renewed from the refresh token`() {
        val credential = RealDebridTokens.compose("CLIENT2", "SECRET2", "REFRESH2")
        RealDebridTokens.remember(credential, "OLD", 3_600, now = 0)
        val http = FakeRealDebrid { request ->
            assertEquals("REFRESH2", request.fields["code"])
            assertEquals("CLIENT2", request.fields["client_id"])
            """{"access_token":"NEW","expires_in":3600,"refresh_token":"REFRESH2"}"""
        }
        assertEquals("OLD", RealDebridTokens.bearer(http, credential, now = 1_000))
        assertEquals("NEW", RealDebridTokens.bearer(http, credential, now = 3_600_000))
    }

    @Test fun `a pasted private token is sent unchanged`() {
        val http = FakeRealDebrid { fail("No token request expected"); "" }
        assertEquals("private-token", RealDebridTokens.bearer(http, "private-token"))
    }

    @Test fun `a revoked access token is renewed once and the request repeated`() {
        val credential = RealDebridTokens.compose("CLIENT3", "SECRET3", "REFRESH3")
        RealDebridTokens.remember(credential, "REVOKED", 3_600)
        val http = FakeRealDebrid { request -> when {
            request.url.endsWith("/oauth/v2/token") -> """{"access_token":"FRESH","expires_in":3600}"""
            request.headers["Authorization"] == "Bearer REVOKED" -> throw ApiException(401, "bad_token")
            else -> {
                assertEquals("Bearer FRESH", request.headers["Authorization"])
                """{"id":7,"username":"viewer","type":"premium"}"""
            }
        } }
        val account = RealDebridProvider(http).account(credential, "")
        assertEquals("viewer", account.label)
        assertTrue(account.premium)
    }

    @Test fun `the saved account holds the lasting credential and connects through the hub`() {
        val credential = RealDebridTokens.compose("CLIENT4", "SECRET4", "REFRESH4")
        RealDebridTokens.remember(credential, "ACCESS4", 3_600)
        val http = FakeRealDebrid { request ->
            assertEquals("Bearer ACCESS4", request.headers["Authorization"])
            """{"id":1,"username":"viewer","type":"premium"}"""
        }
        val credentials = MemoryCredentials()
        val hub = ProviderHub(credentials, http)
        assertTrue(hub.connect("realdebrid", credential).premium)
        assertEquals(credential, credentials.get("realdebrid.token"))
    }
}
