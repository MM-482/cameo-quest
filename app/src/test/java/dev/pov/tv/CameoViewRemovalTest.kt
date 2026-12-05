package dev.pov.tv

import android.app.Activity
import android.content.Context
import android.os.Looper
import android.view.View
import android.widget.FrameLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class CameoViewRemovalTest {
    /** Stands in for a video SurfaceView, whose surfaceDestroyed callback runs inside the parent's walk. */
    private class Reporter(context: Context) : View(context) {
        var onHidden: (() -> Unit)? = null
        override fun onWindowVisibilityChanged(visibility: Int) {
            super.onWindowVisibilityChanged(visibility)
            if (visibility != VISIBLE) onHidden?.invoke()
        }
    }

    private fun mounted(test: (FrameLayout, Reporter, View) -> Unit) {
        val owner = Robolectric.buildActivity(Activity::class.java).setup().visible()
        try {
            val activity = owner.get()
            val parent = FrameLayout(activity)
            val reporter = Reporter(activity)
            val sibling = View(activity)
            parent.addView(reporter)
            parent.addView(sibling)
            activity.setContentView(parent)
            test(parent, reporter, sibling)
        } finally { owner.pause().stop().destroy() }
    }

    @Test fun `removing a later sibling inside the window-visibility walk is what the framework cannot survive`() =
        mounted { parent, reporter, sibling ->
            reporter.onHidden = { parent.removeView(sibling) }
            assertThrows(NullPointerException::class.java) { parent.dispatchWindowVisibilityChanged(View.GONE) }
        }

    @Test fun `a sibling released during the walk is hidden at once and leaves when the walk has finished`() =
        mounted { parent, reporter, sibling ->
            reporter.onHidden = { CameoViewRemoval.duringTreeWalk { CameoViewRemoval.remove(sibling) } }
            parent.dispatchWindowVisibilityChanged(View.GONE)
            assertSame("The walk still owns the child array", parent, sibling.parent)
            assertEquals(View.GONE, sibling.visibility)
            shadowOf(Looper.getMainLooper()).idle()
            assertNull(sibling.parent)
            assertEquals(1, parent.childCount)
        }

    @Test fun `outside a walk the view leaves immediately`() = mounted { parent, _, sibling ->
        CameoViewRemoval.remove(sibling)
        assertNull(sibling.parent)
        assertEquals(1, parent.childCount)
    }

    @Test fun `a view that was added back before the deferred removal ran is left with its new parent`() =
        mounted { parent, reporter, sibling ->
            reporter.onHidden = { CameoViewRemoval.duringTreeWalk { CameoViewRemoval.remove(sibling) } }
            parent.dispatchWindowVisibilityChanged(View.GONE)
            reporter.onHidden = null
            val other = FrameLayout(parent.context)
            parent.removeView(sibling)
            other.addView(sibling)
            shadowOf(Looper.getMainLooper()).idle()
            assertSame(other, sibling.parent)
        }
}
