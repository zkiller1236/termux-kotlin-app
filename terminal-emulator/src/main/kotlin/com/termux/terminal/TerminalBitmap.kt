package com.termux.terminal

/**
 * An image shown in the cell grid, currently only created from a [TerminalSixel].
 *
 * The image is cut into cell-sized slices: each covered cell gets a style made by [TextStyle.encodeTerminalBitmap]
 * holding [num] and the slice position, so the slices scroll, get overwritten and are erased exactly like text. The
 * [TerminalBuffer] maps [num] back to this object and frees it once no cell refers to it any more.
 *
 * The pixels are kept as ARGB ints, [width] x [height], both whole multiples of [cellWidth] and [cellHeight] taken at
 * the time the image arrived. The view converts them once into a platform bitmap kept in [renderCache] and may then
 * drop [pixels] to halve the memory held.
 *
 * Ported from official Termux `TerminalBitmap.java` (Matan Ziv-Av, agnostic-apollo), GPLv3.
 */
class TerminalBitmap(
    @JvmField val num: Int,
    pixels: IntArray,
    @JvmField val width: Int,
    @JvmField val height: Int,
    @JvmField val cellWidth: Int,
    @JvmField val cellHeight: Int
) {
    /** The ARGB pixels, row by row; null once the view has converted them into [renderCache]. */
    @Volatile
    @JvmField
    var pixels: IntArray? = pixels

    /** The platform bitmap the view made from [pixels]; opaque to the emulator. */
    @Volatile
    @JvmField
    var renderCache: Any? = null

    /** The memory this image accounts for, in bytes, whichever form it is held in. */
    val byteCount: Long
        get() = width.toLong() * height * 4

    companion object {
        /**
         * The most memory one image may use. 64 MiB is 16 megapixels: a 4K (3840x2160) image fits with room to spare,
         * while the transient decode buffer plus the final copy stays well inside an app's heap.
         */
        const val MAX_BITMAP_BYTES = 64 * 1024 * 1024

        const val MAX_BITMAP_PIXELS = MAX_BITMAP_BYTES / 4

        /**
         * The most memory all images of one [TerminalBuffer] may use together. When a new image would go past it,
         * the oldest images are dropped first, and their cells render as empty.
         */
        const val MAX_TOTAL_BYTES = 192L * 1024 * 1024

        /**
         * Make the bitmap for a decoded [sixel], cropped to [maxColumns] cells wide and padded with transparent pixels
         * to whole cells. Returns null for an empty image or when memory runs out.
         */
        @JvmStatic
        fun fromSixel(num: Int, sixel: TerminalSixel, cellWidth: Int, cellHeight: Int, maxColumns: Int): TerminalBitmap? {
            if (cellWidth <= 0 || cellHeight <= 0 || maxColumns <= 0) return null
            val imageWidth = sixel.width
            val imageHeight = sixel.height
            if (imageWidth <= 0 || imageHeight <= 0) return null

            val columns = minOf(maxColumns, (imageWidth + cellWidth - 1) / cellWidth)
            val rows = (imageHeight + cellHeight - 1) / cellHeight
            val width = columns * cellWidth
            val height = rows * cellHeight
            if (width.toLong() * height > MAX_BITMAP_PIXELS) return null

            val pixels = try {
                sixel.copyPixels(width, height)
            } catch (e: OutOfMemoryError) {
                return null
            }
            return TerminalBitmap(num, pixels, width, height, cellWidth, cellHeight)
        }
    }

    /** The number of cell columns the image covers. */
    val columns: Int
        get() = width / cellWidth

    /** The number of cell rows the image covers. */
    val rows: Int
        get() = height / cellHeight
}
