package dev.pov.tv

import android.animation.ArgbEvaluator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.icu.text.BreakIterator
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.ScrollView
import java.util.Locale
import java.util.concurrent.Future

internal enum class TvSearchFilter(val key: String, val label: String) {
    ALL("all", "All"), MOVIES("movie", "Movies"), SHOWS("series", "TV Shows"), ANIME("anime", "Anime"),
}

internal data class TvSearchRequest(
    val query: String,
    val filter: TvSearchFilter,
    val animeType: String = "all",
    val offset: Int = 0,
    val suggestion: Boolean = false,
)

internal class TvSearchState(
    var filter: TvSearchFilter = TvSearchFilter.ALL,
    var query: String = "",
    var animeType: String = "all",
    val animeOnly: Boolean = false,
) {
    var submitted = query.trim()
    var animeOffset = 0
    val feeds = mutableMapOf<TvSearchRequest, TvSearchFeed>()
    val pages = object : LinkedHashMap<TvSearchRequest, TvSearchPage>(12, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<TvSearchRequest, TvSearchPage>?) = size > 12
    }
}

internal data class TvSearchTitle(
    val key: String,
    val title: String,
    val detail: String,
    val artwork: String,
    val bindOptions: ((View, ImageView) -> Unit)? = null,
    val openInContext: (() -> Unit)? = null,
    val open: (ImageView) -> Unit,
)

internal data class TvSearchPage(
    val titles: List<TvSearchTitle>,
    val previousOffset: Int? = null,
    val nextOffset: Int? = null,
)

internal class TvSearchFeed {
    val titles = LinkedHashMap<String, TvSearchTitle>()
    val offsets = HashMap<String, Int>()
    private val completed = mutableSetOf<Int>()
    var nextOffset: Int? = null
    var loading = false
    private var noGrowth = 0
    fun append(request: TvSearchRequest, page: TvSearchPage): List<TvSearchTitle> {
        if (!completed.add(request.offset)) return emptyList()
        val added = page.titles.filter { title ->
            if (titles.containsKey(title.key)) false else { titles[title.key] = title; offsets[title.key] = request.offset; true }
        }
        noGrowth = if (added.isEmpty()) noGrowth + 1 else 0
        nextOffset = page.nextOffset?.takeIf { it > request.offset && noGrowth < 2 }
        return added
    }
}

