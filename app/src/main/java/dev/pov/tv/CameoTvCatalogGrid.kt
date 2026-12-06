package dev.pov.tv

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.util.SparseArray
import java.util.TreeMap
import java.util.IdentityHashMap
import kotlin.math.roundToInt

/** Equal TV poster columns (five across the full safe area), measured against the real width they are given. */
internal class CameoTvCatalogGrid(
    context: Context,
    private val columns: Int = 5,
    /** The space between tiles, and between rows, in Cameo's 960-wide units. */
    private val gapUnits: Int = 16,
    private val rowGapUnits: Int = 20,
    /** A tile's height above its caption for a tile [Int] pixels wide; a 2:3 poster when null. */
    private val pictureHeight: ((Int) -> Int)? = null,
) : ViewGroup(context) {
    private fun art(width: Int): Int = pictureHeight?.invoke(width) ?: (width * 1.5f).roundToInt()
    private val tilesById = SparseArray<View>()
    private val captionHeights = mutableListOf<Int>()
    private val rowHeights = mutableListOf<Int>()
    private val rowTops = mutableListOf<Int>()
    private val rowBottoms = mutableListOf<Int>()
    private val artworkCallbacks = mutableListOf<((Boolean) -> Unit)?>()
    private var laidOutTiles = 0
    private var firstActiveArtworkTile = 0
    private var endActiveArtworkTile = 0
    private var artworkViewportTop = 0
    private var artworkViewportHeight = 0
    private data class Entry(val key: String, val caption: Int, val id: Int,
        val create: () -> View, val artwork: (View, Boolean) -> Unit)
    private val entries = mutableListOf<Entry>()
    private val entryPositions = HashMap<String, Int>()
    private val attachedEntries = TreeMap<Int, View>()
    private val positionsByView = IdentityHashMap<View, Int>()
    private var geometryWidth = -1
    private var linkedEntryCount = 0
    private var dirtyRow = 0
    private var virtualLayout = false
    // Cards just outside the screen are built one at a time while the main thread is idle between frames.
    // Building a whole row inside a scroll frame (or three screens of cards when the page opened) skipped frames.
    private val waiting = java.util.TreeSet<Int>()
    private var windowFirst = 0
    private var windowLimit = 0
    private var building = false
    private val buildWhenIdle = android.os.MessageQueue.IdleHandler {
        val next = waiting.pollFirst()
        if (next != null && isAttachedToWindow && virtualLayout && next in windowFirst until windowLimit &&
            next < entries.size && geometryWidth > 0 && attachedEntries[next] == null) {
            measureAndPlace(next, attachEntry(next))
            invalidate()
        }
        building = waiting.isNotEmpty() && isAttachedToWindow
        building
    }
    val itemCount: Int get() = if (virtualLayout) entries.size else childCount
    private val scale get() = resources.displayMetrics.widthPixels / 960f
    private fun px(value: Int) = (value * scale).roundToInt()

    init {
        tag = "cameo-tv:catalog-grid"
        isFocusable = false
        descendantFocusability = FOCUS_AFTER_DESCENDANTS
        clipChildren = false
        clipToPadding = false
    }

    /** Caption height is in the same logical TV pixels as MainActivity.tile. */
    fun addTile(tile: View, captionHeight: Int, artwork: ((Boolean) -> Unit)? = null) {
        check(!virtualLayout) { "A catalog cannot mix lazy and eager entries." }
        if (tile.id == View.NO_ID) tile.id = View.generateViewId()
        tilesById.put(tile.id, tile)
        captionHeights += captionHeight.coerceAtLeast(0)
        artworkCallbacks += artwork
        artwork?.invoke(false)
        addView(tile, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        val index = childCount - 1
        for (changed in (index / columns * columns - columns).coerceAtLeast(0)..index) {
            linkFocus(changed)
        }
    }

    /** Data is retained in source order; only the viewport and its neighbours create real cards. */
    fun addEntry(key: String, captionHeight: Int, createTile: () -> View,
        artwork: (View, Boolean) -> Unit = { _, _ -> }): Boolean {
        check(virtualLayout || childCount == 0) { "A catalog cannot mix lazy and eager entries." }
        require(key.isNotBlank())
        if (entryPositions.containsKey(key)) return false
        virtualLayout = true
        val position = entries.size
        entryPositions[key] = position
        entries += Entry(key, captionHeight.coerceAtLeast(0), View.generateViewId(), createTile, artwork)
        dirtyRow = minOf(dirtyRow, position / columns)
        requestLayout()
        return true
    }

    /** Materialize a canonical content key before restoring focus or jumping into a loaded page. */
    fun materializeKey(key: String): View? {
        if (!virtualLayout) return (0 until childCount).map(::getChildAt).firstOrNull { it.tag == key }
        val position = entryPositions[key] ?: return null
        return placeVirtualEntry(position).also { invalidate() }
    }

    fun restoreViewport(top: Int, height: Int, focusKey: String? = null) {
        updateArtworkWindow(top, height)
        focusKey?.let(::materializeKey)
    }

    /** Preload a viewport above and below the visible interval, in grid-local pixels. */
    fun updateArtworkWindow(viewportTop: Int, viewportHeight: Int) {
        artworkViewportTop = viewportTop
        artworkViewportHeight = viewportHeight.coerceAtLeast(0)
        if (virtualLayout) {
            if (measuredWidth > 0) {
                ensureVirtualGeometry(measuredWidth)
                if (syncVirtualWindow(placeNewEntries = true)) invalidate()
            }
        } else applyArtworkWindow()
    }

    private fun applyArtworkWindow() {
        if (artworkViewportHeight == 0 || laidOutTiles == 0) {
            setArtworkRange(0, 0)
            return
        }
        val start = artworkViewportTop.toLong() - artworkViewportHeight
        val end = artworkViewportTop.toLong() + 2L * artworkViewportHeight
        // Exclude rows touching, but not crossing, either end of the interval.
        val bottomMatch = rowBottoms.binarySearch { it.toLong().compareTo(start) }
        val firstRow = if (bottomMatch >= 0) bottomMatch + 1 else -bottomMatch - 1
        val topMatch = rowTops.binarySearch { it.toLong().compareTo(end) }
        val endRow = if (topMatch >= 0) topMatch else -topMatch - 1
        setArtworkRange(
            (firstRow * columns).coerceAtMost(laidOutTiles),
            (endRow * columns).coerceAtMost(laidOutTiles),
        )
    }

    private fun setArtworkRange(first: Int, end: Int) {
        val oldFirst = firstActiveArtworkTile
        val oldEnd = endActiveArtworkTile
        firstActiveArtworkTile = first
        endActiveArtworkTile = end
        // Touch only the symmetric difference between the old and new ranges.
        for (index in oldFirst until minOf(oldEnd, first)) artworkCallbacks[index]?.invoke(false)
        for (index in maxOf(oldFirst, end) until oldEnd) artworkCallbacks[index]?.invoke(false)
        for (index in first until minOf(end, oldFirst)) artworkCallbacks[index]?.invoke(true)
        for (index in maxOf(first, oldEnd) until end) artworkCallbacks[index]?.invoke(true)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (virtualLayout) requestLayout() else applyArtworkWindow()
    }

    override fun onDetachedFromWindow() {
        if (building) android.os.Looper.myQueue().removeIdleHandler(buildWhenIdle)
        building = false
        waiting.clear()
        if (virtualLayout) {
            attachedEntries.forEach { (position, tile) -> entries[position].artwork(tile, false) }
            removeAllViewsInLayout()
            attachedEntries.clear()
            positionsByView.clear()
        } else setArtworkRange(0, 0)
        super.onDetachedFromWindow()
    }

    private fun linkFocus(index: Int) {
        val tile = getChildAt(index)
        val column = index % columns
        val row = index / columns
        val lastRow = (childCount - 1) / columns
        tile.nextFocusLeftId = if (column > 0) getChildAt(index - 1).id else tile.id
        tile.nextFocusRightId = if (column < columns - 1 && index + 1 < childCount) getChildAt(index + 1).id else tile.id
        tile.nextFocusUpId = if (row > 0) getChildAt(index - columns).id else View.NO_ID
        // Preserve the column where it exists; enter a short final row at its last tile.
        tile.nextFocusDownId = if (row < lastRow) getChildAt((index + columns).coerceAtMost(childCount - 1)).id else View.NO_ID
    }

    fun neighbor(tile: View, direction: Int): View? {
        if (virtualLayout) {
            val position = positionsByView[tile] ?: return null
            val column = position % columns
            val target = when (direction) {
                View.FOCUS_LEFT -> if (column > 0) position - 1 else position
                View.FOCUS_RIGHT -> if (column < columns - 1 && position + 1 < entries.size) position + 1 else position
                View.FOCUS_UP -> if (position >= columns) position - columns else return null
                View.FOCUS_DOWN -> if (position / columns < (entries.lastIndex / columns))
                    (position + columns).coerceAtMost(entries.lastIndex) else return null
                else -> return null
            }
            return placeVirtualEntry(target)
        }
        val id = when (direction) {
            View.FOCUS_LEFT -> tile.nextFocusLeftId
            View.FOCUS_RIGHT -> tile.nextFocusRightId
            View.FOCUS_UP -> tile.nextFocusUpId
            View.FOCUS_DOWN -> tile.nextFocusDownId
            else -> View.NO_ID
        }
        return if (id == View.NO_ID) null else tilesById[id]?.takeIf { it.parent === this }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = resolveSize(px(864), widthMeasureSpec)
        if (virtualLayout) {
            ensureVirtualGeometry(width)
            syncVirtualWindow()
            attachedEntries.forEach { (position, tile) -> measureEntry(position, tile) }
            val contentHeight = (rowBottoms.lastOrNull() ?: paddingTop) + paddingBottom
            setMeasuredDimension(width, resolveSize(contentHeight, heightMeasureSpec))
            return
        }
        val gap = px(gapUnits)
        val contentWidth = (width - paddingLeft - paddingRight).coerceAtLeast(0)
        val spaceForTiles = (contentWidth - gap * (columns - 1)).coerceAtLeast(columns)
        val baseWidth = spaceForTiles / columns
        val remainder = spaceForTiles % columns
        rowHeights.clear()
        var height = paddingTop + paddingBottom
        for (start in 0 until childCount step columns) {
            var rowHeight = 0
            for (column in 0 until minOf(columns, childCount - start)) {
                val index = start + column
                val tileWidth = baseWidth + if (column < remainder) 1 else 0
                val tileHeight = art(tileWidth) + px(captionHeights[index])
                getChildAt(index).measure(MeasureSpec.makeMeasureSpec(tileWidth, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(tileHeight, MeasureSpec.EXACTLY))
                rowHeight = maxOf(rowHeight, tileHeight)
            }
            rowHeights += rowHeight
            height += rowHeight
            if (start + columns < childCount) height += px(rowGapUnits)
        }
        setMeasuredDimension(width, resolveSize(height, heightMeasureSpec))
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        if (virtualLayout) {
            ensureVirtualGeometry(right - left)
            syncVirtualWindow()
            attachedEntries.forEach { (position, tile) -> measureAndPlace(position, tile) }
            return
        }
        rowTops.clear()
        rowBottoms.clear()
        var rowTop = paddingTop
        for (start in 0 until childCount step columns) {
            val rowBottom = rowTop + rowHeights[start / columns]
            rowTops += rowTop
            rowBottoms += rowBottom
            var tileLeft = paddingLeft
            for (column in 0 until minOf(columns, childCount - start)) {
                val tile = getChildAt(start + column)
                tile.layout(tileLeft, rowTop, tileLeft + tile.measuredWidth, rowTop + tile.measuredHeight)
                tileLeft += tile.measuredWidth + px(gapUnits)
            }
            rowTop = rowBottom + px(rowGapUnits)
        }
        laidOutTiles = childCount
        applyArtworkWindow()
    }

    private fun ensureVirtualGeometry(width: Int) {
        if (width != geometryWidth) { geometryWidth = width; dirtyRow = 0 }
        val rows = (entries.size + columns - 1) / columns
        if (dirtyRow >= rows) return
        while (rowTops.size > dirtyRow) { rowTops.removeAt(rowTops.lastIndex); rowBottoms.removeAt(rowBottoms.lastIndex) }
        var top = rowBottoms.lastOrNull()?.plus(px(rowGapUnits)) ?: paddingTop
        for (row in dirtyRow until rows) {
            var height = 0
            for (position in row * columns until minOf((row + 1) * columns, entries.size)) {
                height = maxOf(height, art(virtualTileWidth(position)) + px(entries[position].caption))
            }
            rowTops += top
            rowBottoms += top + height
            top += height + px(rowGapUnits)
        }
        dirtyRow = rows
    }

    private fun virtualTileWidth(position: Int): Int {
        val space = (geometryWidth - paddingLeft - paddingRight - px(gapUnits) * (columns - 1)).coerceAtLeast(columns)
        return space / columns + if (position % columns < space % columns) 1 else 0
    }

    private fun syncVirtualWindow(placeNewEntries: Boolean = false): Boolean {
        if (entries.isEmpty() || rowTops.isEmpty()) return false
        val viewport = artworkViewportHeight.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels.coerceAtLeast(px(540))
        val start = artworkViewportTop.toLong() - viewport
        val end = artworkViewportTop.toLong() + viewport * 2L
        val bottomMatch = rowBottoms.binarySearch { it.toLong().compareTo(start) }
        val firstRow = if (bottomMatch >= 0) bottomMatch + 1 else -bottomMatch - 1
        val topMatch = rowTops.binarySearch { it.toLong().compareTo(end) }
        val endRow = if (topMatch >= 0) topMatch else -topMatch - 1
        val first = (firstRow * columns).coerceIn(0, entries.size)
        val limit = (endRow * columns).coerceIn(first, entries.size)
        // Rows on screen now are built at once; the rest of the window waits for idle time.
        val screenTop = artworkViewportTop.toLong()
        val screenBottom = screenTop + viewport
        val screenMatch = rowBottoms.binarySearch { it.toLong().compareTo(screenTop) }
        val screenFirstRow = if (screenMatch >= 0) screenMatch + 1 else -screenMatch - 1
        val screenEndMatch = rowTops.binarySearch { it.toLong().compareTo(screenBottom) }
        val screenEndRow = if (screenEndMatch >= 0) screenEndMatch else -screenEndMatch - 1
        val screenFirst = (screenFirstRow * columns).coerceIn(first, limit)
        val screenLimit = (screenEndRow * columns).coerceIn(screenFirst, limit)
        windowFirst = first
        windowLimit = limit
        var changed = false
        val iterator = attachedEntries.entries.iterator()
        while (iterator.hasNext()) {
            val (position, tile) = iterator.next()
            if (position !in first until limit && !tile.hasFocus()) {
                entries[position].artwork(tile, false)
                positionsByView.remove(tile)
                removeViewInLayout(tile)
                iterator.remove()
                changed = true
            }
        }
        waiting.removeAll { it !in first until limit }
        for (position in first until limit) {
            val existing = attachedEntries[position]
            if (existing == null && position !in screenFirst until screenLimit) {
                waiting += position
                continue
            }
            val tile = existing ?: attachEntry(position).also { changed = true }
            if (placeNewEntries && (tile.width == 0 || tile.height == 0 || tile.isLayoutRequested)) {
                measureAndPlace(position, tile)
                changed = true
            }
        }
        if (waiting.isNotEmpty() && !building && isAttachedToWindow) {
            building = true
            android.os.Looper.myQueue().addIdleHandler(buildWhenIdle)
        }
        // An append can add a Down neighbour to the previous last row.
        if (linkedEntryCount != entries.size) {
            linkedEntryCount = entries.size
            attachedEntries.forEach { (position, tile) -> linkVirtualFocus(position, tile) }
        }
        return changed
    }

    private fun placeVirtualEntry(position: Int): View {
        // D-pad repeats can reach an appended page before Android runs the requested layout.
        val width = geometryWidth.takeIf { it > 0 } ?: measuredWidth.takeIf { it > 0 } ?: px(864)
        ensureVirtualGeometry(width)
        return attachEntry(position).also { measureAndPlace(position, it) }
    }

    private fun attachEntry(position: Int): View {
        attachedEntries[position]?.let { return it }
        val entry = entries[position]
        val tile = entry.create().apply { id = entry.id; tag = entry.key }
        val childIndex = attachedEntries.headMap(position).size
        addViewInLayout(tile, childIndex, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT), true)
        attachedEntries[position] = tile
        positionsByView[tile] = position
        linkVirtualFocus(position, tile)
        entry.artwork(tile, true)
        return tile
    }

    private fun linkVirtualFocus(position: Int, tile: View) {
        val column = position % columns
        tile.nextFocusLeftId = entries[if (column > 0) position - 1 else position].id
        tile.nextFocusRightId = entries[if (column < columns - 1 && position < entries.lastIndex) position + 1 else position].id
        tile.nextFocusUpId = entries.getOrNull(position - columns)?.id ?: View.NO_ID
        tile.nextFocusDownId = if (position / columns < entries.lastIndex / columns)
            entries[(position + columns).coerceAtMost(entries.lastIndex)].id else View.NO_ID
    }

    private fun measureEntry(position: Int, tile: View) {
        val width = virtualTileWidth(position)
        val height = art(width) + px(entries[position].caption)
        if (tile.measuredWidth != width || tile.measuredHeight != height || tile.isLayoutRequested)
            tile.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
    }

    private fun measureAndPlace(position: Int, tile: View) {
        measureEntry(position, tile)
        val column = position % columns
        val space = (geometryWidth - paddingLeft - paddingRight - px(gapUnits) * (columns - 1)).coerceAtLeast(columns)
        val left = paddingLeft + column * (space / columns + px(gapUnits)) + minOf(column, space % columns)
        val top = rowTops[position / columns]
        if (tile.left != left || tile.top != top || tile.width != tile.measuredWidth || tile.height != tile.measuredHeight || tile.isLayoutRequested)
            tile.layout(left, top, left + tile.measuredWidth, top + tile.measuredHeight)
    }
}
