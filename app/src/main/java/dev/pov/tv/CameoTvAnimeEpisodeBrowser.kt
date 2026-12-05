package dev.pov.tv

import android.content.Context
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.pov.tv.data.AnimeEpisodeGroup
import dev.pov.tv.data.AnimeEpisodeCatalog

/** Scoped anime groups and their exact episode rows, with independent focus and scrolling. */
internal class CameoTvAnimeEpisodeBrowser(
    private val context: Context,
    theme: ThemeSpec,
    private val catalog: AnimeEpisodeCatalog,
    selectedSeason: Int?,
    private val onSeasonChanged: (Int) -> Unit,
    private val renderEpisodes: (AnimeEpisodeGroup, LinearLayout) -> Unit,
) {
    private val ui = ConceptUi(context, theme)
    private val palette = theme.palette
    private val controls = CameoTvControlStyle(ui, palette)
    private val groups = catalog.groups
    private val key = "anime:${catalog.anime.kitsuId}"
    private val leftRows = list()
    private val rightRows = list()
    private val leftScroll = scroll(leftRows)
    private val rightScroll = scroll(rightRows)
    private val leftFocus = TvFocusController(leftRows, leftScroll)
    private val rightFocus = TvFocusController(rightRows, rightScroll)
    private val heading = ui.text("", 20, palette.text, true)
    private val groupButtons = mutableListOf<TextView>()
    private var selected = groups.indexOfFirst { it.season == selectedSeason }.coerceAtLeast(0)
    private val panel = LinearLayout(context).apply {
        tag = "anime-episode-browser:$key"
        clipChildren = false
        clipToPadding = false
        setBaselineAligned(false)
        gravity = Gravity.TOP
        background = CameoTvPane.surface(ui, palette, radius = 19)
        setPaddingRelative(ui.px(14), ui.px(12), ui.px(14), ui.px(12))
    }

    fun mount(host: LinearLayout) {
        val groupsHeading = when (catalog.anime.category) {
            "special" -> "Specials & OVAs"
            else -> "Seasons & parts"
        }
        val seasons = column().apply {
            addView(ui.text(groupsHeading, 19, palette.text, true).apply { accessibilityHeading() }, headingParams())
            addView(leftScroll, LinearLayout.LayoutParams(-1, ui.px(213)))
        }
        val episodes = column().apply {
            heading.accessibilityHeading()
            addView(heading, headingParams())
            addView(rightScroll, LinearLayout.LayoutParams(-1, ui.px(213)))
        }
        panel.addView(seasons, LinearLayout.LayoutParams(ui.px(222), -2).apply { marginEnd = ui.px(18) })
        panel.addView(episodes, LinearLayout.LayoutParams(0, -2, 1f))
        host.addView(panel, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.px(8); bottomMargin = ui.px(16) })

        groups.forEachIndexed { index, group ->
            val count = group.episodes.size
            val label = "${group.title}\n$count ${if (count == 1) "episode" else "episodes"}"
            val choice = ui.text(label, 15, palette.text, true).apply {
                id = View.generateViewId()
                contentDescription = "${group.title}, $count ${if (count == 1) "episode" else "episodes"}"
                maxLines = 2
                gravity = Gravity.CENTER_VERTICAL
                setPaddingRelative(ui.px(12), ui.px(5), ui.px(9), ui.px(5))
                isFocusable = true
                isFocusableInTouchMode = true
                defaultFocusHighlightEnabled = false
                setTextColor(controls.labelColors())
                background = controls.buttonSurface(radius = 11)
                setOnFocusChangeListener { view, focused -> controls.moveFocus(view, focused) }
                setOnClickListener {
                    if (selected == index) enterEpisodes() else select(index, animated = true)
                }
            }
            groupButtons.lastOrNull()?.let { previous ->
                previous.nextFocusDownId = choice.id
                choice.nextFocusUpId = previous.id
            }
            groupButtons += choice
            leftRows.addView(choice, LinearLayout.LayoutParams(-1, ui.px(61)).apply { bottomMargin = ui.px(6) })
        }
        select(selected, animated = false)
    }

    private fun select(index: Int, animated: Boolean) {
        val group = groups.getOrNull(index) ?: return
        selected = index
        groupButtons.forEachIndexed { row, button ->
            button.isSelected = row == selected
            button.tag = if (row == selected) "anime-group:$key" else "anime-season:$key:${groups[row].season}"
            if (android.os.Build.VERSION.SDK_INT >= 30) button.stateDescription = if (row == selected) "Selected" else null
        }
        heading.text = if (catalog.anime.category == "special") "Episodes in this entry" else group.title
        rightFocus.reset()
        rightRows.removeAllViews()
        rightScroll.scrollTo(0, 0)
        renderEpisodes(group, rightRows)
        if (animated) {
            onSeasonChanged(group.season)
            CameoMotion.revealPane(rightRows)
        }
    }

    fun handleRemoteKey(event: KeyEvent): Boolean {
        if (!panel.isAttachedToWindow) return false
        val inGroups = leftRows.hasFocus()
        if (!inGroups && !rightRows.hasFocus()) return false
        if (event.action == KeyEvent.ACTION_UP) {
            leftFocus.paceRemoteKey(event)
            rightFocus.paceRemoteKey(event)
            return false
        }
        val focus = if (inGroups) leftFocus else rightFocus
        if (focus.paceRemoteKey(event)) return true
        if (event.action != KeyEvent.ACTION_DOWN) return false
        return when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_RIGHT -> inGroups && enterEpisodes()
            KeyEvent.KEYCODE_DPAD_LEFT -> if (inGroups) false else leftFocus.moveTo(groupButtons.getOrNull(selected))
            KeyEvent.KEYCODE_DPAD_UP -> {
                val previous = focus.next(View.FOCUS_UP) ?: return false
                alignOuterViewport()
                focus.moveTo(previous)
            }
            KeyEvent.KEYCODE_DPAD_DOWN -> {
                val next = focus.next(View.FOCUS_DOWN) ?: return inGroups
                alignOuterViewport()
                focus.moveTo(next)
            }
            else -> false
        }
    }

    private fun enterEpisodes(): Boolean {
        val index = groupButtons.indexOfFirst { it.hasFocus() }
        if (index >= 0 && index != selected) select(index, animated = true)
        alignOuterViewport()
        return rightFocus.first()
    }

    private fun alignOuterViewport() {
        generateSequence(panel.parent) { it.parent }.filterIsInstance<CameoTvScrollView>().firstOrNull()
            ?.revealWithMotion(panel, ui.px(12), null)
    }

    private fun TextView.accessibilityHeading() {
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
        if (android.os.Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
    }

    private fun headingParams() = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = ui.px(10) }

    private fun column() = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        clipChildren = false
        clipToPadding = false
    }

    private fun list() = column().apply { setPaddingRelative(ui.px(3), ui.px(3), ui.px(3), ui.px(5)) }

    private fun scroll(items: LinearLayout) = CameoTvScrollView(context).apply {
        isVerticalScrollBarEnabled = false
        overScrollMode = View.OVER_SCROLL_NEVER
        descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        addView(items, FrameLayout.LayoutParams(-1, -2))
    }
}
