package dev.pov.tv

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import dev.pov.tv.data.MediaItemData
import kotlin.math.roundToInt

internal enum class CameoGlassDetailSection(val key: String) {
    EPISODES("episodes"), RELATED("related"), OPTIONS("options"),
}

internal class CameoGlassDetailState {
    var section: CameoGlassDetailSection? = null
    var synopsisExpanded = false
    /** Which group of related titles comes first, such as "specials" when the page was opened from Specials. */
    var lead: String? = null
}

/** Artwork-led phone detail layout. Its host supplies the existing catalog and playback actions. */
internal class CameoGlassDetailRenderer(
    private val context: Context,
    private val theme: MobileCameoTheme,
) {
    private val design = theme.design
    private val premiere = CameoPremiereLayout.forScreen(context, theme)
    private val palette = theme.palette
    private val chrome = CameoGlassChrome(context, design)
    private val typography = ConceptUi(context, theme.foundation)
    private val velvet = design == CameoDesign.VELVET_HOUSE
    private val displayTypeface by lazy { Typeface.createFromAsset(context.assets, "fonts/InstrumentSerif-Regular.ttf") }
    private val deepCurrent = design == CameoDesign.DEEP_CURRENT
    private val radius = if (velvet) 7 else 24
    /** Apple's iOS 27 measures for this screen; a design with its own reference layout keeps that. */
    private val kit = if (premiere == null) CameoPhoneKit.screen(context) else null
    private fun dp(value: Int) = (value * context.resources.displayMetrics.density).roundToInt()

    fun heroHeightPx(): Int = dp(
        premiere?.detailHero ?: (context.resources.configuration.screenWidthDp * .90f).roundToInt().coerceIn(310, 400),
    )

    fun render(
        body: LinearLayout,
        item: MediaItemData,
        saved: Boolean,
        loadArtwork: (ImageView, String) -> Unit,
        back: () -> Unit,
        toggleSaved: () -> Unit,
        play: (() -> Unit)?,
        episodeSection: LinearLayout?,
        options: LinearLayout,
        relatedSection: LinearLayout? = null,
        metadataItems: List<String>? = null,
        state: CameoGlassDetailState = CameoGlassDetailState(),
        /** Says whether the title is saved now. With it, the bookmark is redrawn where it stands after a press. */
        isSaved: (() -> Boolean)? = null,
    ) {
        // On the iOS 27 layout the picture reaches the top edge of the screen, behind the status bar the page is
        // padded for, as a picture at the top of an iOS page does.
        val bleeding = mutableListOf<View>()
        val hero = object : FrameLayout(context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                if (kit != null && !velvet) {
                    var ancestor = parent
                    while (ancestor is View && ancestor.tag != MobileCameoRenderer.ROOT) ancestor = ancestor.parent
                    val bar = (ancestor as? View)?.paddingTop ?: 0
                    bleeding.forEach { layer -> (layer.layoutParams as LayoutParams).topMargin = -bar }
                }
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            }
        }.apply { tag = "mobile:glass-detail-hero" }
        val artwork = ImageView(context).apply {
            id = R.id.cameo_detail_artwork
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            scaleType = ImageView.ScaleType.CENTER_CROP
            setBackgroundColor(palette.panel)
        }
        val artInset = if (velvet) dp(12) else 0
        val artTop = if (velvet) dp(53) else 0
        fun artworkLayer() = FrameLayout.LayoutParams(-1, -1).apply {
            marginStart = artInset
            marginEnd = artInset
            topMargin = artTop
        }
        hero.addView(artwork, artworkLayer())
        loadArtwork(artwork, item.background.ifBlank { item.poster })
        val shade = View(context).apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            background = premiere?.scrim() ?: GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(0x4D000000, Color.TRANSPARENT, 0x55000000, palette.background))
        }
        hero.addView(shade, artworkLayer())
        bleeding += artwork
        bleeding += shade

        val heading = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        heading.addView(text(item.title, premiere?.displayTitle ?: if (velvet) 42 else 36, palette.text,
            if (premiere != null) 800 else if (velvet) 400 else 700, velvet).apply {
            maxLines = 3
            ellipsize = TextUtils.TruncateAt.END
            if (premiere != null) { letterSpacing = premiere.titleSpacing; setLineSpacing(0f, .95f) }
            // The kit's Large Title: 34 on 41, Bold. (A serif design keeps its own display face.)
            if (kit != null && !velvet) CameoPhoneKit.apply(this, kit.titleStyle, emphasized = true)
            if (Build.VERSION.SDK_INT >= 28) setAccessibilityHeading(true)
        })
        val seasonCount = EpisodePresentation.seasons(item.episodes).count { it > 0 }
        val length = if (item.type == "series" && seasonCount > 0) {
            if (seasonCount == 1) "1 season" else "$seasonCount seasons"
        } else item.runtime
        val metadata = (metadataItems ?: listOf(item.genres.firstOrNull().orEmpty(), length, item.year))
            .filter(String::isNotBlank).joinToString(" · ")
        if (metadata.isNotEmpty()) heading.addView(text(metadata, premiere?.units(12) ?: 13, palette.muted).apply {
            // The kit's subtitle under a large title: Subheadline, Medium.
            if (kit != null) CameoPhoneKit.apply(this, CameoPhoneKit.SUBHEADLINE, weight = 500)
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(premiere?.units(9) ?: if (kit != null) 2 else 6) })
        val side = premiere?.contentInset ?: kit?.margin ?: 16
        hero.addView(heading, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply {
            marginStart = dp(side)
            marginEnd = dp(side)
            bottomMargin = dp(premiere?.captionBottom ?: 12)
        })
        if (deepCurrent) {
            heading.setPadding(dp(12), dp(12), dp(12), dp(12))
            chrome.frost(heading, artwork, 16)
        }

        // The kit's toolbar buttons are circles of glass at the page margin; Back is its chevron alone.
        val backButton: View = if (kit != null) FrameLayout(context).apply {
            contentDescription = "Back"
            isFocusable = true
            setOnClickListener { back() }
            addView(ImageView(context).apply {
                setImageDrawable(CameoPhoneKit.Chevron(CameoPhoneKit.VIBRANT, back = true, density = resources.displayMetrics.density))
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        } else action("‹  Back", "Back", palette.text, back)
        val bookmark = Bookmark(context, if (kit != null) CameoPhoneKit.VIBRANT else palette.text, saved)
        val saveButton = FrameLayout(context).apply {
            tag = "mobile:glass-detail-save"
            contentDescription = if (saved) "Remove from my watchlist" else "Add to my watchlist"
            isSelected = saved
            isFocusable = true
            setOnClickListener {
                toggleSaved()
                // Only the bookmark changes: the page under it stays exactly where it is.
                isSaved?.invoke()?.let { now ->
                    bookmark.saved = now
                    isSelected = now
                    contentDescription = if (now) "Remove from my watchlist" else "Add to my watchlist"
                }
            }
            addView(bookmark, FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER))
        }
        val control = kit?.control?.coerceAtLeast(48) ?: 48
        hero.addView(backButton, FrameLayout.LayoutParams(dp(premiere?.units(79) ?: if (kit != null) control else 76), dp(control), Gravity.TOP or Gravity.START).apply {
            marginStart = dp(premiere?.categoryInset ?: kit?.margin ?: 16)
            topMargin = dp(premiere?.topControls ?: if (kit != null) 0 else 10)
        })
        hero.addView(saveButton, FrameLayout.LayoutParams(dp(control), dp(control), Gravity.TOP or Gravity.END).apply {
            marginEnd = dp(premiere?.categoryInset ?: kit?.margin ?: 16)
            topMargin = dp(premiere?.topControls ?: if (kit != null) 0 else 10)
        })
        chrome.frost(backButton, artwork, if (kit != null) control / 2 else radius)
        chrome.frost(saveButton, artwork, if (kit != null) control / 2 else radius)
        body.addView(hero, LinearLayout.LayoutParams(-1, heroHeightPx()))

        val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val inset = dp(premiere?.contentInset ?: kit?.margin ?: 16)
            setPadding(inset, if (premiere == null) dp(2) else 0, inset, dp(16))
        }
        body.addView(content, LinearLayout.LayoutParams(-1, -2))
        play?.let {
            // The kit's large prominent button: a capsule 50 points tall, its label 17 point Medium.
            val visualHeight = premiere?.units(46) ?: if (kit != null) CameoPhoneKit.BUTTON_LARGE else 48
            val touchHeight = maxOf(48, visualHeight)
            content.addView(action("▶  Start watching", "Start watching", palette.buttonText, it).apply {
                tag = "mobile:glass-detail-play"
                if (kit != null) { textSize = 17f; typeface = CameoPhoneKit.font(context, 500) }
                background = premiere?.coralAction(visualHeight, touchHeight)
                    ?: chrome.frostedSurface(if (kit != null) CameoPhoneKit.BUTTON_LARGE / 2 else radius, primary = true)
            }, LinearLayout.LayoutParams(-1, dp(touchHeight)).apply { bottomMargin = dp(premiere?.units(15) ?: 14) })
        }
        addSynopsis(content, item.description, state)
        addSections(content, episodeSection, relatedSection, options, state)
    }

    private fun addSynopsis(content: LinearLayout, summary: String, state: CameoGlassDetailState) {
        if (summary.isBlank()) return
        val synopsis = text(summary, premiere?.units(12) ?: 14, palette.muted).apply {
            setLineSpacing(dp(3).toFloat(), 1f)
            // The kit's Subheadline: 15 on 20.
            if (kit != null) { setLineSpacing(0f, 1f); CameoPhoneKit.apply(this, CameoPhoneKit.SUBHEADLINE) }
        }
        fun applyExpansion() {
            synopsis.maxLines = if (state.synopsisExpanded) Int.MAX_VALUE else 4
            synopsis.ellipsize = if (state.synopsisExpanded) null else TextUtils.TruncateAt.END
        }
        applyExpansion()
        val toggle = text(if (state.synopsisExpanded) "Show less" else "Read more", 14, palette.accent, 650).apply {
            if (kit != null) CameoPhoneKit.apply(this, CameoPhoneKit.SUBHEADLINE, emphasized = true)
            tag = "mobile:glass-detail-synopsis-toggle"
            gravity = Gravity.CENTER_VERTICAL
            minHeight = dp(48)
            visibility = if (state.synopsisExpanded) View.VISIBLE else View.GONE
            isFocusable = true
            setOnClickListener {
                state.synopsisExpanded = !state.synopsisExpanded
                applyExpansion()
                text = if (state.synopsisExpanded) "Show less" else "Read more"
            }
        }
        synopsis.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            val layout = synopsis.layout
            val truncated = layout != null && layout.lineCount > 0 && layout.getEllipsisCount(layout.lineCount - 1) > 0
            toggle.visibility = if (state.synopsisExpanded || truncated) View.VISIBLE else View.GONE
        }
        content.addView(synopsis, LinearLayout.LayoutParams(-1, -2))
        content.addView(toggle, LinearLayout.LayoutParams(-1, -2))
        content.addView(View(context).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO },
            LinearLayout.LayoutParams(-1, dp(12)))
    }

    private data class Section(
        val id: CameoGlassDetailSection, val label: String, val description: String, val content: LinearLayout,
    )

    private fun addSections(
        content: LinearLayout, episodes: LinearLayout?, related: LinearLayout?, options: LinearLayout,
        state: CameoGlassDetailState,
    ) {
        if (episodes == null && related == null) {
            content.addView(text("Title options", 15, palette.text, 650).apply {
                // The kit's prominent list header.
                if (kit != null) CameoPhoneKit.apply(this, CameoPhoneKit.TITLE3, emphasized = true)
                if (Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
            }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(if (kit != null) 10 else 8) })
            content.addView(options)
            return
        }
        val sections = buildList {
            if (episodes != null) add(Section(CameoGlassDetailSection.EPISODES, "Episodes", "Episodes", episodes))
            if (related != null) add(Section(CameoGlassDetailSection.RELATED, "Related", "Related titles", related))
            add(Section(CameoGlassDetailSection.OPTIONS, "Title options", "Title options", options))
        }
        val tabs = CameoLensLayout(context).apply {
            if (premiere == null) {
                // The kit's large segmented control: a capsule track 50 points tall. Its selection is one plate of
                // glass 2 points inside the track, which glides to the option that is chosen.
                background = chrome.frostedSurface(CameoPhoneKit.SEGMENTED_LARGE / 2)
                setPaddingRelative(0, 0, 0, 0)
                minimumHeight = dp(CameoPhoneKit.SEGMENTED_LARGE)
                glassPlate(CameoPhoneKit.SEGMENT_SELECTED, insetAcross = 2f, insetAlong = 2f, grow = 0f)
                carries = true
            }
        }
        val controls = ArrayList<TextView>(sections.size)
        fun choose(selected: Int) {
            val previous = controls.indexOfFirst { it.isSelected }
            controls.forEachIndexed { index, control ->
                val active = index == selected
                control.isSelected = active
                control.background = if (premiere == null) {
                    // The chosen option's plate (white at 27%) is the row's own glass; the option keeps its press mark.
                    InsetDrawable(CameoPhoneKit.pressable(null, CameoPhoneKit.capsule(Color.WHITE)), dp(2), dp(2), dp(2), dp(2))
                } else LayerDrawable(arrayOf(ColorDrawable(if (active) palette.accent else 0xFF28282B.toInt()))).apply {
                    setLayerGravity(0, Gravity.BOTTOM)
                    setLayerHeight(0, dp(if (active) 2 else 1))
                }
                control.setTextColor(if (premiere == null) CameoPhoneKit.VIBRANT else if (active) palette.text else palette.muted)
                if (premiere == null) control.typeface = CameoPhoneKit.font(context, if (active) 600 else 500)
                sections[index].content.visibility = if (active) View.VISIBLE else View.GONE
            }
            if (premiere == null) tabs.select(selected, animate = previous >= 0 && previous != selected)
            if (previous >= 0 && previous != selected) CameoMotion.revealPane(sections[selected].content)
        }
        content.addView(tabs, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        sections.forEachIndexed { index, section ->
            val tab = action(section.label, section.description, palette.text) {
                state.section = section.id
                choose(index)
            }.apply {
                tag = "mobile:glass-detail-tab:${section.id.key}"
                minHeight = dp(if (premiere == null) CameoPhoneKit.SEGMENTED_LARGE else 48)
                setPaddingRelative(dp(5), dp(5), dp(5), dp(5))
                if (premiere != null) textSize = premiere.units(12).toFloat()
                else CameoPhoneKit.apply(this, CameoPhoneKit.SEGMENT_LABEL)
                setOnFocusChangeListener { target, focused ->
                    target.foreground = if (focused) focusOutline() else null
                }
            }
            controls.add(tab)
            tabs.addView(tab, LinearLayout.LayoutParams(0, -1, 1f))
            content.addView(section.content, LinearLayout.LayoutParams(-1, -2))
        }
        choose(sections.indexOfFirst { it.id == state.section }.coerceAtLeast(0))
    }

    /**
     * A title option. To the kit these are the rows of one grouped list: 52 points tall, the label in Body 16
     * points in, hairlines between them, in a group with 26 point corners.
     */
    fun addOption(host: LinearLayout, label: String, run: () -> Unit) {
        if (kit != null) {
            val last = host.getChildAt(host.childCount - 1)
            val group = (last as? LinearLayout)?.takeIf { it.tag == OPTION_GROUP } ?: LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                tag = OPTION_GROUP
                background = CameoPhoneKit.rounded(context, palette.panel, CameoPhoneKit.GROUP_RADIUS)
                clipToOutline = true
                host.addView(this, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(7) })
            }
            if (group.childCount > 0) group.addView(View(context).apply {
                setBackgroundColor(Color.argb(43, Color.red(palette.text), Color.green(palette.text), Color.blue(palette.text)))
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(-1, dp(1)).apply { marginStart = dp(16); marginEnd = dp(16) })
            group.addView(CameoPhoneKit.text(context, label, CameoPhoneKit.BODY, palette.text).apply {
                contentDescription = label
                isFocusable = true
                gravity = Gravity.CENTER_VERTICAL or Gravity.START
                minHeight = dp(CameoPhoneKit.ROW)
                setPaddingRelative(dp(16), dp(10), dp(16), dp(10))
                background = RippleDrawable(ColorStateList.valueOf(0x26FFFFFF), null, GradientDrawable().apply { setColor(Color.WHITE) })
                setOnFocusChangeListener { target, focused -> target.foreground = if (focused) focusOutline() else null }
                setOnClickListener { run() }
            }, LinearLayout.LayoutParams(-1, -2))
            return
        }
        host.addView(action(label, label, palette.text, run).apply {
            minHeight = dp(48)
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            background = actionSurface(palette.panel)
            setPaddingRelative(dp(14), dp(10), dp(14), dp(10))
            setOnFocusChangeListener { target, focused ->
                target.foreground = if (focused) focusOutline() else null
            }
        }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(7) })
    }

    private fun actionSurface(color: Int) = RippleDrawable(
        ColorStateList.valueOf(0x26FFFFFF), actionShape(color), actionShape(Color.WHITE),
    )

    private fun actionShape(color: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius.coerceAtMost(18)).toFloat()
    }

    private fun focusOutline() = InsetDrawable(actionShape(Color.TRANSPARENT).apply {
        setStroke(dp(2), palette.text)
    }, dp(1))

    private fun action(label: String, description: String, color: Int, run: () -> Unit) =
        text(label, 14, color, 650).apply {
            gravity = Gravity.CENTER
            contentDescription = description
            isFocusable = true
            setOnClickListener { run() }
        }

    private fun text(value: String, size: Int, color: Int, weight: Int = 400, serif: Boolean = false) =
        TextView(context).apply {
            text = value
            textSize = size.toFloat()
            typeface = if (serif) displayTypeface else typography.font(weight)
            setTextColor(color)
            includeFontPadding = false
            // Every text of the kit's layout stands on the kit's type scale.
            if (kit != null && !serif) CameoPhoneKit.apply(this, CameoPhoneKit.nearest(size.toFloat()), weight = weight)
        }

    private companion object { const val OPTION_GROUP = "mobile:glass-detail-options" }

    private class Bookmark(context: Context, ink: Int, saved: Boolean) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ink
            style = if (saved) Paint.Style.FILL_AND_STROKE else Paint.Style.STROKE
            strokeWidth = 1.6f
            strokeJoin = Paint.Join.ROUND
        }
        /** Filled when the title is saved. */
        var saved: Boolean = saved
            set(value) {
                field = value
                paint.style = if (value) Paint.Style.FILL_AND_STROKE else Paint.Style.STROKE
                invalidate()
            }
        private val outline = Path().apply {
            moveTo(5f, 3f)
            lineTo(15f, 3f)
            lineTo(15f, 17f)
            lineTo(10f, 13f)
            lineTo(5f, 17f)
            close()
        }

        init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

        override fun onDraw(canvas: Canvas) {
            val savedCanvas = canvas.save()
            canvas.scale(width / 20f, height / 20f)
            canvas.drawPath(outline, paint)
            canvas.restoreToCount(savedCanvas)
        }
    }
}
