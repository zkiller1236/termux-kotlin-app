package com.termux.terminal

/**
 * A stored kitty image: the pixel data a client sent with the kitty graphics protocol, looked up by [id] (or by
 * [number], newest first). It is shown by placements: [TerminalBitmap]s in the cell grid, or virtual placements that
 * Unicode placeholder cells ([KittyPlaceholder]) refer to.
 */
class KittyImage(
    @JvmField val id: Long,
    @JvmField val number: Long,
    @JvmField val image: TerminalImage
) {
    /** Virtual placements made with `U=1`, by placement id: columns and rows, 0 meaning "the natural size". */
    @JvmField
    val virtualPlacements = LinkedHashMap<Long, IntArray>()

    /** The virtual placement [placementId] refers to, or any one if it is 0. */
    fun virtualPlacement(placementId: Long): IntArray? =
        if (placementId != 0L) virtualPlacements[placementId] else virtualPlacements.values.firstOrNull()

    val byteCount: Long
        get() = image.byteCount

    companion object {
        /**
         * Fit [imageWidth] x [imageHeight] pixels into a box of [columns] x [rows] cells of [cellWidth] x
         * [cellHeight] pixels, keeping the aspect ratio and centring the image, as kitty does. Writes the image box
         * into [out] in cells: left, top, width, height.
         */
        @JvmStatic
        fun fit(
            imageWidth: Int, imageHeight: Int, columns: Int, rows: Int, cellWidth: Int, cellHeight: Int, out: FloatArray
        ) {
            val boxWidthPx = columns.toFloat() * cellWidth
            val boxHeightPx = rows.toFloat() * cellHeight
            val scale = minOf(boxWidthPx / maxOf(1, imageWidth), boxHeightPx / maxOf(1, imageHeight))
            val width = imageWidth * scale / cellWidth
            val height = imageHeight * scale / cellHeight
            out[0] = (columns - width) / 2
            out[1] = (rows - height) / 2
            out[2] = width
            out[3] = height
        }
    }
}

/**
 * Unicode placeholders of the kitty graphics protocol: a cell holding [PLACEHOLDER] shows a piece of an image instead
 * of a glyph. The image id is the cell's foreground colour (24-bit, or a 256-colour index), its high byte an
 * optional third diacritic; the first two diacritics give the row and column of the piece. Missing values are taken
 * from the placeholder cell to the left.
 */
object KittyPlaceholder {
    const val PLACEHOLDER = 0x10EEEE

    /** kitty's `gen/rowcolumn-diacritics.txt`, in order: the diacritic at index n stands for the number n. */
    private val DIACRITICS = intArrayOf(
            0x305, 0x30D, 0x30E, 0x310, 0x312, 0x33D, 0x33E, 0x33F, 0x346, 0x34A,
            0x34B, 0x34C, 0x350, 0x351, 0x352, 0x357, 0x35B, 0x363, 0x364, 0x365,
            0x366, 0x367, 0x368, 0x369, 0x36A, 0x36B, 0x36C, 0x36D, 0x36E, 0x36F,
            0x483, 0x484, 0x485, 0x486, 0x487, 0x592, 0x593, 0x594, 0x595, 0x597,
            0x598, 0x599, 0x59C, 0x59D, 0x59E, 0x59F, 0x5A0, 0x5A1, 0x5A8, 0x5A9,
            0x5AB, 0x5AC, 0x5AF, 0x5C4, 0x610, 0x611, 0x612, 0x613, 0x614, 0x615,
            0x616, 0x617, 0x657, 0x658, 0x659, 0x65A, 0x65B, 0x65D, 0x65E, 0x6D6,
            0x6D7, 0x6D8, 0x6D9, 0x6DA, 0x6DB, 0x6DC, 0x6DF, 0x6E0, 0x6E1, 0x6E2,
            0x6E4, 0x6E7, 0x6E8, 0x6EB, 0x6EC, 0x730, 0x732, 0x733, 0x735, 0x736,
            0x73A, 0x73D, 0x73F, 0x740, 0x741, 0x743, 0x745, 0x747, 0x749, 0x74A,
            0x7EB, 0x7EC, 0x7ED, 0x7EE, 0x7EF, 0x7F0, 0x7F1, 0x7F3, 0x816, 0x817,
            0x818, 0x819, 0x81B, 0x81C, 0x81D, 0x81E, 0x81F, 0x820, 0x821, 0x822,
            0x823, 0x825, 0x826, 0x827, 0x829, 0x82A, 0x82B, 0x82C, 0x82D, 0x951,
            0x953, 0x954, 0xF82, 0xF83, 0xF86, 0xF87, 0x135D, 0x135E, 0x135F, 0x17DD,
            0x193A, 0x1A17, 0x1A75, 0x1A76, 0x1A77, 0x1A78, 0x1A79, 0x1A7A, 0x1A7B, 0x1A7C,
            0x1B6B, 0x1B6D, 0x1B6E, 0x1B6F, 0x1B70, 0x1B71, 0x1B72, 0x1B73, 0x1CD0, 0x1CD1,
            0x1CD2, 0x1CDA, 0x1CDB, 0x1CE0, 0x1DC0, 0x1DC1, 0x1DC3, 0x1DC4, 0x1DC5, 0x1DC6,
            0x1DC7, 0x1DC8, 0x1DC9, 0x1DCB, 0x1DCC, 0x1DD1, 0x1DD2, 0x1DD3, 0x1DD4, 0x1DD5,
            0x1DD6, 0x1DD7, 0x1DD8, 0x1DD9, 0x1DDA, 0x1DDB, 0x1DDC, 0x1DDD, 0x1DDE, 0x1DDF,
            0x1DE0, 0x1DE1, 0x1DE2, 0x1DE3, 0x1DE4, 0x1DE5, 0x1DE6, 0x1DFE, 0x20D0, 0x20D1,
            0x20D4, 0x20D5, 0x20D6, 0x20D7, 0x20DB, 0x20DC, 0x20E1, 0x20E7, 0x20E9, 0x20F0,
            0x2CEF, 0x2CF0, 0x2CF1, 0x2DE0, 0x2DE1, 0x2DE2, 0x2DE3, 0x2DE4, 0x2DE5, 0x2DE6,
            0x2DE7, 0x2DE8, 0x2DE9, 0x2DEA, 0x2DEB, 0x2DEC, 0x2DED, 0x2DEE, 0x2DEF, 0x2DF0,
            0x2DF1, 0x2DF2, 0x2DF3, 0x2DF4, 0x2DF5, 0x2DF6, 0x2DF7, 0x2DF8, 0x2DF9, 0x2DFA,
            0x2DFB, 0x2DFC, 0x2DFD, 0x2DFE, 0x2DFF, 0xA66F, 0xA67C, 0xA67D, 0xA6F0, 0xA6F1,
            0xA8E0, 0xA8E1, 0xA8E2, 0xA8E3, 0xA8E4, 0xA8E5, 0xA8E6, 0xA8E7, 0xA8E8, 0xA8E9,
            0xA8EA, 0xA8EB, 0xA8EC, 0xA8ED, 0xA8EE, 0xA8EF, 0xA8F0, 0xA8F1, 0xAAB0, 0xAAB2,
            0xAAB3, 0xAAB7, 0xAAB8, 0xAABE, 0xAABF, 0xAAC1, 0xFE20, 0xFE21, 0xFE22, 0xFE23,
            0xFE24, 0xFE25, 0xFE26, 0x10A0F, 0x10A38, 0x1D185, 0x1D186, 0x1D187, 0x1D188, 0x1D189,
            0x1D1AA, 0x1D1AB, 0x1D1AC, 0x1D1AD, 0x1D242, 0x1D243, 0x1D244
    )

