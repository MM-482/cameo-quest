package dev.pov.tv

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.UUID

internal data class CameoProfile(val id: String, val name: String)

/** Local viewing profiles. Service credentials and device settings stay in their existing stores. */
internal class CameoProfiles(context: Context) {
    private val preferences =
        context.applicationContext.getSharedPreferences("cameo_profiles", Context.MODE_PRIVATE)

    fun list(): List<CameoProfile> = synchronized(lock) { readProfiles() }

    fun active(): CameoProfile = synchronized(lock) {
        val profiles = readProfiles()
        val selected = preferences.getString("active", DEFAULT_ID)
        profiles.firstOrNull { it.id == selected } ?: profiles.first()
    }

    fun create(name: String): CameoProfile = synchronized(lock) {
        val profiles = readProfiles()
        require(profiles.size < 8) { "Cameo supports up to eight local profiles." }
        val profile = CameoProfile(UUID.randomUUID().toString(), validatedName(name, profiles))
        saveProfiles(profiles + profile)
        profile
    }

    fun rename(id: String, name: String) = synchronized(lock) {
        val profiles = readProfiles()
        require(profiles.any { it.id == id }) { "This profile is no longer available." }
        val updated = validatedName(name, profiles.filterNot { it.id == id })
        saveProfiles(profiles.map { if (it.id == id) it.copy(name = updated) else it })
    }

    /** The picture a profile shows instead of its initials (a [CameoProfilePictures] key), or null for initials. */
    fun picture(id: String): String? = preferences.getString("picture.$id", null)?.takeIf { key ->
        CameoProfilePictures.all.any { it.key == key }
    }

    fun setPicture(id: String, key: String?) = synchronized(lock) {
        require(readProfiles().any { it.id == id }) { "This profile is no longer available." }
        val edit = preferences.edit()
        if (key == null) edit.remove("picture.$id") else edit.putString("picture.$id", key)
        check(edit.commit()) { "The picture could not be saved." }
    }

    fun activate(id: String) = synchronized(lock) {
        require(readProfiles().any { it.id == id }) { "This profile is no longer available." }
        check(preferences.edit().putString("active", id).commit()) { "The profile could not be switched." }
    }

    private fun readProfiles(): List<CameoProfile> {
        val original = CameoProfile(DEFAULT_ID, "Default")
        val raw = preferences.getString("profiles", null) ?: return listOf(original)
        val parsed = try {
            val saved = JSONArray(raw)
            List(saved.length()) { index ->
                val entry = saved.getJSONObject(index)
                val id = entry.getString("id")
                require(id == DEFAULT_ID || PROFILE_ID.matches(id))
                CameoProfile(id, validatedName(entry.getString("name"), emptyList()))
            }.also { records ->
                require(records.map(CameoProfile::id).distinct().size == records.size)
                require(records.firstOrNull()?.id == DEFAULT_ID)
            }
        } catch (_: Exception) {
            throw IllegalStateException("Saved profiles could not be read. Existing profiles were preserved.")
        }
        return parsed
    }

    private fun saveProfiles(profiles: List<CameoProfile>) {
        val records = JSONArray(profiles.map { JSONObject().put("id", it.id).put("name", it.name) })
        check(preferences.edit().putString("profiles", records.toString()).commit()) { "Profiles could not be saved." }
    }

    private fun validatedName(raw: String, others: List<CameoProfile>): String {
        val name = raw.trim()
        require(name.length in 1..32 && name.none(Char::isISOControl)) { "Use a profile name between 1 and 32 characters." }
        require(others.none { it.name.lowercase(Locale.ROOT) == name.lowercase(Locale.ROOT) }) {
            "That profile name is already in use."
        }
        return name
    }

    companion object {
        const val DEFAULT_ID = "default"
        const val PLAYBACK_EXTRA = "cameo_profile_id"
        private val lock = Any()
        private val PROFILE_ID = Regex("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}")

        fun activeId(context: Context): String = CameoProfiles(context).active().id

        /** tvOS's "Ask who's watching": when a household has several profiles, Cameo asks as it opens. On by default. */
        fun asksAtLaunch(context: Context): Boolean = context.applicationContext
            .getSharedPreferences("cameo_profiles", Context.MODE_PRIVATE).getBoolean("ask_at_launch", true)

        fun setAsksAtLaunch(context: Context, value: Boolean) {
            context.applicationContext.getSharedPreferences("cameo_profiles", Context.MODE_PRIVATE)
                .edit().putBoolean("ask_at_launch", value).apply()
        }

        fun scopedKey(key: String, profileId: String): String {
            require(profileId == DEFAULT_ID || PROFILE_ID.matches(profileId)) { "Invalid profile identifier." }
            return if (profileId == DEFAULT_ID) key else "$key.profile.$profileId"
        }
    }
}
