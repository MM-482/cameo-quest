package dev.pov.tv

import android.view.FocusFinder
import android.view.View
import android.widget.FrameLayout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w960dp-h540dp-land-mdpi")
class CameoTvCatalogGridTest {
    private fun fixture(count: Int, changed: ((Int, Boolean) -> Unit)? = null): CameoTvCatalogGrid {
        val context = RuntimeEnvironment.getApplication()
        return CameoTvCatalogGrid(context).apply {
            repeat(count) { index ->
                addTile(FrameLayout(context).apply {
                    isFocusable = true
                    isFocusableInTouchMode = true
                    tag = "fixture:$index"
                }, if (index % 2 == 0) 31 else 43, changed?.let { callback ->
                    { active -> callback(index, active) }
                })
            }
        }
    }

    private fun layout(grid: CameoTvCatalogGrid, width: Int) {
        grid.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        grid.layout(0, 0, width, grid.measuredHeight)
    }

    @Test fun `five posters fill safe width with exact gutters and two by three artwork`() {
        val grid = fixture(12)
        layout(grid, 864)
        assertEquals(0, grid.getChildAt(0).left)
        assertEquals(864, grid.getChildAt(4).right)
        for (index in 0 until grid.childCount) {
            val tile = grid.getChildAt(index)
            val caption = if (index % 2 == 0) 31 else 43
            assertEquals(160, tile.width)
            assertEquals(240, tile.height - caption)
            if (index % 5 > 0) assertEquals(16, tile.left - grid.getChildAt(index - 1).right)
        }
        assertEquals(20, grid.getChildAt(5).top - (0 until 5).maxOf { grid.getChildAt(it).bottom })
        assertEquals(20, grid.getChildAt(10).top - (5 until 10).maxOf { grid.getChildAt(it).bottom })
        assertEquals(grid.getChildAt(0).left, grid.getChildAt(10).left)
        assertEquals(grid.getChildAt(1).left, grid.getChildAt(11).left)
    }

    @Test fun `fractional widths distribute their remainder instead of leaving a right strip`() {
        val grid = fixture(5)
        layout(grid, 721)
        val widths = (0 until 5).map { grid.getChildAt(it).width }
        assertTrue(widths.max() - widths.min() <= 1)
        assertEquals(721, grid.getChildAt(4).right)
        for (index in 0 until 5) {
            val tile = grid.getChildAt(index)
            val caption = if (index % 2 == 0) 31 else 43
            assertTrue(abs(tile.height - caption - tile.width * 1.5f) <= .5f)
        }
    }

    @Test fun `artwork follows the bounded viewport and only changed rows are notified`() {
        val enabled = mutableSetOf<Int>()
        val notifications = mutableListOf<Pair<Int, Boolean>>()
        val grid = fixture(80) { index, active ->
            notifications += index to active
            if (active) enabled.add(index) else enabled.remove(index)
        }
        assertEquals((0..79).map { it to false }, notifications)
        notifications.clear()
        grid.updateArtworkWindow(viewportTop = 0, viewportHeight = 250)
        assertTrue(notifications.isEmpty())
        layout(grid, 864)
        assertEquals((0..9).toSet(), enabled)
        assertEquals((0..9).map { it to true }, notifications)

        notifications.clear()
        grid.updateArtworkWindow(viewportTop = 5, viewportHeight = 250)
        assertTrue(notifications.isEmpty())
        grid.updateArtworkWindow(viewportTop = 300, viewportHeight = 250)
        assertEquals((10..14).map { it to true }, notifications)

        notifications.clear()
        grid.updateArtworkWindow(viewportTop = 950, viewportHeight = 250)
        assertEquals((10..24).toSet(), enabled)
        assertEquals((0..9).map { it to false } + (15..24).map { it to true }, notifications)

        notifications.clear()
        grid.updateArtworkWindow(viewportTop = 950, viewportHeight = 0)
        assertTrue(enabled.isEmpty())
        assertEquals((10..24).map { it to false }, notifications)
    }

    @Test fun `append waits for layout and changed row widths rescan the saved viewport`() {
        val enabled = mutableSetOf<Int>()
        fun track(index: Int, active: Boolean) {
            if (active) enabled.add(index) else enabled.remove(index)
        }
        val grid = fixture(7, ::track)
        grid.updateArtworkWindow(viewportTop = 0, viewportHeight = 245)
        layout(grid, 864)
        assertEquals((0..6).toSet(), enabled)
        repeat(13) { offset ->
            val index = offset + 7
            grid.addTile(View(grid.context), captionHeight = 43) { track(index, it) }
        }
        grid.updateArtworkWindow(viewportTop = 0, viewportHeight = 245)
        assertEquals((0..6).toSet(), enabled)

        layout(grid, 864)
        assertEquals((0..9).toSet(), enabled)
        layout(grid, 594)
        assertEquals((0..14).toSet(), enabled)
    }

    @Test fun `D pad keeps columns and enters an incomplete final row at its nearest tile`() {
        val grid = fixture(12)
        layout(grid, 864)
        for (index in 0 until 7) assertEquals(grid.getChildAt(index + 5).id, grid.getChildAt(index).nextFocusDownId)
        for (index in 7..9) assertEquals(grid.getChildAt(11).id, grid.getChildAt(index).nextFocusDownId)
        for (index in 5 until 12) assertEquals(grid.getChildAt(index - 5).id, grid.getChildAt(index).nextFocusUpId)
        assertSame(grid.getChildAt(11), FocusFinder.getInstance().findNextFocus(grid, grid.getChildAt(9), View.FOCUS_DOWN))
        assertSame(grid.getChildAt(6), FocusFinder.getInstance().findNextFocus(grid, grid.getChildAt(11), View.FOCUS_UP))
        assertSame(grid.getChildAt(11), grid.neighbor(grid.getChildAt(9), View.FOCUS_DOWN))
        assertSame(grid.getChildAt(6), grid.neighbor(grid.getChildAt(11), View.FOCUS_UP))
        assertSame(grid.getChildAt(4), grid.neighbor(grid.getChildAt(4), View.FOCUS_RIGHT))
        assertNull(grid.neighbor(grid.getChildAt(0), View.FOCUS_UP))
        assertEquals(grid.getChildAt(0).id, grid.getChildAt(0).nextFocusLeftId)
        assertEquals(grid.getChildAt(4).id, grid.getChildAt(4).nextFocusRightId)
        assertEquals(grid.getChildAt(11).id, grid.getChildAt(11).nextFocusRightId)
        // No hard link at the outer vertical boundaries: filters and paging remain reachable.
        assertEquals(View.NO_ID, grid.getChildAt(0).nextFocusUpId)
        assertEquals(View.NO_ID, grid.getChildAt(11).nextFocusDownId)
    }
}
