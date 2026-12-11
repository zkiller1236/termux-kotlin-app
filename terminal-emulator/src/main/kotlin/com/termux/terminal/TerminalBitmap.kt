package com.termux.terminal

/**
 * One placement of an image in the cell grid: a sixel image, or one placement of a [KittyImage].
 *
 * The placement covers [columns] x [rows] cells. Each covered cell gets a style made by
 * [TextStyle.encodeTerminalBitmap] holding [num] and the slice position, so the slices scroll, get overwritten and are
 * erased exactly like text. The [TerminalBuffer] maps [num] back to this object and frees it once no cell refers to
 * it any more.
 *
 * The source rectangle [srcX], [srcY], [srcWidth], [srcHeight] (pixels of [image]) is drawn stretched into the box
 * [boxX], [boxY], [boxWidth], [boxHeight], measured in cells from the top-left cell of the placement. The box may be
 * smaller than the cells (an image ending inside a cell, or a letterboxed image); cells outside it stay empty. See
 * [sliceRects].
 *
 * Ported in part from official Termux `TerminalBitmap.java` (Matan Ziv-Av, agnostic-apollo), GPLv3.
 */
class TerminalBitmap(
    @JvmField val num: Int,
    @JvmField val image: TerminalImage,
    @JvmField val srcX: Int,
    @JvmField val srcY: Int,
    @JvmField val srcWidth: Int,
    @JvmField val srcHeight: Int,
    @JvmField val columns: Int,
    @JvmField val rows: Int,
    @JvmField val boxX: Float,
    @JvmField val boxY: Float,
    @JvmField val boxWidth: Float,
    @JvmField val boxHeight: Float,
    /** If this placement owns [image] (sixel), so its memory is counted here; a kitty image is counted by its store. */
    @JvmField val ownsImage: Boolean,
    /** The kitty image id this placement shows, 0 for sixel. */
    @JvmField val kittyImageId: Long = 0,
    /** The kitty placement id, 0 if none was given. */
    @JvmField val kittyPlacementId: Long = 0
) {
    /**
     * What each slice of this placement is drawn over, by [sliceKey]: the style of the slice that was in the cell
     * before, which the renderer draws first. Only kept where this placement does not fully hide it.
     */
    @JvmField
    var underlays: HashMap<Int, Long>? = null

    /** The slice style under this placement's slice ([x], [y]), or 0 if none. */
    fun underlay(x: Int, y: Int): Long = underlays?.get(sliceKey(x, y)) ?: 0L

    fun setUnderlay(x: Int, y: Int, style: Long) {
        if (style == 0L) {
            underlays?.remove(sliceKey(x, y))
        } else {
            (underlays ?: HashMap<Int, Long>().also { underlays = it })[sliceKey(x, y)] = style
        }
    }

    /** The width of the image in pixels. */
    val width: Int
        get() = image.width

    /** The height of the image in pixels. */
    val height: Int
        get() = image.height

    /** The memory this placement accounts for, in bytes. */
    val byteCount: Long
        get() = if (ownsImage) image.byteCount else 0L

    /** See [sliceRects]: the slice of this placement at cell ([x], [y]). */
    fun sliceRects(x: Int, y: Int, out: FloatArray): Boolean =
        sliceRects(srcX, srcY, srcWidth, srcHeight, boxX, boxY, boxWidth, boxHeight, x, y, out)

    companion object {
        /** How many images may be stacked in one cell; deeper ones are dropped. */
        const val MAX_LAYERS = 8

        @JvmStatic
        fun sliceKey(x: Int, y: Int): Int = (y shl 12) or x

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
         * Where cell ([x], [y]) of a placement draws: the source rectangle ([srcX], [srcY], [srcWidth], [srcHeight])
         * is stretched over the box ([boxX], [boxY], [boxWidth], [boxHeight]) given in cells. Writes into [out] the
         * part of the cell to draw, as fractions of the cell (left, top, right, bottom in 0..1), then the source
         * rectangle in pixels (left, top, right, bottom). Returns false if the box does not touch the cell.
         */
        @JvmStatic
        fun sliceRects(
            srcX: Int, srcY: Int, srcWidth: Int, srcHeight: Int,
            boxX: Float, boxY: Float, boxWidth: Float, boxHeight: Float,
            x: Int, y: Int, out: FloatArray
        ): Boolean {
            if (srcWidth <= 0 || srcHeight <= 0 || boxWidth <= 0f || boxHeight <= 0f) return false
            val left = maxOf(x.toFloat(), boxX)
            val top = maxOf(y.toFloat(), boxY)
            val right = minOf(x + 1f, boxX + boxWidth)
            val bottom = minOf(y + 1f, boxY + boxHeight)
            if (right <= left || bottom <= top) return false
            out[0] = left - x
            out[1] = top - y
            out[2] = right - x
            out[3] = bottom - y
            val scaleX = srcWidth / boxWidth
            val scaleY = srcHeight / boxHeight
            out[4] = srcX + (left - boxX) * scaleX
            out[5] = srcY + (top - boxY) * scaleY
            out[6] = srcX + (right - boxX) * scaleX
            out[7] = srcY + (bottom - boxY) * scaleY
            return true
        }

        /**
         * Make the placement for a decoded [sixel] at 1:1 scale, cropped to [maxColumns] cells wide and padded with
         * transparent pixels to whole cells. Returns null for an empty image or when memory runs out.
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
            return TerminalBitmap(
                num, TerminalImage(pixels, width, height), 0, 0, width, height, columns, rows,
                0f, 0f, columns.toFloat(), rows.toFloat(), ownsImage = true
            )
        }
    }
}