internal class CameoTvSearch(
    private val context: Context,
    private val theme: ThemeSpec,
    private val state: TvSearchState,
    private val fetch: (TvSearchRequest, (Result<TvSearchPage>) -> Unit) -> Future<*>,
    private val loadImage: (ImageView, String) -> Unit,
    private val releaseImage: (ImageView) -> Unit = { art ->
        art.setTag(R.id.cameo_artwork_request, null); art.setImageDrawable(null)
    },
    private val onGridMounted: (CameoTvCatalogGrid?) -> Unit = {},
    private val onContextSelection: ((TvSearchTitle) -> Unit)? = null,
    /** Starts the TV's voice input for this search; null when the TV has none. */
    private val dictate: (() -> Unit)? = null,
    /** Looks up actors and directors by name; null leaves people out of the results. */
    private val findPeople: ((String, (List<CameoPersonCredit>) -> Unit) -> Unit)? = null,
    private val openPerson: ((CameoPersonCredit) -> Unit)? = null,
    /** Searches made before; null leaves Recent Searches out. */
    private val recentSearches: CameoTvRecentSearches? = null,
    /** Popular titles offered as Top Searches while nothing is typed; must not wait on the network. */
    private val topSearches: (() -> List<TvSearchTitle>)? = null,
) {
    private val palette = theme.palette
    private val ui = ConceptUi(context, theme)
    private val controls = CameoTvControlStyle(ui, palette)
    private val panel = column()
    private val filters = row()
    private val animeTypes = row()
    private val suggestions = column()
    private val results = column()
    private val input = EditText(context)
    private val keyboard = CameoTvSearchKeyboard(context, theme, ::insert, ::delete, ::submit, { hideKeyboard() },
        onDictate = dictate?.let { start -> { start() } })

    /** Text the TV's voice input heard: it replaces the query and searches at once. */
    fun dictated(words: String) {
        val heard = words.trim().take(200)
        if (heard.isEmpty() || !panel.isAttachedToWindow) return
        input.setText(heard)
        input.setSelection(input.length())
        submit()
    }
    private var keyboardOpen = false
    private var phoneInput: TvPhoneKeyboard? = null
    private var phoneDialog: android.app.Dialog? = null
    // Where the kit's Search bar has its hint ("Hold the microphone to dictate search"): the same 38 point Medium
    // type at 30%, at the right end of the bar. Cameo's line offers the phone's keyboard and can take focus.
    private val phoneButton = ui.text("Type on phone", 19, CameoTvKit.TEXT_TERTIARY).apply {
        tag = "tv:search:phone"
        gravity = Gravity.CENTER_VERTICAL or Gravity.END
        maxLines = 1
        isFocusable = true
        isFocusableInTouchMode = true
        typeface = ui.font(500)
        setTextSize(TypedValue.COMPLEX_UNIT_PX, CameoTvTextStyle.size(19f * ui.scale))
        setTextColor(android.content.res.ColorStateList(arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf()),
            intArrayOf(CameoTvKit.TEXT, CameoTvKit.TEXT_TERTIARY)))
        defaultFocusHighlightEnabled = false
        setOnClickListener { showPhoneKeyboard() }
    }
    private val titleHeading = ui.text("Search", 37, palette.text, true)
    private val clear = button("×", "tv:search:clear") {
        input.text.clear()
        submit()
        showKeyboard()
    }.apply {
        contentDescription = "Clear search"
        visibility = if (state.query.isEmpty()) View.GONE else View.VISIBLE
        setTextSize(TypedValue.COMPLEX_UNIT_PX, ui.px(23).toFloat())
    }
    private val work = mutableListOf<Future<*>>()
    private var revision = 0
    private var suggestionRevision = 0
    private var suggestionTask: Runnable? = null
    private val suggestionWork = mutableListOf<Future<*>>()
    private var updateResultViewport: (() -> Unit)? = null
    private var viewportPosted = false
    private var observedTree: android.view.ViewTreeObserver? = null
    private val scrollChanged = android.view.ViewTreeObserver.OnScrollChangedListener { scheduleResultViewport() }

    fun mount(body: LinearLayout, openKeyboard: Boolean) {
        body.addView(panel, params(-1, -2))
        // In the kit the field is the page's title: a magnifier and the words in 57 point Bold, with no box.
        panel.addView(titleHeading.apply {
            tag = "tv:search:heading"
            if (android.os.Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
            visibility = View.GONE
        }, params(-1, -2))

        val field = row().apply {
            // The kit's hint ends 2 points inside the page margin (1838 of 1920).
            setPadding(0, 0, ui.px(1), 0)
        }
        field.addView(NavigationIconView(context, "search", if (CameoSpatial.active) 0x99FFFFFF.toInt() else CameoTvKit.TEXT_SECONDARY).apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, if (CameoSpatial.active) (20f * context.resources.displayMetrics.widthPixels / 1280f).toInt().let { LinearLayout.LayoutParams(it, it) } else params(26, 26))
        input.apply {
            tag = "tv:search:input"
            setTextColor(CameoTvKit.TEXT)
            setHintTextColor(CameoTvKit.TEXT_SECONDARY)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, CameoTvTextStyle.size(28.5f * ui.scale))
            typeface = ui.font(700)
            setSingleLine()
            inputType = InputType.TYPE_CLASS_TEXT
            showSoftInputOnFocus = false
            imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            filters = arrayOf(InputFilter.LengthFilter(200))
            background = null
            setPadding(ui.px(12), 0, ui.px(12), 0)
            setText(state.query)
            setSelection(length())
            setOnClickListener { showKeyboard() }
            setOnKeyListener { _, keyCode, event ->
                if (keyCode != KeyEvent.KEYCODE_DPAD_CENTER) return@setOnKeyListener false
                if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) showKeyboard()
                true
            }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(value: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(value: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(value: Editable?) {
                    state.query = value?.toString().orEmpty()
                    clear.visibility = if (state.query.isEmpty()) View.GONE else View.VISIBLE
                    updateSuggestions()
                }
            })
            setOnFocusChangeListener { _, focused ->
                field.foreground = if (focused) controls.focusOutline(8) else null
            }
            setOnEditorActionListener { _, action, _ ->
                if (action != EditorInfo.IME_ACTION_SEARCH && action != EditorInfo.IME_NULL)
                    return@setOnEditorActionListener false
                submit()
                true
            }
        }
        field.addView(input, LinearLayout.LayoutParams(0, -1, 1f))
        field.addView(clear, params(40, 33, end = 6))
        field.addView(phoneButton, LinearLayout.LayoutParams(-2, ui.px(33)).apply { marginStart = ui.px(8) })
        if (CameoSpatial.active) visionField(field) else panel.addView(field, params(-1, 44, bottom = 14))
        // The kit's scope bar: a segmented control (white at 20%, 12 point corners) centred on the page.
        for (bar in listOf(filters, animeTypes)) if (CameoSpatial.active) CameoTvSegmentedBar.visionPicker(bar) else bar.background = ui.rounded(0x33FFFFFF, 6)
        panel.addView(filters, LinearLayout.LayoutParams(-2, -2).apply { gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = ui.px(12) })
        panel.addView(animeTypes, LinearLayout.LayoutParams(-2, -2).apply { gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = ui.px(10) })
        // As on tvOS the keyboard is one line across the panel, with suggestions under it.
        val workspace = column()
        keyboard.view.visibility = View.GONE
        workspace.addView(keyboard.view, params(-1, -2, bottom = 12))
        // The kit's hairline between the keyboard and what it found: white at 30%.
        if (!CameoSpatial.active) workspace.addView(View(context).apply {
            tag = "tv:search:separator"
            setBackgroundColor(CameoTvKit.TEXT_TERTIARY)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(-1, ui.px(1).coerceAtLeast(1)).apply { bottomMargin = ui.px(14) })
        workspace.addView(suggestions, params(-1, -2))
        panel.addView(workspace, params(-1, -2))
        panel.addView(results, params(-1, -2))
        filters.visibility = if (state.animeOnly) View.GONE else View.VISIBLE
        val choiceHeight = if (CameoSpatial.active) (36f * context.resources.displayMetrics.widthPixels / 1280f).toInt() else ui.px(33)
        TvSearchFilter.entries.forEach { type ->
            filters.addView(segment(type.label, "tv:search:filter:${type.key}") { select(type) }, LinearLayout.LayoutParams(-2, choiceHeight))
        }
        for ((key, label) in animeFormats) {
            animeTypes.addView(segment(label, "tv:search:anime-type:$key") {
                if (state.animeType != key) {
                    state.animeType = key
                    state.animeOffset = 0
                    refresh()
                }
            }, LinearLayout.LayoutParams(-2, choiceHeight))
        }
        panel.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) {
                observedTree = panel.viewTreeObserver.also { it.addOnScrollChangedListener(scrollChanged) }
                updateSuggestions()
                scheduleResultViewport()
            }
            override fun onViewDetachedFromWindow(view: View) {
                observedTree?.takeIf { it.isAlive }?.removeOnScrollChangedListener(scrollChanged)
                observedTree = null
                updateResultViewport = null
                cancel()
                cancelSuggestions()
                closePhoneKeyboard()
            }
        })
        refresh()
        if (openKeyboard) panel.post { showKeyboard() }
    }

    fun closePhoneKeyboard() {
        val session = phoneInput
        phoneInput = null
        val dialog = phoneDialog
        phoneDialog = null
        session?.close()
        dialog?.dismiss()
        phoneButton.text = "Type on phone"
    }

    private fun showPhoneKeyboard() {
        if (!panel.isAttachedToWindow) return
        val active = phoneInput
        if (active != null) {
            if (active.isPaired) CameoPanels.builder(context, theme).setTitle("Phone connected")
                .setMessage("Your phone can type into this search.")
                .setPositiveButton("Disconnect") { _, _ -> closePhoneKeyboard() }
                .setNegativeButton("Back", null).show()
            return
        }
        lateinit var session: TvPhoneKeyboard
        val address = TvPhoneKeyboard.localAddress()
        val opened = address?.let {
            runCatching {
                TvPhoneKeyboard(it, paired = {
                    panel.post {
                        if (phoneInput === session && panel.isAttachedToWindow) {
                            phoneButton.text = "Phone connected"
                            phoneDialog?.dismiss()
                            phoneDialog = null
                        }
                    }
                }, input = { query, submitted ->
                    panel.post {
                        if (phoneInput === session && panel.isAttachedToWindow) {
                            input.setText(query)
                            input.setSelection(input.length())
                            if (submitted) submit()
                        }
                    }
                }, expired = {
                    panel.post { if (phoneInput === session) closePhoneKeyboard() }
                })
            }.getOrNull()
        }
        if (opened == null) {
            CameoPanels.builder(context, theme).setTitle("Phone typing unavailable")
                .setMessage("Connect your TV and phone to the same local Wi-Fi or home network, then try again.")
                .setPositiveButton("OK", null).show()
            return
        }
        session = opened
        phoneInput = session
        val dialog = CameoPanels.builder(context, theme).setTitle("Type on phone")
            .setMessage("Open ${session.url} in your phone browser on the same home network.\n\nCode  ${session.code}\n\nThis connection expires after 5 minutes.")
            .setNegativeButton("Cancel", null).create()
        phoneDialog = dialog
        dialog.setOnDismissListener {
            if (phoneInput === session && !session.isPaired) closePhoneKeyboard()
        }
        dialog.show()
        session.start()
    }

    fun showKeyboard() {
        if (!panel.isAttachedToWindow) return
        if (CameoSpatial.active) { visionTyping(); return }
        if (!keyboardOpen) {
            keyboardOpen = true
            keyboard.view.visibility = View.VISIBLE
            updateSuggestions()
            CameoMotion.revealPane(keyboard.view)
        }
        if (!keyboard.focusFirst()) keyboard.view.post {
            if (keyboardOpen && keyboard.view.isAttachedToWindow) keyboard.focusFirst()
        }
    }

    fun hideKeyboard(): Boolean = closeKeyboard(restoreFocus = true, refresh = true)

    private fun closeKeyboard(restoreFocus: Boolean, refresh: Boolean): Boolean {
        if (!keyboardOpen) return false
        keyboardOpen = false
        if (restoreFocus) input.requestFocus()
        keyboard.view.animate().cancel()
        keyboard.view.visibility = View.GONE
        if (refresh) updateSuggestions()
        return true
    }

    fun handleHardwareKey(event: KeyEvent): Boolean {
        if (!keyboardOpen || !keyboard.view.hasFocus() || event.isCtrlPressed || event.isAltPressed) return false
        if (event.keyCode == KeyEvent.KEYCODE_DEL) {
            if (event.action == KeyEvent.ACTION_DOWN) delete()
            return true
        }
        val character = event.unicodeChar
        if (character <= 0 || !Character.isValidCodePoint(character) || Character.isISOControl(character)) return false
        if (event.action == KeyEvent.ACTION_DOWN) insert(String(Character.toChars(character)))
        return true
    }

    private fun insert(value: String) {
        val query = input.text
        val start = minOf(input.selectionStart, input.selectionEnd).takeIf { it >= 0 } ?: query.length
        val end = maxOf(input.selectionStart, input.selectionEnd).takeIf { it >= 0 } ?: start
        val originalLength = query.length
        query.replace(start, end, value)
        input.setSelection((end + query.length - originalLength).coerceIn(start, query.length))
    }

    private fun delete() {
        val query = input.text
        val start = minOf(input.selectionStart, input.selectionEnd).takeIf { it >= 0 } ?: query.length
        val end = maxOf(input.selectionStart, input.selectionEnd).takeIf { it >= 0 } ?: start
        if (end == 0) return
        val from = if (start != end) start else BreakIterator.getCharacterInstance(Locale.ROOT).run {
            setText(query.toString())
            preceding(start).coerceAtLeast(0)
        }
        query.delete(from, end)
        input.setSelection(from)
    }

    private fun select(filter: TvSearchFilter) {
        if (state.filter == filter) return
        state.filter = filter
        state.animeOffset = 0
        refresh()
    }

    private fun submit() {
        closeKeyboard(restoreFocus = keyboard.view.hasFocus(), refresh = false)
        state.query = input.text.toString()
        val query = state.query.trim()
        if (query.isNotEmpty()) recentSearches?.add(query)
        if (query != state.submitted) {
            val suggested = state.pages.filterKeys { it.query == query && it.offset == 0 }
            state.submitted = query
            state.pages.clear()
            state.pages.putAll(suggested)
            state.feeds.clear()
            state.animeOffset = 0
        }
        refresh()
    }

    private fun refresh() {
        cancel()
        updateResultViewport = null
        onGridMounted(null)
        for ((index, type) in TvSearchFilter.entries.withIndex()) {
            filters.getChildAt(index).isSelected = type == state.filter
        }
        val anime = state.filter == TvSearchFilter.ANIME
        titleHeading.text = if (anime) "Search anime" else "Search"
        input.hint = when (state.filter) {
            TvSearchFilter.ANIME -> "Enter an anime title"
            TvSearchFilter.MOVIES -> "Enter a movie title"
            TvSearchFilter.SHOWS -> "Enter a TV show title"
            TvSearchFilter.ALL -> "Movies, TV shows, and anime"
        }
        animeTypes.visibility = if (anime) View.VISIBLE else View.GONE
        for (index in animeFormats.indices) {
            animeTypes.getChildAt(index).isSelected = animeFormats[index].first == state.animeType
        }
        updateSuggestions()
        results.removeAllViews()
        if (state.submitted.isBlank()) return
        val all = state.filter == TvSearchFilter.ALL
        // tvOS search also finds people: a Cast & Crew row above the titles when the words name someone.
        val lookup = findPeople
        val open = openPerson
        if (all && lookup != null && open != null && state.submitted.trim().length >= 3) {
            val people = column().apply { tag = "tv:search:people"; visibility = View.GONE }
            results.addView(people, params(-1, -2, bottom = 14))
            val asked = revision
            lookup(state.submitted) { found ->
                if (asked != revision || !panel.isAttachedToWindow || found.isEmpty()) return@lookup
                CameoTvTitleExtras(context, theme, loadImage).cast(people, found, open)
            }
        }
        val sections = if (all) TvSearchFilter.entries.drop(1) else listOf(state.filter)
        val epoch = revision
        for (section in sections) {
            // Each kind of result takes the page's whole width: the kit's tiles are four to a row, so three kinds
            // side by side would lay their tiles over one another.
            val host = column().apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
            results.addView(host, params(-1, -2, bottom = 18))
            val request = TvSearchRequest(state.submitted, section,
                if (section == TvSearchFilter.ANIME && !all) state.animeType else "all", if (all) 0 else state.animeOffset)
            val existing = state.feeds[request.copy(offset = 0)]?.takeIf { !all && it.titles.isNotEmpty() }
            if (existing != null) { drawContinuousPage(host, request, existing); continue }
            // A complete suggestion reply can seed results; a truncated reply must fetch its full page.
            val cached = state.pages[request] ?: state.pages[request.copy(suggestion = true)]
                ?.takeIf { it.previousOffset == null && it.nextOffset == null }
            if (cached != null) drawPage(host, request, cached)
            else {
                heading(host, section)
                status(host, "Searching…")
                work += fetch(request) { result ->
                    if (epoch != revision || !panel.isAttachedToWindow) return@fetch
                    result.fold({ page ->
                        state.pages[request] = page
                        drawPage(host, request, page)
                    }, {
                        host.removeAllViews()
                        heading(host, section)
                        status(host, "Couldn’t search ${section.label.lowercase()}.")
                        host.addView(button("Try again", "tv:search:retry:${section.key}") {
                            input.requestFocus()
                            refresh()
                        }, params(126, 38))
                    })
                }
            }
        }
    }

    private fun updateSuggestions() {
        cancelSuggestions()
        val query = state.query.trim()
        val popularAnime = state.filter == TvSearchFilter.ANIME && query.isEmpty()
        val drafting = keyboardOpen || popularAnime || query != state.submitted
        results.visibility = if (drafting) View.GONE else View.VISIBLE
        suggestions.removeAllViews()
        suggestions.visibility = View.GONE
        if (query.isEmpty() && state.submitted.isBlank() && !popularAnime) { showIdle(); return }
        if (!drafting || !popularAnime && query.length < 2) return

        val sections = if (state.filter == TvSearchFilter.ALL) TvSearchFilter.entries.drop(1) else listOf(state.filter)
        val requests = sections.map { section ->
            val type = if (state.filter == TvSearchFilter.ANIME) state.animeType else "all"
            TvSearchRequest(query, section, type, suggestion = true)
        }
        val pending = requests.filterNot(state.pages::containsKey)
        var remaining = pending.size
        var receivedPage = pending.size < requests.size
        fun render() {
            showSuggestions(query, requests.mapNotNull { state.pages[it] }, finished = remaining == 0, receivedPage = receivedPage)
        }
        render()
        if (pending.isEmpty()) return
        val epoch = suggestionRevision
        val task = Runnable {
            if (epoch != suggestionRevision || !panel.isAttachedToWindow) return@Runnable
            for (request in pending) {
                suggestionWork += fetch(request) { result ->
                    if (epoch != suggestionRevision || !panel.isAttachedToWindow) return@fetch
                    remaining--
                    result.onSuccess { page ->
                        state.pages[request] = page
                        receivedPage = true
                    }
                    render()
                }
            }
        }
        suggestionTask = task
        panel.postDelayed(task, if (query.isBlank()) 0L else SUGGESTION_DELAY_MS)
    }

    /** tvOS's empty Search: the last searches to run again, and what is popular now. */
    private fun showIdle() {
        if (suggestions.hasFocus()) return
        suggestions.removeAllViews()
        val recent = recentSearches?.list().orEmpty().take(6)
        val top = runCatching { topSearches?.invoke().orEmpty() }.getOrDefault(emptyList()).take(6)
        if (recent.isEmpty() && top.isEmpty()) return
        suggestions.visibility = View.VISIBLE
        if (recent.isNotEmpty()) {
            suggestions.addView(ui.text("Recent Searches", 19, CameoTvKit.TEXT_SECONDARY, true).apply {
                tag = "tv:search:recent-heading"
                if (android.os.Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
            }, params(-1, -2, bottom = 10))
            val chips = row().apply { clipChildren = false; clipToPadding = false }
            recent.forEachIndexed { index, words ->
                chips.addView(button(words, "tv:search:recent:$index") {
                    input.setText(words)
                    input.setSelection(input.length())
                    submit()
                }.apply {
                    contentDescription = "Search again for $words"
                    setPadding(ui.px(16), 0, ui.px(16), 0)
                }, LinearLayout.LayoutParams(-2, ui.px(38)).apply { if (index > 0) marginStart = ui.px(10) })
            }
            suggestions.addView(android.widget.HorizontalScrollView(context).apply {
                isHorizontalScrollBarEnabled = false
                clipChildren = false
                clipToPadding = false
                addView(chips)
            }, params(-1, -2, bottom = 18))
        }
        if (top.isNotEmpty()) {
            suggestions.addView(ui.text("Top Searches", 19, CameoTvKit.TEXT_SECONDARY, true).apply {
                tag = "tv:search:top-heading"
                if (android.os.Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
            }, params(-1, -2, bottom = 10))
            top.chunked(3).forEach { line ->
                val entries = row().apply { weightSum = 3f }
                line.forEachIndexed { index, title ->
                    entries.addView(suggestionCard(title), LinearLayout.LayoutParams(0, ui.px(66), 1f).apply {
                        if (index < 2) marginEnd = ui.px(12)
                    })
                }
                suggestions.addView(entries, params(-1, -2, bottom = 12))
            }
        }
    }

    private fun showSuggestions(query: String, pages: List<TvSearchPage>, finished: Boolean, receivedPage: Boolean) {
        // A slower catalog can finish while the viewer is already choosing a suggestion.
        if (suggestions.hasFocus()) return
        suggestions.removeAllViews()
        suggestions.visibility = View.GONE
        val term = query.lowercase(Locale.ROOT)
        val ranked = pages.map { page ->
            val distinct = page.titles.distinctBy { it.key }
            if (term.isBlank()) distinct else distinct.sortedBy {
                val title = it.title.lowercase(Locale.ROOT)
                when {
                    title == term -> 0
                    title.startsWith(term) -> 1
                    else -> 2
                }
            }
        }
        val titles = (0 until 3).flatMap { index -> ranked.mapNotNull { it.getOrNull(index) } }.distinctBy { it.key }.take(3)
        if (titles.isEmpty()) {
            if (finished && term.isNotBlank()) {
                suggestions.visibility = View.VISIBLE
                status(suggestions, when {
                    !receivedPage -> "Suggestions unavailable. Try Search."
                    state.filter == TvSearchFilter.ANIME -> "No matching anime"
                    state.filter == TvSearchFilter.MOVIES -> "No matching movies"
                    state.filter == TvSearchFilter.SHOWS -> "No matching TV shows"
                    else -> "No matching titles"
                })
            }
            return
        }
        suggestions.visibility = View.VISIBLE
        suggestions.addView(ui.text(if (term.isBlank()) "Popular anime" else "Suggested titles", 19, CameoTvKit.TEXT_SECONDARY, true).apply {
            if (android.os.Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
        }, params(-1, -2, bottom = 10))
        val entries = row().apply { weightSum = 3f }
        suggestions.addView(entries, params(-1, -2, bottom = 14))
        titles.forEachIndexed { index, title ->
            val position = LinearLayout.LayoutParams(0, ui.px(66), 1f).apply {
                if (index < titles.lastIndex) marginEnd = ui.px(12)
            }
            entries.addView(suggestionCard(title), position)
        }
    }

    private fun suggestionCard(title: TvSearchTitle): View {
        val suggestion = row().apply {
            tag = "tv:search:suggestion:${title.key}"
            contentDescription = listOf(title.title, title.detail).filter(String::isNotBlank).joinToString(", ")
            isFocusable = true
            isFocusableInTouchMode = true
            descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            background = controls.buttonSurface(radius = 13)
            setPaddingRelative(ui.px(8), ui.px(6), ui.px(10), ui.px(6))
            setOnFocusChangeListener { view, focused -> controls.moveFocus(view, focused) }
        }
        val art = ImageView(context).apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = ui.rounded(palette.background, 8)
            clipToOutline = true
            setTag(R.id.cameo_artwork_origin, "tv:search:suggestion:${title.key}")
        }
        loadImage(art, title.artwork)
        suggestion.addView(art, params(60, 46, end = 10))
        val copy = column().apply {
            isDuplicateParentStateEnabled = true
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
        copy.addView(ui.text(title.title, 15, palette.text, true).apply {
            setTextColor(controls.labelColors())
            isDuplicateParentStateEnabled = true
        }, params(-1, -2, bottom = 4))
        copy.addView(ui.text(title.detail, 12, palette.muted).apply {
            setTextColor(controls.labelColors(palette.muted))
            isDuplicateParentStateEnabled = true
            maxLines = 1
        }, params(-1, -2))
        suggestion.addView(copy, LinearLayout.LayoutParams(0, -2, 1f))
        suggestion.setOnClickListener { openTitle(title, art) }
        if (onContextSelection == null) title.bindOptions?.invoke(suggestion, art)
        return suggestion
    }

    private fun cancelSuggestions() {
        suggestionRevision++
        suggestionTask?.let(panel::removeCallbacks)
        suggestionTask = null
        suggestionWork.forEach { it.cancel(true) }
        suggestionWork.clear()
    }

    private fun drawPage(host: LinearLayout, request: TvSearchRequest, page: TvSearchPage) {
        if (state.filter != TvSearchFilter.ALL) {
            val feed = state.feeds.getOrPut(request.copy(offset = 0)) { TvSearchFeed() }
            feed.append(request, page)
            drawContinuousPage(host, request, feed)
            return
        }
        host.removeAllViews()
        heading(host, request.filter)
        if (page.titles.isEmpty()) {
            status(host, "No matches")
        } else {
            val combined = state.filter == TvSearchFilter.ALL
            // The kit's results: four 410 by 231 point tiles to a row, 40 apart, rows 317 points apart.
            val columns = 4
            val titles = if (combined) page.titles.take(ALL_PREVIEW_SIZE) else page.titles
            titles.chunked(columns).forEach { group ->
                val cards = row()
                host.addView(cards, params(-1, -2, bottom = 14))
                group.forEachIndexed { index, title ->
                    cards.addView(card(title, TILE_HEIGHT), LinearLayout.LayoutParams(ui.px(TILE_WIDTH), (TILE_HEIGHT * ui.scale).toInt() + ui.px(29)).apply {
                        if (index < columns - 1) marginEnd = ui.px(20)
                    })
                }
            }
        }
        if (state.filter == TvSearchFilter.ALL) {
            if (page.titles.size > ALL_PREVIEW_SIZE || page.nextOffset != null) {
                host.addView(button("More ${request.filter.label.lowercase()}", "tv:search:more:${request.filter.key}") {
                    if (request.filter == TvSearchFilter.ANIME) {
                        state.animeType = "all"
                        state.animeOffset = 0
                    }
                    select(request.filter)
                    filters.findViewWithTag<View>("tv:search:filter:${request.filter.key}")?.requestFocus()
                }, params(140, 38))
            }
        } else if (page.previousOffset != null || page.nextOffset != null) {
            val paging = row()
            fun move(label: String, offset: Int?, key: String) {
                if (offset == null) return
                paging.addView(button(label, "tv:search:page:$key") {
                    state.animeOffset = offset
                    refresh()
                    animeTypes.findViewWithTag<View>("tv:search:anime-type:${state.animeType}")?.requestFocus()
                }, params(134, 38, end = 9))
            }
            move("Previous", page.previousOffset, "previous")
            move("Next", page.nextOffset, "next")
            host.addView(paging, params(-1, -2))
        }
    }

    private fun scheduleResultViewport() {
        if (viewportPosted || updateResultViewport == null) return
        viewportPosted = true
        panel.postOnAnimation {
            viewportPosted = false
            if (panel.isAttachedToWindow) updateResultViewport?.invoke()
        }
    }

    private fun drawContinuousPage(host: LinearLayout, initial: TvSearchRequest, feed: TvSearchFeed) {
        host.removeAllViews()
        val epoch = revision
        val grid = CameoTvCatalogGrid(context)
        val pool = CameoTvCatalogPosterPool(context, theme, loadImage, releaseImage)
        val message = ui.text("", 14, palette.muted).apply {
            visibility = View.GONE
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        host.addView(grid, params(-1, -2, bottom = 12))
        onGridMounted(grid)
        host.addView(message, params(-1, -2, bottom = 10))
        var retry: View? = null
        fun add(titles: List<TvSearchTitle>) {
            titles.forEach { title ->
                grid.addEntry(title.key, if (title.detail.isBlank()) 31 else 43, createTile = {
                    pool.slot(title.key, title.title, title.detail, title.artwork, "tv:search:${title.key}", { art ->
                        openTitle(title, art)
                    }).also { slot ->
                        if (onContextSelection == null) title.bindOptions?.invoke(slot, slot.attachedArtwork())
                        val paintFocus = slot.onFocusChangeListener
                        slot.setOnFocusChangeListener { view, focused ->
                            paintFocus?.onFocusChange(view, focused)
                            if (focused) state.animeOffset = feed.offsets[title.key] ?: initial.offset
                            scheduleResultViewport()
                        }
                    }
                }, artwork = { tile, active -> (tile as CameoTvCatalogPosterPool.Slot).setInArtworkWindow(active) })
            }
        }
        fun status(value: String) { message.text = value; message.visibility = if (value.isEmpty()) View.GONE else View.VISIBLE }
        lateinit var requestNext: () -> Unit
        requestNext = nextPage@{
            val offset = feed.nextOffset ?: return@nextPage
            if (feed.loading || epoch != revision || !panel.isAttachedToWindow) return@nextPage
            feed.loading = true
            status("Loading more ${initial.filter.label.lowercase()}…")
            val request = initial.copy(offset = offset)
            work += fetch(request) { result ->
                if (epoch != revision || !panel.isAttachedToWindow) return@fetch
                feed.loading = false
                result.fold({ page ->
                    val scroll = generateSequence(grid.parent) { it.parent }.filterIsInstance<CameoTvScrollView>().firstOrNull()
                    scroll?.preserveViewportOnNextLayout()
                    add(feed.append(request, page))
                    retry?.let(host::removeView); retry = null
                    status(if (feed.titles.isEmpty()) "No matches" else "")
                    androidx.core.view.OneShotPreDrawListener.add(grid) { scheduleResultViewport() }
                }, {
                    status("More results couldn’t load.")
                    if (retry == null) retry = button("Try again", "tv:search:retry:${initial.filter.key}", action = requestNext).also {
                        host.addView(it, params(126, 38, bottom = 10))
                    }
                })
            }
        }
        add(feed.titles.values.toList())
        status(if (feed.titles.isEmpty()) "No matches" else "")
        val bounds = Rect()
        updateResultViewport = {
            val scroll = generateSequence(grid.parent) { it.parent }.filterIsInstance<ScrollView>().firstOrNull()
            if (scroll != null && grid.isLaidOut && !grid.isLayoutRequested && results.visibility == View.VISIBLE) {
                bounds.set(0, 0, grid.width, grid.height)
                scroll.offsetDescendantRectToMyCoords(grid, bounds)
                val top = scroll.scrollY - bounds.top
                grid.updateArtworkWindow(top, scroll.height)
                val focused = grid.findFocus()
                val lead = maxOf(top + scroll.height, focused?.bottom ?: 0)
                if (retry == null && (focused != null || scroll.scrollY > 0) && grid.height - lead <= scroll.height) requestNext()
            }
        }
        androidx.core.view.OneShotPreDrawListener.add(grid) { scheduleResultViewport() }
    }

    /**
     * The kit's search result: a 16:9 picture with 12 point corners and its title centred under it in 31 point Medium
     * at half strength. Under focus the picture grows from 410 to 456 points on a soft shadow, and the title turns
     * white and steps down 26 points.
     */
    private fun card(title: TvSearchTitle, imageHeight: Float): FrameLayout {
        val card = FrameLayout(context).apply {
            tag = title.key
            contentDescription = listOf(title.title, title.detail).filter(String::isNotBlank).joinToString(", ")
            descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            isFocusable = true
            isFocusableInTouchMode = true
            clipChildren = false
            clipToPadding = false
        }
        val content = column().apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS }
        card.addView(content, FrameLayout.LayoutParams(-1, -1))
        val picture = FrameLayout(context).apply {
            background = ui.rounded(controls.panel, 6)
            clipToOutline = true
        }
        val placeholder = when {
            title.key.startsWith("anime:") -> "anime"
            title.key.startsWith("media:movie:") -> "movie"
            else -> "series"
        }
        picture.addView(NavigationIconView(context, placeholder, ui.alpha(palette.muted, 190)),
            FrameLayout.LayoutParams(ui.px(25), ui.px(25), Gravity.CENTER))
        val art = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setTag(R.id.cameo_artwork_origin, "tv:search:${title.key}")
        }
        loadImage(art, title.artwork)
        picture.addView(art, FrameLayout.LayoutParams(-1, -1))
        content.addView(picture, LinearLayout.LayoutParams(-1, (imageHeight * ui.scale).toInt()))
        val name = ui.text(title.title, 15, CameoTvKit.TEXT_SECONDARY).apply {
            tag = "tv:search:tile-title"
            typeface = ui.font(500)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, CameoTvTextStyle.size(15.5f * ui.scale))
            gravity = Gravity.CENTER_HORIZONTAL
            maxLines = 1
        }
        content.addView(name, LinearLayout.LayoutParams(-1, ui.px(19)).apply { topMargin = (1.5f * ui.scale).toInt() })
        card.setOnFocusChangeListener { view, focused ->
            val zoom = if (focused) 456f / 410f else 1f
            val drop = if (focused) 13f * ui.scale else 0f
            name.setTextColor(if (focused) CameoTvKit.TEXT else CameoTvKit.TEXT_SECONDARY)
            picture.animate().cancel(); name.animate().cancel()
            if (view.isLaidOut && CameoTvGlassPreferences.motionEnabled(context)) {
                picture.animate().scaleX(zoom).scaleY(zoom).translationZ(if (focused) ui.px(8).toFloat() else 0f).setDuration(160L).start()
                name.animate().translationY(drop).setDuration(160L).start()
            } else {
                picture.scaleX = zoom; picture.scaleY = zoom; picture.translationZ = if (focused) ui.px(8).toFloat() else 0f
                name.translationY = drop
            }
        }
        card.setOnClickListener { openTitle(title, art) }
        if (onContextSelection == null) title.bindOptions?.invoke(card, art)
        return card
    }

    private fun openTitle(title: TvSearchTitle, art: ImageView) {
        if (onContextSelection != null && title.openInContext != null) onContextSelection.invoke(title)
        else title.open(art)
    }

    private fun heading(host: LinearLayout, type: TvSearchFilter) {
        if (state.filter != TvSearchFilter.ALL) return
        host.addView(ui.text(type.label, 22, palette.text, true).apply {
            if (android.os.Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
        }, params(-1, -2, bottom = 10))
    }

    private fun status(host: LinearLayout, message: String) {
        host.addView(ui.text(message, 15, palette.muted), params(-1, -2, bottom = 10))
    }

    /** The kit's platter button: white at 20% with 12 point corners and 29 point Medium type; white at 90% with black type under focus. */
    private fun button(label: String, key: String, primary: Boolean = false, action: () -> Unit): TextView =
        ui.text(label, 14, CameoTvKit.TEXT).apply {
            tag = key
            gravity = Gravity.CENTER
            maxLines = 1
            isFocusable = true
            isFocusableInTouchMode = true
            typeface = ui.font(500)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, CameoTvTextStyle.size(14.5f * ui.scale))
            val focus = intArrayOf(android.R.attr.state_focused)
            setTextColor(android.content.res.ColorStateList(arrayOf(focus, intArrayOf()), intArrayOf(CameoTvKit.INK, CameoTvKit.TEXT)))
            background = android.graphics.drawable.StateListDrawable().apply {
                addState(focus, ui.rounded(CameoTvKit.PLATE, 6))
                addState(intArrayOf(), ui.rounded(0x33FFFFFF, 6))
            }
            isSelected = primary
            setOnFocusChangeListener { view, focused -> controls.moveFocus(view, focused) }
            setOnClickListener { action() }
        }

    /**
     * An item of the kit's segmented control: its label with 40 points on either side. The chosen item is white,
     * the others at half strength; under focus the item stands on a white plate with black Bold type.
     */
    private fun segment(label: String, key: String, action: () -> Unit): TextView =
        ui.text(label, 14, CameoTvKit.TEXT_SECONDARY).apply {
            tag = key
            gravity = Gravity.CENTER
            maxLines = 1
            isFocusable = true
            isFocusableInTouchMode = true
            typeface = ui.font(500)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, CameoTvTextStyle.size(14.5f * ui.scale))
            setPadding(ui.px(20), 0, ui.px(20), 0)
            val focus = intArrayOf(android.R.attr.state_focused)
            val chosen = intArrayOf(android.R.attr.state_selected)
            setTextColor(android.content.res.ColorStateList(arrayOf(focus, chosen, intArrayOf()),
                intArrayOf(CameoTvKit.INK, CameoTvKit.TEXT, CameoTvKit.TEXT_SECONDARY)))
            background = android.graphics.drawable.StateListDrawable().apply {
                addState(focus, ui.rounded(0xFFFFFFFF.toInt(), 6))
                addState(intArrayOf(), android.graphics.drawable.ColorDrawable(0))
            }
            setOnFocusChangeListener { view, focused ->
                (view as TextView).typeface = ui.font(if (focused) 700 else 500)
                view.translationZ = if (focused) ui.px(6).toFloat() else 0f
            }
            setOnClickListener { action() }
            if (CameoSpatial.active) CameoTvSegmentedBar.visionChoice(this, ui)
        }

    /**
     * Search on the Quest, as visionOS has it: a capsule of glass 44 points tall at the top of the page with a
     * magnifier and Regular 17 type (the hint at 60%), which brings up the headset's own keyboard. tvOS's keyboard on
     * the page and "Type on phone" have no place there.
     */
    private fun visionField(field: LinearLayout) {
        val point = context.resources.displayMetrics.widthPixels / 1280f
        fun pt(value: Float) = (value * point).toInt()
        field.background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = 22f * point; setColor(0x24000000) }
        field.setPadding(pt(14f), 0, pt(10f), 0)
        phoneButton.visibility = View.GONE
        input.apply {
            typeface = ui.font(400)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, CameoTvTextStyle.size(17f * point))
            setHintTextColor(0x99FFFFFF.toInt())
            setPadding(pt(8f), 0, pt(8f), 0)
            showSoftInputOnFocus = true
            isFocusableInTouchMode = true
            setOnClickListener { visionTyping() }
            setOnFocusChangeListener { _, _ -> field.foreground = null }
        }
        panel.addView(field, LinearLayout.LayoutParams(-1, pt(44f)).apply { bottomMargin = pt(16f) })
    }

    /** The headset's keyboard for the search field. */
    private fun visionTyping() {
        input.requestFocus()
        val keyboard = context.getSystemService(android.view.inputmethod.InputMethodManager::class.java)
        input.post { keyboard?.showSoftInput(input, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT) }
    }

    private fun cancel() {
        revision++
        work.forEach { it.cancel(true) }
        work.clear()
        state.feeds.values.forEach { it.loading = false }
    }

    private fun column() = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; clipChildren = false; clipToPadding = false }
    private fun row() = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL; clipChildren = false; clipToPadding = false }
    private fun params(width: Int, height: Int, end: Int = 0, bottom: Int = 0) =
        LinearLayout.LayoutParams(if (width < 0) width else ui.px(width), if (height < 0) height else ui.px(height)).apply {
            marginEnd = ui.px(end)
            bottomMargin = ui.px(bottom)
        }

    private companion object {
        const val ALL_PREVIEW_SIZE = 4
        /** The kit's result tile in 960-wide units: 410 by 231 points. */
        const val TILE_WIDTH = 205
        const val TILE_HEIGHT = 115.5f
        const val SUGGESTION_DELAY_MS = 320L
        val animeFormats = listOf("all" to "All formats", "series" to "Series & seasons", "movie" to "Anime movies", "special" to "Specials & OVAs")
    }
}