    /** The number a row/column diacritic stands for, or -1 if [codePoint] is not one. */
    @JvmStatic
    fun diacriticValue(codePoint: Int): Int {
        val index = java.util.Arrays.binarySearch(DIACRITICS, codePoint)
        return if (index >= 0) index else -1
    }

    /**
     * Decode the placeholder cells of [row]. For each column below [columns] holding a placeholder, sets [ids] to
     * the image id (0 if the colour gives none), [imageRows] and [imageColumns] to the piece of the image it shows;
     * other columns get id -1. Returns false if the row has no placeholder.
     */
    @JvmStatic
    fun resolveRow(row: TerminalRow, columns: Int, ids: LongArray, imageRows: IntArray, imageColumns: IntArray): Boolean {
        val text = row.mText
        val used = row.spaceUsed
        var found = false
        var column = 0
        var index = 0
        var previousColor = 0
        var previousRow = -1
        var previousColumn = -1
        var previousMsb = 0
        var previousValid = false
        while (column < columns && index < used) {
            val codePoint = Character.codePointAt(text, index)
            index += Character.charCount(codePoint)
            val width = WcWidth.width(codePoint)
            // Collect the combining marks that follow the base character.
            var marks = 0
            val values = IntArray(3)
            while (index < used) {
                val mark = Character.codePointAt(text, index)
                if (WcWidth.width(mark) > 0) break
                index += Character.charCount(mark)
                if (marks < 3) values[marks] = diacriticValue(mark)
                marks++
            }
            if (codePoint != PLACEHOLDER) {
                ids[column] = -1
                previousValid = false
            } else {
                found = true
                val color = TextStyle.decodeForeColor(row.getStyle(column))
                val low = when {
                    (color and 0xff000000.toInt()) == 0xff000000.toInt() -> (color and 0xffffff).toLong()
                    color in 0..255 -> color.toLong()
                    else -> 0L
                }
                val sameAsLeft = previousValid && previousColor == color
                var imageRow = if (marks >= 1) values[0] else -1
                var imageColumn = if (marks >= 2) values[1] else -1
                var msb = if (marks >= 3) values[2] else -1
                if (imageRow < 0) imageRow = if (sameAsLeft) previousRow else 0
                if (imageColumn < 0) {
                    imageColumn = if (sameAsLeft && previousRow == imageRow) previousColumn + 1 else 0
                }
                if (msb < 0) {
                    msb = if (sameAsLeft && previousRow == imageRow && previousColumn == imageColumn - 1) previousMsb else 0
                }
                ids[column] = if (low == 0L) 0L else (msb.toLong() shl 24) or low
                imageRows[column] = imageRow
                imageColumns[column] = imageColumn
                previousColor = color
                previousRow = imageRow
                previousColumn = imageColumn
                previousMsb = msb
                previousValid = true
            }
            if (width == 2 && column + 1 < columns) ids[column + 1] = -1
            column += maxOf(1, width)
        }
        while (column < columns) ids[column++] = -1
        return found
    }
}
