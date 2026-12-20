package dev.localtype.keyboard

import kotlin.math.abs

internal enum class LandscapeKeyHeight(val percent: Int) {
    SHORTER(80), STANDARD(100), TALLER(120);

    val scale: Float get() = percent / 100f

    companion object {
        fun of(name: String?): LandscapeKeyHeight = entries.firstOrNull { it.name == name } ?: STANDARD
    }
}

internal val KeyboardLayout.Mode.supportsSplit: Boolean
    get() = when (this) {
        KeyboardLayout.Mode.LETTERS, KeyboardLayout.Mode.SYMBOLS, KeyboardLayout.Mode.MORE_SYMBOLS -> true
        KeyboardLayout.Mode.NUMBER, KeyboardLayout.Mode.PHONE, KeyboardLayout.Mode.DATETIME -> false
    }

internal fun fitKeyRowHeight(preferred: Float, available: Float, rowUnits: Float): Float =
    if (rowUnits > 0f) (available / rowUnits).coerceIn(1f, preferred) else preferred

/** The keys on each side of a centered gap. Widths remain in the layout's units until the view measures them. */
internal class SplitKeyRow private constructor(val keys: List<Key>, val splitAt: Int) {
    val leftUnits = keys.take(splitAt).sumOf { it.width.toDouble() }.toFloat()
    val rightUnits = keys.drop(splitAt).sumOf { it.width.toDouble() }.toFloat()

    /** Projects a fraction of the usable view width back into the contiguous row for swipe decoding. */
    fun logicalX(fraction: Float): Float = when {
        fraction < LEFT_END -> fraction / LEFT_END * leftUnits
        fraction > RIGHT_START -> leftUnits + (fraction - RIGHT_START) / LEFT_END * rightUnits
        else -> leftUnits
    }

    companion object {
        const val GAP = .15f
        const val LEFT_END = (1f - GAP) / 2f
        const val RIGHT_START = 1f - LEFT_END

        fun isGap(fraction: Float): Boolean = fraction > LEFT_END && fraction < RIGHT_START

        fun from(row: List<Key>): SplitKeyRow {
            val midpoint = row.sumOf { it.width.toDouble() }.toFloat() / 2f
            val space = row.indexOfFirst { it.action == KeyAction.Space }
            if (space >= 0) {
                val key = row[space]
                val before = row.take(space).sumOf { it.width.toDouble() }.toFloat()
                val left = (midpoint - before).coerceIn(key.width / 4f, key.width * 3f / 4f)
                // Some bottom rows also fit a voice, language or non-joiner key.
                val halves = listOf(key.copy(width = left.coerceAtLeast(.75f)),
                    key.copy(width = (key.width - left).coerceAtLeast(.75f)))
                return SplitKeyRow(row.take(space) + halves + row.drop(space + 1), space + 1)
            }
            var used = 0f
            val boundaries = row.dropLast(1).map { key ->
                used += key.width
                used
            }
            // Keep a key centered on the seam on the left, as with G on QWERTY.
            val closest = boundaries.indices.reversed().minBy { abs(boundaries[it] - midpoint) }
            return SplitKeyRow(row, closest + 1)
        }
    }
}
