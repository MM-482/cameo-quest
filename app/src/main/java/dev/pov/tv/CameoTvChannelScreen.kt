package dev.pov.tv

import android.app.Activity
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import java.text.DateFormat
import java.util.Date

/** TV guide over the viewer's playlists. Mount inside the existing Cameo Library page. */
internal class CameoTvChannelScreen(
    private val activity: Activity,
    private val theme: ThemeSpec,
    private val store: CameoTvChannelStore,
    private val playlists: () -> List<CameoPlaylist>,
    private val profileId: String,
    private val onTune: (CameoChannelTune) -> Unit,
    private val onError: (Exception) -> Unit = { CameoTvNotices.show(activity, it.message ?: "The channel could not be opened.", true) },
) {
    private val ui = ConceptUi(activity, theme)
    private val palette = theme.palette
    private val controls = CameoTvControlStyle(ui, palette)
    private val pane = column().apply { tag = "cameo-tv:personal-channels" }
    private val updates = mutableListOf<() -> Unit>()
    private var playlistSnapshot = emptyList<CameoPlaylist>()
    private val clock = DateFormat.getTimeInstance(DateFormat.SHORT)
    private val tick = object : Runnable {
        override fun run() {
            if (!pane.isAttachedToWindow || !active()) return
            updates.forEach { it() }
            pane.postDelayed(this, 15_000)
        }
    }

    fun mount(body: LinearLayout) {
        body.addView(pane, params(-1, -2))
        pane.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) { pane.removeCallbacks(tick); pane.post(tick) }
            override fun onViewDetachedFromWindow(view: View) { pane.removeCallbacks(tick) }
        })
        render()
    }

    private fun active() = !activity.isDestroyed && !activity.isFinishing && CameoProfiles.activeId(activity) == profileId
    private fun action(block: () -> Unit) {
        if (!active()) return
        try { block() } catch (error: Exception) { onError(error) }
    }

    private fun render() {
        val focusKey = pane.findFocus()?.tag
        pane.removeAllViews()
        updates.clear()
        playlistSnapshot = playlists()
        pane.addView(ui.text("Your own programme guide", 18, palette.muted), params(-1, -2, bottom = 9))
        pane.addView(ui.text("Personal channels loop the films, exact episodes and saved files in your manual playlists. Join the current scheduled position, or start that title from the beginning.", 15, palette.muted).apply {
            maxLines = 4
        }, params(-1, -2, bottom = 14))
        pane.addView(button("Create from a playlist", "channels:create") { choosePlaylist() }, params(230, 44, bottom = 18))
        val channels = store.list()
        if (channels.isEmpty()) pane.addView(ui.text("Create a playlist in Library, then turn it into a channel here. Channels stay on this device and in this viewing profile.", 16, palette.text).apply {
            maxLines = 3
        }, params(-1, -2, bottom = 18))
        channels.forEachIndexed { index, channel -> card(index + 1, channel) }
        updates.forEach { it() }
        if (focusKey != null) pane.post { pane.findViewWithTag<View>(focusKey)?.requestFocus() }
    }

    private fun choosePlaylist() {
        val choices = playlists().filter { it.entries.isNotEmpty() }
        if (choices.isEmpty()) error("Create a manual playlist and add videos or exact episodes first.")
        CameoPanels.builder(activity, theme).setTitle("Choose a playlist")
            .setItems(choices.map { "${it.name} · ${it.entries.size} titles" }.toTypedArray()) { _, index ->
                action { chooseLengths(choices[index], null) }
            }.setNegativeButton("Cancel", null).show()
    }

    private fun chooseLengths(playlist: CameoPlaylist, existing: CameoTvChannel?) {
        val lengths = listOf(20, 24, 30, 45, 60, 90, 120)
        CameoPanels.builder(activity, theme).setTitle("Set the schedule")
            .setMessage("Listed runtimes are used when available. Choose a slot length for titles with no runtime. You can edit individual slots later. These are personal schedule lengths; source duration and availability can differ.")
            .setItems(lengths.map { "$it minutes for unknown runtimes" }.toTypedArray()) { _, index -> action {
                val current = playlists().firstOrNull { it.id == playlist.id } ?: error("This playlist no longer exists.")
                if (existing == null) store.create(current, lengths[index]) else store.rebuild(existing.id, current, lengths[index])
                render()
            } }.setNegativeButton("Cancel", null).show()
    }

    private fun card(number: Int, channel: CameoTvChannel) {
        val card = column().apply {
            background = ui.rounded(controls.panel, 18, controls.border)
            setPadding(ui.px(22), ui.px(18), ui.px(22), ui.px(18))
        }
        pane.addView(card, params(-1, -2, bottom = 16))
        card.addView(ui.text("${number.toString().padStart(2, '0')}  ·  ${channel.name}", 25, palette.text, true), params(-1, -2, bottom = 9))
        val now = ui.text("", 20, palette.text, true).apply { tag = "channel:${channel.id}:now" }
        val timing = ui.text("", 13, palette.muted)
        val next = ui.text("", 15, palette.muted).apply { maxLines = 3 }
        card.addView(now, params(-1, -2, bottom = 5))
        card.addView(timing, params(-1, -2, bottom = 10))
        card.addView(next, params(-1, -2, bottom = 14))
        val actions = LinearLayout(activity).apply { clipChildren = false; clipToPadding = false }
        card.addView(actions, params(-1, -2))
        val join = button("Join live position", "channel:${channel.id}:live") { tune(channel.id, true) }
        val beginning = button("Start from beginning", "channel:${channel.id}:beginning") { tune(channel.id, false) }
        actions.addView(join, params(188, 42, end = 10))
        actions.addView(beginning, params(218, 42, end = 10))
        actions.addView(button("Schedule & options", "channel:${channel.id}:options") { options(channel) }, params(194, 42))
        val playlist = playlistSnapshot.firstOrNull { it.id == channel.playlistId }
        val schedule = playlist?.let { runCatching { CameoTvChannelSchedule(channel, it) }.getOrNull() }
        fun TextView.copy(value: String) { if (text.toString() != value) text = value }
        updates += {
            if (schedule == null) {
                now.copy(if (playlist == null) "Playlist unavailable" else "Playlist changed · rebuild schedule")
                timing.copy("Open Schedule & options to review this channel.")
                next.copy("")
                join.isEnabled = false; beginning.isEnabled = false
            } else {
                val time = System.currentTimeMillis()
                val programmes = schedule.programmes(time, 3)
                val current = programmes.first()
                now.copy("Now · ${current.entry.name}")
                timing.copy("${clock.format(Date(current.startMs))} – ${clock.format(Date(current.endMs))}  ·  ${(current.elapsed(time) / 60_000)} min into this scheduled slot")
                next.copy(programmes.drop(1).joinToString("\n") { "${clock.format(Date(it.startMs))}  ${it.entry.name}" })
                join.isEnabled = time >= current.startMs; beginning.isEnabled = true
            }
        }
    }

    private fun tune(id: String, live: Boolean) {
        val channel = store.list().firstOrNull { it.id == id } ?: error("This channel no longer exists.")
        val playlist = playlists().firstOrNull { it.id == channel.playlistId } ?: error("This playlist no longer exists.")
        onTune(CameoTvChannelSchedule(channel, playlist).tune(System.currentTimeMillis(), live, profileId))
    }

    private fun options(channel: CameoTvChannel) {
        val playlist = playlists().firstOrNull { it.id == channel.playlistId }
        val labels = buildList {
            if (playlist != null) {
                if (runCatching { CameoTvChannelSchedule(channel, playlist) }.isSuccess) { add("Programme schedule"); add("Edit slot lengths") }
                add("Rebuild from playlist and restart clock")
            }
            add("Remove channel")
        }
        CameoPanels.builder(activity, theme).setTitle(channel.name).setItems(labels.toTypedArray()) { _, index -> action {
            when (labels[index]) {
                "Programme schedule" -> programmeGuide(channel, requireNotNull(playlist))
                "Edit slot lengths" -> editLengths(channel, requireNotNull(playlist))
                "Rebuild from playlist and restart clock" -> chooseLengths(requireNotNull(playlist), channel)
                "Remove channel" -> CameoPanels.builder(activity, theme).setTitle("Remove ${channel.name}?")
                    .setMessage("Your playlist and video files stay in place.").setPositiveButton("Remove") { _, _ -> action { store.remove(channel.id); render() } }
                    .setNegativeButton("Cancel", null).show()
            }
        } }.setNegativeButton("Close", null).show()
    }

    private fun programmeGuide(channel: CameoTvChannel, playlist: CameoPlaylist) {
        val programmes = CameoTvChannelSchedule(channel, playlist).programmes(System.currentTimeMillis(), 12)
        CameoPanels.builder(activity, theme).setTitle("${channel.name} · Schedule")
            .setMessage("Personal looping schedule. Catalog titles still ask you to choose a source.")
            .setItems(programmes.map { "${clock.format(Date(it.startMs))} · ${it.entry.name}" }.toTypedArray()) { _, index -> action {
                CameoPanels.builder(activity, theme).setTitle(programmes[index].entry.name)
                    .setPositiveButton("Start from beginning") { _, _ -> action {
                        onTune(CameoChannelTune(channel.id, channel.name, channel.playlistId, channel.playlistRevision, profileId, programmes[index], false))
                    } }.setNegativeButton("Back", null).show()
            } }.setNegativeButton("Close", null).show()
    }

    private fun editLengths(channel: CameoTvChannel, playlist: CameoPlaylist) {
        CameoPanels.builder(activity, theme).setTitle("Scheduled slot lengths")
            .setItems(playlist.entries.mapIndexed { index, entry -> "${entry.name} · ${channel.durationsMs[index] / 60_000} min" }.toTypedArray()) { _, index -> action {
                val choices = listOf(15, 20, 24, 30, 45, 60, 90, 120, 150, 180, 240)
                CameoPanels.builder(activity, theme).setTitle(playlist.entries[index].name)
                    .setMessage("Changing a slot updates this channel's repeating schedule.")
                    .setItems(choices.map { "$it minutes" }.toTypedArray()) { _, selected -> action { store.changeDuration(channel.id, index, choices[selected]); render() } }
                    .setNegativeButton("Cancel", null).show()
            } }.setNegativeButton("Close", null).show()
    }

    private fun button(label: String, key: String, open: () -> Unit): TextView = ui.text(label, 14, palette.text, true).apply {
        tag = key; gravity = Gravity.CENTER; maxLines = 1
        isFocusable = true; isFocusableInTouchMode = true; isClickable = true
        setTextColor(controls.labelColors()); background = controls.buttonSurface(radius = 12)
        setOnFocusChangeListener { view, focused -> controls.moveFocus(view, focused) }
        setOnClickListener { action(open) }
    }
    private fun column() = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; clipChildren = false; clipToPadding = false }
    private fun params(width: Int, height: Int, bottom: Int = 0, end: Int = 0) = LinearLayout.LayoutParams(
        if (width < 0) width else ui.px(width), if (height < 0) height else ui.px(height)).apply { bottomMargin = ui.px(bottom); marginEnd = ui.px(end) }
}
