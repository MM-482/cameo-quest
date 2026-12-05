package dev.pov.tv

import android.app.Activity
import android.graphics.Typeface
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w960dp-h540dp-land-mdpi")
class CameoTvWhoIsWatchingTest {
    @Test fun `initials follow tvOS monograms`() {
        assertEquals("JL", CameoTvWhoIsWatching.initials("Jordan Lee"))
        assertEquals("D", CameoTvWhoIsWatching.initials("Default"))
        assertEquals("AC", CameoTvWhoIsWatching.initials("  ana  de la cruz "))
        assertEquals("?", CameoTvWhoIsWatching.initials("   "))
    }

    @Test fun `the row holds each profile then Add Profile, marks the current one and keeps focus inside`() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val picker = CameoTvWhoIsWatching(activity, ThemeSpec.CAMEO_GLASS.palette) { Typeface.DEFAULT_BOLD }
            val chosen = mutableListOf<String>()
            var added = 0
            val people = listOf(
                CameoTvWhoIsWatching.Person("default", "Jordan", kids = false, current = true),
                CameoTvWhoIsWatching.Person("00000000-0000-0000-0000-000000000001", "Robin", kids = true, current = false),
            )
            val row = picker.row(people, { chosen += it.id }, { added++ })
            activity.setContentView(row)
            assertEquals(listOf("cameo-tv:who:default", "cameo-tv:who:00000000-0000-0000-0000-000000000001", "cameo-tv:who:add"),
                (0 until row.childCount).map { row.getChildAt(it).tag })
            val cells = (0 until row.childCount).map(row::getChildAt)
            assertTrue(cells.all { it.isFocusable })
            assertEquals(cells[0].id, cells[0].nextFocusLeftId)
            assertEquals(cells[2].id, cells[2].nextFocusRightId)
            assertEquals(cells[1].id, cells[0].nextFocusRightId)
            assertTrue(cells[0].contentDescription.contains("current profile"))
            assertTrue(cells[1].contentDescription.contains("Kids"))
            assertTrue(texts(cells[1]).contains("Kids"))
            cells[1].performClick()
            cells[2].performClick()
            assertEquals(listOf("00000000-0000-0000-0000-000000000001"), chosen)
            assertEquals(1, added)
            assertTrue(cells[1].requestFocus())
        } finally { controller.pause().stop().destroy() }
    }

    private fun texts(view: View): List<String> = when (view) {
        is TextView -> listOf(view.text.toString())
        is ViewGroup -> (0 until view.childCount).flatMap { texts(view.getChildAt(it)) }
        else -> emptyList()
    }
}
