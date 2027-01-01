package app.shuno.voice.bubble

/**
 * Pure-Kotlin floating button positioning & keyboard-avoidance geometry (Section 9.5).
 * No Android framework dependencies so every edge case is unit-tested on JVM.
 */
data class IntBox(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width: Int get() = (right - left).coerceAtLeast(0)
    val height: Int get() = (bottom - top).coerceAtLeast(0)
    val isEmpty: Boolean get() = width <= 0 || height <= 0

    fun withTop(newTop: Int): IntBox = IntBox(left, newTop, right, newTop + height)

    fun intersects(other: IntBox): Boolean {
        if (isEmpty || other.isEmpty) return false
        return left < other.right && right > other.left && top < other.bottom && bottom > other.top
    }
}

data class IntPos(val x: Int, val y: Int)

object BubblePositioner {

    /**
     * Computes where the bubble should be drawn without ever modifying the user's saved `userPos`.
     * - Moves above `ime` (keyboard) with `marginPx` clearance if `userPos` intersects it.
     * - Also moves above `focusedBox` if `ime` is visible and `focusedBox` sits directly above `ime`
     *   and overlaps the bubble (Design F2: stay clear of the focused text box).
     * - When `fallbackTop55Only` is true (Accessibility OFF), clamps to top 55% of `safe` height.
     */
    fun targetPosition(
        userPos: IntBox,
        ime: IntBox?,
        focusedBox: IntBox? = null,
        safe: IntBox,
        marginPx: Int,
        fallbackTop55Only: Boolean = false,
    ): IntPos {
        val effectiveSafe = if (fallbackTop55Only) {
            val maxBottom = safe.top + ((safe.height * 0.55f).toInt()).coerceAtLeast(userPos.height)
            IntBox(safe.left, safe.top, safe.right, maxBottom.coerceAtMost(safe.bottom))
        } else {
            safe
        }

        if (ime == null || ime.isEmpty) {
            return clamp(userPos, effectiveSafe)
        }

        var blockedTop = ime.top - marginPx
        val blocked = IntBox(ime.left, blockedTop, ime.right, ime.bottom)
        if (!userPos.intersects(blocked)) {
            return clamp(userPos, effectiveSafe)
        }

        var candidate = userPos.withTop(blockedTop - userPos.height)

        // Also clear focused text box if it sits right above the keyboard and overlaps the candidate
        if (focusedBox != null && !focusedBox.isEmpty) {
            val boxGuard = IntBox(
                focusedBox.left,
                focusedBox.top - marginPx,
                focusedBox.right,
                focusedBox.bottom,
            )
            if (candidate.intersects(boxGuard)) {
                candidate = candidate.withTop(focusedBox.top - marginPx - userPos.height)
            }
        }

        return clamp(candidate, effectiveSafe)
    }

    /**
     * Converts saved `(sideRight, yFraction)` into a concrete `IntBox` for the current screen/safe area.
     */
    fun boxFromNormalized(
        sideRight: Boolean,
        yFraction: Float,
        bubbleWidth: Int,
        bubbleHeight: Int,
        safe: IntBox,
        edgeMarginPx: Int,
    ): IntBox {
        val x = if (sideRight) {
            (safe.right - edgeMarginPx - bubbleWidth).coerceAtLeast(safe.left)
        } else {
            (safe.left + edgeMarginPx).coerceAtMost(safe.right - bubbleWidth)
        }
        val usableH = (safe.height - bubbleHeight).coerceAtLeast(0)
        val y = safe.top + (usableH * yFraction.coerceIn(0f, 1f)).toInt()
        return IntBox(x, y, x + bubbleWidth, y + bubbleHeight)
    }

    /**
     * Snaps a dragged x/y to the nearest screen edge and returns `(sideRight, yFraction)`.
     */
    fun snapToEdge(
        centerX: Int,
        topY: Int,
        bubbleHeight: Int,
        safe: IntBox,
    ): Pair<Boolean, Float> {
        val midX = (safe.left + safe.right) / 2
        val sideRight = centerX >= midX
        val usableH = (safe.height - bubbleHeight).coerceAtLeast(1)
        val yFraction = ((topY - safe.top).toFloat() / usableH.toFloat()).coerceIn(0f, 1f)
        return sideRight to yFraction
    }

    fun clamp(box: IntBox, safe: IntBox): IntPos {
        val maxX = (safe.right - box.width).coerceAtLeast(safe.left)
        val maxY = (safe.bottom - box.height).coerceAtLeast(safe.top)
        return IntPos(
            x = box.left.coerceIn(safe.left, maxX),
            y = box.top.coerceIn(safe.top, maxY),
        )
    }
}
