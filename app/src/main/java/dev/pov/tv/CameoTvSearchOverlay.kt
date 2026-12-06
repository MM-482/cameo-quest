package dev.pov.tv

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import java.util.concurrent.Future

/** A separate focus scope. Closing it never rebuilds the TV page below. */
internal class CameoTvSearchOverlay(
    private val activity: Activity,
    theme: ThemeSpec,
    state: TvSearchState,
    fetch: (TvSearchRequest, (Result<TvSearchPage>) -> Unit) -> Future<*>,
    loadImage: (ImageView, String) -> Unit,
    releaseImage: (ImageView) -> Unit,
    dictate: (() -> Unit)? = null,
    findPeople: ((String, (List<CameoPersonCredit>) -> Unit) -> Unit)? = null,
    openPerson: ((CameoPersonCredit) -> Unit)? = null,
    recentSearches: CameoTvRecentSearches? = null,
    topSearches: (() -> List<TvSearchTitle>)? = null,
    onClosed: ((() -> Unit)?) -> Unit,
) {
    private val ui = ConceptUi(activity, theme)
    private val body = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        clipChildren = false
        clipToPadding = false
        // The kit's Search is a page of its own: its content keeps the 80 point side margins, with no box.
        setPadding(ui.px(CameoTvSafeArea.SIDE), ui.px(56), ui.px(CameoTvSafeArea.SIDE), ui.px(18))
    }
    private val scroll = CameoTvScrollView(activity).apply {
        tag = "tv:search:overlay"
        isFillViewport = true
        isVerticalScrollBarEnabled = false
        overScrollMode = View.OVER_SCROLL_NEVER
        background = ColorDrawable(CameoTvKit.DIM)
        descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        addView(body, FrameLayout.LayoutParams(-1, -2))
    }
    private val focus = TvFocusController(body, scroll)
    private var selection: (() -> Unit)? = null
    private val search: CameoTvSearch = CameoTvSearch(activity, theme, state, fetch, loadImage, releaseImage,
        onContextSelection = { title ->
            selection = title.openInContext
            dismiss()
        },
        dictate = dictate,
        findPeople = findPeople,
        // A person opens on the page under the overlay, once it has closed.
        openPerson = openPerson?.let { show -> { person -> selection = { show(person) }; dismiss() } },
        recentSearches = recentSearches,
        topSearches = topSearches,
    )

    /** Words from the TV's voice input go straight into this search. */
    fun dictated(words: String) = search.dictated(words)
    private val dialog: Dialog = object : Dialog(activity) {
        @Deprecated("Android TV Back handling")
        override fun onBackPressed() { dismiss() }

        override fun dispatchKeyEvent(event: KeyEvent): Boolean {
            if (event.keyCode == KeyEvent.KEYCODE_BACK) {
                if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) dismiss()
                return true
            }
            if (search.handleHardwareKey(event) || focus.paceRemoteKey(event)) return true
            if (event.action == KeyEvent.ACTION_DOWN) {
                val direction = when (event.keyCode) {
                    KeyEvent.KEYCODE_DPAD_LEFT -> View.FOCUS_LEFT
                    KeyEvent.KEYCODE_DPAD_RIGHT -> View.FOCUS_RIGHT
                    KeyEvent.KEYCODE_DPAD_UP -> View.FOCUS_UP
                    KeyEvent.KEYCODE_DPAD_DOWN -> View.FOCUS_DOWN
                    else -> null
                }
                val vertical = direction == View.FOCUS_UP || direction == View.FOCUS_DOWN
                if (direction != null && (vertical || body.findFocus()?.parent is CameoTvCatalogGrid)) {
                    return focus.move(direction)
                }
            }
            return super.dispatchKeyEvent(event)
        }
    }

    val isShowing get() = dialog.isShowing

    init {
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setContentView(scroll)
        dialog.setCanceledOnTouchOutside(false)
        dialog.setOnDismissListener {
            search.closePhoneKeyboard()
            val open = selection
            selection = null
            onClosed(open)
        }
    }

    fun show(openKeyboard: Boolean) {
        search.mount(body, openKeyboard)
        dialog.window?.apply {
            setGravity(Gravity.CENTER)
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND or WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM)
            setDimAmount(.48f)
            setWindowAnimations(0)
        }
        CameoSpatial.pointerFocus(dialog)
        dialog.show()
        dialog.window?.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
        if (!openKeyboard) body.post { focus.first() }
        // tvOS frosts what lies behind the panel; this TV cannot blur live, so a blurred still of the page is used.
        CameoTvFrost.under(scroll, activity.window, 0f)
        CameoMotion.revealPane(scroll)
    }

    fun showKeyboard() = search.showKeyboard()
    fun dismiss() { dialog.dismiss() }
}
