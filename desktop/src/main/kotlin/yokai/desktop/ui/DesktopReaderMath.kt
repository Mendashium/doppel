package yokai.desktop.ui

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Pure helper calculations for Long Strip scroll fraction persistence, restore,
 * memory windowing, and end-of-chapter read detection.
 */
object DesktopReaderMath {

    fun computeOffsetFraction(scrollOffsetPx: Int, renderedHeightPx: Int): Float {
        if (renderedHeightPx <= 0) return 0f
        return (scrollOffsetPx.toFloat() / renderedHeightPx.toFloat()).coerceIn(0f, 1f)
    }

    fun computeRestoreOffsetPx(offsetFraction: Float, renderedHeightPx: Int): Int {
        if (renderedHeightPx <= 0) return 0
        val clampedFraction = offsetFraction.coerceIn(0f, 1f)
        val raw = (clampedFraction * renderedHeightPx.toFloat()).roundToInt()
        return raw.coerceIn(0, (renderedHeightPx - 1).coerceAtLeast(0))
    }

    fun computePrefetchWindow(
        visibleRange: IntRange,
        totalPages: Int,
        beforeCount: Int = 2,
        afterCount: Int = 3,
    ): IntRange {
        if (totalPages <= 0 || visibleRange.isEmpty()) return IntRange.EMPTY
        val start = (visibleRange.first - beforeCount).coerceIn(0, totalPages - 1)
        val end = (visibleRange.last + afterCount).coerceIn(start, totalPages - 1)
        return start..end
    }

    fun selectEvictionIndices(
        loadedIndices: Set<Int>,
        visibleRange: IntRange,
        keepMargin: Int = 3,
        maxCached: Int = 12,
    ): List<Int> {
        if (loadedIndices.isEmpty()) return emptyList()
        if (visibleRange.isEmpty()) return emptyList()

        val keepStart = visibleRange.first - keepMargin
        val keepEnd = visibleRange.last + keepMargin
        val outOfWindow = loadedIndices.filter { it < keepStart || it > keepEnd }
        val remainingCount = loadedIndices.size - outOfWindow.size
        if (remainingCount <= maxCached) {
            return outOfWindow
        }

        val center = (visibleRange.first + visibleRange.last) / 2
        val extraToDrop = loadedIndices
            .filter { it in keepStart..keepEnd }
            .sortedByDescending { abs(it - center) }
            .take(remainingCount - maxCached)
        return outOfWindow + extraToDrop
    }

    fun isLongStripAtEnd(
        lastPageIndex: Int,
        lastVisibleIndex: Int?,
        lastVisibleBottomPx: Int?,
        viewportBottomPx: Int,
        canScrollForward: Boolean,
    ): Boolean {
        if (lastPageIndex < 0 || lastVisibleIndex == null || lastVisibleIndex < lastPageIndex) {
            return false
        }
        if (!canScrollForward) return true
        return lastVisibleBottomPx != null && lastVisibleBottomPx <= viewportBottomPx + 8
    }
}
