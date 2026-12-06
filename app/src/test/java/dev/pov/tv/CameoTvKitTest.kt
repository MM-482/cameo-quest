package dev.pov.tv

import android.app.Activity
import android.app.UiModeManager
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.drawable.BitmapDrawable
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.ListView
import android.widget.TextView
import dev.pov.tv.data.MediaItemData
import dev.pov.tv.data.PlaybackIdentity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowDialog
import java.io.File
import java.time.Duration

/**
 * Cameo's TV screens against Apple's tvOS design kit (1920x1080 points; one point is one pixel on this screen).
 * With CAMEO_RENDER_DIR set, each check also saves its picture there (native test renders of fixture data, not
 * physical-TV captures).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w960dp-h540dp-land-television-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class CameoTvKitTest {
    private val out = System.getenv("CAMEO_RENDER_DIR")?.takeIf(String::isNotBlank)?.let(::File)

    @Test fun `the tab bar is the kit's - a capsule 68 points tall 45 down, tabs 56 tall with 36 points beside their labels`() = withHome { _, root, _ ->
        val home = requireNotNull(root.findViewWithTag<View>("nav:home"))
        val box = bounds(root, home)
        val bar = bounds(root, requireNotNull(root.findViewWithTag<View>("cameo-tv:navigation-bar")))
        assertEquals("The capsule's top is 45 points down", 45, bar.top)
        assertEquals(68, bar.height())
        assertEquals("A tab is 56 points tall, 6 inside the capsule", 56, box.height())
        assertEquals(51, box.top)
        assertEquals(6, box.left - bar.left)
        val movies = bounds(root, requireNotNull(root.findViewWithTag<View>("nav:movie")))
        assertEquals("Tabs stand side by side", box.right, movies.left)
        assertEquals("The capsule is centred", 1920f, (bar.left + bar.right).toFloat(), 2f)
        val text = descendants(home).filterIsInstance<TextView>().single()
        assertEquals("36.5 points on either side of the label", 73f, box.width() - text.paint.measureText(text.text.toString()), 2.5f)
        assertEquals("A resting tab is #999999", CameoTvKit.TAB_RESTING, descendants(requireNotNull(root.findViewWithTag<View>("nav:movie"))).filterIsInstance<TextView>().single().currentTextColor)
        val label = descendants(home).filterIsInstance<TextView>().single()
        assertEquals("The kit's tab label is 29 points", 29f, label.textSize, .6f)
        // Everything in the bar shares one centre line.
        val centre = box.centerY()
        listOf("cameo-tv:brand", "nav:quick").mapNotNull { root.findViewWithTag<View>(it) }.forEach {
            assertEquals(centre.toFloat(), bounds(root, it).exactCenterY(), 2f)
        }
        export(root, "home.png")
    }

    @Test fun `Up Next is tvOS's lockup - a 16 to 9 picture with its progress inside and the title under it`() = withHome { _, root, recent ->
        val cards = descendants(root).filter { (it.tag as? String)?.startsWith("cameo-tv:resume:") == true }
        assertEquals(recent.size, cards.size)
        val card = cards.first()
        val art = bounds(root, requireNotNull(card.findViewWithTag<View>("cameo-tv:card-art")))
        assertEquals("Sixteen to nine", 16f / 9f, art.width().toFloat() / art.height(), .03f)
        assertEquals("Five to a row with the kit's 40 point gutter: 320 by 180", 320, art.width())
        assertEquals(180, art.height())
        assertEquals("80 points from the side", 80, art.left)
        val second = bounds(root, requireNotNull(cards[1].findViewWithTag<View>("cameo-tv:card-art")))
        assertEquals(40, second.left - art.right)
        val progress = bounds(root, requireNotNull(card.findViewWithTag<View>("cameo-tv:card-progress")))
        assertTrue("The progress bar lies inside the picture, 16 points from its sides and foot, 10 points thick",
            progress.left - art.left == 16 && art.right - progress.right == 16 && art.bottom - progress.bottom == 16 && progress.height() == 10)
        val title = requireNotNull(card.findViewWithTag<TextView>("cameo-tv:card-title"))
        val subtitle = requireNotNull(card.findViewWithTag<TextView>("cameo-tv:card-subtitle"))
        assertTrue("The title stands under the picture", bounds(root, title).top >= art.bottom)
        assertEquals(25f, title.textSize, .6f)
        assertEquals("S1, E2  ·  8m left", subtitle.text.toString())
        assertTrue(bounds(root, subtitle).top >= bounds(root, title).bottom - 2)
        // Focus grows the picture by tvOS's set amount and the caption steps down with it.
        assertTrue(card.requestFocus())
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(600))
        val picture = requireNotNull(card.findViewWithTag<View>("cameo-tv:card-art")).parent as View
        assertEquals("About 50 points wider", 50f, picture.width * (picture.scaleX - 1f), 3f)
        val caption = requireNotNull(card.findViewWithTag<View>("cameo-tv:card-caption"))
        assertEquals(picture.height * (picture.scaleY - 1f) / 2f, caption.translationY, 1.5f)
        frame(root)
        export(root, "home-upnext-focus.png")
    }

    @Test fun `the page dots are round, 10 points across and 22 apart in a 26 point capsule`() = withHome { _, root, _ ->
        val dots = requireNotNull(root.findViewWithTag<View>("cameo-tv:hero-dots"))
        assertEquals(26, dots.height)
        assertEquals(CameoTvPageDots.width(5) * 2, dots.width)
        val picture = Bitmap.createBitmap(dots.width, dots.height, Bitmap.Config.ARGB_8888)
        dots.draw(Canvas(picture))
        // The first dot is lit; every dot is as tall as it is wide.
        fun lit(x: Int, y: Int) = Color.alpha(picture.getPixel(x, y)) > 200 && Color.red(picture.getPixel(x, y)) > 240
        // The first dot starts 18 points inside the capsule.
        val first = 18 + 5
        assertTrue(lit(first, 13))
        assertTrue("Round: lit 4 points from its centre across and down, not 7", lit(first + 4, 13) && lit(first, 13 + 4) && !lit(first + 7, 13) && !lit(first, 13 + 7))
        // White at 30% over the capsule, which over Home's picture carries the picture, toned down, under its tint.
        assertTrue("The next dot is dim", !lit(first + 22, 13) && Color.red(picture.getPixel(first + 22, 13)) in 60..200)
    }

    @Test fun `an alert is the kit's compact card with stacked buttons`() = withHome { activity, _, _ ->
        CameoPanels.builder(activity, ThemeSpec.CAMEO_AURORA).setTitle("Remove from Continue Watching?")
            .setMessage("The Last Horizon will leave Continue Watching on this TV. Your place in it is kept.")
            .setPositiveButton("Remove", null).setNegativeButton("Cancel", null).show()
        val decor = requireNotNull(ShadowDialog.getLatestDialog().window).decorView as ViewGroup
        frame(decor)
        val card = bounds(decor, requireNotNull(decor.findViewWithTag<View>("cameo:tv-panel")))
        assertEquals("504 points wide", 504, card.width())
        assertEquals("Centred", 960f, card.exactCenterX(), 1f)
        assertEquals(540f, card.exactCenterY(), 2f)
        val buttons = descendants(decor).filterIsInstance<Button>()
        assertEquals(2, buttons.size)
        buttons.forEach {
            val box = bounds(decor, it)
            assertEquals("Buttons are 440 by 66", 440, box.width())
            assertEquals(66, box.height())
            assertEquals(29f, it.textSize, .6f)
        }
        assertEquals("Stacked 16 points apart", 16, bounds(decor, buttons[1]).top - bounds(decor, buttons[0]).bottom)
        assertEquals("32 points of card under the last button", 32, card.bottom - bounds(decor, buttons[1]).bottom)
        val title = requireNotNull(decor.findViewWithTag<TextView>("cameo:tv-panel:title"))
        assertEquals("31 point Bold title, 48 points under the card's top", 31f, title.textSize, .6f)
        assertEquals(48, bounds(decor, title).top - card.top)
        val message = requireNotNull(decor.findViewWithTag<TextView>("cameo:tv-panel:message"))
        assertEquals(25f, message.textSize, .6f)
        assertEquals("On a 32 point line", 32, message.lineHeight)
        assertEquals("At half strength", 0x80, Color.alpha(message.currentTextColor))
        export(decor, "alert.png")
    }

    @Test fun `a list of choices is the kit's context menu - a 440 point platter, rows 70 apart, no buttons`() = withHome { activity, _, _ ->
        CameoPanels.builder(activity, ThemeSpec.CAMEO_AURORA).setTitle("Subtitle Size")
            .setSingleChoiceItems(arrayOf("Small", "Medium", "Large", "Extra Large"), 1, null)
            .setNegativeButton("Done", null).show()
        val decor = requireNotNull(ShadowDialog.getLatestDialog().window).decorView as ViewGroup
        frame(decor)
        val card = requireNotNull(decor.findViewWithTag<View>("cameo:tv-panel"))
        assertEquals("The platter is 440 points wide", 440, card.width)
        assertEquals("30 point corners", 30f, (card.background as android.graphics.drawable.GradientDrawable).cornerRadius, .5f)
        val list = descendants(decor).filterIsInstance<ListView>().single()
        assertEquals("Rows reach the platter's sides", 440, list.width)
        val rows = (0 until list.childCount).map(list::getChildAt)
        assertEquals(4, rows.size)
        rows.forEach { assertEquals(70, it.height) }
        assertEquals("Rows follow one another with no gap", rows[0].bottom, rows[1].top)
        assertEquals(25f, (rows[0] as TextView).textSize, .6f)
        assertTrue((rows[1] as android.widget.Checkable).isChecked)
        val header = requireNotNull(decor.findViewWithTag<TextView>("cameo:tv-panel:title"))
        assertEquals("A 23 point upper-case header at half strength", 23f, header.textSize, .6f)
        assertEquals(CameoTvKit.TEXT_SECONDARY, header.currentTextColor)
        assertTrue("No button shows: Back leaves a menu", descendants(decor).filterIsInstance<Button>().none { it.isShown })
        export(decor, "alert-options.png")
    }

    @Test fun `a choice with a message stays an alert with its options and buttons`() = withHome { activity, _, _ ->
        CameoPanels.builder(activity, ThemeSpec.CAMEO_AURORA).setTitle("Subtitle Size").setMessage("Applies to every video.")
            .setSingleChoiceItems(arrayOf("Small", "Medium"), 1, null).setNegativeButton("Done", null).show()
        val decor = requireNotNull(ShadowDialog.getLatestDialog().window).decorView as ViewGroup
        frame(decor)
        assertEquals(504, requireNotNull(decor.findViewWithTag<View>("cameo:tv-panel")).width)
        val list = descendants(decor).filterIsInstance<ListView>().single()
        (0 until list.childCount).map(list::getChildAt).forEach { assertEquals(66, it.height) }
        assertTrue(descendants(decor).filterIsInstance<Button>().any { it.isShown })
    }

    @Test fun `a title page ends in the kit's action area - buttons stacked at the left, the description beside them`() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get()
        shadowOf(requireNotNull(activity.getSystemService(UiModeManager::class.java))).setCurrentModeType(Configuration.UI_MODE_TYPE_TELEVISION)
        try {
            val theme = ThemeSpec.CAMEO_AURORA
            val labels = mapOf("home" to "Home", "movie" to "Movies", "series" to "Shows", "anime" to "Anime", "library" to "Library",
                "search" to "Search", "settings" to "Settings", "quick" to "Dana")
            val renderer = CameoTvRenderer(activity, theme)
            val shell = renderer.shell(labels.map { (key, label) -> ConceptDestination(key, label) {} }) { "series" }
            val item = MediaItemData("tt7654321", "series", "Harbour Lights", "2025", "https://public-fixture.example/s.jpg",
                "https://public-fixture.example/s-backdrop.jpg",
                "When the lamp at Carrow Point goes dark for the first time in ninety years, the keeper's daughter comes home to " +
                    "a town that has been keeping more than one secret from the sea. A slow, salt-stained mystery in six parts.",
                listOf("Drama", "Mystery"), "52 min", "8.1")
            shell.body.setPadding(0, 56, 0, 0)
            activity.setContentView(shell.root)
            frame(shell.root)
            renderer.titleHero(shell.body, item, { image, address -> image.setImageDrawable(still(activity, address)) })
            val pressed = mutableListOf<String>()
            renderer.titleActions(shell.body, "Play S1 E1" to { pressed += "play" }, false, { true },
                "Browse Episodes" to { pressed += "episodes" }) { pressed += "options" }
            frame(shell.root)
            val root = shell.root
            val buttons = listOf("primary", "episodes", "watchlist", "options").map { requireNotNull(root.findViewWithTag<View>("cameo-tv:title-$it")) }
            val boxes = buttons.map { bounds(root, it) }
            boxes.forEach {
                assertEquals("384 points wide", 384, it.width())
                assertEquals("66 points tall", 66, it.height())
                assertEquals("90 points from the side, as in the kit", 90, it.left)
            }
            boxes.zipWithNext().forEach { (upper, lower) -> assertEquals("82 points from one to the next", 82, lower.top - upper.top) }
            assertEquals("31 point labels", 31f, (buttons.first() as TextView).textSize, .6f)
            assertTrue("The buttons end inside the first screen", boxes.last().bottom <= 1080 - 40)
            buttons.zipWithNext().forEach { (upper, lower) -> assertEquals(lower.id, upper.nextFocusDownId); assertEquals(upper.id, lower.nextFocusUpId) }
            val synopsis = requireNotNull(root.findViewWithTag<TextView>("cameo-tv:title-synopsis"))
            val about = bounds(root, synopsis)
            assertTrue("The description stands beside the buttons", about.left >= boxes.first().right + 40 && about.top in boxes.first().top - 4..boxes.first().top + 12)
            assertEquals("29 points on a 36 point line", 29f, synopsis.textSize, .6f)
            assertEquals(36, synopsis.lineHeight)
            assertTrue(synopsis.lineCount <= 4)
            assertEquals("40 points after the buttons", 40, about.left - boxes.first().right)
            val logo = bounds(root, requireNotNull(root.findViewWithTag<View>("cameo-tv:title-logo-box")))
            assertTrue("The logo stands over the action area", logo.bottom <= boxes.first().top && logo.left == 90)
            assertEquals("The kit's logo is 550 by 165 points", 550, logo.width())
            assertEquals(165, logo.height())
            assertNotNull(root.findViewWithTag<View>("cameo-tv:title-more"))
            buttons.first().performClick()
            assertEquals(listOf("play"), pressed)
            assertTrue(buttons.first().requestFocus())
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(400))
            frame(shell.root)
            export(root, "title.png")
        } finally {
            activity.finish()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test fun `the player's Info tab is the kit's - a still, the title and facts, and two stacked buttons at the right`() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get()
        try {
            val root = FrameLayout(activity).apply { background = still(activity, "video") }
            // The playback controls the panel stands above.
            val dock = View(activity).apply { setBackgroundColor(0x66000000) }
            root.addView(dock, FrameLayout.LayoutParams(-1, 300, android.view.Gravity.BOTTOM))
            activity.setContentView(root)
            frame(root)
            val panel = CameoTvPlayerPanel(root, dock)
            panel.open(1, "")
            val pressed = mutableListOf<String>()
            val info = panel.info("Harbour Lights", "Season 1 · Episode 2  ·  2025  ·  Drama  ·  52:10", listOf("4K", "DOLBY VISION", "5.1", "CC"),
                "From Beginning", { pressed += "start" }, "Playback Details", { pressed += "details" })
            info.about.text = "When the lamp at Carrow Point goes dark for the first time in ninety years, the keeper's daughter comes home " +
                "to a town that has been keeping more than one secret from the sea. A slow, salt-stained mystery in six parts, told over one winter."
            info.about.visibility = View.VISIBLE
            info.still.setImageDrawable(still(activity, "still"))
            frame(root)
            panel.place()
            frame(root)
            val sheet = bounds(root, requireNotNull(root.findViewWithTag<View>("cameo-tv:player-panel")))
            assertEquals("The panel is 1760 points wide, 80 from each side", 1760, sheet.width())
            assertEquals(80, sheet.left)
            assertTrue("It stands just above the controls", sheet.bottom <= 1080 - 300)
            val picture = bounds(root, info.still)
            assertEquals(368, picture.width())
            assertEquals(207, picture.height())
            listOf(info.primary, info.secondary).forEach {
                val box = bounds(root, it)
                assertEquals("Buttons are 360 by 66", 360, box.width())
                assertEquals(66, box.height())
                assertEquals(31f, it.textSize, .6f)
            }
            assertEquals("28 points between the two", 28, bounds(root, info.secondary).top - bounds(root, info.primary).bottom)
            assertTrue("Stacked at the right", bounds(root, info.secondary).top > bounds(root, info.primary).bottom && bounds(root, info.primary).right > 1920 - 200)
            assertEquals(31f, info.name.textSize, .6f)
            assertEquals(25f, info.about.textSize, .6f)
            assertEquals(32, info.about.lineHeight)
            assertTrue(info.about.lineCount <= 3)
            val badges = requireNotNull(root.findViewWithTag<ViewGroup>("cameo-tv:player-badges"))
            assertEquals("Every badge shows whole beside the facts", listOf("4K", "DOLBY VISION", "5.1", "CC"),
                (0 until badges.childCount).map { badges.getChildAt(it) as TextView }.filter { it.width > 30 && it.layout.getEllipsisCount(0) == 0 }.map { it.text.toString() })
            assertEquals("The still sits 20 points inside the panel", 20, picture.left - sheet.left)
            assertEquals(0, info.primary.layout.getEllipsisCount(0))
            assertEquals(info.primary, panel.firstFocusable())
            info.primary.performClick()
            assertEquals(listOf("start"), pressed)
            assertTrue(info.primary.requestFocus())
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(400))
            export(root, "player-info.png")
        } finally {
            activity.finish()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test fun `picture in picture is the video itself with rounded corners, 570 by 320 points`() = withHome { activity, root, _ ->
        val pip = CameoTvPictureInPicture(activity, ThemeSpec.CAMEO_AURORA)
        root.addView(pip.frame, pip.layout(102))
        pip.update("Harbour Lights", "Playing")
        frame(root)
        val box = bounds(root, pip.frame)
        assertEquals(570, box.width())
        assertEquals(320, box.height())
        assertEquals("80 points from the side of the screen", 1920 - 80, box.right)
        // Nothing stands behind the video: it fills the frame, and the frame's rounded outline clips it.
        assertEquals(box, bounds(root, pip.video))
        assertEquals(0, pip.frame.paddingLeft + pip.frame.paddingTop + pip.frame.paddingRight + pip.frame.paddingBottom)
        assertTrue("The frame clips to its outline", pip.frame.clipToOutline)
        assertEquals("24 point corners", 24f, (pip.frame.background as android.graphics.drawable.GradientDrawable).cornerRadius, .5f)
        assertTrue(pip.frame.outlineProvider === android.view.ViewOutlineProvider.BACKGROUND)
        val edge = requireNotNull(pip.frame.findViewWithTag<View>("cameo-tv:pip-edge"))
        assertEquals(box, bounds(root, edge))
        assertTrue("The hairline is drawn over the video", pip.frame.indexOfChild(edge) > pip.frame.indexOfChild(pip.video) && !edge.willNotDraw())
        export(root, "pip.png")
        // With focus the picture shows the kit's three round controls, 90 points apart, their centres 235 points down.
        val controls = requireNotNull(pip.frame.findViewWithTag<ViewGroup>("cameo-tv:pip-controls"))
        assertTrue("No controls until the picture has focus", !controls.isShown)
        pip.focus(true)
        frame(root)
        assertTrue(controls.isShown)
        assertEquals(3, controls.childCount)
        val cells = (0 until 3).map { bounds(root, controls.getChildAt(it)) }
        assertEquals("90 points from one control to the next", 90, cells[1].left - cells[0].left)
        assertEquals(90, cells[2].left - cells[1].left)
        assertEquals("Centred on the picture", box.exactCenterX(), cells[1].exactCenterX(), 1f)
        assertEquals("Their centres are 235 points down", 235f, cells[0].exactCenterY() - box.top, 1f)
        val name = requireNotNull(pip.frame.findViewWithTag<TextView>("cameo-tv:pip-control-name"))
        assertEquals(CameoTvPictureInPicture.FULL_SCREEN, pip.chosen)
        assertEquals("Full Screen", name.text.toString())
        assertTrue(pip.move(1)); assertEquals("Move", name.text.toString())
        assertTrue(pip.move(1)); assertEquals(CameoTvPictureInPicture.CLOSE, pip.chosen); assertEquals("Close", name.text.toString())
        assertTrue("Right at the last control leaves the choice where it is", !pip.move(1))
        assertTrue(pip.move(-1)); assertTrue(pip.move(-1)); assertTrue("Left at the first control lets focus leave", !pip.move(-1))
        frame(root)
        export(root, "pip-controls.png")
        // A pointer (the Quest's controller) lights the control it rests on, and a press acts on the one under it.
        fun pointer(action: Int, at: Rect?, source: Int = android.view.InputDevice.SOURCE_MOUSE): Boolean {
            val x = at?.let { it.exactCenterX() - box.left } ?: (box.width() / 2f)
            val y = at?.let { it.exactCenterY() - box.top } ?: 20f
            val event = android.view.MotionEvent.obtain(0L, 0L, action, x, y, 0).apply { this.source = source }
            return try {
                if (action == android.view.MotionEvent.ACTION_DOWN) pip.frame.dispatchTouchEvent(event)
                else pip.frame.dispatchGenericMotionEvent(event)
            } finally { event.recycle() }
        }
        pointer(android.view.MotionEvent.ACTION_HOVER_ENTER, cells[1])
        assertEquals(CameoTvPictureInPicture.MOVE, pip.chosen); assertEquals("Move", name.text.toString())
        pointer(android.view.MotionEvent.ACTION_HOVER_MOVE, cells[2])
        assertEquals(CameoTvPictureInPicture.CLOSE, pip.chosen)
        pointer(android.view.MotionEvent.ACTION_HOVER_EXIT, cells[2])
        assertEquals("A pinch starting where the pointer rests keeps its choice", CameoTvPictureInPicture.CLOSE, pip.chosen)
        pointer(android.view.MotionEvent.ACTION_DOWN, cells[1], android.view.InputDevice.SOURCE_TOUCHSCREEN)
        assertEquals("A press acts on the control under it", CameoTvPictureInPicture.MOVE, pip.chosen)
        pointer(android.view.MotionEvent.ACTION_HOVER_MOVE, null)
        assertEquals("Elsewhere on the picture a press returns to the video", CameoTvPictureInPicture.FULL_SCREEN, pip.chosen)
        pip.focus(false)
        assertTrue(!controls.isShown)
    }

    @Test fun `the paused cast card gives every face its own column`() = withHome { activity, root, _ ->
        val insight = CameoTvInsight(root)
        val cast = listOf("Tom Holland", "Sadie Sink", "Zendaya", "Mark Ruffalo").mapIndexed { index, name ->
            CameoPersonCredit("Q$index", name, "cast", CameoPortrait("https://fixture.invalid/$index.jpg", "", "", "", "", ""))
        }
        CameoTvInsight::class.java.getDeclaredField("wantedFor").apply { isAccessible = true }.set(insight, "movie:tt1234567")
        CameoTvInsight::class.java.getDeclaredMethod("show", List::class.java, String::class.java).apply { isAccessible = true }
            .invoke(insight, cast, "movie:tt1234567")
        frame(root)
        val card = requireNotNull(root.findViewWithTag<ViewGroup>("cameo-tv:insight"))
        val faces = card.getChildAt(1) as ViewGroup
        assertEquals(cast.size, faces.childCount)
        val scale = root.resources.displayMetrics.widthPixels / 960f
        for (index in 0 until faces.childCount) {
            val column = faces.getChildAt(index) as ViewGroup
            assertEquals("Column $index is a whole 76 points wide", Math.round(76 * scale), column.width)
            assertTrue("Its face is a whole circle", column.getChildAt(0).let { it.left >= 0 && it.right <= column.width })
        }
        assertTrue("The card holds the whole row", card.width >= faces.right + card.paddingRight)
        insight.release()
    }

    @Test fun `the picture chooser for a profile`() = withHome { activity, _, _ ->
        val ui = ConceptUi(activity, ThemeSpec.CAMEO_AURORA)
        val who = CameoTvWhoIsWatching(activity, ThemeSpec.CAMEO_AURORA.palette) { weight -> ui.font(weight) }
        val dialog = who.choosePicture(activity, CameoTvWhoIsWatching.Person("p", "Dana", kids = false, current = true, picture = "cat")) {}
        val decor = requireNotNull(dialog.window).decorView as ViewGroup
        frame(decor)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(400))
        frame(decor)
        val keys = listOf("initials", "fox", "panda", "tiger", "frog", "octopus", "unicorn", "dog", "cat")
        val cells = keys.map { requireNotNull(decor.findViewWithTag<ViewGroup>("cameo-tv:picture:$it")) }
        val boxes = cells.map { bounds(decor, it) }
        assertEquals("184 point circles, 40 points apart", 184 + 40, boxes[1].left - boxes[0].left)
        assertEquals("The second row starts under the first", boxes[0].left, boxes[7].left)
        assertEquals("The grid stands in the middle of the screen", 1920, boxes[0].left + boxes[6].right)
        // A name stands close under its own circle, well clear of the row below.
        val fox = cells[1]
        val circle = bounds(decor, (fox.getChildAt(0) as ViewGroup).getChildAt(0))
        val name = fox.getChildAt(1) as TextView
        assertEquals(184, circle.width())
        assertEquals(29f, name.textSize, .6f)
        assertTrue("The name is within 24 points of its circle", bounds(decor, name).top - circle.bottom in 8..24)
        assertTrue("and farther from the row below", boxes[7].top - bounds(decor, name).bottom >= 30)
        // The chosen picture has focus, has grown, and wears its tick in front.
        val cat = cells[8]
        assertTrue(cat.isFocused)
        val stage = cat.getChildAt(0) as ViewGroup
        val tick = stage.getChildAt(1)
        assertTrue(tick.visibility == View.VISIBLE && tick.translationZ > stage.getChildAt(0).translationZ)
        assertTrue("The whole chooser fits the screen", bounds(decor, cells.last()).bottom < 1080 - 60)
        export(decor, "picture-chooser.png")
        dialog.dismiss()
    }

    private fun withHome(test: (Activity, FrameLayout, List<PlaybackStore.Recent>) -> Unit) {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get()
        shadowOf(requireNotNull(activity.getSystemService(UiModeManager::class.java))).setCurrentModeType(Configuration.UI_MODE_TYPE_TELEVISION)
        activity.getSharedPreferences("pov_appearance", Context.MODE_PRIVATE).edit().clear().putString("theme", ThemeSpec.CAMEO_AURORA.id).commit()
        try {
            val theme = ThemeSpec.CAMEO_AURORA
            var selected = "home"
            val labels = mapOf("home" to "Home", "movie" to "Movies", "series" to "Shows", "anime" to "Anime", "library" to "Library",
                "search" to "Search", "settings" to "Settings", "quick" to "Dana")
            val targets = labels.map { (key, label) -> ConceptDestination(key, label) { if (key != "quick") selected = key } }
            val renderer = CameoTvRenderer(activity, theme)
            val shell = renderer.shell(targets) { selected }
            val movies = (1..7).map {
                MediaItemData("tt123456$it", "movie", if (it == 1) "The Last Horizon" else "Northern Line $it", "2026",
                    "https://public-fixture.example/$it.jpg", "https://public-fixture.example/$it-backdrop.jpg",
                    "A survey crew at the edge of the map finds a signal that should not be there.", listOf("Sci-Fi"), runtime = "2h 08m")
            }
            val shows = (1..5).map {
                MediaItemData("tt765432$it", "series", "Harbour Lights $it", "2025",
                    "https://public-fixture.example/s$it.jpg", "https://public-fixture.example/s$it-backdrop.jpg", genres = listOf("Drama"))
            }
            val recent = shows.take(3).mapIndexed { index, item ->
                PlaybackStore.Recent("fixture:s$index", item.title, PlaybackIdentity(item.imdbId, "series", item.title, season = 1, episode = index + 2),
                    120_000L + index * 60_000L, 600_000L)
            } + movies.drop(1).take(3).mapIndexed { index, item ->
                PlaybackStore.Recent("fixture:m$index", item.title, PlaybackIdentity(item.imdbId, "movie", item.title), 1_800_000L, 7_680_000L)
            }
            renderer.home(shell.body, shell.heroBackdrop, shell.backdropArt, ConceptHomeData(movies, shows, recent),
                ConceptHomeCallbacks({ image, address -> image.setImageDrawable(still(activity, address)) }, {}, {}, {}, {}, { _, _ -> }, {})) {}
            activity.setContentView(shell.root)
            frame(shell.root)
            test(activity, shell.root, recent)
        } finally {
            activity.finish()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    /** A stand-in picture: a soft two-colour wash chosen by the address, so neighbouring cards differ. */
    private fun still(context: Context, address: String): BitmapDrawable {
        val hue = (address.hashCode() and 0x7FFFFFFF) % 360
        val bitmap = Bitmap.createBitmap(64, 36, Bitmap.Config.ARGB_8888)
        val paint = Paint().apply {
            shader = LinearGradient(0f, 0f, 64f, 36f, Color.HSVToColor(floatArrayOf(hue.toFloat(), .55f, .62f)),
                Color.HSVToColor(floatArrayOf((hue + 48f) % 360f, .65f, .28f)), Shader.TileMode.CLAMP)
        }
        Canvas(bitmap).drawRect(0f, 0f, 64f, 36f, paint)
        return BitmapDrawable(context.resources, bitmap)
    }

    private fun frame(root: View) {
        repeat(2) {
            root.measure(View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY))
            root.layout(0, 0, 1920, 1080)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(400))
        }
    }

    private fun export(root: View, name: String) {
        val folder = out ?: return
        check(folder.mkdirs() || folder.isDirectory)
        val bitmap = Bitmap.createBitmap(1920, 1080, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(0xFF101012.toInt())
        root.draw(canvas)
        File(folder, name).outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    }

    private fun bounds(root: ViewGroup, view: View) = Rect(0, 0, view.width, view.height).also { root.offsetDescendantRectToMyCoords(view, it) }
    private fun descendants(view: View): List<View> = listOf(view) + if (view is ViewGroup)
        (0 until view.childCount).flatMap { descendants(view.getChildAt(it)) } else emptyList()
}
