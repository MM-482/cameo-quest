package dev.pov.tv

import android.app.UiModeManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Looper
import android.view.View
import android.widget.FrameLayout
import dev.pov.tv.data.MdbListApi
import dev.pov.tv.data.PlaybackIdentity
import dev.pov.tv.data.ProviderHub
import dev.pov.tv.data.SecureStore
import dev.pov.tv.data.SimklApi
import dev.pov.tv.data.TorBoxApi
import dev.pov.tv.data.TraktApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.util.concurrent.ExecutorService

/**
 * Choosing another episode in the player's Episodes tab: the player hands the episode to the main screen, which is
 * paused behind it and still counts the player it opened as starting. The episode must start from there, not leave
 * the viewer on the page underneath with the old episode playing on in the mini player.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w960dp-h540dp-land-television-xhdpi")
@LooperMode(LooperMode.Mode.PAUSED)
class CameoPlayerEpisodeHandoffTest {
    private val episode = PlaybackIdentity("tt0903747", "series", "Breaking Bad", season = 1, episode = 3)

    @Test fun `an episode handed back by the player is started, not dropped because the old player was starting`() = withScreen { activity, _ ->
        // The main screen opened the player and went behind it.
        set(activity, "launchingPlayer", true)
        set(activity, "resumed", false)
        val handBack = Intent(activity, MainActivity::class.java).putExtra("open_identity", episode.toJson().toString())
            .putExtra("choose_source", false).putExtra("from_player", true)
        MainActivity::class.java.getDeclaredMethod("onNewIntent", Intent::class.java).apply { isAccessible = true }.invoke(activity, handBack)
        assertFalse("the old player's start no longer blocks Play", field(activity, "launchingPlayer") as Boolean)
        assertFalse("the hand-back is used once", activity.intent.hasExtra("from_player"))
        assertFalse(field(activity, "startCoverOpaque") as Boolean)
    }

    @Test fun `a title the viewer opens while the main screen is in front does not cancel a player that is starting`() = withScreen { activity, _ ->
        set(activity, "launchingPlayer", true)
        set(activity, "resumed", true)
        val elsewhere = Intent(activity, MainActivity::class.java).putExtra("open_identity", episode.toJson().toString())
        MainActivity::class.java.getDeclaredMethod("onNewIntent", Intent::class.java).apply { isAccessible = true }.invoke(activity, elsewhere)
        assertTrue(field(activity, "launchingPlayer") as Boolean)
    }

    @Test fun `while the player changes episode the start cover is solid black and shows at once`() = withScreen { activity, root ->
        val preferences = CameoAutoSource.Preferences(CameoAutoSource.Limit.UHD, englishAudio = true, av1Decoder = true)
        val cover = MainActivity::class.java.getDeclaredMethod("automaticStartCover", PlaybackIdentity::class.java, CameoAutoSource.Preferences::class.java)
            .apply { isAccessible = true }
        set(activity, "startCoverOpaque", true)
        val fromPlayer = cover.invoke(activity, episode, preferences) as View
        assertEquals(Color.BLACK, (fromPlayer.background as ColorDrawable).color)
        assertEquals(1f, fromPlayer.alpha, 0f)
        root.removeView(fromPlayer)
        set(activity, "startCoverOpaque", false)
        val fromPlay = cover.invoke(activity, episode, preferences) as View
        assertEquals(0xE0000000.toInt(), (fromPlay.background as ColorDrawable).color)
    }

    private fun withScreen(test: (MainActivity, FrameLayout) -> Unit) {
        val owner = Robolectric.buildActivity(MainActivity::class.java)
        val activity = owner.get()
        shadowOf(requireNotNull(activity.getSystemService(UiModeManager::class.java))).setCurrentModeType(Configuration.UI_MODE_TYPE_TELEVISION)
        activity.setTheme(R.style.AppTheme)
        activity.getSharedPreferences("pov_appearance", Context.MODE_PRIVATE).edit().clear().putString("theme", ThemeSpec.CAMEO_GLASS.id).commit()
        val preferences = ThemePreferences(activity)
        val store = SecureStore(activity)
        set(activity, "themePreferences", preferences)
        set(activity, "theme", preferences.selectedCameoTv())
        set(activity, "publicPreview", true)
        set(activity, "playbackPreferences", PlaybackPreferences(activity))
        val saved = object : CameoLibraryStorage {
            var value = "{}"
            override fun read() = value
            override fun write(value: String) { this.value = value }
        }
        set(activity, "library", CameoLibraryStore(saved))
        set(activity, "store", store)
        set(activity, "torbox", TorBoxApi(store))
        set(activity, "providers", ProviderHub(store))
        set(activity, "trakt", TraktApi(store))
        set(activity, "mdblist", MdbListApi(store))
        set(activity, "simkl", SimklApi(store))
        set(activity, "profiles", CameoProfiles(activity))
        set(activity, "history", PlaybackStore(activity))
        try {
            MainActivity::class.java.getDeclaredMethod("shell").apply { isAccessible = true }.invoke(activity)
            owner.visible().windowFocusChanged(true)
            shadowOf(Looper.getMainLooper()).idle()
            test(activity, field(activity, "shellRoot") as FrameLayout)
        } finally {
            listOf("worker", "images", "authWorker").forEach { (field(activity, it) as ExecutorService).shutdownNow() }
            activity.finish()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun field(activity: MainActivity, name: String) = MainActivity::class.java.getDeclaredField(name).apply { isAccessible = true }.get(activity)
    private fun set(activity: MainActivity, name: String, value: Any?) = MainActivity::class.java.getDeclaredField(name).apply { isAccessible = true }.set(activity, value)
}
