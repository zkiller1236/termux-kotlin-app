package com.termux.terminal

/**
 * A streaming decoder for one sixel image, the data part of `DCS P1 ; P2 ; P3 q <sixel data> ST`.
 *
 * The [TerminalEmulator] feeds every byte between `q` and the string terminator to [feed] as it arrives, so an
 * image of any length is decoded without buffering its text. Pixels are written into a plain ARGB [IntArray] that
 * grows as the image grows, which keeps this class free of `android.graphics` and testable on the JVM; the view
 * turns the finished [TerminalBitmap] into an Android bitmap when it first draws it.
 *
 * Unset pixels stay transparent (the `P2` background selector is not honoured), as in official Termux.
 *
 * - https://vt100.net/docs/vt3xx-gp/chapter14.html
 * - https://en.wikipedia.org/wiki/Sixel
 *
 * Ported from official Termux `TerminalSixel.java` (Matan Ziv-Av, agnostic-apollo), GPLv3, reworked from a
 * per-command string parser into a per-byte state machine.
 */
class TerminalSixel(
    /** The most pixels the image may have; decoding is abandoned past it. */
    private val maxPixels: Int = TerminalBitmap.MAX_BITMAP_PIXELS
) {

    companion object {
        /** A sixel is six vertical pixels. */
        const val SIXEL_LINE_LEN = 6

        /** The largest accepted Graphics Repeat Introducer count; bigger counts are clamped to it. */
        const val MAX_REPEAT = 8192

        /** The number of color registers, also reported to `XTSMGRAPHICS` queries. */
        const val COLOR_REGISTERS = 256

        /** The VT340 default color map for the first 16 registers. */
        private val INITIAL_COLOR_MAP = intArrayOf(
            0xFF000000.toInt(), 0xFF3333CC.toInt(), 0xFFCC2323.toInt(), 0xFF33CC33.toInt(),
            0xFFCC33CC.toInt(), 0xFF33CCCC.toInt(), 0xFFCCCC33.toInt(), 0xFF777777.toInt(),
            0xFF444444.toInt(), 0xFF565699.toInt(), 0xFF994444.toInt(), 0xFF569956.toInt(),
            0xFF995699.toInt(), 0xFF569999.toInt(), 0xFF999956.toInt(), 0xFFCCCCCC.toInt()
        )

        private const val STATE_DATA = 0
        private const val STATE_COLOR = 1
        private const val STATE_REPEAT = 2
        private const val STATE_RASTER = 3

        private const val MAX_PARAMS = 5
        private const val MAX_PARAM_VALUE = 1_000_000
    }

    /** The pixel buffer, [capacityWidth] wide (its row stride) and [capacityHeight] tall. */
    private var pixels = IntArray(0)
    private var capacityWidth = 0
    private var capacityHeight = 0

    /** The extent of the pixels drawn so far. */
    private var drawnWidth = 0
    private var drawnHeight = 0

    /** The image size declared by Raster Attributes (`"`), or 0 if none was declared. */
    private var rasterWidth = 0
    private var rasterHeight = 0

    private var curX = 0
    private var curY = 0

    private val colorMap = IntArray(COLOR_REGISTERS).also { INITIAL_COLOR_MAP.copyInto(it) }
    private var color = colorMap[0]

    private var state = STATE_DATA
    private val params = IntArray(MAX_PARAMS)
    private var paramCount = 0
    private var repeat = 1

    /** True once the image exceeded [maxPixels] or could not be allocated; the rest of the data is then ignored. */
    var failed: Boolean = false
        private set

    /** Feed one byte of sixel data. Bytes outside the sixel alphabet (such as whitespace) are ignored. */
    fun feed(b: Int) {
        if (state != STATE_DATA) {
            if (b in '0'.code..'9'.code) {
                val v = params[paramCount] * 10 + (b - '0'.code)
                params[paramCount] = if (v > MAX_PARAM_VALUE) MAX_PARAM_VALUE else v
                return
            }
            if (b == ';'.code) {
                if (paramCount < MAX_PARAMS - 1) paramCount++
                return
            }
            finishCommand()
        }

        when (b) {
            in '?'.code..'~'.code -> {
                draw(b - '?'.code, repeat)
                repeat = 1
            }
            '$'.code -> curX = 0 // Graphics Carriage Return.
            '-'.code -> { // Graphics New Line.
                curX = 0
                curY += SIXEL_LINE_LEN
            }
            '#'.code -> startCommand(STATE_COLOR)
            '!'.code -> startCommand(STATE_REPEAT)
            '"'.code -> startCommand(STATE_RASTER)
        }
    }

    private fun startCommand(newState: Int) {
        state = newState
        params.fill(0)
        paramCount = 0
    }

    private fun finishCommand() {
        val count = paramCount + 1
        when (state) {
            STATE_COLOR -> {
                val register = params[0]
                if (register in 0 until COLOR_REGISTERS) {
                    if (count >= 5) {
                        val rgb = when (params[1]) {
                            1 -> hlsToRgb(params[2], params[3], params[4])
                            2 -> rgbPercentToRgb(params[2], params[3], params[4])
                            else -> null
                        }
                        if (rgb != null) colorMap[register] = rgb
                    }
                    color = colorMap[register]
                }
            }
            STATE_REPEAT -> repeat = params[0].coerceIn(1, MAX_REPEAT)
            STATE_RASTER -> {
                if (count >= 4 && params[2] > 0 && params[3] > 0) {
                    // Pre-size the buffer so a well-behaved encoder like img2sixel causes no regrowth.
                    if (ensureCapacity(params[2], params[3])) {
                        rasterWidth = params[2]
                        rasterHeight = params[3]
                    }
                }
            }
        }
        state = STATE_DATA
    }

    private fun draw(bits: Int, count: Int) {
        if (failed) return
        if (!ensureCapacity(curX + count, curY + SIXEL_LINE_LEN)) return
        if (bits != 0) {
            for (i in 0 until SIXEL_LINE_LEN) {
                if ((bits and (1 shl i)) != 0) {
                    val rowStart = (curY + i) * capacityWidth + curX
                    pixels.fill(color, rowStart, rowStart + count)
                }
            }
            if (curY + SIXEL_LINE_LEN > drawnHeight) drawnHeight = curY + SIXEL_LINE_LEN
        }
        curX += count
        if (curX > drawnWidth) drawnWidth = curX
    }

    /** Grow [pixels] to hold at least [width] x [height], or set [failed] and return false. */
    private fun ensureCapacity(width: Int, height: Int): Boolean {
        if (failed) return false
        if (width <= capacityWidth && height <= capacityHeight) return true

        // Grow geometrically so a long image does not reallocate on every sixel line.
        var newWidth = maxOf(capacityWidth, if (width > capacityWidth) maxOf(width, capacityWidth * 3 / 2) else width)
        var newHeight = maxOf(capacityHeight, if (height > capacityHeight) maxOf(height, capacityHeight * 3 / 2) else height)
        if (newWidth.toLong() * newHeight > maxPixels) {
            newWidth = maxOf(capacityWidth, width)
            newHeight = maxOf(capacityHeight, height)
            if (newWidth.toLong() * newHeight > maxPixels) {
                failed = true
                return false
            }
        }

        val newPixels = try {
            IntArray(newWidth * newHeight)
        } catch (e: OutOfMemoryError) {
            failed = true
            return false
        }
        for (row in 0 until capacityHeight) {
            System.arraycopy(pixels, row * capacityWidth, newPixels, row * newWidth, capacityWidth)
        }
        pixels = newPixels
        capacityWidth = newWidth
        capacityHeight = newHeight
        return true
    }

    /** The width of the finished image: the declared raster width if any, else the drawn width. */
    val width: Int
        get() = minOf(if (rasterWidth > 0) rasterWidth else drawnWidth, capacityWidth)

    /** The height of the finished image: the declared raster height if any, else the drawn height. */
    val height: Int
        get() = minOf(if (rasterHeight > 0) rasterHeight else drawnHeight, capacityHeight)

    /** The ARGB color at ([x], [y]) of the image, transparent if never drawn. */
    fun getPixel(x: Int, y: Int): Int = pixels[y * capacityWidth + x]

    /**
     * Copy the image into a new array [outWidth] wide and [outHeight] tall, cropping or padding with transparent
     * pixels as needed.
     */
    fun copyPixels(outWidth: Int, outHeight: Int): IntArray {
        val out = IntArray(outWidth * outHeight)
        val copyWidth = minOf(outWidth, width)
        for (row in 0 until minOf(outHeight, height)) {
            System.arraycopy(pixels, row * capacityWidth, out, row * outWidth, copyWidth)
        }
        return out
    }

    private fun rgbPercentToRgb(r: Int, g: Int, b: Int): Int {
        fun c(v: Int) = (v.coerceIn(0, 100) * 255 + 50) / 100
        return (0xFF shl 24) or (c(r) shl 16) or (c(g) shl 8) or c(b)
    }

    /**
     * The sixel HLS model: hue 0-360 with blue at 0 (red at 120, green at 240), lightness and saturation 0-100.
     * - https://vt100.net/docs/vt3xx-gp/chapter2.html#S2.4
     */
    private fun hlsToRgb(hue: Int, lightness: Int, saturation: Int): Int {
        val l = lightness.coerceIn(0, 100) / 100.0
        val s = saturation.coerceIn(0, 100) / 100.0
        // Rotate so the standard HSL formula (red at 0) applies.
        val h = ((hue % 360) + 240) % 360 / 360.0
        if (s == 0.0) return rgbPercentToRgb(lightness, lightness, lightness)
        val q = if (l < 0.5) l * (1 + s) else l + s - l * s
        val p = 2 * l - q
        fun channel(tIn: Double): Int {
            var t = tIn
            if (t < 0) t += 1.0
            if (t > 1) t -= 1.0
            val v = when {
                t < 1.0 / 6 -> p + (q - p) * 6 * t
                t < 1.0 / 2 -> q
                t < 2.0 / 3 -> p + (q - p) * (2.0 / 3 - t) * 6
                else -> p
            }
            return (v * 255 + 0.5).toInt().coerceIn(0, 255)
        }
        return (0xFF shl 24) or (channel(h + 1.0 / 3) shl 16) or (channel(h) shl 8) or channel(h - 1.0 / 3)
    }
}
