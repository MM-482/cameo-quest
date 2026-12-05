package dev.pov.tv

import android.content.Context
import android.util.Base64
import dev.pov.tv.data.MediaItemData
import dev.pov.tv.data.PlaybackIdentity
import dev.pov.tv.data.SecureStore
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/** Guardian-managed local viewing limits. An unknown title is hidden until an adult approves it. */
internal class CameoKidsMode(context: Context, private val secure: SecureStore = SecureStore(context)) {
    data class Approval(val item: MediaItemData, val minimumAge: Int, val exception: Boolean)
    data class Rules(val maximumAge: Int, val approvals: List<Approval>) {
        fun available() = approvals.filter { it.exception || it.minimumAge <= maximumAge }
    }

    private val flags = context.applicationContext.getSharedPreferences("cameo_family_profiles", Context.MODE_PRIVATE)

    fun isChild(profileId: String): Boolean = flags.getBoolean(CameoProfiles.scopedKey("restricted", profileId), false)

    fun hasPin(): Boolean = secure.has(PIN)

    fun setPin(value: String) = synchronized(lock) {
        require(value.length in 4..8 && value.all { it in '0'..'9' }) { "Enter a 4 to 8 digit PIN." }
        val salt = ByteArray(16).also(random::nextBytes)
        secure.put(PIN, JSONObject().put("salt", encode(salt)).put("value", encode(derive(value, salt))).toString())
        flags.edit().remove("tries").remove("retryAt").commit()
    }

    fun verify(value: String, now: Long = System.currentTimeMillis()): Boolean = synchronized(lock) {
        val retryAt = flags.getLong("retryAt", 0L)
        require(retryAt <= now) { "Too many attempts. Try again in a minute." }
        require(value.length in 4..8 && value.all { it in '0'..'9' }) { "Enter the household PIN." }
        val pin = secure.get(PIN).takeIf(String::isNotBlank)?.let(::JSONObject) ?: return@synchronized false
        val expected = Base64.decode(pin.getString("value"), Base64.NO_WRAP)
        if (MessageDigest.isEqual(expected, derive(value, Base64.decode(pin.getString("salt"), Base64.NO_WRAP)))) {
            check(flags.edit().remove("tries").remove("retryAt").commit())
            true
        } else {
            val attempts = (flags.getInt("tries", 0) + 1).coerceIn(1, 5)
            val edit = flags.edit().putInt("tries", attempts)
            if (attempts == 5) edit.putLong("retryAt", now + 60_000L)
            check(edit.commit())
            false
        }
    }

    fun enable(profileId: String, maximumAge: Int) = synchronized(lock) {
        require(profileId != CameoProfiles.DEFAULT_ID) { "Create a separate profile for Kids mode." }
        check(hasPin()) { "Set a household PIN first." }
        writeRules(profileId, rules(profileId).copy(maximumAge = validAge(maximumAge)))
        check(flags.edit().putBoolean(CameoProfiles.scopedKey("restricted", profileId), true).commit())
    }

    fun rules(profileId: String): Rules {
        val saved = secure.get(CameoProfiles.scopedKey("cameo.family.rules", profileId))
        if (saved.isEmpty()) return Rules(12, emptyList())
        val root = JSONObject(saved)
        val approved = root.getJSONArray("approved")
        return Rules(validAge(root.getInt("age")), List(approved.length()) { index ->
            val entry = approved.getJSONObject(index)
            val item = checkNotNull(CameoLibraryEntry.fromJson(entry.getJSONObject("entry")).media)
            Approval(item, validAge(entry.getInt("age")), entry.optBoolean("exception"))
        })
    }

    fun approve(profileId: String, item: MediaItemData, age: Int, exception: Boolean) = synchronized(lock) {
        require(isChild(profileId) && key(item.type, item.imdbId) != null)
        val rules = rules(profileId)
        val approvals = rules.approvals.filterNot { it.item.type == item.type && it.item.imdbId == item.imdbId } +
            Approval(item.copy(episodes = emptyList()), validAge(age), exception)
        require(approvals.size <= 250) { "A Kids profile can hold up to 250 reviewed titles." }
        writeRules(profileId, rules.copy(approvals = approvals))
    }

    fun remove(profileId: String, item: MediaItemData) = synchronized(lock) {
        val rules = rules(profileId)
        writeRules(profileId, rules.copy(approvals = rules.approvals.filterNot { it.item.type == item.type && it.item.imdbId == item.imdbId }))
    }

    fun permits(profileId: String, identity: PlaybackIdentity?): Boolean {
        if (!isChild(profileId)) return true
        val target = identity?.takeIf { it.catalogNamespace.isEmpty() }?.let { key(it.type, it.imdbId) } ?: return false
        return runCatching { rules(profileId).available().any { key(it.item.type, it.item.imdbId) == target } }.getOrDefault(false)
    }

    private fun writeRules(profileId: String, rules: Rules) {
        val approved = JSONArray().apply {
            rules.approvals.forEach {
                put(JSONObject().put("entry", CameoLibraryEntry.catalog(it.item).toJson())
                    .put("age", it.minimumAge).put("exception", it.exception))
            }
        }
        secure.put(CameoProfiles.scopedKey("cameo.family.rules", profileId),
            JSONObject().put("age", rules.maximumAge).put("approved", approved).toString())
    }

    private fun validAge(age: Int): Int = age.also { require(it in 0..18) { "Choose an age from 0 to 18." } }

    private fun key(type: String, id: String): Pair<String, String>? =
        (type to id).takeIf { type in setOf("movie", "series") && imdbId.matches(id) }

    private fun encode(value: ByteArray) = Base64.encodeToString(value, Base64.NO_WRAP)
    private fun derive(value: String, salt: ByteArray): ByteArray {
        val spec = PBEKeySpec(value.toCharArray(), salt, 160_000, 256)
        return try { SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded }
        finally { spec.clearPassword() }
    }

    private companion object {
        const val PIN = "cameo.family.pin"
        val lock = Any()
        val random = SecureRandom()
        val imdbId = Regex("tt[0-9]{7,12}")
    }
}
