package dev.pov.tv

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import androidx.media3.ui.PlayerView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.math.roundToInt

/**
 * The Quest's player: the visionOS kit's video bottom bar over the film, inside Cameo's window. With CAMEO_RENDER_DIR
 * set the window is drawn over a dimmed stand-in room: renders of fixture data, not captures from a headset.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w960dp-h540dp-land-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CameoQuestPlayerTest {
    private val out = System.getenv("CAMEO_RENDER_DIR")?.takeIf(String::isNotBlank)?.let(::File)

    @Test fun `the Quest's player controls are visionOS's video bar with play, skips and the scrubber`() {
        assertTrue("The Quest build", CameoSpatial.active)
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        activity.setTheme(R.style.AppTheme)
        val view = LayoutInflater.from(activity).inflate(R.layout.pov_player_tv, null, false) as PlayerView
        activity.setContentView(view)
        val chrome = CameoTvPlayerChrome(view)
        chrome.setTitle("The Last Horizon", "S1 · E3")
        view.showController()
        layout(view)

        val bar = view.findViewById<View>(R.id.pov_bottom_scrim)
        assertTrue("The bar is visionOS glass", bar.background is CameoSpatial.WindowGlass)
        // 1008 points: 756 dp, 1512 pixels in the 1920 pixel window; 200 points tall.
        assertEquals(1512, bar.width)
        assertEquals(300, bar.height)
        val play = view.findViewById<ImageView>(androidx.media3.ui.R.id.exo_play_pause)
        assertTrue("Play and pause can be pressed", play.isShown)
        assertEquals("The kit's 54 point play button", 81, play.width)
        assertNotNull("Media3 gives it its play glyph", play.drawable)
        for (tag in listOf("cameo-vision:back", "cameo-vision:forward")) {
            val skip = view.findViewWithTag<View>(tag)
            assertTrue("$tag is shown", skip.isShown)
            assertTrue("$tag skips", skip.hasOnClickListeners())
            assertEquals("the kit's 32 point skip", 48, skip.width)
        }
        assertTrue("The scrubber is on the bar", view.findViewById<View>(androidx.media3.ui.R.id.exo_progress).isShown)
        assertTrue(view.findViewById<View>(R.id.pov_audio).isShown)
        assertTrue(view.findViewById<View>(R.id.pov_subtitles).isShown)
        assertTrue(view.findViewById<View>(R.id.pov_browse).isShown)
        assertTrue("One list button: chapters for a film", view.findViewById<View>(R.id.pov_player_chapters).isShown)
        assertFalse("The television's tabs are not drawn", view.findViewById<View>(R.id.pov_player_sections).isShown)
        val title = view.findViewById<TextView>(R.id.pov_playback_title)
        assertEquals("The Last Horizon", title.text.toString())
        assertEquals("Medium 24 points", 36f, title.textSize, .5f)
        assertEquals("S1 · E3", view.findViewById<TextView>(R.id.cameo_player_context).text.toString())
        render(view, "quest-player.png")

        // Pointing at play: visionOS's hover plate behind the glyph, white type kept.
        play.isHovered = true
        render(view, "quest-player-hover.png")
        play.isHovered = false

        // A show: the list button opens its episodes instead of chapters.
        view.findViewById<View>(R.id.pov_player_episodes).visibility = View.VISIBLE
        view.findViewById<View>(R.id.pov_player_chapters).visibility = View.GONE
        layout(view)
        assertTrue(view.findViewById<View>(R.id.pov_player_episodes).isShown)
        chrome.release()
    }

    /** On the headset (2026-12-06 10:23) the first film crashed here: the time left was given a tint meant for "Ends at". */
    @Test fun `a playing film's clock on the Quest bar is just the time left`() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        activity.setTheme(R.style.AppTheme)
        val view = LayoutInflater.from(activity).inflate(R.layout.pov_player_tv, null, false) as PlayerView
        activity.setContentView(view)
        val chrome = CameoTvPlayerChrome(view)
        val film = object : androidx.media3.common.SimpleBasePlayer(Looper.getMainLooper()) {
            override fun getState(): androidx.media3.common.SimpleBasePlayer.State = androidx.media3.common.SimpleBasePlayer.State.Builder()
                .setAvailableCommands(androidx.media3.common.Player.Commands.Builder().addAllCommands().build())
                .setPlaylist(listOf(androidx.media3.common.SimpleBasePlayer.MediaItemData.Builder("film").setDurationUs(7_200_000_000L).build()))
                .setPlaybackState(androidx.media3.common.Player.STATE_READY)
                .setPlayWhenReady(true, androidx.media3.common.Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
                .setContentPositionMs(1_800_000L)
                .build()
        }
        view.showController()
        layout(view)
        chrome.refresh(film)
        assertEquals("-1:30:00", view.findViewById<TextView>(R.id.cameo_player_remaining).text.toString())
        render(view, "quest-player-playing.png")
        chrome.release()
    }

    @Test fun `the film's panels are visionOS glass above the bar`() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        activity.setTheme(R.style.AppTheme)
        val view = LayoutInflater.from(activity).inflate(R.layout.pov_player_tv, null, false) as PlayerView
        activity.setContentView(view)
        val chrome = CameoTvPlayerChrome(view)
        chrome.setTitle("Harbour Lights", "S1 · E3")
        view.showController()
        layout(view)
        val host = view.findViewById<android.widget.FrameLayout>(R.id.pov_controller_root)
        val panel = CameoTvPlayerPanel(host, view.findViewById(R.id.pov_bottom_scrim))
        panel.open(R.id.pov_player_episodes, "Episodes")
        val row = panel.row()
        val cells = (1..5).map { number ->
            panel.card("episode:$number", null, "$number. The Lamp at Carrow Point", "52 min", active = number == 3, width = 160f) {}.first
                .also { row.addView(it, android.widget.LinearLayout.LayoutParams(panel.px(160f), -2).apply { if (number > 1) marginStart = panel.px(14f) }) }
        }
        panel.link(cells)
        layout(view)
        val sheet = view.findViewWithTag<View>("cameo-tv:player-panel")
        assertTrue("The panel is visionOS glass", sheet.background is CameoSpatial.WindowGlass)
        assertEquals("As wide as the bar: 1008 points", 1512, sheet.width)
        render(view, "quest-player-episodes.png")
        panel.open(R.id.pov_player_info, "")
        panel.info("Harbour Lights", "Drama · 2025 · 52 min", listOf("4K", "CC"), "Play from the beginning", {}, "More episodes") {}
        layout(view)
        render(view, "quest-player-info.png")
        val play = view.findViewWithTag<android.widget.TextView>("cameo-tv:player-plate:Play from the beginning")
        assertEquals("Play is visionOS's Selected button", 0xFF000000.toInt(), play.currentTextColor)
        chrome.release()
    }

    @Test fun `the Quest scene hears when the player comes and goes`() {
        var heard = 0
        val watcher: () -> Unit = { heard++ }
        CameoSpatial.watch(watcher)
        try {
            CameoSpatial.playerOnScreen(true)
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(CameoSpatial.playerShown)
            assertEquals(1, heard)
            CameoSpatial.playerOnScreen(true)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals("Only a change is announced", 1, heard)
            CameoSpatial.playerOnScreen(false)
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse(CameoSpatial.playerShown)
            assertEquals(2, heard)
        } finally {
            CameoSpatial.unwatch(watcher)
            CameoSpatial.playerOnScreen(false)
        }
    }

    private fun layout(view: View) {
        repeat(2) {
            view.measure(View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY))
            view.layout(0, 0, 1920, 1080)
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    /** The window over a stand-in room dimmed to a third (as while a film plays), a fixture film still behind the controls. */
    private fun render(player: View, name: String) {
        val folder = out ?: return
        check(folder.mkdirs() || folder.isDirectory)
        val left = 200f
        val top = 120f
        val width = (left * 2 + 1920f).roundToInt()
        val height = (top * 2 + 1080f).roundToInt()
        val image = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(image)
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), Paint().apply {
            shader = LinearGradient(0f, 0f, 0f, height.toFloat(), 0xFF8A8278.toInt(), 0xFF4A443D.toInt(), Shader.TileMode.CLAMP)
        })
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), Paint().apply { color = Color.argb((255 * .7f).roundToInt(), 0, 0, 0) })
        canvas.save(); canvas.translate(left, top)
        val corner = CameoSpatial.WINDOW_CORNER_POINTS * 1.5f
        canvas.clipPath(android.graphics.Path().apply { addRoundRect(0f, 0f, 1920f, 1080f, corner, corner, android.graphics.Path.Direction.CW) })
        // A film still: a dusk sky over dark hills.
        canvas.drawRect(0f, 0f, 1920f, 1080f, Paint().apply {
            shader = LinearGradient(0f, 0f, 0f, 1080f, intArrayOf(0xFF1E3A5F.toInt(), 0xFFE08A4A.toInt(), 0xFF2B1A12.toInt()),
                floatArrayOf(0f, .62f, 1f), Shader.TileMode.CLAMP)
        })
        canvas.drawCircle(1340f, 600f, 220f, Paint().apply {
            shader = RadialGradient(1340f, 600f, 220f, 0xCCFFE2B0.toInt(), 0x00FFE2B0, Shader.TileMode.CLAMP)
        })
        player.findViewById<View>(androidx.media3.ui.R.id.exo_shutter)?.visibility = View.GONE
        player.background = null
        player.draw(canvas)
        canvas.restore()
        File(folder, name).outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