internal class CameoTvControlStyle(private val ui: ConceptUi, private val palette: ThemePalette) {
    private val colors = ArgbEvaluator()
    private val light = Color.luminance(palette.background) > .5f
    val panel = colors.evaluate(.62f, palette.background, palette.panel) as Int
    val border = ui.alpha(palette.text, 34)
    val activeAccent = if (light) 0xFF3D6352.toInt() else 0xFFE5E5EA.toInt()
    private val ivory = 0xFFF5F5F7.toInt()
    /** Type on a focused plate: the kit's black. */
    private val ink = CameoTvKit.INK

    fun labelColors(resting: Int = palette.text) = ColorStateList(
        arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf(android.R.attr.state_focused), intArrayOf()),
        intArrayOf(ui.alpha(resting, 132), ink, resting),
    )

    fun focusOutline(radius: Int): GradientDrawable {
        return ui.rounded(Color.TRANSPARENT, radius).apply {
            setStroke(ui.px(2).coerceAtLeast(1), if (light) ink else ivory)
        }
    }

    fun buttonSurface(radius: Int, prominent: Boolean = false) = StateListDrawable().apply {
        val focus = android.R.attr.state_focused
        val pressed = android.R.attr.state_pressed
        val selected = android.R.attr.state_selected
        val tint = colors.evaluate(if (prominent) .19f else .12f, panel, palette.text) as Int
        val edge = if (light) ui.alpha(ink, 100) else 0xFFFFFFFF.toInt()
        val activeFill = colors.evaluate(.14f, panel, activeAccent) as Int
        // On the dark canvas a control is the kit's platter: white at 20% with 12 point corners, white at 90% under focus.
        // In the Quest's visionOS window it is visionOS's capsule on its softer platter, brightening under the pointer.
        val corner = if (CameoSpatial.active) 999 else if (light) radius else 6
        addState(intArrayOf(-android.R.attr.state_enabled), ui.rounded(ui.alpha(panel, 120), corner))
        addState(intArrayOf(focus, pressed), if (light) ui.rounded(0xFFE1D5C8.toInt(), corner, edge) else ui.rounded(0xFFD9D9DE.toInt(), corner))
        addState(intArrayOf(focus), if (light) ui.gradient(intArrayOf(0xFFFFFBF4.toInt(), ivory, 0xFFECE0D2.toInt()),
            GradientDrawable.Orientation.TOP_BOTTOM, corner, edge) else ui.rounded(CameoTvKit.PLATE, corner))
        addState(intArrayOf(pressed), ui.rounded(tint, corner, activeAccent))
        addState(intArrayOf(selected), if (light) ui.rounded(activeFill, corner, ui.alpha(activeAccent, 160))
            else ui.rounded(0x4DFFFFFF, corner))
        addState(intArrayOf(), if (light) ui.rounded(panel, corner, border)
            else ui.rounded(if (CameoSpatial.active) CameoTvKit.VISION_PLATTER else 0x33FFFFFF, corner))
    }

    /**
     * tvOS's one focus look: the focused control grows by a few pixels and rises on a soft shadow, and the one
     * it left settles back. Wide rows grow by a smaller fraction than keys, so all of them rise alike.
     */
    fun moveFocus(view: View, focused: Boolean) {
        val lift = if (focused) ui.px(6).toFloat() else 0f
        val zoom = if (focused) focusScale(view) else 1f
        // A control standing at its row's start grows away from it: the page cuts whatever passes its side.
        if (focused && view.left <= ui.px(2)) { view.pivotX = 0f; view.pivotY = view.height / 2f }
        else if (focused) { view.pivotX = view.width / 2f; view.pivotY = view.height / 2f }
        view.animate().cancel()
        if (view.isLaidOut && view.isAttachedToWindow && CameoTvGlassPreferences.motionEnabled(view.context)) {
            view.animate().scaleX(zoom).scaleY(zoom).translationZ(lift).setDuration(if (focused) 170L else 140L)
                .setInterpolator(focusEasing).start()
        } else {
            view.scaleX = zoom
            view.scaleY = zoom
            view.translationZ = lift
        }
    }

    private val focusEasing = android.view.animation.PathInterpolator(.2f, .8f, .25f, 1f)

    /** The kit's focused button: 21 points wider (405 from 384), within 2% to 8% of a control's size. */
    private fun focusScale(view: View): Float {
        val width = view.width.takeIf { it > 0 } ?: return 1.04f
        return (1f + CameoTvKitList.ptf(ui, FOCUS_GROWTH) / width).coerceIn(1.02f, 1.08f)
    }

    companion object {
        /** How much wider a focused button is in the kit, in its points. */
        const val FOCUS_GROWTH = 21f
    }
}
