package dev.pov.tv.data

/**
 * Real-Debrid's device sign-in for open-source apps: the viewer enters a short code at real-debrid.com/device
 * instead of typing the long private API token. Approval yields a client id, a client secret and a refresh token
 * that lasts until the viewer revokes Cameo; those three are stored together as the account's credential, so the
 * saved account never changes when the hour-long access token is renewed.
 */
internal class RealDebridSignIn(private val http: ProviderTransport = LiveProviderTransport) {
    fun start(): DeviceAuth {
        val value = providerObject(http.request("$OAUTH/device/code?client_id=$OPEN_SOURCE_CLIENT&new_credentials=yes"))
        val code = value.providerString("device_code")
        val userCode = value.providerString("user_code")
        if (code.isBlank() || userCode.isBlank()) throw ApiException(0, "Real-Debrid did not return a sign-in code. Try again.")
        return DeviceAuth(code, userCode, value.providerString("verification_url").ifBlank { "https://real-debrid.com/device" },
            value.optInt("interval", 5).coerceIn(1, 60), value.optInt("expires_in", 600).coerceIn(1, 86_400))
    }

    /** Null until the viewer approves the code; then the lasting credential Cameo saves as this account's token. */
    fun credential(auth: DeviceAuth): String? {
        val credentials = try {
            providerObject(http.request("$OAUTH/device/credentials?client_id=$OPEN_SOURCE_CLIENT&code=${Net.encode(auth.deviceCode)}"))
        } catch (error: ApiException) {
            // Real-Debrid answers with an error until the code is approved.
            if (error.code in 400..499 && error.code != 429) return null else throw error
        }
        val clientId = credentials.providerString("client_id")
        val secret = credentials.providerString("client_secret")
        if (clientId.isBlank() || secret.isBlank()) return null
        val token = providerObject(http.request("$OAUTH/token", "POST", fields = listOf("client_id" to clientId,
            "client_secret" to secret, "code" to auth.deviceCode, "grant_type" to GRANT)))
        val refresh = token.providerString("refresh_token")
        val access = token.providerString("access_token")
        if (refresh.isBlank() || access.isBlank()) throw ApiException(0, "Real-Debrid did not finish signing in. Try again.")
        return RealDebridTokens.compose(clientId, secret, refresh).also {
            RealDebridTokens.remember(it, access, token.optLong("expires_in", 3_600))
        }
    }

    internal companion object {
        const val OAUTH = "https://api.real-debrid.com/oauth/v2"
        /** Real-Debrid's published client id for open-source apps. */
        const val OPEN_SOURCE_CLIENT = "X245A4XAIBGVM"
        const val GRANT = "http://oauth.net/grant_type/device/1.0"
    }
}

/** Turns a signed-in Real-Debrid credential into a current access token; a pasted private token is used as it is. */
internal object RealDebridTokens {
    private const val PREFIX = "rdsignin:"
    private class Access(val token: String, val expiresAt: Long)
    private val cache = mutableMapOf<String, Access>()

    fun compose(clientId: String, secret: String, refresh: String): String {
        require(listOf(clientId, secret, refresh).all { part -> part.isNotBlank() && ':' !in part && part.all { it.code in 33..126 } }) {
            "Real-Debrid returned an unusable sign-in."
        }
        return "$PREFIX$clientId:$secret:$refresh"
    }

    fun isSignIn(credential: String) = credential.startsWith(PREFIX)

    @Synchronized fun remember(credential: String, access: String, expiresInSeconds: Long, now: Long = System.currentTimeMillis()) {
        // Renew a minute early so a request never starts with a token about to lapse.
        cache[credential] = Access(access, now + (expiresInSeconds.coerceIn(60, 86_400) - 60) * 1000)
    }

    @Synchronized fun forget(credential: String) { cache.remove(credential) }

    @Synchronized fun bearer(http: ProviderTransport, credential: String, now: Long = System.currentTimeMillis()): String {
        if (!isSignIn(credential)) return credential
        cache[credential]?.takeIf { it.expiresAt > now }?.let { return it.token }
        val parts = credential.removePrefix(PREFIX).split(':')
        if (parts.size != 3) throw ApiException(401, "This Real-Debrid sign-in is damaged. Sign in again.")
        val (clientId, secret, refresh) = parts
        val value = providerObject(http.request("${RealDebridSignIn.OAUTH}/token", "POST", fields = listOf("client_id" to clientId,
            "client_secret" to secret, "code" to refresh, "grant_type" to RealDebridSignIn.GRANT)))
        val access = value.providerString("access_token")
        if (access.isBlank()) throw ApiException(401, "Real-Debrid ended this sign-in. Sign in again.")
        remember(credential, access, value.optLong("expires_in", 3_600), now)
        return access
    }
}
