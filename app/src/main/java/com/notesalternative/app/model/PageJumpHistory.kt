package com.notesalternative.app.model

import kotlin.math.abs

/**
 * Pure JVM-testable return-jump tracker powering the floating `↩ p.X` quick-return pill.
 *
 * Records an origin anchor ONLY when the user makes a non-sequential jump (e.g., Search hit,
 * Outline heading, Bookmark, Page Overview jump, Go-to-Page dialog, or skipping > 1 page).
 * Normal sequential page flips (`±1`) never create noise, and walking manually back onto the
 * origin page automatically clears the pill. Tapping the pill restores the exact origin page
 * (and continuous vertical scroll offset) while flipping the pill to the page you just left so
 * you can bounce back-and-forth (e.g., formula sheet p.1 <-> active problem p.12) in 1 tap.
 */
class PageJumpHistory {

    data class JumpAnchor(
        val pageIndex: Int,
        val scrollOffsetY: Float = 0f,
        val isContinuous: Boolean = false,
    )

    var activeReturnAnchor: JumpAnchor? = null
        private set

    fun recordJump(
        from: JumpAnchor,
        toPageIndex: Int,
        explicitNonSequentialJump: Boolean = false,
    ): Boolean {
        if (from.pageIndex < 0 || toPageIndex < 0) return false
        if (from.pageIndex == toPageIndex) return false

        val isNonSequential = explicitNonSequentialJump || abs(toPageIndex - from.pageIndex) > 1
        if (isNonSequential) {
            activeReturnAnchor = from
            return true
        }

        // Sequential ±1 page flip: if the user arrived back on the saved origin page, clear it.
        if (activeReturnAnchor?.pageIndex == toPageIndex) {
            activeReturnAnchor = null
        }
        return false
    }

    /**
     * Consumes the active return anchor so the caller can navigate back to it.
     * When [allowToggleBounce] is true and [current] is on a different page than the target,
     * swaps [activeReturnAnchor] to [current] so the user can bounce back in 1 tap.
     */
    fun consumeJumpBack(
        current: JumpAnchor,
        allowToggleBounce: Boolean = true,
    ): JumpAnchor? {
        val target = activeReturnAnchor ?: return null
        activeReturnAnchor = if (allowToggleBounce && current.pageIndex >= 0 && current.pageIndex != target.pageIndex) {
            current
        } else {
            null
        }
        return target
    }

    fun onPageInsertedAt(insertedIndex: Int, newPageCount: Int) {
        val cur = activeReturnAnchor ?: return
        if (newPageCount <= 1) {
            activeReturnAnchor = null
            return
        }
        val shiftedIdx = if (insertedIndex <= cur.pageIndex) {
            (cur.pageIndex + 1).coerceIn(0, newPageCount - 1)
        } else {
            cur.pageIndex.coerceIn(0, newPageCount - 1)
        }
        activeReturnAnchor = cur.copy(pageIndex = shiftedIdx)
    }

    fun onPageCountChanged(newPageCount: Int) {
        val cur = activeReturnAnchor ?: return
        if (newPageCount <= 1 || cur.pageIndex !in 0 until newPageCount) {
            activeReturnAnchor = null
        }
    }

    fun dismiss() {
        activeReturnAnchor = null
    }

    fun clear() {
        activeReturnAnchor = null
    }

    fun formatPillLabel(currentPageIndex: Int = -1): String? {
        val anchor = activeReturnAnchor ?: return null
        if (currentPageIndex >= 0 && anchor.pageIndex == currentPageIndex) return null
        return "\u21A9 p.${anchor.pageIndex + 1}"
    }
}
