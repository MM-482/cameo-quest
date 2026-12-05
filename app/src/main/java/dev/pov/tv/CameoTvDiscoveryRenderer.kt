package dev.pov.tv

import android.content.Context
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import dev.pov.tv.data.MediaItemData
import dev.pov.tv.data.PlaybackIdentity
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

internal class CameoTvDiscoveryRenderer(
    private val context: Context,
    private val theme: ThemeSpec,
    private val body: LinearLayout,
    private val loadArt: (ImageView, String) -> Unit = { _, _ -> },
) {
    private val ui = ConceptUi(context, theme)
    private val palette = theme.palette
    private val controls = CameoTvControlStyle(ui, palette)

    fun library(
        page: CameoTvLibraryPage,
        openEntry: (CameoLibraryEntry) -> Unit,
        openTitle: (MediaItemData, ImageView?) -> Unit,
        restoreKey: String? = null,
    ) {
        val titles = page.visibleTitles
        if (titles.isEmpty()) note("Save a title, import a video, or connect a library to see it here.")
        var rendered = 0
        var previousAvailability: Boolean? = null
        var tail: View? = null
        fun append(count: Int) {
            val end = minOf(rendered + count, titles.size)
            while (rendered < end) {
                val index = rendered++
                val title = titles[index]
                if (previousAvailability != title.available) {
                    heading(if (title.available) "Available now" else "Saved for later")
                    previousAvailability = title.available
                }
                val readyEpisodes = title.episodes.count { it.available }
                val caption = when {
                    readyEpisodes > 0 -> episodeCount(readyEpisodes, "available")
                    title.sources.isNotEmpty() -> title.sources.map { it.label }.distinct().joinToString(" · ")
                    title.episodes.isNotEmpty() -> episodeCount(title.episodes.size, "saved")
                    else -> "Find sources"
                }
                val media = catalogMedia(title)
                val action: ((ImageView?) -> Unit)? = if (media != null || title.sources.isNotEmpty() || title.episodes.any { it.sources.isNotEmpty() }) {
                    { image -> librarySources(title, openEntry) { openTitle(it, image) } }
                } else null
                tail = artworkRow(libraryRowKey(index, title), title.title, caption, media?.let(::poster).orEmpty(),
                    action)
            }
            if (rendered >= titles.size) {
                if (page.unavailableConnections > 0) note("Some connections were unavailable. Imported and saved items are still shown.")
                if (page.limited) note("Some connections list only part of their library here. Open the connection to browse the rest.")
            }
        }
        val scroller = generateSequence(body.parent) { it.parent }.filterIsInstance<ScrollView>().firstOrNull()
        val restoredIndex = if (restoreKey == null) -1 else {
            titles.indexOfFirst { title -> title.identity?.let(::libraryIdentityKey) == restoreKey }
                .takeIf { it >= 0 } ?: restoreKey.substringAfter("unified-library:local:", "").toIntOrNull() ?: -1
        }
        append(if (scroller == null) titles.size else maxOf(30, restoredIndex + 1))
        if (scroller == null || rendered == titles.size) return
        val anchor = tail ?: return
        val viewport = IntArray(2)
        val rowPosition = IntArray(2)
        val observer = anchor.viewTreeObserver
        var scheduled = false
        lateinit var listener: android.view.ViewTreeObserver.OnScrollChangedListener
        lateinit var attachment: View.OnAttachStateChangeListener
        fun disconnect() {
            if (observer.isAlive) observer.removeOnScrollChangedListener(listener)
            else anchor.viewTreeObserver.removeOnScrollChangedListener(listener)
            anchor.removeOnAttachStateChangeListener(attachment)
        }
        listener = android.view.ViewTreeObserver.OnScrollChangedListener {
            if (scheduled || rendered == titles.size) return@OnScrollChangedListener
            scheduled = true
            body.postOnAnimation {
                scheduled = false
                val last = tail ?: return@postOnAnimation
                if (!last.isAttachedToWindow || !last.isLaidOut) return@postOnAnimation
                scroller.getLocationInWindow(viewport)
                last.getLocationInWindow(rowPosition)
                if (rowPosition[1] - viewport[1] <= scroller.height + ui.px(320)) {
                    append(30)
                    if (rendered == titles.size) disconnect()
                }
            }
        }
        attachment = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) = Unit
            override fun onViewDetachedFromWindow(view: View) = disconnect()
        }
        anchor.addOnAttachStateChangeListener(attachment)
        observer.addOnScrollChangedListener(listener)
    }

    private fun libraryRowKey(index: Int, title: CameoUnifiedTitle) =
        title.identity?.let(::libraryIdentityKey) ?: "unified-library:local:$index"

    private fun libraryIdentityKey(identity: PlaybackIdentity) =
        "unified-library:${identity.catalogNamespace}:${identity.type}:${identity.imdbId}:${identity.season}:${identity.episode}"

    private fun poster(item: MediaItemData): String = item.poster.ifBlank {
        item.imdbId.takeIf { it.matches(Regex("tt[0-9]{5,12}")) }
            ?.let { "https://images.metahub.space/poster/medium/$it/img" }.orEmpty()
    }

    fun librarySources(title: CameoUnifiedTitle, openEntry: (CameoLibraryEntry) -> Unit, openTitle: (MediaItemData) -> Unit) {
        val media = catalogMedia(title)
        val details = media?.let { item -> "Title details" to { openTitle(item) } }
        val episodes = title.episodes.filter { it.sources.isNotEmpty() }
        if (episodes.isEmpty()) {
            sourceChoices(title.title, title.sources, openEntry, details)
            return
        }
        val groups = episodes.map { episode ->
            val id = checkNotNull(episode.identity)
            val caption = if (id.season == 0) "Special ${id.episode}" else "Season ${id.season} · Episode ${id.episode}"
            val status = if (episode.available) "Available" else "Check sources"
            "$caption · $status" to { sourceChoices(caption, episode.sources, openEntry) }
        }
        val otherSources = title.sources.takeIf { it.isNotEmpty() }?.let { sources ->
            "Other saved sources" to { sourceChoices(title.title, sources, openEntry) }
        }
        options(title.title, groups + listOfNotNull(otherSources, details))
    }

    private fun sourceChoices(
        title: String,
        sources: List<CameoLibraryAvailability>,
        openEntry: (CameoLibraryEntry) -> Unit,
        details: Pair<String, () -> Unit>? = null,
    ) {
        if (sources.isEmpty()) {
            details?.second?.invoke()
            return
        }
        val choices = sources.map { source ->
            "${source.label} · ${source.entry.name}" to { openEntry(source.entry) }
        } + listOfNotNull(details)
        if (choices.size == 1 && sources.single().ready) choices.single().second()
        else options(title, choices)
    }

    private fun options(title: String, entries: List<Pair<String, () -> Unit>>) {
        CameoPanels.builder(context, theme).setTitle(title).setItems(entries.map { it.first }.toTypedArray()) { _, index ->
            entries[index].second()
        }.setNegativeButton("Back", null).show()
    }

    private fun catalogMedia(title: CameoUnifiedTitle): MediaItemData? =
        title.identity?.takeIf { it.catalogNamespace.isBlank() && it.imdbId.matches(Regex("tt[0-9]{5,12}")) }
            ?.let { identity ->
                title.item?.takeIf { it.imdbId == identity.imdbId && it.type == identity.type }
                    ?: MediaItemData(identity.imdbId, identity.type, identity.title)
            }

    private fun episodeCount(count: Int, status: String) = "$count ${if (count == 1) "episode" else "episodes"} $status"

    fun calendar(
        page: CameoWeeklyCalendarPage,
        onWeek: (LocalDate) -> Unit,
        openRelease: (CameoCalendarRelease) -> Unit,
        onUnfollow: ((PlaybackIdentity) -> Unit)? = null,
    ) {
        val todayWeek = CameoWeeklyCalendar.weekStart()
        val navigation = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        listOf(
            "Previous week" to { onWeek(page.start.minusWeeks(1)) },
            "This week" to { onWeek(todayWeek) },
            "Next week" to { onWeek(page.start.plusWeeks(1)) },
        ).forEachIndexed { index, (title, action) ->
            navigation.addView(control("calendar:week:$index", title, "", "", action),
                LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = ui.px(8) })
        }
        body.addView(navigation, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = ui.px(8) })
        val shortDate = DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.getDefault())
        heading("${page.start.format(shortDate)} – ${page.start.plusDays(6).format(shortDate)}")
        if (page.followed == 0) note("Open a TV or anime title and choose Follow releases to start your calendar.")
        else if (page.releases.isEmpty()) note(if (page.unavailable == 0) "No announced releases for followed titles this week." else "Some release schedules are unavailable.")
        val dayFormat = DateTimeFormatter.ofPattern("EEEE, MMMM d", Locale.getDefault())
        val today = LocalDate.now()
        page.releases.groupBy { it.date }.forEach { (date, releases) ->
            heading(date.format(dayFormat))
            releases.forEach { release ->
                val episode = release.playback?.let { "S${it.season} E${it.episode}" } ?: "Episode ${release.episodeNumber}"
                val status = when {
                    release.availableFiles.isNotEmpty() -> "Available in Library"
                    release.date > today -> "Scheduled"
                    release.date == today -> "Scheduled today"
                    else -> "Check sources"
                }
                val subtitle = listOf(episode, release.episodeTitle, status).filter(String::isNotBlank).joinToString(" · ")
                row("calendar:${date}:${release.series.catalogNamespace}:${release.series.imdbId}:$episode",
                    release.series.title, subtitle) { openRelease(release) }
            }
        }
        if (page.unavailable > 0 && page.releases.isNotEmpty()) note("Some release schedules could not be loaded.")
        if (page.limited) note("Some anime schedules cover recent catalog pages only.")
        if (onUnfollow != null && page.followedTitles.isNotEmpty()) {
            row("calendar:manage", "Manage followed titles", "${page.followedTitles.size} followed") {
                CameoPanels.builder(context, theme).setTitle("Unfollow releases")
                    .setItems(page.followedTitles.map { it.title }.toTypedArray()) { _, index ->
                        onUnfollow(page.followedTitles[index])
                    }.setNegativeButton("Cancel", null).show()
            }
        }
    }

    fun credits(items: List<CameoPersonCredit>, onPerson: (CameoPersonCredit) -> Unit) {
        if (items.isEmpty()) note("No cast or directors are listed for this title.")
        CameoPortraitCredits.action(context, items, theme)?.let {
            body.addView(it, LinearLayout.LayoutParams(-2, -2).apply { bottomMargin = ui.px(7) })
        }
        items.groupBy { it.role }.forEach { (role, people) ->
            heading(if (role == "director") "Directors" else "Cast")
            people.forEach { person ->
                val card = control("credit:$role:${person.id.ifBlank { person.name }}", person.name,
                    person.character.ifBlank { if (person.id.isBlank()) "Filmography unavailable" else "" },
                    person.portrait?.thumbnailUrl.orEmpty(), { onPerson(person) }.takeIf { person.id.isNotBlank() },
                    initials = CameoTvWhoIsWatching.initials(person.name))
                body.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = ui.px(7) })
            }
        }
    }

    fun filmography(
        titles: List<MediaItemData>,
        availableTitles: Set<Pair<String, String>>,
        onTitle: (MediaItemData, ImageView?) -> Unit,
    ) {
        if (titles.isEmpty()) note("No confirmed movies or shows are listed for this role.")
        titles.sortedByDescending { it.type to it.imdbId in availableTitles }.forEach { item ->
            val availability = when {
                item.type to item.imdbId !in availableTitles -> "Find sources"
                item.type == "series" -> "Episodes available in Library"
                else -> "Available in Library"
            }
            val caption = listOf(item.year, if (item.type == "movie") "Movie" else "TV show",
                availability).filter(String::isNotBlank)
            artworkRow("filmography:${item.type}:${item.imdbId}", item.title, caption.joinToString(" · "), poster(item)) { art ->
                onTitle(item, art)
            }
        }
    }

    private fun heading(label: String) {
        body.addView(ui.text(label, 21, palette.text, true).apply {
            if (Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.px(14); bottomMargin = ui.px(8) })
    }

    private fun note(label: String) {
        body.addView(ui.text(label, 14, palette.muted), LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = ui.px(6)
            bottomMargin = ui.px(10)
        })
    }

    private fun row(key: String, title: String, detail: String = "", artwork: String = "", action: (() -> Unit)? = null): View =
        control(key, title, detail, artwork, action).also {
            body.addView(it, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = ui.px(7) })
        }

    private fun artworkRow(key: String, title: String, detail: String, artwork: String, action: ((ImageView?) -> Unit)?): View {
        lateinit var target: View
        target = row(key, title, detail, artwork, action?.let { open ->
            { open(target.findViewWithTag("cameo:discovery-art")) }
        })
        return target
    }

    private fun control(key: String, title: String, detail: String, artwork: String, action: (() -> Unit)?,
        initials: String? = null): LinearLayout =
        LinearLayout(context).apply {
            tag = key
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = ui.px(56)
            setPaddingRelative(ui.px(16), ui.px(7), ui.px(14), ui.px(7))
            descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            isFocusable = action != null
            isFocusableInTouchMode = action != null
            background = controls.buttonSurface(13)
            val accessibility = listOf(title, detail).filter(String::isNotBlank).joinToString(", ")
            if (action != null) contentDescription = accessibility
            if (artwork.isNotBlank() || initials != null) {
                val art = artwork.takeIf(String::isNotBlank)?.let {
                    ImageView(context).apply {
                        tag = "cameo:discovery-art"
                        setTag(R.id.cameo_artwork_origin, key)
                        scaleType = ImageView.ScaleType.CENTER_CROP
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    }
                }
                val tile = if (initials == null) requireNotNull(art) else FrameLayout(context).apply {
                    addView(ui.text(initials, 14, palette.text, true).apply {
                        gravity = Gravity.CENTER
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    }, FrameLayout.LayoutParams(-1, -1))
                    if (art != null) addView(art, FrameLayout.LayoutParams(-1, -1))
                }
                tile.apply {
                    background = ui.rounded(controls.panel, 6)
                    clipToOutline = true
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }
                addView(tile, LinearLayout.LayoutParams(ui.px(36), ui.px(48)).apply { marginEnd = ui.px(13) })
                if (art != null) loadArt(art, artwork)
            }
            val copy = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            fun label(text: String, size: Int, ink: Int, bold: Boolean) {
                copy.addView(ui.text(text, size, ink, bold).apply {
                    maxLines = 2
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    if (action != null) {
                        isDuplicateParentStateEnabled = true
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                        setTextColor(controls.labelColors(ink))
                    }
                })
            }
            copy.isDuplicateParentStateEnabled = true
            label(title, 16, palette.text, true)
            if (detail.isNotBlank()) label(detail, 13, palette.muted, false)
            addView(copy, LinearLayout.LayoutParams(0, -2, 1f))
            if (action != null) {
                setOnFocusChangeListener { view, focused -> controls.moveFocus(view, focused) }
                setOnClickListener { action() }
            }
        }
}
