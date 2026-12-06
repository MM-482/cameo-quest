package dev.pov.tv

import android.app.Activity
import android.graphics.Color
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.ColorDrawable
import android.os.Looper
import android.view.FocusFinder
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import dev.pov.tv.data.MediaItemData
import dev.pov.tv.data.AnimeTitle
import dev.pov.tv.data.PlaybackIdentity
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.roundToInt
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w960dp-h540dp-land-mdpi")
class CameoTvRendererTest {
    private fun descendants(view: View): List<View> = listOf(view) + if (view is ViewGroup) (0 until view.childCount).flatMap { descendants(view.getChildAt(it)) } else emptyList()
    private fun bounds(root: ViewGroup, view: View) = Rect().also { view.getDrawingRect(it); root.offsetDescendantRectToMyCoords(view, it) }
    private fun assertFocusedArtworkInside(root: ViewGroup, card: View, shelf: View, viewport: Rect, message: String) {
        val image = descendants(card).filterIsInstance<ImageView>().single()
        val artwork = image.parent as View
        assertNull("$message stable target has no out-of-bounds border", card.foreground)
        assertNotNull("$message ivory outline belongs to artwork", artwork.foreground)
        assertEquals(1f, card.scaleX, .001f)
        assertEquals(1f, card.scaleY, .001f)
        // A focused picture grows as tvOS grows a lockup: 50 points wider (25 logical pixels) whatever its size,
        // a tall poster stopping 13 logical pixels above its resting edge. It floats over its neighbours, and
        // must stay inside the row's clip and the screen.
        val scale = root.width / 960f
        val painted = RectF(bounds(root, artwork))
        val zoom = minOf(1f + 25f * scale / painted.width(), 1f + 26f * scale / painted.height()).coerceIn(1.03f, 1.2f)
        painted.inset(-painted.width() * (zoom - 1f) / 2f, -painted.height() * (zoom - 1f) / 2f)
        assertTrue("$message full focused picture fits vertically: $painted in $viewport",
            painted.top >= viewport.top && painted.bottom <= viewport.bottom)
        val shelfBounds = bounds(root, shelf)
        assertTrue("$message full focused picture stays inside its row's clip: $painted in $shelfBounds",
            painted.left >= shelfBounds.left && painted.right <= shelfBounds.right &&
                painted.top >= shelfBounds.top && painted.bottom <= shelfBounds.bottom)
    }
    private fun fixture(width: Int, height: Int) {
        ThemeSpec.cameoTvThemes.forEach { theme ->
            val controller = Robolectric.buildActivity(Activity::class.java).setup()
            try {
                val activity = controller.get(); var selected = "home"; val navigated = mutableListOf<String>()
                val targets = listOf("home", "movie", "series", "anime", "library", "search", "settings").map { key ->
                    ConceptDestination(key, key.replaceFirstChar { it.uppercaseChar() }) { selected = key; navigated += key }
                }
                val renderer = CameoTvRenderer(activity, theme); val shell = renderer.shell(targets) { selected }
                val movies = (1..7).map { MediaItemData("tt123456$it", "movie", if (it == 1) "The Last Horizon" else "Movie $it", "2026",
                    "https://public-fixture.example/$it.jpg", "https://public-fixture.example/$it-backdrop.jpg", genres = listOf("Sci-Fi"), runtime = "2h 08m") }
                val recent = movies.take(7).mapIndexed { index, item -> PlaybackStore.Recent("fixture:$index", item.title, PlaybackIdentity(item.imdbId, item.type, item.title), 120_000, 600_000) }
                val details = mutableListOf<MediaItemData>(); val saves = mutableListOf<MediaItemData>(); val resumed = mutableListOf<PlaybackStore.Recent>(); val images = mutableListOf<String>()
                renderer.home(shell.body, shell.heroBackdrop, shell.backdropArt, ConceptHomeData(movies, emptyList(), recent),
                    ConceptHomeCallbacks({ _, address -> images += address }, { details += it }, {}, { resumed += it }, {}, { _, _ -> }, {})) { saves += it }
                activity.setContentView(shell.root)
                val density = activity.resources.displayMetrics.density
                val screenWidth = (width * density).roundToInt(); val screenHeight = (height * density).roundToInt()
                val profile = requireNotNull(theme.conceptProfile)
                val expectedHeader = (profile.headerHeight * screenWidth / 960f).roundToInt()
                fun layoutShell() {
                    shell.root.measure(View.MeasureSpec.makeMeasureSpec(screenWidth, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(screenHeight, View.MeasureSpec.EXACTLY))
                    shell.root.layout(0, 0, screenWidth, screenHeight)
                }
                fun assertScrollViewport(page: String) {
                    val margins = shell.scroller.layoutParams as FrameLayout.LayoutParams
                    assertEquals("${theme.id} $page reserves the header", expectedHeader, margins.topMargin)
                    assertEquals(expectedHeader, shell.scroller.top)
                    // The page may draw up into the header band (under the tab bar, which tucks away), never beyond the screen.
                    assertEquals("${theme.id} $page clips to the screen above the scroll viewport",
                        Rect(0, -expectedHeader, shell.scroller.width, shell.scroller.height), shell.scroller.clipBounds)
                }
                layoutShell()
                assertScrollViewport("Home")
                val viewport = Rect(0, 0, screenWidth, screenHeight)
                assertTrue(viewport.contains(bounds(shell.root, shell.root.findViewWithTag<View>("cameo:mark"))))
                listOf("cameo-tv:hero-title", "cameo-tv:hero:explore", "cameo-tv:hero:save").forEach { tag ->
                    val view = shell.root.findViewWithTag<View>(tag); assertNotNull(tag, view); assertTrue("${theme.id} $tag fits", viewport.contains(bounds(shell.root, view)))
                }
                shell.root.findViewWithTag<View>("cameo-tv:hero:explore").performClick()
                shell.root.findViewWithTag<View>("cameo-tv:hero:save").performClick()
                assertEquals(listOf(movies.first()), details); assertEquals(listOf(movies.first()), saves)
                assertNull("${theme.id} uses open navigation rather than the obsolete frosted tray",
                    shell.root.findViewWithTag<View>("cameo-tv:glass-navigation"))
                assertNotNull(shell.root.findViewWithTag<View>("cameo-tv:header-shade").background)
                shell.navigationViews.values.forEachIndexed { index, view ->
                    assertTrue("${theme.id} navigation stays inside screen", viewport.contains(bounds(shell.root, view)))
                    val caption = descendants(view).filterIsInstance<TextView>().single()
                    assertEquals("${theme.id} shows the full ${caption.text} navigation label",
                        0, requireNotNull(caption.layout).getEllipsisCount(0))
                    assertTrue(view.isFocusable && view.isClickable); assertTrue(view.requestFocus())
                    assertNull("A shared pill replaces per-cell focus backgrounds", view.background)
                    assertNull(view.foreground)
                    assertEquals(1f, view.scaleX, .001f)
                    val pill = shell.root.findViewWithTag<CameoTvNavigationFocus>("cameo-tv:navigation-focus")
                    assertEquals(View.VISIBLE, pill.visibility)
                    assertEquals(view.left + view.width / 2f, pill.destination.centerX(), .5f)
                    // The kit's focused pill reaches 9 points past the tab's top and foot.
                    assertEquals(view.height + 9f * view.resources.displayMetrics.widthPixels / 960f, pill.destination.height(), .6f)
                    val cells = shell.navigationViews.values.toList()
                    if (index < cells.lastIndex) assertSame("${theme.id} adjacent navigation", cells[index + 1], FocusFinder.getInstance().findNextFocus(shell.root, view,
                        if (theme.layout.navigation == NavigationPlacement.LEFT_RAIL) View.FOCUS_DOWN else View.FOCUS_RIGHT))
                    assertSame("Focus alone preserves the active destination", cells[(index - 1).coerceAtLeast(0)], cells.single { it.isSelected })
                    assertTrue("Only the shared capsule marks the top navigation", descendants(shell.root).none {
                        (it.tag as? String)?.startsWith("nav:active-indicator:") == true
                    })
                    view.performClick()
                    assertSame("Selecting updates the active destination", view, cells.single { it.isSelected })
                }
                assertEquals(targets.map { it.key }, navigated)
                val rows = listOf(CameoTvRenderer.CONTINUE_SHELF, CameoTvRenderer.DISCOVER_SHELF).map {
                    requireNotNull(shell.root.findViewWithTag<HorizontalScrollView>(it))
                }
                val home = requireNotNull(shell.body.findViewWithTag<ViewGroup>("cameo-tv:home:${theme.id}"))
                assertEquals("${theme.id} Home composition maintains its position", 0, bounds(shell.root, home).top)
                val credits = descendants(shell.root).filter { it.tag == "cameo-tv:home-credit" }
                assertEquals("${theme.id} renders one Home credit", 1, credits.size)
                val credit = credits.single() as TextView
                assertSame(home, credit.parent)
                assertTrue(credit.isShown && credit.text.contains("Mark Mateo"))
                val resumeCards = descendants(rows[0]).filter { (it.tag as? String)?.startsWith("cameo-tv:resume:") == true }
                val posterCards = descendants(rows[1]).filter { (it.tag as? String)?.startsWith("cameo-tv:poster:") == true }
                assertEquals(7, resumeCards.size)
                assertEquals(7, posterCards.size)
                // tvOS's Up Next shows five lockups to a row.
                resumeCards.take(5).forEach { assertTrue("${theme.id} initial resume card fits", viewport.contains(bounds(shell.root, it))) }
                listOf(resumeCards to rows[0], posterCards to rows[1]).forEach { (cards, rowViewport) ->
                    assertTrue(cards.all { it.isFocusable && it.isClickable })
                    val initialColumns = 5
                    val later = cards[initialColumns]
                    val laterArt = descendants(later).filterIsInstance<ImageView>().single()
                    assertTrue("${theme.id} later artwork stays within its horizontal shelf",
                        bounds(shell.root, laterArt).left >= bounds(shell.root, rowViewport).right)
                    cards.zipWithNext().forEach { (before, after) ->
                        assertEquals(after.id, before.nextFocusRightId)
                        assertEquals(before.id, after.nextFocusLeftId)
                    }
                    assertEquals(cards.first().id, cards.first().nextFocusLeftId)
                    // tvOS ends a poster row with See All; Up Next ends on its last card.
                    val end = if (cards === posterCards) requireNotNull(rowViewport.findViewWithTag<View>("cameo-tv:see-all:discover")) else cards.last()
                    assertEquals(end.id, cards.last().nextFocusRightId)
                    assertEquals(end.id, end.nextFocusRightId)
                }
                val focusViewport = Rect(0, shell.scroller.top, screenWidth, screenHeight)
                listOf(resumeCards.first(), resumeCards.last()).forEach { card ->
                    assertTrue(card.requestFocus())
                    shell.scroller.scrollTo(0, 0)
                    rows[0].scrollTo(if (card === resumeCards.last()) rows[0].getChildAt(0).width else 0, 0)
                    assertFocusedArtworkInside(shell.root, card, rows[0], focusViewport, "${theme.id} Continue")
                }
                rows[0].scrollTo(0, 0)
                // The larger artwork-first composition intentionally scrolls. Discovery and its
                // attribution must become fully visible, rather than being shrunk to fit above the fold.
                assertTrue("${theme.id} Discover follows the first resume shelf",
                    bounds(shell.root, rows[1]).top > bounds(shell.root, rows[0]).bottom)
                val discoveryScroll = (bounds(shell.root, posterCards.first()).top - shell.scroller.top - (12 * screenWidth / 960f).roundToInt()).coerceAtLeast(0)
                shell.scroller.scrollTo(0, discoveryScroll)
                posterCards.take(5).forEach { assertTrue("${theme.id} Discover artwork is reachable", viewport.contains(bounds(shell.root, it))) }
                listOf(posterCards.first(), posterCards[4], posterCards.last()).forEach { card ->
                    assertTrue(card.requestFocus())
                    shell.scroller.scrollTo(0, discoveryScroll)
                    rows[1].scrollTo(if (card === posterCards.last()) rows[1].getChildAt(0).width else 0, 0)
                    assertFocusedArtworkInside(shell.root, card, rows[1], focusViewport, "${theme.id} Discover after Continue")
                }
                rows[1].scrollTo(0, 0)
                val creditBounds = bounds(shell.root, credit)
                assertTrue("${theme.id} credit becomes fully visible after scrolling", !creditBounds.isEmpty && viewport.contains(creditBounds))
                assertTrue("${theme.id} credit clears Discover", creditBounds.top >= bounds(shell.root, rows.last()).bottom)
                shell.scroller.scrollTo(0, 0)
                descendants(shell.root).first { (it.tag as? String)?.startsWith("cameo-tv:resume:") == true }.performClick()
                assertEquals(listOf(recent.first()), resumed)
                assertTrue(images.isNotEmpty()); assertFalse(images.any { it.contains("theme_previews") || it.contains("concepts-2026") })
                // Every theme's Home is the Apple TV app's: the featured picture fills the screen behind the tab bar.
                assertEquals(View.VISIBLE, shell.heroBackdrop.visibility)
                assertTrue("${theme.id} picture covers the whole screen", shell.heroBackdrop.height >= screenHeight)
                shell.body.removeAllViews()
                shell.body.addView(TextView(activity).apply { text = "Movies" })
                ConceptShellRenderer.applyContentInsets(shell.scroller, theme, false)
                layoutShell()
                assertScrollViewport("Movies")
                assertNull("${theme.id} Home credit leaves with the Home content", shell.root.findViewWithTag<View>("cameo-tv:home-credit"))
                val margins = shell.scroller.layoutParams as FrameLayout.LayoutParams
                assertEquals((maxOf(CameoTvSafeArea.SIDE, profile.contentLeft) * screenWidth / 960f).roundToInt(), margins.leftMargin)
            } finally { controller.pause().stop().destroy() }
        }
    }
    @Test fun `five Cameo TV themes keep live actions navigation and both artwork shelves usable`() { fixture(960, 540) }
    @Test @Config(qualifiers = "w800dp-h450dp-land-mdpi") fun `smaller TV viewports retain accessible artwork shelves and five initial resume cards`() { fixture(800, 450) }

    private fun freshHomeFixture(width: Int, height: Int) {
        ThemeSpec.cameoTvThemes.forEach { theme ->
            val controller = Robolectric.buildActivity(Activity::class.java).setup()
            try {
                val activity = controller.get()
                val renderer = CameoTvRenderer(activity, theme)
                val shell = renderer.shell(emptyList()) { "home" }
                val movies = (1..7).map { index -> MediaItemData("tt123456$index", "movie", "Readable title $index", "2026",
                    "https://public-fixture.example/$index.jpg", "https://public-fixture.example/$index-backdrop.jpg",
                    description = "The full synopsis remains available in title details.", genres = listOf("Drama"), runtime = "2h 08m") }
                renderer.home(shell.body, shell.heroBackdrop, shell.backdropArt, ConceptHomeData(movies, emptyList(), emptyList()),
                    ConceptHomeCallbacks({ image, _ -> image.setImageDrawable(ColorDrawable(Color.BLUE)) }, {}, {}, {}, {}, { _, _ -> }, {})) {}
                activity.setContentView(shell.root)
                val density = activity.resources.displayMetrics.density
                val screenWidth = (width * density).roundToInt()
                val screenHeight = (height * density).roundToInt()
                shell.root.measure(View.MeasureSpec.makeMeasureSpec(screenWidth, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(screenHeight, View.MeasureSpec.EXACTLY))
                shell.root.layout(0, 0, screenWidth, screenHeight)
                val viewport = Rect(0, shell.scroller.top, screenWidth, screenHeight)
                val shelf = requireNotNull(shell.root.findViewWithTag<HorizontalScrollView>(CameoTvRenderer.DISCOVER_SHELF))
                val cards = descendants(shelf).filter { (it.tag as? String)?.startsWith("cameo-tv:poster:") == true }
                assertEquals(0, shell.scroller.scrollY)
                assertEquals(7, cards.size)
                cards.take(5).forEach { card ->
                    assertTrue("${theme.id} complete initial Discover tile fits", viewport.contains(bounds(shell.root, card)))
                }
                val heading = shell.root.findViewWithTag<View>("cameo-tv:section:Discover")
                val explore = shell.root.findViewWithTag<View>("cameo-tv:hero:explore")
                assertTrue("${theme.id} actions clear the shelf heading", bounds(shell.root, explore).bottom < bounds(shell.root, heading).top)
                assertTrue("${theme.id} heading clears the poster targets", bounds(shell.root, heading).bottom <= bounds(shell.root, cards.first()).top)
                // Test both initially visible edges and the actual final horizontal edge.
                listOf(cards.first(), cards[4], cards.last()).forEach { card ->
                    assertTrue(card.requestFocus())
                    // Inspect the settled endpoint explicitly. Native focus scrolling
                    // can be deferred to the next frame; it has separate motion tests.
                    shelf.scrollTo(if (card === cards.last()) shelf.getChildAt(0).width else 0, 0)
                    assertFocusedArtworkInside(shell.root, card, shelf, viewport, "${theme.id} fresh Discover")
                }
            } finally { controller.pause().stop().destroy() }
        }
    }

    @Test fun `fresh Home shows a complete Discover row and inset focus at both shelf edges`() { freshHomeFixture(960, 540) }
    @Test @Config(qualifiers = "w800dp-h450dp-land-mdpi")
    fun `smaller fresh Home keeps a complete Discover row and focused artwork inside the viewport`() { freshHomeFixture(800, 450) }

    @Test
    @Config(sdk = [33], qualifiers = "w960dp-h540dp-land-television-mdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `After Hours artwork scrolls below stable open navigation with an independent focus state`() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val theme = ThemeSpec.CAMEO_GLASS
            val renderer = CameoTvRenderer(activity, theme)
            val shell = renderer.shell(listOf("home", "movie").map { ConceptDestination(it, it) {} }) { "home" }
            val movie = MediaItemData("tt1234567", "movie", "Fixture movie")
            renderer.home(shell.body, shell.heroBackdrop, shell.backdropArt,
                ConceptHomeData(listOf(movie), emptyList(), emptyList()),
                ConceptHomeCallbacks({ view, _ -> view.setImageDrawable(ColorDrawable(Color.RED)) },
                    {}, {}, {}, {}, { _, _ -> }, {})) {}
            activity.setContentView(shell.root)
            shadowOf(Looper.getMainLooper()).idle()
            shell.root.measure(View.MeasureSpec.makeMeasureSpec(960, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(540, View.MeasureSpec.EXACTLY))
            shell.root.layout(0, 0, 960, 540)
            assertNull(shell.root.findViewWithTag<View>("cameo-tv:glass-navigation"))
            val header = shell.root.findViewWithTag<View>("cameo-tv:header-shade")
            val originalHeader = bounds(shell.root, header)
            val originalNavigation = shell.navigationViews.mapValues { bounds(shell.root, it.value) }
            shell.scroller.scrollTo(0, 24)
            assertEquals(-24f, shell.heroBackdrop.translationY, .01f)
            assertEquals(originalHeader, bounds(shell.root, header))
            shell.navigationViews.forEach { (key, view) -> assertEquals(originalNavigation[key], bounds(shell.root, view)) }
            shell.heroBackdrop.alpha = .5f
            shell.heroBackdrop.visibility = View.GONE
            val home = shell.navigationViews.getValue("home")
            val movies = shell.navigationViews.getValue("movie")
            assertTrue(movies.requestFocus())
            val pill = shell.root.findViewWithTag<CameoTvNavigationFocus>("cameo-tv:navigation-focus")
            assertEquals(View.VISIBLE, pill.visibility)
            assertEquals(movies.left + movies.width / 2f, pill.destination.centerX(), .5f)
            assertNull(movies.foreground)
            assertNull(movies.background)
            assertTrue(home.isSelected)
            assertFalse(movies.isSelected)
            assertNull(home.background)
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun `TV choices contain only the five Cameo themes and update only appearance preferences`() {
        val context = org.robolectric.RuntimeEnvironment.getApplication()
        val prefs = context.getSharedPreferences("pov_appearance", android.content.Context.MODE_PRIVATE)
        prefs.edit().clear().putString("unrelated", "keep").commit()
        ThemeSpec.cameoTvThemes.forEach { theme ->
            ThemePreferences(context).select(theme)
            assertEquals(theme, ThemePreferences(context).selectedConcept())
            context.assets.open(theme.previewAsset).use { assertTrue(it.available() > 0) }
        }
        assertEquals("keep", prefs.getString("unrelated", null))
        assertEquals(5, ThemeSpec.allSelectableThemes.distinct().size)
        assertEquals(ThemeSpec.cameoTvThemes, ThemeSpec.selectableThemes)
        assertEquals(ThemeSpec.cameoTvThemes, ThemeSpec.allSelectableThemes)
        assertEquals(listOf("After Hours", "Print Edition", "Signal", "Marquee", "Stillwater"), ThemeSpec.cameoTvThemes.map { it.displayName })
        // Television shares one neutral dark canvas. The phone keeps each theme's own colours.
        assertEquals(ThemeSpec.cameoTvThemes.map { it.palette },
            MobileCameoTheme.selectable.filterNot { it.design.isGlass }.map {
                if (it.design == CameoDesign.PRINT_EDITION) it.palette else it.palette.televisionCanvas()
            })
        assertTrue(ThemeSpec.cameoTvThemes.all { it.isConcept && it.isCameoTv })
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `one navigation pill retargets fast focus moves while the active category stays marked`() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val renderer = CameoTvRenderer(activity, ThemeSpec.CAMEO_GLASS)
            val shell = renderer.shell(listOf("home", "movie", "settings").map { ConceptDestination(it, it) {} }) { "home" }
            activity.setContentView(shell.root)
            shell.root.measure(View.MeasureSpec.makeMeasureSpec(960, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(540, View.MeasureSpec.EXACTLY))
            shell.root.layout(0, 0, 960, 540)
            val pill = shell.root.findViewWithTag<CameoTvNavigationFocus>("cameo-tv:navigation-focus")
            val home = shell.navigationViews.getValue("home")
            val movies = shell.navigationViews.getValue("movie")
            val settings = shell.navigationViews.getValue("settings")
            assertTrue(home.requestFocus())
            val narrow = pill.destination.width()
            assertTrue(settings.requestFocus())
            assertTrue("Native Settings text plus icon produces a wider pill than Home: ${pill.destination.width()} versus $narrow", pill.destination.width() > narrow)
            assertTrue(descendants(shell.root).none { (it.tag as? String)?.startsWith("nav:active-indicator:") == true })
            assertTrue(home.isSelected)
            assertFalse(settings.isSelected)
            assertTrue(movies.requestFocus())
            assertTrue(settings.requestFocus())
            assertTrue(home.requestFocus())
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(400))
            assertEquals(pill.destination, pill.frame)
            assertEquals(1f, pill.alpha, .001f)
            assertEquals(1, descendants(shell.root).filterIsInstance<CameoTvNavigationFocus>().size)
            shell.navigationViews.values.forEach { assertNull(it.background); assertNull(it.foreground); assertEquals(1f, it.scaleX, .001f) }
            val content = android.widget.Button(activity).apply { text = "Content action"; isFocusableInTouchMode = true }
            shell.body.addView(content, android.widget.LinearLayout.LayoutParams(-1, 48))
            shell.root.measure(View.MeasureSpec.makeMeasureSpec(960, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(540, View.MeasureSpec.EXACTLY))
            shell.root.layout(0, 0, 960, 540)
            assertTrue(content.requestFocus())
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(400))
            assertEquals("The single indicator returns to the active destination when content owns focus",
                home.left + home.width / 2f, pill.destination.centerX(), .5f)
            assertEquals(View.VISIBLE, pill.visibility)
            assertSame(content, shell.root.findFocus())
            val rendered = android.graphics.Bitmap.createBitmap(960, 51, android.graphics.Bitmap.Config.ARGB_8888)
            pill.draw(android.graphics.Canvas(rendered))
            val capsule = rendered.getPixel(pill.frame.centerX().toInt(), pill.frame.centerY().toInt())
            fun near(expected: Int, actual: Int) = listOf(24, 16, 8, 0).all { shift -> kotlin.math.abs(((expected ushr shift) and 0xFF) - ((actual ushr shift) and 0xFF)) <= 2 }
            assertTrue("With focus in the page, the selected tab keeps the kit's capsule at half strength", near(CameoTvKit.PLATE_TAB_SELECTED, capsule))
            assertTrue(home.requestFocus())
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(400))
            val lit = android.graphics.Bitmap.createBitmap(960, 91, android.graphics.Bitmap.Config.ARGB_8888)
            pill.draw(android.graphics.Canvas(lit))
            assertEquals("The focused tab sits on the kit's opaque light capsule", CameoTvKit.PLATE_TAB,
                lit.getPixel(pill.frame.centerX().toInt(), pill.frame.centerY().toInt()))
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun `Home focus follows real titles and async Anime adds only its shelf without stealing focus`() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val renderer = CameoTvRenderer(activity, ThemeSpec.CAMEO_GLASS)
            val shell = renderer.shell(emptyList()) { "home" }
            val first = MediaItemData("tt1111111", "movie", "First film", "2025", "https://fixture/one.jpg", "https://fixture/one-back.jpg")
            val second = MediaItemData("tt2222222", "movie", "Second film", "2026", "https://fixture/two.jpg", "https://fixture/two-back.jpg")
            val series = MediaItemData("tt3333333", "series", "Actual show", "2024", "https://fixture/show.jpg")
            val anime = AnimeTitle("987", "Actual anime", "series", "2023", "https://fixture/anime.jpg", "https://fixture/anime-back.jpg")
            val opened = mutableListOf<MediaItemData>()
            val openedAnime = mutableListOf<AnimeTitle>()
            renderer.home(shell.body, shell.heroBackdrop, shell.backdropArt, ConceptHomeData(listOf(first, second), listOf(series), emptyList()),
                ConceptHomeCallbacks({ image, _ -> image.setImageDrawable(ColorDrawable(Color.BLUE)) }, { opened += it }, {}, {}, {}, { _, _ -> }, {},
                    openAnimeArtwork = { title, _ -> openedAnime += title })) {}
            activity.setContentView(shell.root)
            shell.root.measure(View.MeasureSpec.makeMeasureSpec(960, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(540, View.MeasureSpec.EXACTLY))
            shell.root.layout(0, 0, 960, 540)
            val canvas = shell.root.findViewWithTag<View>("cameo-tv:home:${ThemeSpec.CAMEO_GLASS.id}")
            val title = shell.root.findViewWithTag<TextView>("cameo-tv:hero-title")
            val discover = shell.root.findViewWithTag<ViewGroup>(CameoTvRenderer.DISCOVER_SHELF)
            val secondCard = descendants(discover).first { it.tag == "cameo-tv:poster:movie:tt2222222" }
            assertTrue(secondCard.requestFocus())
            // The hero follows once the focused poster's light has crossed it.
            // Select already acts on the new title; its words wait for its picture (which never comes here) at most a moment.
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(CameoTvPosterDepth.settledAfterFocusMillis(activity) + 60))
            shell.root.findViewWithTag<View>("cameo-tv:hero:explore").performClick()
            assertEquals(listOf(second), opened)
            opened.clear()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(CameoTvRenderer.COPY_WAITS_MS))
            assertSame(canvas, shell.root.findViewWithTag<View>("cameo-tv:home:${ThemeSpec.CAMEO_GLASS.id}"))
            assertEquals(second.title, title.text.toString())
            shell.root.findViewWithTag<View>("cameo-tv:hero:explore").performClick()
            assertEquals(listOf(second), opened)
            val firstCard = descendants(discover).first { it.tag == "cameo-tv:poster:movie:tt1111111" }
            assertTrue(firstCard.requestFocus())
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(CameoTvPosterDepth.settledAfterFocusMillis(activity) + CameoTvRenderer.COPY_WAITS_MS + 60))
            assertEquals(first.title, title.text.toString())
            assertEquals("tv:home:featured:movie:${first.imdbId}", shell.backdropArt.getTag(R.id.cameo_artwork_origin))
            // Each move fades through the same picture; adding and removing one per move laid out all of Home.
            assertEquals(1, descendants(shell.root).count { it.tag == "cameo-tv:hero-incoming" })
            assertNotNull(shell.root.findViewWithTag<View>(CameoTvRenderer.MOVIES_SHELF))
            assertNotNull(shell.root.findViewWithTag<View>(CameoTvRenderer.SHOWS_SHELF))
            val focused = shell.root.findFocus()
            renderer.updateHomeAnime(shell.body, listOf(anime))
            assertSame(focused, shell.root.findFocus())
            assertSame(title, shell.root.findViewWithTag<TextView>("cameo-tv:hero-title"))
            val focusTags = descendants(shell.root).filter { it.isFocusable }.mapNotNull { it.tag as? String }
            assertEquals("Every Home remote target has a unique restoration key", focusTags.size, focusTags.distinct().size)
            val curatedMovie = requireNotNull(shell.root.findViewWithTag<View>("cameo-tv:curated-poster:movies:movie:${first.imdbId}"))
            assertEquals("tv:home:curated:movies:movie:${first.imdbId}",
                curatedMovie.findViewWithTag<ImageView>("cameo-tv:card-art").getTag(R.id.cameo_artwork_origin))
            val animeCard = requireNotNull(shell.root.findViewWithTag<View>("cameo-tv:anime:987"))
            animeCard.performClick()
            assertEquals(listOf(anime), openedAnime)
            assertEquals("tv:home:anime:kitsu:987", animeCard.findViewWithTag<ImageView>("cameo-tv:card-art").getTag(R.id.cameo_artwork_origin))
            shell.body.removeAllViews()
            renderer.updateHomeAnime(shell.body, listOf(anime.copy(kitsuId = "988")))
            assertEquals(0, shell.body.childCount)
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun `title episode browsing is an optional direct action without replacing watchlist or options`() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val activity = controller.get()
            val actions = mutableListOf<String>()
            val body = LinearLayout(activity)
            CameoTvRenderer(activity, ThemeSpec.CAMEO_GLASS).titleActions(body, "Play" to { actions += "play" }, false,
                toggleWatchlist = { actions += "watchlist"; true }, browseEpisodes = "Episodes" to { actions += "episodes" }) { actions += "options" }
            val buttons = listOf("primary", "episodes", "watchlist", "options").map { body.findViewWithTag<View>("cameo-tv:title-$it") }
            buttons.zipWithNext().forEach { (left, right) ->
                assertEquals(left.id, right.nextFocusLeftId)
                assertEquals(right.id, left.nextFocusRightId)
            }
            buttons.forEach { it.performClick() }
            assertEquals(listOf("play", "episodes", "watchlist", "options"), actions)
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun `title artwork keeps the transition receiver and anime format readable`() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val activity = controller.get()
            val body = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
            val show = MediaItemData("tt1234567", "series", "A Test Title", "2026",
                poster = "https://example.invalid/poster", background = "https://example.invalid/background",
                description = "Episode details go here.")
            val loads = mutableListOf<Pair<ImageView, String>>()
            CameoTvRenderer(activity, ThemeSpec.CAMEO_GLASS).titleHero(body, show, { view, address ->
                loads += view to address
            }, "OVA / extra")
            val hero = body.findViewWithTag<View>("featured-hero")
            val artwork = hero.findViewById<ImageView>(R.id.cameo_detail_artwork)
            assertEquals(show.background, loads.single { it.first === artwork }.second)
            // The title's logo artwork is asked for beside it; its name in type stays for a title without one.
            assertEquals(CameoTvTitleLogo.logoAddress(show.imdbId), loads.single { it.first !== artwork }.second)
            val labels = descendants(hero).filterIsInstance<TextView>()
            assertEquals(listOf("A Test Title", "2026  ·  OVA / extra", show.description), labels.map { it.text.toString() })
            assertTrue(labels.first().isAccessibilityHeading)
        } finally { controller.pause().stop().destroy() }
    }
    @Test fun `fresh TV installs and removed dashboard selections use After Hours`() {
        val context = org.robolectric.RuntimeEnvironment.getApplication()
        val prefs = context.getSharedPreferences("pov_appearance", android.content.Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        assertEquals(ThemeSpec.CAMEO_GLASS, ThemePreferences(context).selectedCameoTv())
        assertEquals("cameo-glass", prefs.getString("theme", null))
        ThemePreferences(context).select(ThemeSpec.STUDIO)
        assertEquals(ThemeSpec.CAMEO_GLASS, ThemePreferences(context).selectedCameoTv())
        ThemePreferences(context).select(ThemeSpec.NEON)
        assertEquals(ThemeSpec.CAMEO_AURORA, ThemePreferences(context).selectedCameoTv())
    }
    @Test fun `Up Next holds the next episode as a card in its row and opens the exact supplied episode`() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val activity = controller.get(); val renderer = CameoTvRenderer(activity, ThemeSpec.CAMEO_GLASS)
            val shell = renderer.shell(emptyList()) { "home" }
            val episode = PlaybackIdentity("tt7654321", "series", "Exact Show", 4, 7)
            val selected = mutableListOf<PlaybackIdentity>()
            renderer.home(shell.body, shell.heroBackdrop, shell.backdropArt, ConceptHomeData(emptyList(), emptyList(), emptyList(), listOf(episode)),
                ConceptHomeCallbacks({ _, _ -> }, {}, {}, {}, {}, { _, _ -> }, { selected += it })) {}
            activity.setContentView(shell.root)
            shell.root.measure(View.MeasureSpec.makeMeasureSpec(960, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(540, View.MeasureSpec.EXACTLY)); shell.root.layout(0, 0, 960, 540)
            // tvOS: one Up Next row under the hero, on the first screen.
            val shelf = shell.root.findViewWithTag<android.view.ViewGroup>(CameoTvRenderer.CONTINUE_SHELF)
            assertNotNull(shell.root.findViewWithTag<View>("cameo-tv:section:Up Next"))
            val action = shell.root.findViewWithTag<View>("cameo-tv:next:tt7654321:4:7")
            assertTrue(bounds(shell.root, shelf).top < 540)
            assertTrue(generateSequence(action.parent as? View) { it.parent as? View }.any { it === shelf })
            assertTrue(action.isFocusable && action.isClickable); action.performClick()
            assertEquals(listOf(episode), selected)
        } finally { controller.pause().stop().destroy() }
    }
}
