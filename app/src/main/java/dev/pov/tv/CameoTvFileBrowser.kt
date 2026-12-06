package dev.pov.tv

import android.app.Activity
import android.app.Dialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import java.io.File

/**
 * Cameo's own picker for a TV without Android's document picker: the TV's storage and USB drives in the shape of
 * the tvOS kit's Library ("Sidebar Plain with Library"), on the kit's screen.
 *
 * - The places (the TV's storage, each USB drive, its Movies and Download folders) stand in the kit's plain list
 *   35 points from the side, first row 157 down; the open folder's contents are kit rows from 440 points across,
 *   160 down, under kit section headers.
 * - The open folder's name sits in the kit's "Header Floating": a 299 x 60 material pill at 50, 50 with the chevron
 *   before it, a 50 point circle (white at 20%) holding the glyph and the name in Bold 29.
 * - Back climbs to the folder above and, at a place's top, closes the picker. Select opens a folder or takes a file;
 *   the first row takes the whole folder where that is what is being chosen.
 *
 * What is chosen comes back as [CameoStorageProvider] documents, so the code that reads Android's own picker's
 * answers reads these unchanged. Files Android keeps from apps without all-files access show once that is allowed,
 * on the TV's own settings screen, from the list's last row.
 */
internal class CameoTvFileBrowser(
    private val activity: Activity,
    theme: ThemeSpec,
    private val mode: Mode,
    private val title: String,
    private val accepts: (File) -> Boolean = { true },
    private val saveName: String = "",
    private val onChosen: (List<Uri>) -> Unit,
) {
    enum class Mode { VIDEOS, FOLDER, FILE, SAVE }

    private val ui = ConceptUi(activity, theme)
    private fun pt(points: Float) = CameoTvKitList.pt(ui, points)
    private var places = CameoStorageProvider.places(activity)
    private var place = places.first()
    private var folder: File = place.folder
    private var waitingForAccess = false
    private val placeRows = LinkedHashMap<File, View>()

    private val root = object : FrameLayout(activity) {
        override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
            super.onWindowFocusChanged(hasWindowFocus)
            // Back from the TV's settings screen: show what the new access lets Cameo see.
            if (hasWindowFocus && waitingForAccess) {
                waitingForAccess = false
                buildPlaces()
                open(folder)
            }
        }
    }.apply {
        tag = TAG
        background = CameoTvKitBackdrop()
        clipChildren = false
    }
    private val placesList = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        tag = "$TAG:places"
        forceHasOverlappingRendering(false)
    }
    private val pane = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        tag = "$TAG:pane"
        clipChildren = false
        clipToPadding = false
        forceHasOverlappingRendering(false)
    }
    private val paneScroll = ScrollView(activity).apply {
        isVerticalScrollBarEnabled = false
        clipChildren = false
        clipToPadding = false
        isFillViewport = false
        addView(pane, FrameLayout.LayoutParams(-1, -2))
    }
    private val headerName = CameoTvKitList.Label(activity, CameoTvKit.TEXT).apply {
        isDuplicateParentStateEnabled = false
        tag = "$TAG:header"
        CameoTvKitList.type(ui, this, HEADER_SIZE, HEADER_LINE, bold = true)
        if (Build.VERSION.SDK_INT >= 29) paint.blendMode = null
    }
    private val headerIcon = FrameLayout(activity).apply { isSelected = true }

    private val dialog = Dialog(activity, android.R.style.Theme_DeviceDefault_NoActionBar_Fullscreen).apply {
        setContentView(root, ViewGroup.LayoutParams(-1, -1))
        setOnKeyListener { _, code, event ->
            if (code == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) { back(); true }
            else code == KeyEvent.KEYCODE_BACK
        }
    }

    init {
        header()
        root.addView(placesList, FrameLayout.LayoutParams(pt(PLACES_WIDTH), -2, Gravity.TOP or Gravity.START).apply {
            leftMargin = pt(PLACES_LEFT)
            topMargin = pt(PLACES_TOP)
        })
        root.addView(paneScroll, FrameLayout.LayoutParams(pt(PANE_WIDTH), -1, Gravity.TOP or Gravity.START).apply {
            leftMargin = pt(PANE_LEFT)
            topMargin = pt(PANE_TOP)
        })
        buildPlaces()
    }

    fun show() {
        // Videos on the TV's storage need Android's media permission; ask once, and list again when it is answered.
        val media = if (Build.VERSION.SDK_INT >= 33) android.Manifest.permission.READ_MEDIA_VIDEO
            else android.Manifest.permission.READ_EXTERNAL_STORAGE
        if (!allFiles() && activity.checkSelfPermission(media) != PackageManager.PERMISSION_GRANTED) {
            waitingForAccess = true
            runCatching { activity.requestPermissions(arrayOf(media), ACCESS_REQUEST) }.onFailure { waitingForAccess = false }
        }
        CameoSpatial.pointerFocus(dialog)
        dialog.show()
        dialog.window?.let { window ->
            window.setLayout(-1, -1)
            window.setBackgroundDrawable(null)
        }
        open(folder)
    }

    /** The kit's floating header: chevron, material pill, glyph in its circle, the open folder's name. */
    private fun header() {
        root.addView(Chevron(activity), FrameLayout.LayoutParams(pt(17f), pt(38f)).apply {
            leftMargin = pt(33f); topMargin = pt(61f)
        })
        val pill = View(activity).apply {
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(CameoTvKit.MATERIAL)
                cornerRadius = CameoTvKitList.ptf(ui, 30f)
                setStroke(pt(1f).coerceAtLeast(1), CameoTvKit.MATERIAL_EDGE)
            }
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) =
                    outline.setRoundRect(0, 0, view.width, view.height, CameoTvKitList.ptf(ui, 30f))
            }
            // The kit's shadow under the pill: black at 20%, 4 points down, softly.
            elevation = CameoTvKitList.ptf(ui, 4f)
            if (Build.VERSION.SDK_INT >= 28) outlineSpotShadowColor = 0x33000000
        }
        root.addView(pill, FrameLayout.LayoutParams(pt(299f), pt(60f)).apply { leftMargin = pt(50f); topMargin = pt(50f) })
        headerIcon.background = android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.OVAL
            setColor(0x33FFFFFF)
        }
        headerIcon.elevation = CameoTvKitList.ptf(ui, 4f) + 1f
        root.addView(headerIcon, FrameLayout.LayoutParams(pt(50f), pt(50f)).apply { leftMargin = pt(55f); topMargin = pt(55f) })
        headerName.elevation = CameoTvKitList.ptf(ui, 4f) + 1f
        root.addView(headerName, FrameLayout.LayoutParams(pt(198f), pt(36f)).apply { leftMargin = pt(117f); topMargin = pt(62f) })
    }

    private fun setHeader(name: String, glyph: String) {
        headerName.text = name
        headerIcon.removeAllViews()
        headerIcon.addView(CameoTvKitList.Glyph(activity, glyph, ui.scale * HEADER_GLYPH, chosen = CameoTvKit.TEXT),
            FrameLayout.LayoutParams(-1, -1))
    }

    private fun allFiles(): Boolean = if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager() else
        activity.checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

    private fun buildPlaces() {
        places = CameoStorageProvider.places(activity)
        placesList.removeAllViews()
        placeRows.clear()
        val internal = places.firstOrNull { !it.removable }?.folder
        val shortcuts = listOfNotNull(
            internal?.let { File(it, Environment.DIRECTORY_MOVIES) }?.takeIf(File::isDirectory)?.let { "Movies" to it },
            internal?.let { File(it, Environment.DIRECTORY_DOWNLOADS) }?.takeIf(File::isDirectory)?.let { "Downloads" to it },
        )
        places.forEach { spot -> addPlace(spot.name, spot.folder, if (spot.removable) "usb" else "drive") }
        shortcuts.forEach { (name, where) -> addPlace(name, where, if (name == "Movies") "movies" else "downloads") }
        if (!allFiles()) {
            val allow = CameoTvKitList.row(ui, "Allow All Files", glyph = "key").apply {
                tag = "$TAG:allow"
                setOnClickListener { askForAccess() }
            }
            placesList.addView(allow, CameoTvKitList.rowParams(ui, inset = true))
        }
    }

    private fun addPlace(name: String, where: File, glyph: String) {
        val row = CameoTvKitList.row(ui, name, glyph = glyph, chosen = CameoTvKit.TEXT).apply {
            tag = "$TAG:place:$name"
            setOnClickListener { open(where, fromPlace = true) }
        }
        placeRows[where] = row
        placesList.addView(row, CameoTvKitList.rowParams(ui, inset = true))
    }

    private fun askForAccess() {
        waitingForAccess = true
        if (Build.VERSION.SDK_INT >= 30) {
            val exact = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${activity.packageName}"))
            val opened = runCatching { activity.startActivity(exact) }.isSuccess ||
                runCatching { activity.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) }.isSuccess
            if (!opened) {
                waitingForAccess = false
                note("This TV has no screen for all-files access. Videos still show; other files may not.")
            }
        } else activity.requestPermissions(arrayOf(android.Manifest.permission.READ_EXTERNAL_STORAGE), ACCESS_REQUEST)
    }

    private fun placeOf(target: File): CameoStorageProvider.Companion.Place? {
        val path = runCatching { target.canonicalPath }.getOrDefault(target.absolutePath)
        return places.filter { path == it.folder.canonicalPath || path.startsWith(it.folder.canonicalPath.trimEnd(File.separatorChar) + File.separator) }
            .maxByOrNull { it.folder.canonicalPath.length }
    }

    private fun open(target: File, fromPlace: Boolean = false) {
        place = placeOf(target) ?: place
        folder = target
        val chosenRow = placeRows.entries.firstOrNull { it.key == target }?.value
            ?: placeRows.entries.filter { target.absolutePath.startsWith(it.key.absolutePath) }.maxByOrNull { it.key.absolutePath.length }?.value
        placeRows.values.forEach { it.isSelected = it === chosenRow }
        val atPlace = places.any { it.folder == target }
        setHeader(if (atPlace) place.name else target.name, if (atPlace) (if (place.removable) "usb" else "drive") else "folder")
        pane.removeAllViews()
        paneScroll.scrollTo(0, 0)

        val children = target.listFiles()?.filter { !it.name.startsWith(".") }?.sortedWith(CameoStorageProvider.ORDER)?.take(LIMIT).orEmpty()
        val folders = children.filter(File::isDirectory)
        val files = if (mode == Mode.FOLDER || mode == Mode.SAVE) emptyList() else children.filter { it.isFile && accepts(it) }

        when (mode) {
            Mode.VIDEOS -> if (files.isNotEmpty()) action("Add All Videos Here", count(files.size, "video", "videos")) {
                finish(files.map(CameoStorageProvider::documentUri))
            }
            Mode.FOLDER -> action("Add This Folder", null) { finish(listOf(CameoStorageProvider.treeUri(target))) }
            Mode.SAVE -> action("Save Here", saveName) { save(target) }
            Mode.FILE -> Unit
        }
        if (folders.isNotEmpty()) {
            section("Folders")
            folders.forEach { child -> row(child.name, null, "folder") { open(child) } }
        }
        if (files.isNotEmpty()) {
            section(if (mode == Mode.VIDEOS) "Videos" else "Files")
            files.forEach { file -> row(file.name, size(file.length()), if (mode == Mode.VIDEOS) "video" else "file") {
                finish(listOf(CameoStorageProvider.documentUri(file)))
            } }
        }
        if (pane.childCount == 0) note(if (allFiles()) "Nothing here to choose." else
            "Nothing here to choose yet. Some files show only after you allow all files.")
        pane.post {
            if (!dialog.isShowing) return@post
            val first = (0 until pane.childCount).map(pane::getChildAt).firstOrNull { it.isFocusable }
            if (fromPlace && chosenRow != null && first == null) chosenRow.requestFocus()
            else (first ?: chosenRow ?: placesList.getChildAt(0))?.requestFocus()
        }
    }

    private fun save(target: File) {
        val created = runCatching {
            CameoStorageProvider.freshFile(target, saveName).also { file -> check(file.createNewFile()) { "not created" } }
        }.getOrNull()
        if (created == null) {
            note(if (allFiles()) "Cameo can't save into this folder. Choose another." else
                "Cameo can't save here yet. Allow all files, or choose Download.")
            return
        }
        finish(listOf(CameoStorageProvider.documentUri(created)))
    }

    private fun back() {
        val up = folder.parentFile
        if (up != null && places.none { it.folder == folder } && placeOf(up) != null) open(up) else dialog.dismiss()
    }

    private fun finish(chosen: List<Uri>) {
        dialog.dismiss()
        onChosen(chosen)
    }

    private fun action(label: String, detail: String?, choose: () -> Unit) = row(label, detail, "here", choose)

    private fun row(label: String, detail: String?, glyph: String, choose: () -> Unit) {
        pane.addView(CameoTvKitList.row(ui, label, detail, glyph = glyph).apply {
            tag = "$TAG:row:$label"
            setOnClickListener { choose() }
        }, CameoTvKitList.rowParams(ui))
    }

    private fun section(title: String) {
        pane.addView(CameoTvKitList.section(ui, title), CameoTvKitList.sectionParams(ui))
    }

    private fun note(message: String) {
        pane.findViewWithTag<View>("$TAG:note")?.let(pane::removeView)
        pane.addView(CameoTvKitList.Label(activity, CameoTvKit.TEXT_SECONDARY).apply {
            isDuplicateParentStateEnabled = false
            tag = "$TAG:note"
            text = message
            CameoTvKitList.type(ui, this, CameoTvKitList.LABEL, CameoTvKitList.LINE)
            maxLines = 3
        }, LinearLayout.LayoutParams(-1, -2).apply {
            marginStart = pt(CameoTvKitList.SECTION_X - CameoTvKitList.INSET)
            topMargin = pt(CameoTvKitList.RISE)
        })
    }

    private fun count(size: Int, one: String, many: String) = if (size == 1) "1 $one" else "$size $many"

    private fun size(bytes: Long): String = when {
        bytes >= 1_000_000_000L -> String.format(java.util.Locale.ROOT, "%.1f GB", bytes / 1e9)
        bytes >= 1_000_000L -> "${bytes / 1_000_000L} MB"
        bytes >= 1_000L -> "${bytes / 1_000L} KB"
        else -> "$bytes bytes"
    }

    /** The kit's chevron before the header (its SF Symbol "chevron.left", Medium 31): white, pointing back. */
    private class Chevron(activity: Activity) : View(activity) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            color = CameoTvKit.TEXT
        }
        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat(); val h = height.toFloat()
            paint.strokeWidth = w * .2f
            canvas.drawPath(Path().apply { moveTo(w * .85f, h * .26f); lineTo(w * .2f, h * .5f); lineTo(w * .85f, h * .74f) }, paint)
        }
    }

    companion object {
        const val TAG = "cameo-tv:file-browser"
        const val ACCESS_REQUEST = 2201
        private const val LIMIT = 600
        /** The kit's places list and pane, in its points (as the Library's). */
        const val PLACES_LEFT = 35f
        const val PLACES_TOP = 157f
        const val PLACES_WIDTH = 340f
        const val PANE_LEFT = 440f
        const val PANE_TOP = 160f
        const val PANE_WIDTH = 1400f
        /** The header's name: Bold 29 on a 36 line. Its glyph: the kit's 25 point symbol (Cameo's are drawn for 21). */
        const val HEADER_SIZE = 29f
        const val HEADER_LINE = 36f
        const val HEADER_GLYPH = 25f / 21f

        /** Video files Cameo plays, by name. */
        val VIDEO_EXTENSIONS = setOf("mkv", "mp4", "m4v", "avi", "mov", "webm", "ts", "m2ts", "mpg", "mpeg", "wmv", "flv", "ogv", "3gp")
        fun isVideo(file: File): Boolean = file.extension.lowercase() in VIDEO_EXTENSIONS
    }
}
