package dev.pov.tv

import android.view.View
import android.app.Activity
import android.os.Looper
import org.robolectric.Shadows.shadowOf
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w960dp-h540dp-land-mdpi")
class CameoTvVirtualCatalogGridTest {
    private fun layout(grid: CameoTvCatalogGrid) {
        grid.measure(View.MeasureSpec.makeMeasureSpec(864, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        grid.layout(0, 0, 864, grid.measuredHeight)
    }

    @Test fun `ten thousand keyed titles create only a bounded viewport and recycle offscreen cards`() {
        val context = RuntimeEnvironment.getApplication()
        val grid = CameoTvCatalogGrid(context)
        val created = mutableListOf<Int>()
        val active = mutableSetOf<String>()
        repeat(10_000) { index ->
            grid.addEntry("title:$index", 43, createTile = {
                created += index
                View(context).apply { isFocusable = true }
            }, artwork = { tile, visible -> if (visible) active.add(tile.tag.toString()) else active.remove(tile.tag.toString()) })
        }
        assertEquals(10_000, grid.itemCount)
        assertEquals(0, grid.childCount)
        assertTrue(created.isEmpty())
        grid.updateArtworkWindow(0, 540)
        layout(grid)
        val height = grid.height
        assertTrue(grid.childCount in 5..40)
        assertTrue(created.size <= 40)
        assertNotNull(grid.findViewWithTag<View>("title:0"))
        grid.updateArtworkWindow(20_000, 540)
        assertEquals(height, grid.height)
        assertTrue(grid.childCount in 5..40)
        assertNull(grid.findViewWithTag<View>("title:0"))
        assertFalse(active.contains("title:0"))
        assertEquals(grid.childCount, active.size)
    }

    @Test fun `deep restoration preserves content identity across recycling and duplicate append`() {
        val context = RuntimeEnvironment.getApplication()
        val grid = CameoTvCatalogGrid(context)
        val clicked = mutableListOf<Int>()
        repeat(120) { index -> grid.addEntry("title:$index", 43, createTile = {
            View(context).apply { isFocusable = true; setOnClickListener { clicked += index } }
        }) }
        grid.updateArtworkWindow(0, 540)
        layout(grid)
        val deep = requireNotNull(grid.materializeKey("title:93"))
        val stableId = deep.id
        assertEquals("title:93", deep.tag)
        assertTrue(deep.top > 0)
        deep.performClick()
        grid.updateArtworkWindow(0, 540)
        assertNull(deep.parent)
        val restored = requireNotNull(grid.materializeKey("title:93"))
        assertEquals(stableId, restored.id)
        restored.performClick()
        assertEquals(listOf(93, 93), clicked)
        assertFalse(grid.addEntry("title:93", 43, createTile = { error("A duplicate must not replace its existing title") }))
        assertEquals(120, grid.itemCount)
    }

    @Test fun `lazy D pad materializes exact row neighbours and appending keeps focus keys stable`() {
        val context = RuntimeEnvironment.getApplication()
        val grid = CameoTvCatalogGrid(context)
        fun add(index: Int) { grid.addEntry("anime:$index", 43, createTile = { View(context).apply { isFocusable = true } }) }
        repeat(12, ::add)
        grid.updateArtworkWindow(0, 540)
        layout(grid)
        val ninth = requireNotNull(grid.materializeKey("anime:9"))
        assertEquals("anime:11", grid.neighbor(ninth, View.FOCUS_DOWN)?.tag)
        assertEquals("anime:6", grid.neighbor(requireNotNull(grid.materializeKey("anime:11")), View.FOCUS_UP)?.tag)
        assertSame(ninth, grid.neighbor(ninth, View.FOCUS_RIGHT))
        assertNull(grid.neighbor(requireNotNull(grid.materializeKey("anime:0")), View.FOCUS_UP))
        val eleventh = requireNotNull(grid.materializeKey("anime:10"))
        (12..16).forEach(::add)
        val nextRow = requireNotNull(grid.neighbor(eleventh, View.FOCUS_DOWN))
        assertEquals("anime:15", nextRow.tag)
        assertTrue(nextRow.top > eleventh.top)
        val nextTop = nextRow.top
        layout(grid)
        assertEquals(nextTop, grid.materializeKey("anime:15")?.top)
        assertSame(ninth, grid.materializeKey("anime:9"))
        assertEquals("anime:14", grid.neighbor(ninth, View.FOCUS_DOWN)?.tag)
        assertEquals(864, requireNotNull(grid.materializeKey("anime:4")).right)
    }

    @Test fun `only cards on screen are built during layout and the rest while the main thread is idle`() {
        val owner = Robolectric.buildActivity(Activity::class.java).setup().visible()
        try {
            val activity = owner.get()
            val grid = CameoTvCatalogGrid(activity)
            activity.setContentView(grid)
            val created = mutableListOf<Int>()
            repeat(120) { index -> grid.addEntry("title:$index", 43, createTile = {
                created += index
                View(activity).apply { isFocusable = true }
            }) }
            grid.updateArtworkWindow(0, 540)
            layout(grid)
            val onScreen = created.size
            assertTrue("rows on screen are built at once: $onScreen", onScreen in 5..15)
            assertNotNull(grid.findViewWithTag<View>("title:0"))
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue("idle time builds the rest of the window: ${created.size}", created.size > onScreen)
            assertTrue(created.size <= 40)
            assertTrue((0 until grid.childCount).map(grid::getChildAt).all { it.width > 0 && it.height > 0 })
            // A focus move still gets its neighbour immediately, built or not.
            assertNotNull(grid.materializeKey("title:100"))
        } finally { owner.pause().stop().destroy() }
    }

    @Test fun `the actually focused card survives window recycling and appended pages`() {
        val owner = Robolectric.buildActivity(Activity::class.java).setup().visible()
        try {
            val activity = owner.get()
            val grid = CameoTvCatalogGrid(activity)
            activity.setContentView(grid)
            fun add(index: Int) { grid.addEntry("title:$index", 43, createTile = {
                View(activity).apply { isFocusable = true; isFocusableInTouchMode = true }
            }) }
            repeat(120, ::add)
            grid.updateArtworkWindow(0, 540)
            layout(grid)
            val focused = requireNotNull(grid.materializeKey("title:17"))
            assertTrue(focused.requestFocus())
            val top = focused.top
            grid.updateArtworkWindow(20_000, 540)
            assertSame(focused, grid.findFocus())
            assertSame(grid, focused.parent)
            (120..149).forEach(::add)
            layout(grid)
            assertSame(focused, grid.findFocus())
            assertSame(focused, grid.materializeKey("title:17"))
            assertEquals(top, focused.top)
        } finally { owner.pause().stop().destroy() }
    }
}
