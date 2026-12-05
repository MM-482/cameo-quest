package dev.pov.tv

import android.app.Activity
import android.content.Context
import android.content.DialogInterface
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import dev.pov.tv.data.EpisodeData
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
import java.util.concurrent.CompletableFuture
import kotlin.math.roundToInt

/**
 * The phone's glass designs against Apple's iOS 27 design kit: the tab bar with its Search circle, the rail a
 * screen wider than tall gets, the toolbar, lists, the search screen, the title page and the alert. With
 * CAMEO_RENDER_DIR set each screen is also saved as a picture (native test renders of made-up artwork, not
 * captures from a phone).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class CameoPhoneKitTest {
    private val out = System.getenv("CAMEO_RENDER_DIR")?.takeIf(String::isNotBlank)?.let(::File)
    private val theme = MobileCameoTheme.DEEP_CURRENT

    // ---------------------------------------------------------------- The tab bar

    /** The kit's own iPhone frame: 402 by 874 points. */
    @Test fun `the phone's colours are the kit's dark appearance`() {
        val colours = theme.palette
        assertEquals("Backgrounds / Primary", 0xFF000000.toInt(), colours.background)
        assertEquals("Backgrounds / Secondary", 0xFF1C1C1E.toInt(), colours.panel)
        assertEquals("Labels / Primary", 0xFFFFFFFF.toInt(), colours.text)
        assertEquals("Labels / Secondary", 0xB3EBEBF5.toInt(), colours.muted)
        assertEquals("Accents / Blue is the tint", 0xFF0091FF.toInt(), colours.accent)
        assertEquals("and fills a prominent button", 0xFF0091FF.toInt(), colours.primaryButton)
        assertEquals("under a white label", Color.WHITE, colours.buttonText)
        assertEquals("White ink on the tint", Color.WHITE, CameoPhoneKit.inkOn(colours.accent))
    }

    @Test @Config(qualifiers = "w402dp-h874dp-port-mdpi")
    fun `the tab bar is the kit's capsule with Search as a circle of its own`() = screen(402, 874) { stage ->
        val bar = stage.box("mobile:bottom-nav")
        val capsule = stage.box("mobile:tab-capsule")
        val circle = stage.box("mobile:tab-search")
        assertEquals("21 points from the left edge", 21, bar.left)
        assertEquals("21 from the right", 402 - 21, bar.right)
        assertEquals("21 from the bottom", 874 - 21, bar.bottom)
        assertEquals("62 tall", 62, bar.height())
        assertEquals("The capsule is the bar less the circle and the 8 between them", 290, capsule.width())
        assertEquals(62, circle.width())
        assertEquals(62, circle.height())
        assertEquals(8, circle.left - capsule.right)
        val home = stage.box("nav:home")
        val browse = stage.box("nav:movie")
        assertEquals("A tab's plate starts 4 points inside the capsule", 4, home.left - capsule.left)
        assertEquals(4, home.top - capsule.top)
        assertEquals("and is 54 tall", 54, home.height())
        // Four tabs share the capsule less 10 at each end: 67.5 each, and the plate reaches 6 past both sides.
        assertTrue("The plate is 12 wider than the tabs' pitch", home.width() in 79..80)
        assertEquals("Neighbours overlap by that 12", 12, home.right - browse.left)
        val search = stage.box("nav:search")
        assertEquals("Search's plate is 54 across", 54, search.width())
        val views = stage.shell.navigationViews
        assertEquals(listOf("Home", "Browse", "Anime", "Library", "Search"), views.values.map { it.contentDescription.toString() })
        val title = stage.shell.root.findViewWithTag<TextView>("mobile:hero:title")
        assertEquals("On a phone the feature's title is the kit's Large Title: 34 on 41", 34f, title.textSize, .01f)
        assertEquals(41, title.lineHeight)
        assertEquals("The toolbar is 44 point controls and 10 under them", 54, stage.box("mobile:header").height())
        val homeLabel = (views.getValue("home") as LinearLayout).getChildAt(1) as TextView
        val browseLabel = (views.getValue("movie") as LinearLayout).getChildAt(1) as TextView
        assertEquals("The chosen tab is in the theme's tint", theme.palette.accent, homeLabel.currentTextColor)
        assertEquals("The others in the glass's own ink", CameoPhoneKit.VIBRANT, browseLabel.currentTextColor)
        assertEquals("10 point labels", 10f, homeLabel.textSize, .01f)
        assertEquals("The label sits 35 points under the plate's top", 35, stage.box(homeLabel).top - home.top)
        assertEquals("Search shows its symbol only", View.GONE, (views.getValue("search") as LinearLayout).getChildAt(1).visibility)
        assertEquals("Content keeps clear of the bar", theme.bottomNavigationClearanceDp, stage.shell.scroller.paddingBottom)
        stage.save("phone-home")
    }

    @Test @Config(qualifiers = "w402dp-h874dp-port-mdpi")
    fun `a system bar under the tab bar counts towards the kit's 21 points`() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val shell = MobileCameoRenderer(controller.get(), theme).shell(emptyList()) { "home" }
            // The root is padded by the system bars; here that padding is set by hand.
            fun barBottom(systemBar: Int): Int {
                shell.root.setPadding(0, 30, 0, systemBar)
                shell.root.measure(View.MeasureSpec.makeMeasureSpec(402, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(874, View.MeasureSpec.EXACTLY))
                shell.root.layout(0, 0, 402, 874)
                return shell.root.findViewWithTag<View>("mobile:bottom-nav").bottom
            }
            assertEquals("8 above a 16 point system bar", 874 - 16 - 8, barBottom(16))
            assertEquals("21 from the screen's edge over a 5 point one", 874 - 21, barBottom(5))
            assertEquals("and with none", 874 - 21, barBottom(0))
        } finally { controller.pause().stop().destroy() }
    }

    /** Apple's foldable, inner screen held sideways: 951 by 669 points. */
    @Test @Config(qualifiers = "w951dp-h669dp-land-mdpi")
    fun `a screen wider than tall has the kit's rail at its right edge`() = screen(951, 669) { stage ->
        val bar = stage.box("mobile:bottom-nav")
        val capsule = stage.box("mobile:tab-capsule")
        val circle = stage.box("mobile:tab-search")
        assertEquals("48 wide", 48, bar.width())
        assertEquals("24 from the right edge", 951 - 24, bar.right)
        assertEquals("24 from the bottom", 669 - 24, bar.bottom)
        assertEquals("As tall as the kit's five-tab rail with Search", 270, bar.height())
        assertEquals("Four tabs at a pitch of 50, with 5 at each end", 210, capsule.height())
        assertEquals(48, circle.height())
        assertEquals("Search stands 12 under the capsule", 12, circle.top - capsule.bottom)
        val home = stage.box("nav:home")
        val browse = stage.box("nav:movie")
        assertEquals("The chosen tab's plate is 58 tall", 58, home.height())
        assertEquals("and starts 1 point inside the capsule", 1, home.top - capsule.top)
        assertEquals("Tabs are 50 apart", 50, browse.top - home.top)
        stage.shell.navigationViews.values.forEach { cell ->
            assertEquals("The rail shows symbols only", View.GONE, (cell as LinearLayout).getChildAt(1).visibility)
            assertTrue("Each still has a full touch area", cell.width >= 48 && cell.height >= 48)
        }
        assertEquals("Page content keeps out of the rail's 84 point column", 84, stage.shell.body.paddingRight)
        assertEquals("No bar along the bottom to clear", 0, stage.shell.scroller.paddingBottom)
        val settings = stage.box("mobile:settings")
        assertEquals("The toolbar's button stands on the rail's axis", bar.exactCenterX(), settings.exactCenterX(), .51f)
        // A row of artwork runs on under the rail to the screen's edge.
        val row = descendants(stage.shell.body).first { it is android.widget.HorizontalScrollView }
        assertEquals(951, stage.box(row).right)
        stage.save("phone-sideways-home")
    }

    /** A narrow foldable cover screen. */
    @Test @Config(qualifiers = "w555dp-h876dp-port-mdpi")
    fun `a wide upright screen keeps the bar no wider than the kit shows it`() = screen(555, 876) { stage ->
        val bar = stage.box("mobile:bottom-nav")
        assertEquals("367 points, as on Apple's foldable held upright", 367, bar.width())
        assertEquals("Centred", 555 / 2f, bar.exactCenterX(), .51f)
        val header = stage.box("mobile:header")
        assertEquals("The larger toolbar: 48 point controls and the kit's 10 under them", 58, header.height())
        val settings = stage.box("mobile:settings")
        val glass = (stage.shell.root.findViewWithTag<ViewGroup>("mobile:settings")).getChildAt(0)
        assertEquals("A 48 point circle of glass", 48, glass.width)
        assertEquals("20 points from the edge", 555 - 20, stage.box(glass).right)
        val strip = stage.box("mobile:categories")
        assertEquals("The bar across the top is the kit's top tab bar: 44 tall", 44, strip.height())
        assertEquals("on the centre line of the row's 48 point buttons", stage.box(glass).exactCenterY(), strip.exactCenterY(), .51f)
        assertEquals("from the page margin, where it cannot be centred beside the Settings button", 20, strip.left)
        assertTrue("and clear of that button", stage.box(glass).left - strip.right >= 12)
        assertEquals(0, settings.top - header.top)
        val chosen = stage.shell.root.findViewWithTag<TextView>("mobile:category:home")
        val other = stage.shell.root.findViewWithTag<TextView>("mobile:category:movie")
        assertEquals("Tabs are 36 tall", 36, chosen.height)
        assertEquals("4 inside the bar", 4, stage.box(chosen).top - strip.top)
        assertEquals(4, stage.box(chosen).left - strip.left)
        assertEquals("15 on 20 labels", 15f, chosen.textSize, .01f)
        assertEquals(20, chosen.lineHeight)
        assertEquals("The chosen tab's label is in the tint", theme.palette.accent, chosen.currentTextColor)
        assertEquals("the others in the kit's #8A8A8A", CameoPhoneKit.VIBRANT_SECONDARY, other.currentTextColor)
        val tabs = stage.shell.root.findViewWithTag<HomeCategoryStrip>("mobile:categories")
        assertEquals("The plate rests on the chosen tab", 0f, tabs.position, 0f)
        assertEquals("flat, as the kit draws it", 0f, tabs.lift, 0f)
        assertEquals(listOf("Home", "Shows", "Movies", "Anime", "Library"),
            (stage.shell.root.findViewWithTag<ViewGroup>("mobile:categories")).let { bar -> (0 until bar.childCount).map { (bar.getChildAt(it) as TextView).text.toString() } })
        val title = stage.shell.root.findViewWithTag<TextView>("mobile:hero:title")
        assertEquals("The feature's title is the kit's large title for a foldable: 28 on 34", 28f, title.textSize, .01f)
        assertEquals(34, title.lineHeight)
        val words = descendants(stage.shell.root.findViewWithTag<View>("mobile:header")).filterIsInstance<TextView>()
        assertEquals("The toolbar holds no brand, only the page's small title", listOf<Any?>("mobile:toolbar-title"), words.map { it.tag })
        assertEquals("which is 17 on 22", 17f, words.single().textSize, .01f)
        assertEquals(22, words.single().lineHeight)
        assertEquals("and out of sight until a large title has scrolled away", 0f, words.single().alpha, 0f)
        stage.save("fold-cover-home")
    }

    // ---------------------------------------------------------------- Home

    @Test @Config(qualifiers = "w555dp-h876dp-port-mdpi")
    fun `Home is one picture from the top of the screen over shelves of posters`() = screen(555, 876) { stage ->
        val root = stage.shell.root
        val tall = (876 * .5f).roundToInt()
        val picture = stage.box("mobile:hero-backdrop")
        assertEquals("The picture starts at the top edge", 0, picture.top)
        assertEquals("and is half of the screen tall, so the shelves under it are in view", tall, picture.height())
        val pages = root.findViewWithTag<LinearLayout>("mobile:hero:pages")
        assertEquals("Six titles take turns on it: films, with a show after every second one", 6, pages.childCount)
        assertEquals("1 of 6", pages.contentDescription)
        assertEquals("iOS's page dots", 8, pages.getChildAt(0).width)
        assertEquals("on the kit's platter, 24 tall, 6 above the picture's end", picture.bottom - 6 - 8, stage.box(pages.getChildAt(0)).bottom)
        assertEquals("8 apart", 16, pages.getChildAt(1).left - pages.getChildAt(0).left)
        assertEquals("12 in from the platter's ends", 12, pages.getChildAt(0).left)
        assertTrue("in a touch area a thumb can hit, which steps through the titles", pages.isClickable && pages.height >= 32)
        assertTrue(pages.performClick())
        assertEquals("2 of 6", pages.contentDescription)
        assertEquals("Play Dune: Part Two", root.findViewWithTag<View>("mobile:hero:explore").contentDescription)
        assertEquals("Each title has its own picture in the backdrop, under the shade", 7, stage.shell.heroBackdrop.childCount)
        assertEquals("and only the one in turn shows", listOf(1f, 0f, 0f, 0f, 0f, 0f),
            (0 until 6).map { stage.shell.heroBackdrop.getChildAt(it).alpha })
        assertEquals("The kit's large button", 50, stage.box("mobile:hero:explore").height())
        assertEquals("Play Dune: Part Two", root.findViewWithTag<View>("mobile:hero:explore").contentDescription)
        assertEquals("with a 50 point circle of glass beside it", 50, stage.box("mobile:hero:save").width())
        assertEquals("Centred on a screen this narrow", 555 / 2f, stage.box("mobile:hero:controls").exactCenterX(), 1f)
        assertEquals("The words end 36 above the picture's end, over the page dots", picture.bottom - 36, stage.box("mobile:hero:controls").bottom)
        val shelves = descendants(root).mapNotNull { (it.tag as? String)?.takeIf { tag -> tag.startsWith("mobile:section:") } }
        assertEquals(listOf("mobile:section:Continue Watching", "mobile:section:Popular Movies", "mobile:section:Popular Shows"), shelves)
        val cards = descendants(root).filter { view ->
            (view.tag as? String)?.let { it.startsWith("mobile:poster:") || it.startsWith("mobile:resume:") } == true
        }
        assertEquals("Two begun, eight films and eight shows", 18, cards.size)
        cards.forEach { card ->
            val art = (card as LinearLayout).getChildAt(0)
            assertEquals("Every title is a poster, 144 wide here", 144, art.width)
            assertEquals("and two by three", 216, art.height)
        }
        val begun = root.findViewWithTag<LinearLayout>("mobile:resume:movie:tt0000012")
        assertEquals("Resume The Batman, 152 min left", begun.contentDescription)
        assertEquals("What was begun shows how far, on the poster", 2, (begun.getChildAt(0) as ViewGroup).childCount - 1)
        val header = root.findViewWithTag<LinearLayout>("mobile:section:Popular Movies")
        assertEquals("A shelf's header is the kit's Title 2", 22f, (header.getChildAt(0) as TextView).textSize, .01f)
        assertTrue("and opens the whole shelf", header.isClickable && header.height >= 44)
    }

    @Test @Config(qualifiers = "w402dp-h874dp-port-mdpi")
    fun `Home's picture and the toolbar's fade reach up behind the status bar`() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val renderer = MobileCameoRenderer(controller.get(), theme)
            val shell = renderer.shell(emptyList()) { "home" }
            renderer.home(shell.body, ConceptHomeData(listOf(MediaItemData("tt1234567", "movie", "Test movie")), emptyList(), emptyList()),
                ConceptHomeCallbacks({ _, _ -> }, {}, {}, {}, {}, { _, _ -> }, {})) {}
            // The root is padded by the system bars; here that padding is set by hand, on a shell no window resets.
            shell.root.setPadding(0, 30, 0, 0)
            shell.root.measure(View.MeasureSpec.makeMeasureSpec(402, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(874, View.MeasureSpec.EXACTLY))
            shell.root.layout(0, 0, 402, 874)
            assertEquals("The picture starts at the screen's top edge, behind the status bar", 0, shell.heroBackdrop.top)
            assertEquals("and keeps its height under the bar", 30 + (874 * .5f).roundToInt(), shell.heroBackdrop.bottom)
            val fade = shell.root.findViewWithTag<View>("mobile:top-fade")
            assertEquals(0, fade.top)
            assertEquals("The fade ends 28 under the toolbar", 30 + 54 + 28, fade.bottom)
            assertEquals("The page itself starts under the toolbar", 30 + 54,
                Rect(0, 0, 1, 1).also { shell.root.offsetDescendantRectToMyCoords(shell.scroller, it) }.top)
        } finally { controller.pause().stop().destroy() }
    }

    @Test @Config(qualifiers = "w555dp-h876dp-port-mdpi")
    fun `a swipe across the page goes to the next place and a shelf keeps its own scrolling`() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val activity = controller.get()
            var place = "home"
            val visited = mutableListOf<String>()
            val destinations = listOf("home", "series", "movie", "anime", "library", "search", "settings").map { key ->
                ConceptDestination(key, key) { visited += key; place = key }
            }
            val shell = MobileCameoRenderer(activity, theme).shell(destinations) { place }
            val shelf = android.widget.HorizontalScrollView(activity).apply {
                addView(View(activity).apply { minimumWidth = 3000 }, ViewGroup.LayoutParams(-2, 200))
            }
            shell.body.addView(View(activity), LinearLayout.LayoutParams(-1, 300))
            shell.body.addView(shelf, LinearLayout.LayoutParams(-1, 200))
            shell.body.addView(View(activity), LinearLayout.LayoutParams(-1, 1500))
            activity.setContentView(shell.root)
            shadowOf(Looper.getMainLooper()).idle()
            shell.root.measure(View.MeasureSpec.makeMeasureSpec(555, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(876, View.MeasureSpec.EXACTLY))
            shell.root.layout(0, 0, 555, 876)
            fun drag(fromX: Float, fromY: Float, toX: Float, toY: Float) {
                val start = android.os.SystemClock.uptimeMillis()
                fun send(action: Int, x: Float, y: Float, at: Long) {
                    val event = android.view.MotionEvent.obtain(start, start + at, action, x, y, 0)
                    try { shell.scroller.dispatchTouchEvent(event) } finally { event.recycle() }
                }
                send(android.view.MotionEvent.ACTION_DOWN, fromX, fromY, 0)
                for (step in 1..4) send(android.view.MotionEvent.ACTION_MOVE, fromX + (toX - fromX) * step / 4, fromY + (toY - fromY) * step / 4, step * 16L)
                send(android.view.MotionEvent.ACTION_UP, toX, toY, 80)
                shadowOf(Looper.getMainLooper()).idle()
            }
            // On the page itself, at thumb height: left goes on, right goes back.
            drag(420f, 600f, 220f, 610f)
            assertEquals("Home, then Shows", listOf("series"), visited)
            drag(420f, 600f, 220f, 610f)
            drag(420f, 600f, 220f, 610f)
            drag(420f, 600f, 220f, 610f)
            assertEquals(listOf("series", "movie", "anime", "library"), visited)
            drag(420f, 600f, 220f, 610f)
            assertEquals("Nothing lies past Library", 4, visited.size)
            drag(220f, 600f, 420f, 590f)
            assertEquals("and a swipe the other way goes back", "anime", visited.last())
            // Up and down is the page's own scrolling.
            drag(300f, 700f, 310f, 400f)
            assertEquals(5, visited.size)
            // A short sideways movement is not a swipe.
            drag(300f, 600f, 270f, 600f)
            assertEquals(5, visited.size)
            // On a shelf of posters: it scrolls while it can, and hands the swipe on at its end.
            shell.scroller.scrollTo(0, 0)
            drag(420f, 400f, 220f, 405f)
            assertEquals("The shelf has more to show that way, so it keeps the swipe", 5, visited.size)
            assertTrue("and scrolls", shelf.scrollX > 0)
            drag(220f, 400f, 420f, 395f)
            assertEquals("and scrolls back the other way, still on the same place", 5, visited.size)
            shelf.scrollTo(0, 0)
            drag(220f, 400f, 420f, 395f)
            assertEquals("At its start a swipe back goes to the place before", listOf("series", "movie", "anime", "library", "anime", "movie"), visited)
            assertTrue(shell.root.findViewWithTag<View>("mobile:category:movie").isSelected)
        } finally { controller.pause().stop().destroy() }
    }

    @Test @Config(qualifiers = "w555dp-h876dp-port-mdpi")
    fun `a page slides with the finger, with the next place's page beside it`() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val activity = controller.get()
            var place = "home"
            val renderer = MobileCameoRenderer(activity, theme)
            val shown = mutableListOf<String>()
            var current: MobilePageHost? = null
            // The screen that owns the pages: it draws the place it is asked for into the host it is given.
            renderer.pageSlide = object : MobilePageSlide {
                override fun show(key: String, host: MobilePageHost, keepPicture: Boolean) {
                    shown += key
                    place = key
                    current = host
                    host.body.removeAllViews()
                    host.body.addView(TextView(activity).apply { text = key; tag = "page:$key" }, LinearLayout.LayoutParams(-1, 1600))
                }
                override fun settled() = true
            }
            val destinations = listOf("home", "series", "movie", "anime", "library", "search", "settings").map { key -> ConceptDestination(key, key) { place = key } }
            val shell = renderer.shell(destinations) { place }
            shell.body.addView(TextView(activity).apply { text = "home"; tag = "page:home" }, LinearLayout.LayoutParams(-1, 1600))
            activity.setContentView(shell.root)
            fun settle(millis: Long = 0) {
                if (millis > 0) shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(millis)) else shadowOf(Looper.getMainLooper()).idle()
                shell.root.measure(View.MeasureSpec.makeMeasureSpec(555, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(876, View.MeasureSpec.EXACTLY))
                shell.root.layout(0, 0, 555, 876)
            }
            settle()
            val stage = shell.root.findViewWithTag<ViewGroup>("mobile:stage")
            val bar = shell.root.findViewWithTag<HomeCategoryStrip>("mobile:categories")
            val tabs = shell.root.findViewWithTag<CameoLensLayout>("mobile:tab-capsule")
            assertEquals(1, stage.childCount)
            assertEquals("The selection rests on Home", 0f, bar.position, 0f)
            assertEquals("in the tab bar too", 0f, tabs.position, 0f)
            assertEquals(0f, tabs.lift, 0f)
            val first = shell.scroller
            val start = android.os.SystemClock.uptimeMillis()
            var clock = 0L
            fun touch(action: Int, x: Float, y: Float) {
                clock += 16
                val event = android.view.MotionEvent.obtain(start, start + clock, action, x, y, 0)
                try { first.dispatchTouchEvent(event) } finally { event.recycle() }
            }
            // The finger goes down and moves left: the next place's page is made and both follow the finger.
            touch(android.view.MotionEvent.ACTION_DOWN, 420f, 600f)
            touch(android.view.MotionEvent.ACTION_MOVE, 380f, 602f)
            touch(android.view.MotionEvent.ACTION_MOVE, 320f, 603f)
            assertEquals("Shows is drawn in a page of its own", listOf("series"), shown)
            assertEquals(2, stage.childCount)
            val second = requireNotNull(current).scroller
            assertEquals("The page under the finger has moved as far as the finger", -100f, first.translationX, 0f)
            assertEquals("and the next page stands at its right edge", 555f - 100f, second.translationX, 0f)
            assertEquals("The bar's selection is as far on its way to Shows", 100f / 555f, bar.position, .001f)
            assertEquals("raised into a lens", 1f, bar.lift, 0f)
            assertEquals("The tab bar's glass goes with it, from Home towards Browse", 100f / 555f, tabs.position, .001f)
            assertEquals(1f, tabs.lift, 0f)
            touch(android.view.MotionEvent.ACTION_MOVE, 220f, 603f)
            assertEquals(-200f, first.translationX, 0f)
            // Back the other way under the same finger: the pages come back with it.
            touch(android.view.MotionEvent.ACTION_MOVE, 400f, 603f)
            assertEquals(-20f, first.translationX, 0f)
            assertEquals(535f, second.translationX, 0f)
            // Let go before a third of the way: the first page settles back, and the place is Home again.
            // The finger comes to rest there before it lets go, so the release is not a flick either way.
            repeat(8) { touch(android.view.MotionEvent.ACTION_MOVE, 400f, 603f) }
            touch(android.view.MotionEvent.ACTION_UP, 400f, 603f)
            settle(600)
            assertEquals("Home is asked for again once the page is back", listOf("series", "home"), shown)
            assertEquals("home", place)
            assertEquals(1, stage.childCount)
            assertEquals(0f, stage.getChildAt(0).translationX, 0f)
            assertEquals(0f, bar.position, .001f)
            assertEquals("The selection has come to rest", 0f, bar.lift, .001f)
            assertEquals(0f, tabs.position, .001f)
            assertEquals(0f, tabs.lift, .001f)
            // This time past half way: the next place takes over and the page that left is let go.
            val home = stage.getChildAt(0) as android.widget.ScrollView
            fun touchHome(action: Int, x: Float, y: Float) {
                clock += 16
                val event = android.view.MotionEvent.obtain(start, start + clock, action, x, y, 0)
                try { home.dispatchTouchEvent(event) } finally { event.recycle() }
            }
            touchHome(android.view.MotionEvent.ACTION_DOWN, 500f, 600f)
            touchHome(android.view.MotionEvent.ACTION_MOVE, 440f, 602f)
            touchHome(android.view.MotionEvent.ACTION_MOVE, 200f, 603f)
            assertEquals(-300f, home.translationX, 0f)
            repeat(8) { touchHome(android.view.MotionEvent.ACTION_MOVE, 200f, 603f) }
            touchHome(android.view.MotionEvent.ACTION_UP, 200f, 603f)
            settle(600)
            assertEquals(listOf("series", "home", "series"), shown)
            assertEquals("series", place)
            assertEquals("Only the page of Shows is left", 1, stage.childCount)
            assertEquals(0f, stage.getChildAt(0).translationX, 0f)
            assertNotNull(stage.findViewWithTag<View>("page:series"))
            assertEquals("The selection rests on Shows", 1f, bar.position, .001f)
            assertEquals("and on Browse in the tab bar, flat again", 1f, tabs.position, .001f)
            assertEquals(0f, tabs.lift, .001f)
            // Past Library nothing lies: the page gives a little and comes back.
            place = "library"
            val last = stage.getChildAt(0) as android.widget.ScrollView
            fun touchLast(action: Int, x: Float, y: Float) {
                clock += 16
                val event = android.view.MotionEvent.obtain(start, start + clock, action, x, y, 0)
                try { last.dispatchTouchEvent(event) } finally { event.recycle() }
            }
            touchLast(android.view.MotionEvent.ACTION_DOWN, 500f, 600f)
            touchLast(android.view.MotionEvent.ACTION_MOVE, 440f, 602f)
            touchLast(android.view.MotionEvent.ACTION_MOVE, 300f, 603f)
            assertEquals("It resists: a quarter of the finger's way", -200f * .28f, last.translationX, .5f)
            repeat(8) { touchLast(android.view.MotionEvent.ACTION_MOVE, 300f, 603f) }
            touchLast(android.view.MotionEvent.ACTION_UP, 300f, 603f)
            settle(600)
            assertEquals(0f, last.translationX, 0f)
            assertEquals("and no other place was asked for", 3, shown.size)
        } finally { controller.pause().stop().destroy() }
    }

    @Test @Config(qualifiers = "w555dp-h876dp-port-mdpi")
    fun `a bookmark is redrawn where it stands and the page under it does not move`() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val activity = controller.get()
            val body = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
            var saved = false
            var presses = 0
            val item = MediaItemData("tt1234567", "movie", "Test movie", "2025", "poster", "wide")
            CameoGlassDetailRenderer(activity, theme).render(body, item, saved, { _, _ -> }, {}, { presses++; saved = !saved }, {}, null,
                LinearLayout(activity), isSaved = { saved })
            val before = (0 until body.childCount).map { body.getChildAt(it) }
            val button = body.findViewWithTag<View>("mobile:glass-detail-save")
            assertEquals("Add to my watchlist", button.contentDescription)
            assertTrue(button.performClick())
            assertEquals(1, presses)
            assertEquals("Remove from my watchlist", button.contentDescription)
            assertTrue(button.isSelected)
            assertEquals("The page's parts are the same ones as before the press", before, (0 until body.childCount).map { body.getChildAt(it) })
            assertTrue(button.performClick())
            assertEquals("Add to my watchlist", button.contentDescription)
        } finally { controller.pause().stop().destroy() }
    }

    @Test @Config(qualifiers = "w555dp-h876dp-port-mdpi")
    fun `a title page's picture reaches the top edge behind the status bar`() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val activity = controller.get()
            val shell = MobileCameoRenderer(activity, theme).shell(emptyList()) { "home" }
            shell.root.findViewWithTag<View>("mobile:header").visibility = View.GONE
            shell.root.findViewWithTag<View>("mobile:categories").visibility = View.GONE
            (shell.scroller.layoutParams as FrameLayout.LayoutParams).topMargin = 0
            shell.body.setPadding(0, 0, 0, 0)
            val item = MediaItemData("tt1234567", "movie", "Test movie", "2025", "poster", "wide")
            CameoGlassDetailRenderer(activity, theme).render(shell.body, item, false, { _, _ -> }, {}, {}, {}, null, LinearLayout(activity))
            // The root is padded by the system bars; here that padding is set by hand, on a shell no window resets.
            shell.root.setPadding(0, 30, 0, 0)
            shell.root.measure(View.MeasureSpec.makeMeasureSpec(555, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(876, View.MeasureSpec.EXACTLY))
            shell.root.layout(0, 0, 555, 876)
            val picture = shell.body.findViewById<View>(R.id.cameo_detail_artwork)
            val box = Rect(0, 0, picture.width, picture.height).also { shell.root.offsetDescendantRectToMyCoords(picture, it) }
            val place = shell.body.findViewWithTag<View>("mobile:glass-detail-hero")
            assertEquals("The picture starts at the screen's top edge, behind the status bar", 0, box.top)
            assertEquals("and so is taller than its place in the page by the bar", place.height + 30, picture.height)
            assertTrue("Nothing on the way up cuts it off",
                !shell.body.clipChildren && !shell.scroller.clipChildren && !shell.root.clipChildren && !shell.root.clipToPadding)
            val back = Rect(0, 0, 1, 1).also { shell.root.offsetDescendantRectToMyCoords(place.findViewWithTag<View>(null) ?: place, it) }
            assertEquals("The page itself, with its buttons, still starts under the bar", 30, back.top)
            val fade = shell.root.findViewWithTag<View>("mobile:top-fade")
            assertEquals("Without a toolbar the fade covers the status bar and 28 points more", 30 + 28, fade.bottom)
            assertEquals("and stays away while the picture is at the top", 0f, fade.alpha, 0f)
        } finally { controller.pause().stop().destroy() }
    }

    @Test @Config(qualifiers = "w555dp-h876dp-port-mdpi")
    fun `a pull past the top of a title page follows the finger and the picture grows to fill it, as on iOS`() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val activity = controller.get()
            val shell = MobileCameoRenderer(activity, theme).shell(emptyList()) { "home" }
            shell.root.findViewWithTag<View>("mobile:header").visibility = View.GONE
            shell.root.findViewWithTag<View>("mobile:categories").visibility = View.GONE
            (shell.scroller.layoutParams as FrameLayout.LayoutParams).topMargin = 0
            shell.body.setPadding(0, 0, 0, 0)
            var plays = 0
            val item = MediaItemData("tt1234567", "movie", "Test movie", "2025", "poster", "wide")
            CameoGlassDetailRenderer(activity, theme).render(shell.body, item, false, { _, _ -> }, {}, {}, { plays++ }, null, LinearLayout(activity))
            shell.root.setPadding(0, 30, 0, 0)
            shell.root.measure(View.MeasureSpec.makeMeasureSpec(555, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(876, View.MeasureSpec.EXACTLY))
            shell.root.layout(0, 0, 555, 876)
            val picture = shell.body.findViewById<View>(R.id.cameo_detail_artwork)
            val play = shell.body.findViewWithTag<View>("mobile:glass-detail-play")
            val at = Rect(0, 0, play.width, play.height).also { shell.scroller.offsetDescendantRectToMyCoords(play, it) }
            val x = at.exactCenterX()
            val y = at.exactCenterY()
            val start = android.os.SystemClock.uptimeMillis()
            var clock = 0L
            fun touch(action: Int, toY: Float) {
                clock += 16
                val event = android.view.MotionEvent.obtain(start, start + clock, action, x, toY, 0)
                try { shell.scroller.dispatchTouchEvent(event) } finally { event.recycle() }
            }
            // The finger begins on Play and pulls the page down from its top.
            touch(android.view.MotionEvent.ACTION_DOWN, y)
            assertEquals("Android's own stretch is not used on a title page", View.OVER_SCROLL_NEVER, shell.scroller.overScrollMode)
            touch(android.view.MotionEvent.ACTION_MOVE, y + 20f)
            touch(android.view.MotionEvent.ACTION_MOVE, y + 220f)
            val slop = android.view.ViewConfiguration.get(activity).scaledTouchSlop
            assertEquals("The page follows the finger at half its way", (220f - slop) / 2f, shell.body.translationY, .5f)
            assertTrue("and the picture has grown", picture.scaleY > 1f)
            assertEquals("from its foot, so its top stays at the screen's edge",
                0f, shell.body.translationY + picture.height * (1f - picture.scaleY), .5f)
            touch(android.view.MotionEvent.ACTION_UP, y + 220f)
            shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(MobileCameoRenderer.PULL_RETURN_MS + 100))
            assertEquals("Let go, the page settles back", 0f, shell.body.translationY, .01f)
            assertEquals(1f, picture.scaleY, .001f)
            assertEquals("and Play, where the finger began, was not pressed", 0, plays)
        } finally { controller.pause().stop().destroy() }
    }

    @Test @Config(qualifiers = "w555dp-h876dp-port-mdpi")
    fun `a page runs on under a clear toolbar that takes its title once it has scrolled`() = screen(555, 876, home = false) { stage ->
        val kit = CameoPhoneKit.screen(stage.activity)
        val body = stage.plainPage(kit)
        val root = stage.shell.root
        val small = root.findViewWithTag<TextView>("mobile:toolbar-title").apply { text = "Movies" }
        body.addView(CameoPhoneKit.text(stage.activity, "Movies", kit.titleStyle, theme.palette.text, emphasized = true).apply {
            tag = MobileCameoRenderer.LARGE_TITLE
        }, LinearLayout.LayoutParams(-1, -2))
        val list = CameoGlassList(stage.activity, theme, body) { throw it }
        list.section("Every film")
        repeat(40) { index -> list.row("Film ${index + 1}") {} }
        stage.layout()
        val fade = root.findViewWithTag<View>("mobile:top-fade")
        assertEquals(0f, fade.alpha, 0f)
        assertEquals(0f, small.alpha, 0f)
        assertTrue("The page is not cut off under the toolbar", !root.clipChildren && !root.clipToPadding)
        assertEquals("The fade reaches a little under the toolbar", 58 + 28, stage.box(fade).bottom)
        stage.shell.scroller.scrollTo(0, 10)
        assertEquals("The fade comes in over the first 20 points", .5f, fade.alpha, .01f)
        assertEquals("while the large title is still in view", 0f, small.alpha, 0f)
        stage.shell.scroller.scrollTo(0, 400)
        assertEquals(1f, fade.alpha, 0f)
        assertEquals("The toolbar takes the title once the large one has gone", 1f, small.alpha, 0f)
        assertEquals(View.GONE, root.findViewWithTag<View>("mobile:toolbar-back").visibility)
        stage.save("fold-cover-scrolled")
    }

    // ---------------------------------------------------------------- The endless grid

    @Test @Config(qualifiers = "w555dp-h876dp-port-mdpi")
    fun `an endless grid adds rows of posters and holds pictures only near the screen`() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val activity = controller.get()
            val host = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
            val asked = mutableListOf<String>()
            val dropped = mutableListOf<ImageView>()
            val renderer = CameoGlassCatalogRenderer(activity, theme, { _, address -> asked += address }, { view -> dropped += view })
            fun place() {
                host.measure(View.MeasureSpec.makeMeasureSpec(555, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
                host.layout(0, 0, 555, host.measuredHeight)
            }
            fun tiles(numbers: IntRange) = numbers.map { number ->
                CameoGlassCatalogRenderer.Tile(MediaItemData("tt%07d".format(number), "movie", "Movie $number", "2025", "poster-$number")) {}
            }
            val grid = renderer.endless(host)
            grid.append(tiles(0 until 7))
            assertEquals(7, grid.count)
            assertEquals("Three across this screen: two full rows and one begun", 3, grid.view.childCount)
            grid.append(tiles(7 until 12))
            assertEquals(12, grid.count)
            assertEquals("The begun row is filled before a new one starts", 4, grid.view.childCount)
            assertEquals(12, descendants(grid.view).count { (it.tag as? String)?.startsWith("media:movie:") == true })
            assertTrue("No picture is asked for before the grid knows what is on screen", asked.isEmpty())
            place()
            val poster = descendants(grid.view).filterIsInstance<ImageView>().first()
            assertEquals("Posters are two by three", poster.width * 1.5f, poster.height.toFloat(), 1f)
            val pitch = grid.view.getChildAt(1).top - grid.view.getChildAt(0).top
            grid.window(0, pitch)
            assertEquals("The row on screen and the one after it", listOf("poster-0", "poster-1", "poster-2", "poster-3", "poster-4", "poster-5"), asked)
            grid.window(3 * pitch, 4 * pitch)
            assertEquals("Far rows let their pictures go", 6, dropped.size)
            assertEquals("and the near ones take theirs", 12, asked.size)
            grid.window(3 * pitch, 4 * pitch)
            assertEquals("Nothing is asked for twice while it stays near", 12, asked.size)
        } finally { controller.pause().stop().destroy() }
    }

    @Test @Config(qualifiers = "w1088dp-h821dp-land-mdpi")
    fun `the unfolded Fold held sideways`() = screen(1088, 821) { stage ->
        assertEquals(1088 - 24, stage.box("mobile:bottom-nav").right)
        assertEquals("On a wide screen the picture's words stand at the page margin", 20, stage.box("mobile:hero:controls").left)
        assertEquals("and the picture is a little over half of the screen tall", (821 * .54f).roundToInt(), stage.box("mobile:hero-backdrop").height())
        val strip = stage.box("mobile:categories")
        val tabs = stage.shell.root.findViewWithTag<ViewGroup>("mobile:categories")
        assertEquals("The bar across the top is as wide as its tabs and the 4 around them",
            (0 until tabs.childCount).sumOf { tabs.getChildAt(it).width } + 8, strip.width())
        assertEquals("centred", 1088 / 2f, strip.exactCenterX(), 1f)
        assertEquals("on the Settings button's line", strip.exactCenterY(), stage.box("mobile:settings").top + 24f, .51f)
        stage.save("fold-open-sideways-home")
    }

    @Test @Config(qualifiers = "w821dp-h1088dp-port-mdpi")
    fun `the unfolded Fold held upright`() = screen(821, 1088) { stage ->
        assertEquals(367, stage.box("mobile:bottom-nav").width())
        stage.save("fold-open-upright-home")
    }

    // ---------------------------------------------------------------- Lists

    @Test @Config(qualifiers = "w555dp-h876dp-port-mdpi")
    fun `a settings page is the kit's large title over grouped rows`() = screen(555, 876, home = false) { stage ->
        val kit = CameoPhoneKit.screen(stage.activity)
        val body = stage.plainPage(kit)
        val heading = CameoPhoneKit.text(stage.activity, "Settings", kit.titleStyle, theme.palette.text, emphasized = true)
        body.addView(heading, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = 10 })
        val list = CameoGlassList(stage.activity, theme, body) { throw it }
        list.section("Accounts")
        val first = list.row("Debrid service", "Connected", connected = true) {}
        val plain = list.row("Trakt") {}
        list.row("Subtitles", "English, when available") {}
        list.section("Playback")
        list.row("Player", "VLC") {}
        list.row("Preferred quality", "4K when it plays smoothly") {}
        list.row("Downloads", "On this phone") {}
        list.note("Changes apply to this phone only.")
        stage.layout()
        assertEquals("On a wide screen the title is 28 point Bold", 28f, heading.textSize, .01f)
        assertEquals("A row with a second line is 68 tall", 68, first.height)
        assertEquals("A plain row is 52", 52, plain.height)
        val group = first.parent as View
        assertEquals("Rows start at the page margin", 20, stage.box(group).left)
        val title = (((first as ViewGroup).getChildAt(0) as ViewGroup).getChildAt(0)) as TextView
        assertEquals("The row's title is Body: 17 on 22", 17f, title.textSize, .01f)
        assertEquals(22, title.lineHeight)
        assertEquals("16 points inside the group", 16, stage.box(title).left - stage.box(group).left)
        val note = descendants(body).filterIsInstance<TextView>().first { it.text.toString().startsWith("Changes apply") }
        assertEquals("The footer is 13 on 18", 13f, note.textSize, .01f)
        assertEquals(18, note.lineHeight)
        assertEquals("8 points under its group", 8, stage.box(note).top - stage.box(plain.parent.let { (it as ViewGroup).parent as ViewGroup }.getChildAt(body.indexOfChild(note) - 1)).bottom)
        assertEquals("The page's title sits straight under the toolbar", stage.box("mobile:header").bottom, stage.box(heading).top)
        stage.save("fold-cover-settings")
    }

    // ---------------------------------------------------------------- Search

    @Test @Config(qualifiers = "w555dp-h876dp-port-mdpi")
    fun `the search screen has the kit's field and segmented control`() = screen(555, 876, home = false) { stage ->
        val kit = CameoPhoneKit.screen(stage.activity)
        val body = stage.plainPage(kit)
        val state = MobileSearchState(MobileSearchFilter.MOVIES, "Dune")
        val titles = listOf("Dune" to "2021", "Dune: Part Two" to "2024", "Dune" to "1984", "Jodorowsky's Dune" to "2013")
        MobileCameoSearch(stage.activity, theme, state,
            search = { _, reply ->
                reply(Result.success(MobileSearchPage(titles.mapIndexed { index, (name, year) ->
                    MobileSearchTitle(name, "Movie", year, "art$index", "media:movie:tt00$index") {}
                })))
                CompletableFuture.completedFuture(Unit)
            },
            loadImage = { view, address -> if (address.isNotBlank()) view.setImageBitmap(stage.art(address.hashCode(), wide = false)) },
            scope = MobileSearchScope.CATALOG,
        ).mount(body, openKeyboard = false)
        stage.layout()
        val field = body.findViewWithTag<TextView>("mobile:search-query")
        val bar = field.parent as View
        assertEquals("The field is 48 tall on a wide screen", 48, bar.height)
        assertEquals("17 point text", 17f, field.textSize, .01f)
        val heading = descendants(body).filterIsInstance<TextView>().first { it.text.toString() == "Search" }
        assertEquals(28f, heading.textSize, .01f)
        val chosen = descendants(body).filterIsInstance<TextView>().first { it.text.toString() == "Movies" }
        assertEquals("The filter is the kit's large segmented control", 50, chosen.height)
        assertTrue(chosen.isSelected)
        assertNotNull(descendants(body).firstOrNull { it.contentDescription == "Dune: Part Two, Movie, 2024" })
        stage.save("fold-cover-search")
    }

    // ---------------------------------------------------------------- The title page

    @Test @Config(qualifiers = "w555dp-h876dp-port-mdpi")
    fun `a title page has the kit's glass buttons, large title and grouped options`() = screen(555, 876, home = false) { stage ->
        val activity = stage.activity
        stage.shell.root.findViewWithTag<View>("mobile:header").visibility = View.GONE
        stage.shell.root.findViewWithTag<View>("mobile:bottom-nav").visibility = View.GONE
        stage.shell.root.findViewWithTag<View>("mobile:categories").visibility = View.GONE
        stage.shell.scroller.setPadding(0, 0, 0, 0)
        (stage.shell.scroller.layoutParams as FrameLayout.LayoutParams).topMargin = 0
        val body = stage.shell.body
        body.setPadding(0, 0, 0, 24)
        val renderer = CameoGlassDetailRenderer(activity, theme)
        val item = MediaItemData("tt0000011", "series", "The Mountain Archive", "2026", "poster", "wide",
            "A cartographer returns to the valley she mapped as a student and finds the paths have moved. " +
                "What the old survey left out is still up there, and someone has been keeping it that way.",
            listOf("Mystery"), "52m", episodes = (1..4).map { EpisodeData(1, it, "Chapter $it") })
        val episodes = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        (1..3).forEach { number ->
            episodes.addView(cameoGlassEpisodeRow(activity, theme, "Episode $number", listOf("The Survey", "Contour Lines", "Dead Ground")[number - 1],
                "52 min", "still$number", "episode:$number", { view, address -> view.setImageBitmap(stage.art(address.hashCode(), wide = true)) }, {}, {}),
                LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = 8 })
        }
        val options = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        listOf("Add to playlist", "Choose a version", "Mark as watched").forEach { renderer.addOption(options, it) {} }
        renderer.render(body, item, false, { view, address -> if (address.isNotBlank()) view.setImageBitmap(stage.art(7, wide = true)) },
            {}, {}, {}, episodes, options)
        stage.layout()
        val back = descendants(body).first { it.contentDescription == "Back" }
        assertEquals("Back is a 48 point circle of glass", 48, back.width)
        assertEquals(48, back.height)
        assertEquals("at the page margin", 20, stage.box(back).left)
        assertEquals("at the top of the toolbar", 0, stage.box(back).top)
        val name = descendants(body).filterIsInstance<TextView>().first { it.text.toString() == "The Mountain Archive" }
        assertEquals("The title is the kit's large title for a foldable", 28f, name.textSize, .01f)
        val play = body.findViewWithTag<TextView>("mobile:glass-detail-play")
        assertEquals("The kit's large button", 50, play.height)
        assertEquals(17f, play.textSize, .01f)
        val tab = body.findViewWithTag<TextView>("mobile:glass-detail-tab:episodes")
        assertEquals("The kit's large segmented control", 50, tab.height)
        val group = options.getChildAt(0) as ViewGroup
        assertEquals("The options are one grouped list", 1, options.childCount)
        assertEquals("Three rows and the two hairlines between them", 5, group.childCount)
        assertEquals("Each at least 52 tall", 52, (group.getChildAt(0) as TextView).minHeight)
        stage.save("fold-cover-title")
    }

    // ---------------------------------------------------------------- Alerts

    @Test @Config(qualifiers = "w402dp-h874dp-port-mdpi")
    fun `an alert is the kit's glass card with capsule buttons side by side`() = screen(402, 874) { stage ->
        val activity = stage.activity
        activity.getSharedPreferences("cameo_mobile_appearance", Context.MODE_PRIVATE).edit().putString("theme", theme.name).commit()
        var chosen = ""
        val dialog = CameoPanels.builder(activity, television = false).setTitle("Remove from Continue Watching?")
            .setMessage("The Last Horizon will leave Continue Watching. Your place in it is kept.")
            .setPositiveButton("Remove") { _, _ -> chosen = "remove" }.setNegativeButton("Cancel", null).show()
        val decor = requireNotNull(ShadowDialog.getLatestDialog().window).decorView as ViewGroup
        frame(decor, 300)
        val card = requireNotNull(decor.findViewWithTag<View>("cameo:phone-panel"))
        assertEquals("300 points wide", 300, card.width)
        val buttons = descendants(decor).filterIsInstance<Button>()
        assertEquals(2, buttons.size)
        assertEquals("Cancel first", "Cancel", buttons[0].text.toString())
        buttons.forEach { assertEquals("48 tall", 48, it.height) }
        assertEquals("132 wide each", 132, buttons[0].width)
        assertEquals("8 apart", 8, bounds(decor, buttons[1]).left - bounds(decor, buttons[0]).right)
        assertEquals("14 from the card's edge", 14, bounds(decor, buttons[0]).left - bounds(decor, card).left)
        assertEquals(14, bounds(decor, card).bottom - bounds(decor, buttons[0]).bottom)
        val title = decor.findViewWithTag<TextView>("cameo:phone-panel:title")
        assertEquals("17 point Semibold on a 22 point line", 17f, title.textSize, .01f)
        assertEquals(22, title.lineHeight)
        assertEquals("The text starts 22 points from the card's edge", 22, bounds(decor, title).left + title.paddingLeft - bounds(decor, card).left)
        assertEquals("and 22 under its top", 22, bounds(decor, title).top + title.paddingTop - bounds(decor, card).top)
        val message = decor.findViewWithTag<TextView>("cameo:phone-panel:message")
        assertEquals("The message is Body: 17 on 22", 17f, message.textSize, .01f)
        assertEquals("10 points under the title", 10, bounds(decor, message).top + message.paddingTop - bounds(decor, title).bottom)
        assertEquals("The buttons stand 24 points under the text", 24, bounds(decor, buttons[0]).top - bounds(decor, message).bottom)
        assertEquals("Remove", dialog.getButton(DialogInterface.BUTTON_POSITIVE).text.toString())
        save(decor, 300, "phone-alert")
        assertTrue(dialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick())
        assertEquals("remove", chosen)
        assertTrue(!dialog.isShowing)
    }

    @Test @Config(qualifiers = "w402dp-h874dp-port-mdpi")
    fun `a list of choices is the kit's action sheet and a chosen option has its checkmark`() = screen(402, 874) { stage ->
        val activity = stage.activity
        activity.getSharedPreferences("cameo_mobile_appearance", Context.MODE_PRIVATE).edit().putString("theme", theme.name).commit()
        var picked = -1
        val sheet = CameoPanels.builder(activity, television = false).setTitle("The Batman")
            .setItems(arrayOf("Play", "Add to playlist", "Save a copy", "Remove from library")) { _, index -> picked = index }
            .setNegativeButton("Cancel", null).show()
        val decor = requireNotNull(sheet.window).decorView as ViewGroup
        frame(decor, 300)
        assertNotNull(decor.findViewWithTag<View>("cameo:phone-panel"))
        assertEquals("Save a copy", sheet.listView.adapter.getItem(2))
        val row = sheet.listView.getChildAt(0) as TextView
        assertEquals("Actions are 48 tall", 48, row.height)
        assertEquals("the full width inside the card's padding", 272, row.width)
        save(decor, 300, "phone-action-sheet")
        assertTrue(sheet.listView.performItemClick(null, 1, 1))
        assertEquals(1, picked)
        assertTrue(!sheet.isShowing)

        val single = CameoPanels.builder(activity, television = false).setTitle("Subtitles")
            .setSingleChoiceItems(arrayOf("Off", "English", "Spanish"), 1) { _, index -> picked = index }
            .setNegativeButton("Done", null).show()
        try {
            val options = requireNotNull(single.window).decorView as ViewGroup
            frame(options, 300)
            assertTrue(single.listView.isItemChecked(1))
            save(options, 300, "phone-options")
            assertTrue(single.listView.performItemClick(null, 2, 2))
            assertEquals(2, picked)
            assertTrue("A choice stays open until Done", single.isShowing)
            assertTrue(single.getButton(DialogInterface.BUTTON_NEGATIVE).performClick())
            assertTrue(!single.isShowing)
        } finally { single.dismiss() }
    }

    // ---------------------------------------------------------------- Helpers

    private class Stage(val activity: Activity, val shell: ConceptShellViews, val width: Int, val height: Int,
        private val out: File?, private val made: MutableList<Bitmap>) {
        fun layout() {
            repeat(2) {
                shadowOf(Looper.getMainLooper()).idle()
                shell.root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
                shell.root.layout(0, 0, width, height)
            }
        }

        fun box(view: View) = Rect(0, 0, view.width, view.height).also { shell.root.offsetDescendantRectToMyCoords(view, it) }
        fun box(tag: String) = box(requireNotNull(shell.root.findViewWithTag<View>(tag)) { "No view tagged $tag" })

        /** A page with no category strip, as a settings or search page is. */
        fun plainPage(kit: CameoPhoneKit.Screen): LinearLayout {
            shell.root.findViewWithTag<View>("mobile:categories").visibility = View.GONE
            (shell.scroller.layoutParams as FrameLayout.LayoutParams).topMargin = kit.contentTop
            shell.body.setPadding(kit.margin, 0, kit.margin + kit.endClearance, 24)
            return shell.body
        }

        fun art(seed: Int, wide: Boolean): Bitmap {
            val bitmap = Bitmap.createBitmap(if (wide) 320 else 200, if (wide) 180 else 300, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            val hue = (Math.floorMod(seed, 360)).toFloat()
            canvas.drawColor(Color.HSVToColor(floatArrayOf(hue, .55f, .55f)))
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.HSVToColor(floatArrayOf((hue + 40) % 360, .5f, .85f)) }
            canvas.drawCircle(bitmap.width * .68f, bitmap.height * .36f, bitmap.width * .26f, paint)
            made += bitmap
            return bitmap
        }

        fun save(name: String) {
            val folder = out ?: return
            check(folder.mkdirs() || folder.isDirectory)
            val bitmap = Bitmap.createBitmap(width * 2, height * 2, Bitmap.Config.ARGB_8888)
            try {
                val canvas = Canvas(bitmap)
                canvas.drawColor(0xFF0B0B0D.toInt())
                canvas.scale(2f, 2f)
                shell.root.draw(canvas)
                File(folder, "$name.png").outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            } finally { bitmap.recycle() }
        }
    }

    private fun screen(width: Int, height: Int, home: Boolean = true, settle: Boolean = true, block: (Stage) -> Unit) {
        val controller = Robolectric.buildActivity(Activity::class.java)
        controller.get().setTheme(android.R.style.Theme_Material_NoActionBar)
        controller.setup()
        val made = mutableListOf<Bitmap>()
        try {
            val activity = controller.get()
            val destinations = listOf("home", "movie", "series", "anime", "library", "search", "settings").map { key -> ConceptDestination(key, key) {} }
            val renderer = MobileCameoRenderer(activity, theme)
            val shell = renderer.shell(destinations) { "home" }
            val stage = Stage(activity, shell, width, height, out, made)
            if (home) {
                val titles = listOf("Interstellar" to "2014", "Dune: Part Two" to "2024", "The Batman" to "2022", "Arrival" to "2016",
                    "The Grand Budapest Hotel" to "2014", "Blade Runner 2049" to "2017", "Mank" to "2020", "Anon" to "2018")
                val movies = titles.mapIndexed { index, (title, year) ->
                    MediaItemData("tt00000${10 + index}", "movie", title, year, "m$index", "m$index-wide", genres = listOf("Sci-Fi"), runtime = "2h 9m")
                }
                val shows = titles.reversed().mapIndexed { index, (title, year) ->
                    MediaItemData("tt00001${10 + index}", "series", "$title: The Series", year, "s$index", "s$index-wide")
                }
                val recent = listOf(
                    PlaybackStore.Recent("fixture:batman", "The Batman", PlaybackIdentity("tt0000012", "movie", "The Batman"), 1_440_000, 10_560_000),
                    PlaybackStore.Recent("fixture:dune", "Dune: Part Two", PlaybackIdentity("tt0000011", "movie", "Dune: Part Two"), 2_880_000, 9_960_000))
                var seed = 0
                val callbacks = ConceptHomeCallbacks(loadImage = { view: ImageView, address: String ->
                    if (address.isNotBlank()) view.setImageBitmap(stage.art(++seed * 47 + address.hashCode() % 7, address.endsWith("-wide")))
                }, details = {}, play = {}, resume = {}, browse = {}, bindContinue = { _, _ -> }, episode = {})
                renderer.home(shell.body, ConceptHomeData(movies, shows, recent), callbacks) {}
            }
            activity.setContentView(shell.root)
            if (settle) stage.layout()
            block(stage)
        } finally {
            made.forEach { it.recycle() }
            controller.pause().stop().destroy()
        }
    }

    private fun frame(decor: View, width: Int) {
        repeat(2) {
            shadowOf(Looper.getMainLooper()).idle()
            decor.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(874, View.MeasureSpec.AT_MOST))
            decor.layout(0, 0, decor.measuredWidth, decor.measuredHeight)
        }
    }

    private fun save(decor: View, width: Int, name: String) {
        val folder = out ?: return
        check(folder.mkdirs() || folder.isDirectory)
        val margin = 30
        val bitmap = Bitmap.createBitmap((width + margin * 2) * 2, (decor.height + margin * 2) * 2, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            // The page behind an alert, under the kit's overlay.
            canvas.drawColor(0xFF05110F.toInt())
            canvas.scale(2f, 2f)
            canvas.translate(margin.toFloat(), margin.toFloat())
            decor.draw(canvas)
            File(folder, "$name.png").outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally { bitmap.recycle() }
    }

    private fun bounds(root: ViewGroup, view: View) = Rect(0, 0, view.width, view.height).also { root.offsetDescendantRectToMyCoords(view, it) }
    private fun descendants(view: View): List<View> = listOf(view) + if (view is ViewGroup)
        (0 until view.childCount).flatMap { descendants(view.getChildAt(it)) } else emptyList()
}
