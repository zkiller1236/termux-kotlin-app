package com.termux.terminal

/**
 * Encodes effects, foreground and background colors into a 64 bit long, which are stored for each cell in a terminal
 * row in [TerminalRow.mStyle].
 *
 * The bit layout is:
 * - 16 flags (11 currently used for text, bit 15 marks a [TerminalBitmap] slice).
 * - 24 for foreground color (only 9 first bits if a color index).
 * - 24 for background color (only 9 first bits if a color index).
 */
object TextStyle {

    const val CHARACTER_ATTRIBUTE_BOLD = 1
    const val CHARACTER_ATTRIBUTE_ITALIC = 1 shl 1
    const val CHARACTER_ATTRIBUTE_UNDERLINE = 1 shl 2
    const val CHARACTER_ATTRIBUTE_BLINK = 1 shl 3
    const val CHARACTER_ATTRIBUTE_INVERSE = 1 shl 4
    const val CHARACTER_ATTRIBUTE_INVISIBLE = 1 shl 5
    const val CHARACTER_ATTRIBUTE_STRIKETHROUGH = 1 shl 6
    /**
     * The selective erase control functions (DECSED and DECSEL) can only erase characters defined as erasable.
     *
     * This bit is set if DECSCA (Select Character Protection Attribute) has been used to define the characters that
     * come after it as erasable from the screen.
     */
    const val CHARACTER_ATTRIBUTE_PROTECTED = 1 shl 7
    /** Dim colors. Also known as faint or half intensity. */
    const val CHARACTER_ATTRIBUTE_DIM = 1 shl 8
    /** If true (24-bit) color is used for the cell for foreground. */
    private const val CHARACTER_ATTRIBUTE_TRUECOLOR_FOREGROUND = 1 shl 9
    /** If true (24-bit) color is used for the cell for foreground. */
    private const val CHARACTER_ATTRIBUTE_TRUECOLOR_BACKGROUND = 1 shl 10

    const val COLOR_INDEX_FOREGROUND = 256
    const val COLOR_INDEX_BACKGROUND = 257
    const val COLOR_INDEX_CURSOR = 258

    /** The 256 standard color entries and the three special (foreground, background and cursor) ones. */
    const val NUM_INDEXED_COLORS = 259

    /** Normal foreground and background colors and no effects. */
    @JvmField
    val NORMAL = encode(COLOR_INDEX_FOREGROUND, COLOR_INDEX_BACKGROUND, 0)

    @JvmStatic
    fun encode(foreColor: Int, backColor: Int, effect: Int): Long {
        var result = (effect and 0b111111111).toLong()
        if ((0xff000000.toInt() and foreColor) == 0xff000000.toInt()) {
            // 24-bit color.
            result = result or CHARACTER_ATTRIBUTE_TRUECOLOR_FOREGROUND.toLong() or ((foreColor.toLong() and 0x00ffffffL) shl 40)
        } else {
            // Indexed color.
            result = result or ((foreColor.toLong() and 0b111111111L) shl 40)
        }
        if ((0xff000000.toInt() and backColor) == 0xff000000.toInt()) {
            // 24-bit color.
            result = result or CHARACTER_ATTRIBUTE_TRUECOLOR_BACKGROUND.toLong() or ((backColor.toLong() and 0x00ffffffL) shl 16)
        } else {
            // Indexed color.
            result = result or ((backColor.toLong() and 0b111111111L) shl 16)
        }
        return result
    }

    @JvmStatic
    fun decodeForeColor(style: Long): Int {
        return if ((style and CHARACTER_ATTRIBUTE_TRUECOLOR_FOREGROUND.toLong()) == 0L) {
            ((style ushr 40) and 0b111111111L).toInt()
        } else {
            0xff000000.toInt() or ((style ushr 40) and 0x00ffffffL).toInt()
        }
    }

    @JvmStatic
    fun decodeBackColor(style: Long): Int {
        return if ((style and CHARACTER_ATTRIBUTE_TRUECOLOR_BACKGROUND.toLong()) == 0L) {
            ((style ushr 16) and 0b111111111L).toInt()
        } else {
            0xff000000.toInt() or ((style ushr 16) and 0x00ffffffL).toInt()
        }
    }

    @JvmStatic
    fun decodeEffect(style: Long): Int {
        return (style and 0b11111111111L).toInt()
    }

    /**
     * If set, the cell is one cell-sized slice of a [TerminalBitmap] (a sixel image), not text. The other bits are
     * then not colors but the slice address: bitmap number in bits 16-31, slice row in bits 32-43 and slice column in
     * bits 48-59. See [encodeTerminalBitmap].
     */
    const val TERMINAL_BITMAP = 1 shl 15

    private const val TERMINAL_BITMAP_MAX_SLICE = 0xfff

    /** The highest bitmap number that fits in a style. */
    const val TERMINAL_BITMAP_MAX_NUM = 0xffff

    @JvmStatic
    fun encodeTerminalBitmap(num: Int, x: Int, y: Int): Long {
        return ((x.toLong() and TERMINAL_BITMAP_MAX_SLICE.toLong()) shl 48) or
            ((y.toLong() and TERMINAL_BITMAP_MAX_SLICE.toLong()) shl 32) or
            ((num.toLong() and TERMINAL_BITMAP_MAX_NUM.toLong()) shl 16) or
            TERMINAL_BITMAP.toLong()
    }

    @JvmStatic
    fun isTerminalBitmap(style: Long): Boolean = (style and TERMINAL_BITMAP.toLong()) != 0L

    /** The bitmap number of a bitmap slice, or -1 if [style] is not a bitmap slice. */
    @JvmStatic
    fun getTerminalBitmapNum(style: Long): Int =
        if (isTerminalBitmap(style)) ((style ushr 16) and TERMINAL_BITMAP_MAX_NUM.toLong()).toInt() else -1

    /** The slice column inside its bitmap, or -1 if [style] is not a bitmap slice. */
    @JvmStatic
    fun getTerminalBitmapX(style: Long): Int =
        if (isTerminalBitmap(style)) ((style ushr 48) and TERMINAL_BITMAP_MAX_SLICE.toLong()).toInt() else -1

    /** The slice row inside its bitmap, or -1 if [style] is not a bitmap slice. */
    @JvmStatic
    fun getTerminalBitmapY(style: Long): Int =
        if (isTerminalBitmap(style)) ((style ushr 32) and TERMINAL_BITMAP_MAX_SLICE.toLong()).toInt() else -1
}
