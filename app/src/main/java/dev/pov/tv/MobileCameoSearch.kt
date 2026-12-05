package dev.pov.tv

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.accessibility.AccessibilityEvent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import dev.pov.tv.data.ApiException
import java.util.concurrent.Future
import kotlin.math.roundToInt

internal enum class MobileSearchFilter(val label: String, val catalogType: String?) {
    ALL("All", null), MOVIES("Movies", "movie"), SHOWS("TV Shows", "series"), ANIME("Anime", null),
    ANIME_SERIES("Series", "series"), SPECIALS("Specials", "special"),
}

internal enum class MobileSearchScope(
    val heading: String,
    val hint: String,
    val emptyQuery: String,
    val queryTag: String,
    val filters: List<MobileSearchFilter>,
    val minimumQueryLength: Int,
) {
    CATALOG("Search", "Movie, show, or anime", "", "mobile:search-query",
        listOf(MobileSearchFilter.ALL, MobileSearchFilter.MOVIES, MobileSearchFilter.SHOWS, MobileSearchFilter.ANIME), 2),
    ANIME("Search anime", "Anime title", "Find anime series, films, and specials.", "mobile:anime-search-query",
        listOf(MobileSearchFilter.ALL, MobileSearchFilter.ANIME_SERIES, MobileSearchFilter.MOVIES, MobileSearchFilter.SPECIALS), 1);

    fun sections(filter: MobileSearchFilter): List<MobileSearchFilter> =
        if (this == CATALOG && filter == MobileSearchFilter.ALL) filters.drop(1) else listOf(filter)
}

/** Holds the search when returning from a title or rebuilding after a fold. */
internal class MobileSearchState(var filter: MobileSearchFilter, var query: String = "", var offset: Int = 0) {
    var animeType = "all"
    val pages = object : LinkedHashMap<MobileSearchRequest, MobileSearchPage>(12, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<MobileSearchRequest, MobileSearchPage>?) = size > 12
    }
}

internal data class MobileSearchRequest(val query: String, val type: String, val offset: Int, val anime: Boolean)

internal data class MobileSearchTitle(
    val title: String,
    val format: String,
    val year: String,
    val artwork: String,
    val tag: String? = null,
    val openArtwork: ((ImageView) -> Unit)? = null,
    val open: () -> Unit,
)

internal data class MobileSearchPage(
    val titles: List<MobileSearchTitle>,
    val previousOffset: Int? = null,
    val nextOffset: Int? = null,
)

