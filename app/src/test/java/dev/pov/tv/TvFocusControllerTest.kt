package dev.pov.tv

import android.app.Activity
import android.graphics.Color
import android.graphics.Rect
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.FrameLayout
import android.widget.ScrollView
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

/** Native attached views: focus must remain on a visible action across several screens. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w960dp-h540dp-land-mdpi")
@LooperMode(LooperMode.Mode.PAUSED)
class TvFocusControllerTest {
    private lateinit var activity: Activity
    private lateinit var scroll: ScrollView
    private lateinit var body: LinearLayout
    private lateinit var controller: TvFocusController

    @Before fun setup() {
        activity = Robolectric.buildActivity(Activity::class.java).setup().visible().get()
        scroll = ScrollView(activity).apply {
            isFillViewport = true
            isVerticalFadingEdgeEnabled = false
        }
        body = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(body, android.widget.FrameLayout.LayoutParams(-1, -2))
        activity.setContentView(scroll)
        controller = TvFocusController(body, scroll)
        rebuild()
        shadowOf(Looper.getMainLooper()).idle()
        layout()
    }

    @After fun cleanup() { activity.finish(); shadowOf(Looper.getMainLooper()).idle() }

    @Test fun `scroll containers cannot become invisible remote selections`() {
        assertFalse(scroll.isFocusable)
        assertFalse(scroll.isFocusableInTouchMode)
        assertFalse(body.isFocusable)
        assertEquals(ViewGroup.FOCUS_AFTER_DESCENDANTS, scroll.descendantFocusability)
        assertTrue(controller.first())
        assertSelected(0)
        assertNotSame(scroll, activity.currentFocus)
        assertNotSame(body, activity.currentFocus)
    }

    @Test fun `down and up always select an actual visible leaf across thirty episode actions`() {
        controller.reset()
        assertTrue(controller.first())
        assertSelected(0)
        for (index in 1 until 30) {
            assertTrue(controller.move(View.FOCUS_DOWN))
            assertSelected(index)
        }
        assertTrue("Traversal must have moved through several screen heights", scroll.scrollY > scroll.height * 4)
        val bottomScroll = scroll.scrollY
        assertTrue(controller.move(View.FOCUS_DOWN))
        assertSelected(29)
        assertEquals("Down at the last action must not scroll into empty space", bottomScroll, scroll.scrollY)
        for (index in 28 downTo 0) {
            assertTrue(controller.move(View.FOCUS_UP))
            assertSelected(index)
        }
        val topScroll = scroll.scrollY
        assertTrue(controller.move(View.FOCUS_UP))
        assertSelected(0)
        assertEquals(topScroll, scroll.scrollY)
    }

    @Test fun `snapshot restores the selected episode and viewport after rebuilding child views`() {
        controller.reset(); controller.first()
        repeat(18) { controller.move(View.FOCUS_DOWN) }
        val oldSelection = body.findFocus()
        val snapshot = controller.capture()
        assertEquals("episode:18", snapshot.key)
        assertTrue(snapshot.scrollY > 0)
        rebuild(); layout()
        assertTrue(controller.restore(snapshot))
        assertSelected(18)
        assertNotSame("Restoration must identify the rebuilt action by its stable key", oldSelection, body.findFocus())
        assertEquals(snapshot.scrollY, scroll.scrollY)
    }

    @Test fun `a removed action does not masquerade as a successful restored selection`() {
        assertFalse(controller.restore(TvFocusSnapshot("episode:removed", 500)))
        controller.reset()
        assertTrue(controller.first())
        assertSelected(0)
    }

    @Test fun `last episode remains reachable and is revealed above an overlapping mini player`() {
        body.setPadding(0, 0, 0, 96)
        val obstruction = Rect()
        controller = TvFocusController(body, scroll) { obstruction }
        layout()
        val viewport = Rect()
        assertTrue(scroll.getGlobalVisibleRect(viewport))
        obstruction.set(viewport.right - 150, viewport.top + 100, viewport.right, viewport.bottom)
        controller.first()
        repeat(29) { controller.move(View.FOCUS_DOWN) }
        assertSelected(29)
        val selectedBounds = Rect()
        assertTrue(body.getChildAt(29).getGlobalVisibleRect(selectedBounds))
        assertTrue("The selected episode must be visible above the mini player", selectedBounds.bottom <= obstruction.top)
    }

    @Test fun `explicit remote links take priority over geometric neighbours`() {
        val first = body.getChildAt(0)
        val linked = body.getChildAt(7)
        linked.id = View.generateViewId()
        first.nextFocusDownId = linked.id
        controller.reset(); assertTrue(controller.first())
        assertTrue(controller.move(View.FOCUS_DOWN))
        assertSame(linked, body.findFocus())
        linked.nextFocusDownId = linked.id
        assertTrue(controller.move(View.FOCUS_DOWN))
        assertSame("A self-link is an intentional boundary", linked, body.findFocus())
    }

    @Test fun `keyed restoration materializes a deep virtual title without requiring Main to find its View first`() {
        body.removeAllViews()
        val grid = CameoTvCatalogGrid(activity)
        repeat(1000) { index -> grid.addEntry("title:$index", 31, createTile = {
            View(activity).apply { isFocusable = true; isFocusableInTouchMode = true }
        }) }
        body.addView(grid, LinearLayout.LayoutParams(-1, -2))
        layout()
        assertNull(body.findViewWithTag<View>("title:900"))
        assertTrue(controller.restore(TvFocusSnapshot("title:900", 0)))
        assertEquals("title:900", body.findFocus()?.tag)
        assertTrue(scroll.scrollY > 0)
        assertTrue("Restoration does not create the whole catalog", grid.childCount < 50)
    }

    @Test fun `children blocked by a single remote card never become restoration targets`() {
        body.removeAllViews()
        val frame = FrameLayout(activity).apply {
            tag = "outer-card"
            isFocusable = true; isFocusableInTouchMode = true
            descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            addView(Button(activity).apply { tag = "blocked-child"; isFocusable = true; isFocusableInTouchMode = true })
        }
        body.addView(frame, LinearLayout.LayoutParams(-1, 48))
        layout()
        assertFalse(controller.restore(TvFocusSnapshot("blocked-child", 0)))
        assertTrue(controller.restore(TvFocusSnapshot("outer-card", 0)))
        assertSame(frame, body.findFocus())
    }

    private fun rebuild() {
        body.removeAllViews()
        repeat(30) { index ->
            body.addView(Button(activity).apply {
                text = "Episode ${index + 1}"
                tag = "episode:$index"
                isFocusable = true; isFocusableInTouchMode = true; isClickable = true
                setOnFocusChangeListener { _, focused ->
                    setBackgroundColor(if (focused) Color.CYAN else Color.DKGRAY)
                    setTextColor(if (focused) Color.BLACK else Color.WHITE)
                }
            }, LinearLayout.LayoutParams(-1, 48))
        }
    }

    private fun layout() {
        scroll.measure(View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(180, View.MeasureSpec.EXACTLY))
        scroll.layout(0, 0, 600, 180)
    }

    private fun assertSelected(index: Int) {
        val selected = body.findFocus()
        assertSame("Episode $index should own the visible selection", body.getChildAt(index), selected)
        assertTrue(controller.hasVisibleLeafFocus())
        assertTrue(selected!!.isFocusable)
        val bounds = Rect()
        selected.getDrawingRect(bounds)
        body.offsetDescendantRectToMyCoords(selected, bounds)
        assertTrue("Selected action top must be inside the viewport", bounds.top >= scroll.scrollY)
        assertTrue("Selected action bottom must be inside the viewport", bounds.bottom <= scroll.scrollY + scroll.height)
    }
}
