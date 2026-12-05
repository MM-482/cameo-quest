package dev.pov.tv

import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup

/**
 * Removes a view from its parent without breaking a framework walk over that parent's children.
 *
 * A SurfaceView reports surfaceDestroyed from inside its parent's window-visibility or detach walk.
 * Removing one of its siblings there shortens the child array under the loop, which then reaches a
 * missing child and takes the process down. Callers that can run from such a callback wrap their
 * work in [duringTreeWalk]; the view is hidden at once and leaves its parent when the walk is over.
 * Main thread only.
 */
internal object CameoViewRemoval {
    private val main = Handler(Looper.getMainLooper())
    private var walks = 0

    /** Runs [work] knowing the framework may still be iterating the affected view's siblings. */
    fun <T> duringTreeWalk(work: () -> T): T {
        walks++
        try {
            return work()
        } finally {
            walks--
        }
    }

    fun remove(child: View) {
        val parent = child.parent as? ViewGroup ?: return
        if (walks == 0) {
            parent.removeView(child)
            return
        }
        child.visibility = View.GONE
        main.post { if (child.parent === parent) parent.removeView(child) }
    }
}