internal class MobileCameoSearch(
    private val context: Context,
    private val theme: MobileCameoTheme,
    private val state: MobileSearchState,
    private val search: (MobileSearchRequest, (Result<MobileSearchPage>) -> Unit) -> Future<*>,
    private val loadImage: (ImageView, String) -> Unit,
    private val scope: MobileSearchScope,
    private val onInitialResultsReady: () -> Unit = {},
) {
    private val palette = theme.palette
    private val chrome = CameoGlassChrome(context, theme.design)
    /** The glass designs follow Apple's iOS 27 kit: its large title, search field, segmented control and rows. */
    private val kit = if (theme.design.isGlass) CameoPhoneKit.screen(context) else null
    private val handler = Handler(Looper.getMainLooper())
    private val work = mutableListOf<Future<*>>()
    private val panel = column()
    private val results = column().apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
    private val input = EditText(context)
    private val clear = label("×", 22, palette.text)
    private val filters = CameoLensLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        if (theme.design.isGlass) {
            // The kit's large segmented control: a capsule track 50 points tall. Its selection is one plate of
            // glass, 2 points inside the track, that glides to the option that is chosen.
            background = chrome.frostedSurface(CameoPhoneKit.SEGMENTED_LARGE / 2)
            setPaddingRelative(0, 0, 0, 0)
        }
    }
    private val animeFormats = CameoLensLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
    private var revision = 0
    private var submitted = false
    private var initialResultsReady = false
    private var statusMessage: String? = null
    private val dispatch = Runnable { submit() }

    fun mount(body: LinearLayout, openKeyboard: Boolean) {
        val width = context.resources.configuration.screenWidthDp
        body.addView(panel, LinearLayout.LayoutParams(if (width > 712) dp(680) else MATCH_PARENT, WRAP_CONTENT).apply {
            gravity = Gravity.CENTER_HORIZONTAL
        })
        val heading = kit?.let { CameoPhoneKit.text(context, scope.heading, it.titleStyle, palette.text, emphasized = true) }
            ?: label(scope.heading, 29, palette.text, bold = true)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) heading.isAccessibilityHeading = true
        panel.addView(heading, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(10) })
        val bar = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = if (theme.design.isGlass) chrome.frostedSurface(26) else capsule(palette.panel, 26)
            // The kit's search field: the magnifier 11 points in, the text from 41.
            if (kit != null) setPadding(dp(14), 0, 0, 0) else setPadding(dp(14), 0, dp(4), 0)
        }
        val glyph = NavigationIconView(context, "search", if (kit != null) CameoPhoneKit.VIBRANT else palette.muted).apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        bar.addView(glyph, LinearLayout.LayoutParams(dp(20), dp(20)))
        input.apply {
            tag = scope.queryTag
            hint = scope.hint
            setTextColor(palette.text)
            setHintTextColor(palette.muted)
            textSize = 16f
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            setSingleLine()
            filters = arrayOf(InputFilter.LengthFilter(200))
            background = null
            setPadding(dp(if (kit != null) 7 else 10), 0, 0, 0)
            if (kit != null) {
                // 17 point Medium, as the kit's field.
                textSize = 17f
                typeface = CameoPhoneKit.font(context, 500)
                setHintTextColor(CameoPhoneKit.VIBRANT_SECONDARY)
            }
            setText(state.query)
            setSelection(length())
            setOnEditorActionListener { _, action, _ ->
                if (action != EditorInfo.IME_ACTION_SEARCH) return@setOnEditorActionListener false
                hideKeyboard()
                handler.removeCallbacks(dispatch)
                submit()
                true
            }
        }
        bar.addView(input, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
        clear.apply {
            gravity = Gravity.CENTER
            isFocusable = true
            contentDescription = "Clear search"
            background = ripple(22)
            visibility = if (state.query.isEmpty()) View.INVISIBLE else View.VISIBLE
            setOnClickListener { input.text.clear(); showKeyboard() }
        }
        // The kit's trailing symbol stands 19 points from the field's end.
        bar.addView(clear, LinearLayout.LayoutParams(dp(if (kit != null) 38 else 48), MATCH_PARENT))
        panel.addView(bar, LinearLayout.LayoutParams(MATCH_PARENT, dp(kit?.control ?: 52)))
        scope.filters.forEach { filter -> addFilter(filters, filter.label) { select(filter) } }
        panel.addView(filters, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8) })
        if (scope == MobileSearchScope.CATALOG) {
            for ((type, name) in animeTypes) {
                addFilter(animeFormats, name) {
                    if (state.animeType != type) {
                        state.animeType = type
                        state.offset = 0
                        paintFilters()
                        schedule(0)
                    }
                }.tag = "mobile:search:anime-format:$type"
            }
            panel.addView(animeFormats, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        panel.addView(results, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(12) })
        paintFilters()
        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(text: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(text: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(text: Editable?) {
                val next = text?.toString().orEmpty()
                if (state.query == next) return
                if (state.query.trim() != next.trim()) state.pages.clear()
                state.query = next
                state.offset = 0
                clear.visibility = if (next.isEmpty()) View.INVISIBLE else View.VISIBLE
                schedule(300)
            }
        })
        panel.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) = Unit
            override fun onViewDetachedFromWindow(view: View) = cancel()
        })
        schedule(0)
        if (openKeyboard) input.post { if (input.isAttachedToWindow) showKeyboard() }
    }

    private fun addFilter(host: LinearLayout, name: String, select: () -> Unit): TextView =
        label(name, 13, palette.text, bold = true).apply {
            gravity = Gravity.CENTER
            isFocusable = true
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setOnFocusChangeListener { view, focused ->
                view.foreground = if (focused) android.graphics.drawable.InsetDrawable(
                    capsule(Color.TRANSPARENT, 19).apply { setStroke(dp(2), palette.text) }, dp(2),
                ) else null
            }
            setOnClickListener { select() }
            if (kit != null) CameoPhoneKit.apply(this, CameoPhoneKit.SEGMENT_LABEL)
            host.addView(this, LinearLayout.LayoutParams(0, dp(if (kit != null) CameoPhoneKit.SEGMENTED_LARGE else 48), 1f))
        }

    private fun select(filter: MobileSearchFilter) {
        if (state.filter == filter) return
        state.filter = filter
        state.offset = 0
        paintFilters()
        schedule(0)
    }

    private fun paintFilters() {
        val lens = kit != null
        scope.filters.forEachIndexed { index, filter ->
            paintChip(filters.getChildAt(index) as TextView, filter == state.filter, background = !theme.design.isGlass, ownPlate = !lens)
        }
        if (lens) {
            if (!filters.glassSelection) {
                filters.ink = { index, near ->
                    (filters.getChildAt(index) as? TextView)?.let { chip ->
                        val face = CameoPhoneKit.font(context, if (near >= .5f) 600 else 500)
                        if (chip.typeface !== face) chip.typeface = face
                    }
                }
                filters.glassPlate(CameoPhoneKit.SEGMENT_SELECTED, insetAcross = 2f, insetAlong = 2f, grow = 0f)
                filters.carries = true
                filters.select(scope.filters.indexOf(state.filter), animate = false)
            } else filters.select(scope.filters.indexOf(state.filter), animate = true)
        }
        animeFormats.visibility = if (scope == MobileSearchScope.CATALOG && state.filter == MobileSearchFilter.ANIME) View.VISIBLE else View.GONE
        for (index in 0 until animeFormats.childCount) {
            paintChip(animeFormats.getChildAt(index) as TextView, animeTypes[index].first == state.animeType, background = false, ownPlate = !lens)
        }
        if (lens && animeFormats.childCount > 0) {
            // The anime formats are a choice like the one above them: the same plate of glass.
            val format = animeTypes.indexOfFirst { it.first == state.animeType }
            if (!animeFormats.glassSelection) {
                animeFormats.ink = { index, near ->
                    (animeFormats.getChildAt(index) as? TextView)?.let { chip ->
                        val face = CameoPhoneKit.font(context, if (near >= .5f) 600 else 500)
                        if (chip.typeface !== face) chip.typeface = face
                    }
                }
                animeFormats.glassPlate(CameoPhoneKit.SEGMENT_SELECTED, insetAcross = 2f, insetAlong = 2f, grow = 0f)
                animeFormats.carries = true
                animeFormats.select(format, animate = false)
            } else animeFormats.select(format, animate = true)
        }
    }

    private fun paintChip(chip: TextView, selected: Boolean, background: Boolean, ownPlate: Boolean = true) {
        if (kit != null) {
            // The kit's option: the chosen one on a capsule of white at 27%, Semibold; the others Medium. Where the
            // row draws its own glass plate, the option draws none.
            chip.isSelected = selected
            chip.setTextColor(CameoPhoneKit.VIBRANT)
            if (ownPlate) chip.typeface = CameoPhoneKit.font(context, if (selected) 600 else 500)
            val plate = if (selected && ownPlate) CameoPhoneKit.capsule(CameoPhoneKit.SEGMENT_SELECTED) else null
            chip.background = android.graphics.drawable.InsetDrawable(
                CameoPhoneKit.pressable(plate, CameoPhoneKit.capsule(Color.WHITE)), dp(2), dp(2), dp(2), dp(2))
            return
        }
        chip.isSelected = selected
        chip.setTextColor(if (selected) palette.buttonText else palette.text)
        val fill = when {
            selected -> palette.primaryButton
            background -> palette.panel
            else -> Color.TRANSPARENT
        }
        chip.background = android.graphics.drawable.InsetDrawable(ripple(19, fill), dp(3), dp(5), dp(3), dp(5))
    }

    private fun minimumLength() = if (state.filter == MobileSearchFilter.ANIME) 1 else scope.minimumQueryLength

    private fun schedule(delay: Long) {
        cancel()
        val term = state.query.trim()
        if (term.length >= minimumLength() && delay == 0L && panel.isAttachedToWindow) {
            submit()
            return
        }
        status(when {
            term.isEmpty() -> scope.emptyQuery
            term.length < minimumLength() -> "Enter at least two characters."
            else -> "Searching…"
        })
        if (term.length >= minimumLength()) handler.postDelayed(dispatch, delay)
        else reportInitialResultsReady()
    }

    private fun submit() {
        val query = state.query.trim()
        if (query.length < minimumLength() || submitted || !panel.isAttachedToWindow) return
        submitted = true
        val token = revision
        val sections = scope.sections(state.filter)
        val found = mutableMapOf<MobileSearchFilter, Result<MobileSearchPage>>()
        statusMessage = null
        results.removeAllViews()
        val hosts = sections.associateWith { column().also(results::addView) }
        val footer = column()
        results.addView(footer)
        addMessage("Searching…", footer)
        sections.forEach { section ->
            val anime = scope == MobileSearchScope.ANIME || section == MobileSearchFilter.ANIME
            val type = if (section == MobileSearchFilter.ANIME && sections.size == 1) state.animeType else section.catalogType ?: "all"
            val request = MobileSearchRequest(query, type, if (anime && sections.size == 1) state.offset else 0, anime)
            fun accept(reply: Result<MobileSearchPage>) {
                if (token != revision || !panel.isAttachedToWindow || section in found) return
                found[section] = reply
                reply.getOrNull()?.let { page ->
                    state.pages[request] = page
                    presentSection(hosts.getValue(section), section, page, grouped = sections.size > 1)
                    if (page.titles.isNotEmpty()) reportInitialResultsReady()
                }
                if (found.size == sections.size) {
                    work.clear()
                    presentSummary(footer, sections, found)
                }
            }
            val cached = state.pages[request]
            if (cached != null) accept(Result.success(cached))
            else work += search(request, ::accept)
        }
    }

    private fun presentSection(host: LinearLayout, section: MobileSearchFilter, page: MobileSearchPage, grouped: Boolean) {
        val limit = if (grouped) 2 else 24
        if (grouped && page.titles.isNotEmpty()) {
            val heading = (if (kit != null) CameoPhoneKit.text(context, section.label, CameoPhoneKit.TITLE3, palette.text, emphasized = true)
                else label(section.label, 17, palette.text, bold = true)).apply {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) isAccessibilityHeading = true
            }
            host.addView(heading, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                topMargin = dp(4)
                bottomMargin = dp(6)
            })
        }
        page.titles.take(limit).forEach { host.addView(titleRow(it)) }
        if (grouped) {
            if (page.titles.size > limit || page.nextOffset != null) {
                addAction("See more ${section.label.lowercase()}", host) {
                    if (section == MobileSearchFilter.ANIME) state.animeType = "all"
                    select(section)
                }
            }
        } else {
            page.previousOffset?.let { offset -> addAction("Previous results", host) { goToPage(offset) } }
            page.nextOffset?.let { offset -> addAction("More results", host) { goToPage(offset) } }
        }
    }

    private fun presentSummary(footer: LinearLayout, sections: List<MobileSearchFilter>,
        found: Map<MobileSearchFilter, Result<MobileSearchPage>>) {
        footer.removeAllViews()
        val hasResults = found.values.any { it.getOrNull()?.titles?.isNotEmpty() == true }
        val failed = sections.filter { found[it]?.isFailure == true }
        if (!hasResults && failed.isEmpty()) {
            addMessage("No titles found. Try another title or filter.", footer)
        }
        if (failed.isNotEmpty()) {
            val error = found[failed.first()]?.exceptionOrNull()
            val animeOnly = scope == MobileSearchScope.ANIME || state.filter == MobileSearchFilter.ANIME
            addMessage(when {
                animeOnly && error is ApiException && error.code == 429 -> {
                    val wait = error.retryAfterSeconds.coerceAtLeast(1)
                    "Kitsu is busy. Try again in $wait ${if (wait == 1) "second" else "seconds"}."
                }
                animeOnly -> "Anime search is unavailable right now."
                failed.size == sections.size -> "Search is unavailable right now."
                else -> "${failed.first().label} results are unavailable right now."
            }, footer)
            addAction("Try again", footer) { schedule(0) }
        }
        results.sendAccessibilityEvent(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
        reportInitialResultsReady()
    }

    private fun reportInitialResultsReady() {
        if (initialResultsReady) return
        initialResultsReady = true
        onInitialResultsReady()
    }

    private fun goToPage(offset: Int) {
        if (state.offset == offset) return
        state.offset = offset
        schedule(0)
        panel.requestRectangleOnScreen(Rect(0, 0, panel.width, dp(52)), true)
    }

    private fun titleRow(item: MobileSearchTitle) = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        if (kit != null) setPadding(dp(16), dp(6), dp(16), dp(6)) else setPadding(dp(8), dp(6), dp(14), dp(6))
        minimumHeight = dp(78)
        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(5) }
        background = ripple(if (kit != null) CameoPhoneKit.GROUP_RADIUS else 16, palette.panel)
        isFocusable = true
        tag = item.tag
        contentDescription = listOf(item.title, item.format, item.year).filter(String::isNotBlank).joinToString(", ")
        val poster = ImageView(context).apply {
            setTag(R.id.cameo_artwork_origin, item.tag)
            scaleType = ImageView.ScaleType.CENTER_CROP
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val thumbnail = FrameLayout(context).apply {
            background = capsule(palette.background, 8)
            clipToOutline = true
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
        val artworkType = when {
            item.tag?.startsWith("anime:") == true -> "anime"
            item.format == "Movie" -> "movie"
            else -> "series"
        }
        thumbnail.addView(NavigationIconView(context, artworkType, palette.muted),
            FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER))
        thumbnail.addView(poster, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        loadImage(poster, item.artwork)
        addView(thumbnail, LinearLayout.LayoutParams(dp(44), dp(64)))
        val copy = column().apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            val facts = listOf(item.format, item.year).filter(String::isNotBlank).joinToString(" · ")
            // The kit's tall row: the title in Body, the second line in Subheadline.
            addView((if (kit != null) CameoPhoneKit.text(context, item.title, CameoPhoneKit.BODY, palette.text)
                else label(item.title, 15, palette.text, bold = true)).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END })
            addView(if (kit != null) CameoPhoneKit.text(context, facts, CameoPhoneKit.SUBHEADLINE, palette.muted) else label(facts, 12, palette.muted),
                LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(if (kit != null) 0 else 4) })
        }
        addView(copy, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = dp(12) })
        addView(if (kit != null) ImageView(context).apply {
            setImageDrawable(CameoPhoneKit.Chevron(CameoPhoneKit.LABEL_TERTIARY, back = false, density = resources.displayMetrics.density))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        } else label("›", 22, palette.muted).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO })
        setOnClickListener {
            hideKeyboard()
            val openArtwork = item.openArtwork
            if (openArtwork != null) openArtwork(poster) else item.open()
        }
    }

    private fun status(value: String) {
        if (statusMessage == value) return
        statusMessage = value
        results.removeAllViews()
        if (value.isNotBlank()) addMessage(value, results)
    }

    private fun addMessage(value: String, host: LinearLayout) {
        host.addView(if (kit != null) CameoPhoneKit.text(context, value, CameoPhoneKit.SUBHEADLINE, palette.muted)
            else label(value, 14, palette.muted), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            topMargin = dp(8); bottomMargin = dp(6)
        })
    }

    private fun addAction(value: String, host: LinearLayout, action: () -> Unit) {
        host.addView((if (kit != null) CameoPhoneKit.text(context, value, CameoPhoneKit.BODY, palette.accent)
            else label(value, 14, palette.accent, bold = true)).apply {
            gravity = Gravity.CENTER_VERTICAL
            minHeight = dp(48)
            setPadding(dp(10), 0, dp(10), 0)
            background = ripple(16)
            isFocusable = true
            setOnClickListener { action() }
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    private fun cancel() {
        revision++
        submitted = false
        handler.removeCallbacks(dispatch)
        work.forEach { it.cancel(true) }
        work.clear()
    }

    private fun showKeyboard() {
        input.requestFocus()
        context.getSystemService(InputMethodManager::class.java)?.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT)
    }

    private fun hideKeyboard() {
        context.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(input.windowToken, 0)
        input.clearFocus()
    }

    private fun dp(value: Int) = (value * context.resources.displayMetrics.density).roundToInt()
    private fun column() = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private fun label(value: String, size: Int, color: Int, bold: Boolean = false) = TextView(context).apply {
        text = value; textSize = size.toFloat(); setTextColor(color)
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        // On the glass design every text stands on the kit's type scale.
        if (theme.design.isGlass) CameoPhoneKit.apply(this, CameoPhoneKit.nearest(size.toFloat()), emphasized = bold)
    }

    private fun capsule(color: Int, radius: Int) = GradientDrawable().apply { cornerRadius = dp(radius).toFloat(); setColor(color) }
    private fun ripple(radius: Int, color: Int = Color.TRANSPARENT) = RippleDrawable(
        ColorStateList.valueOf(if (Color.luminance(palette.background) > .45f) 0x19000000 else 0x26FFFFFF),
        capsule(color, radius), capsule(Color.WHITE, radius),
    )

    private companion object {
        val animeTypes = listOf("all" to "All anime", "series" to "Series", "movie" to "Films", "special" to "Specials")
    }
}
