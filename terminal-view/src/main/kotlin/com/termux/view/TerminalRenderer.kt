package com.termux.view

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import com.termux.terminal.KittyImage
import com.termux.terminal.KittyPlaceholder
import com.termux.terminal.TerminalBitmap
import com.termux.terminal.TerminalBuffer
import com.termux.terminal.TerminalEmulator
import com.termux.terminal.TerminalImage
import com.termux.terminal.TerminalRow
import com.termux.terminal.TextStyle
import com.termux.terminal.WcWidth

/**
 * Renderer of a [TerminalEmulator] into a [Canvas].
 *
 * Saves font metrics, so needs to be recreated each time the typeface or font size changes.
 */
class TerminalRenderer(
    @JvmField val mTextSize: Int,
    @JvmField val mTypeface: Typeface
) {
    private val mTextPaint = Paint()

    /** The width of a single mono spaced character obtained by [Paint.measureText] on a single 'X'. */
    @JvmField
    val mFontWidth: Float

    /** The [Paint.getFontSpacing]. See http://www.fampennings.nl/maarten/android/08numgrid/font.png */
    @JvmField
    val mFontLineSpacing: Int

    /** The [Paint.ascent]. See http://www.fampennings.nl/maarten/android/08numgrid/font.png */
    private val mFontAscent: Int

    /** The [mFontLineSpacing] + [mFontAscent]. */
    @JvmField
    val mFontLineSpacingAndAscent: Int

    private val asciiMeasures = FloatArray(127)

    init {
        mTextPaint.typeface = mTypeface
        mTextPaint.isAntiAlias = true
        mTextPaint.textSize = mTextSize.toFloat()

        mFontLineSpacing = Math.ceil(mTextPaint.fontSpacing.toDouble()).toInt()
        mFontAscent = Math.ceil(mTextPaint.ascent().toDouble()).toInt()
        mFontLineSpacingAndAscent = mFontLineSpacing + mFontAscent
        mFontWidth = mTextPaint.measureText("X")

        val sb = StringBuilder(" ")
        for (i in asciiMeasures.indices) {
            sb.setCharAt(0, i.toChar())
            asciiMeasures[i] = mTextPaint.measureText(sb, 0, 1)
        }
    }

    /** Render the terminal to a canvas with at a specified row scroll, and an optional rectangular selection. */
    fun render(
        mEmulator: TerminalEmulator, canvas: Canvas, topRow: Int,
        selectionY1: Int, selectionY2: Int, selectionX1: Int, selectionX2: Int
    ) {
        val reverseVideo = mEmulator.isReverseVideo()
        val endRow = topRow + mEmulator.mRows
        val columns = mEmulator.mColumns
        val cursorCol = mEmulator.getCursorCol()
        val cursorRow = mEmulator.getCursorRow()
        val cursorVisible = mEmulator.shouldCursorBeVisible()
        val screen = mEmulator.getScreen()
        val palette = mEmulator.mColors.mCurrentColors
        val cursorShape = mEmulator.getCursorStyle()

        if (reverseVideo)
            canvas.drawColor(palette[TextStyle.COLOR_INDEX_FOREGROUND], PorterDuff.Mode.SRC)

        var heightOffset = mFontLineSpacingAndAscent.toFloat()
        for (row in topRow until endRow) {
            heightOffset += mFontLineSpacing

            val cursorX = if (row == cursorRow && cursorVisible) cursorCol else -1
            var selx1 = -1
            var selx2 = -1
            if (row >= selectionY1 && row <= selectionY2) {
                if (row == selectionY1) selx1 = selectionX1
                selx2 = if (row == selectionY2) selectionX2 else mEmulator.mColumns
            }

            val lineObject = screen.allocateFullLineIfNecessary(screen.externalToInternalRow(row))
            val line = lineObject.mText
            val charsUsedInLine = lineObject.spaceUsed

            var lastRunStyle: Long = 0
            var lastRunInsideCursor = false
            var lastRunInsideSelection = false
            var lastRunStartColumn = -1
            var lastRunStartIndex = 0
            var lastRunFontWidthMismatch = false
            var currentCharIndex = 0
            var measuredWidthForRun = 0f

            var column = 0
            while (column < columns) {
                val charAtIndex = line[currentCharIndex]
                val charIsHighsurrogate = Character.isHighSurrogate(charAtIndex)
                val charsForCodePoint = if (charIsHighsurrogate) 2 else 1
                val codePoint = if (charIsHighsurrogate) Character.toCodePoint(charAtIndex, line[currentCharIndex + 1]) else charAtIndex.code
                val codePointWcWidth = WcWidth.width(codePoint)
                val insideCursor = cursorX == column || (codePointWcWidth == 2 && cursorX == column + 1)
                val insideSelection = column >= selx1 && column <= selx2
                // An image slice is drawn over the row afterwards; as text it is a blank in the default style, since
                // its other style bits hold the slice address, not colors.
                // A kitty placeholder keeps its colours (the background shows through a transparent image) but its
                // glyph is hidden: the image is drawn over it afterwards.
                val cellStyle = lineObject.getStyle(column)
                val style = when {
                    TextStyle.isTerminalBitmap(cellStyle) -> TextStyle.NORMAL
                    codePoint == KittyPlaceholder.PLACEHOLDER -> TextStyle.encode(
                        TextStyle.decodeForeColor(cellStyle), TextStyle.decodeBackColor(cellStyle),
                        TextStyle.decodeEffect(cellStyle) or TextStyle.CHARACTER_ATTRIBUTE_INVISIBLE
                    )
                    else -> cellStyle
                }

                // Check if the measured text width for this code point is not the same as that expected by wcwidth().
                // This could happen for some fonts which are not truly monospace, or for more exotic characters such as
                // smileys which android font renders as wide.
                // If this is detected, we draw this code point scaled to match what wcwidth() expects.
                val measuredCodePointWidth = if (codePoint < asciiMeasures.size) asciiMeasures[codePoint] else mTextPaint.measureText(
                    line as CharArray,
                    currentCharIndex, charsForCodePoint
                )
                val fontWidthMismatch = Math.abs(measuredCodePointWidth / mFontWidth - codePointWcWidth) > 0.01

                if (style != lastRunStyle || insideCursor != lastRunInsideCursor || insideSelection != lastRunInsideSelection || fontWidthMismatch || lastRunFontWidthMismatch) {
                    if (column == 0) {
                        // Skip first column as there is nothing to draw, just record the current style.
                    } else {
                        val columnWidthSinceLastRun = column - lastRunStartColumn
                        val charsSinceLastRun = currentCharIndex - lastRunStartIndex
                        val cursorColor = if (lastRunInsideCursor) mEmulator.mColors.mCurrentColors[TextStyle.COLOR_INDEX_CURSOR] else 0
                        var invertCursorTextColor = false
                        if (lastRunInsideCursor && cursorShape == TerminalEmulator.TERMINAL_CURSOR_STYLE_BLOCK) {
                            invertCursorTextColor = true
                        }
                        drawTextRun(
                            canvas, line, palette, heightOffset, lastRunStartColumn, columnWidthSinceLastRun,
                            lastRunStartIndex, charsSinceLastRun, measuredWidthForRun,
                            cursorColor, cursorShape, lastRunStyle, reverseVideo || invertCursorTextColor || lastRunInsideSelection
                        )
                    }
                    measuredWidthForRun = 0f
                    lastRunStyle = style
                    lastRunInsideCursor = insideCursor
                    lastRunInsideSelection = insideSelection
                    lastRunStartColumn = column
                    lastRunStartIndex = currentCharIndex
                    lastRunFontWidthMismatch = fontWidthMismatch
                }
                measuredWidthForRun += measuredCodePointWidth
                column += codePointWcWidth
                currentCharIndex += charsForCodePoint
                while (currentCharIndex < charsUsedInLine && WcWidth.width(line, currentCharIndex).compareTo(0) <= 0) {
                    // Eat combining chars so that they are treated as part of the last non-combining code point,
                    // instead of e.g. being considered inside the cursor in the next run.
                    currentCharIndex += if (Character.isHighSurrogate(line[currentCharIndex])) 2 else 1
                }
            }

            val columnWidthSinceLastRun = columns - lastRunStartColumn
            val charsSinceLastRun = currentCharIndex - lastRunStartIndex
            val cursorColor = if (lastRunInsideCursor) mEmulator.mColors.mCurrentColors[TextStyle.COLOR_INDEX_CURSOR] else 0
            var invertCursorTextColor = false
            if (lastRunInsideCursor && cursorShape == TerminalEmulator.TERMINAL_CURSOR_STYLE_BLOCK) {
                invertCursorTextColor = true
            }
            drawTextRun(
                canvas, line, palette, heightOffset, lastRunStartColumn, columnWidthSinceLastRun, lastRunStartIndex, charsSinceLastRun,
                measuredWidthForRun, cursorColor, cursorShape, lastRunStyle, reverseVideo || invertCursorTextColor || lastRunInsideSelection
            )

            if (lineObject.mHasTerminalBitmap) drawTerminalBitmaps(canvas, screen, lineObject, columns, heightOffset)
            if (lineObject.mHasKittyPlaceholder) drawKittyPlaceholders(canvas, screen, lineObject, columns, heightOffset)
        }
    }

    private val mBitmapSrcRect = Rect()
    private val mBitmapDestRect = RectF()
    private val mSliceRects = FloatArray(8)
    private val mFitBox = FloatArray(4)
    private var mPlaceholderIds = LongArray(0)
    private var mPlaceholderRows = IntArray(0)
    private var mPlaceholderColumns = IntArray(0)

    /** Draw the image slices of one row; [y] is the row's baseline offset as passed to drawTextRun(). */
    private fun drawTerminalBitmaps(canvas: Canvas, screen: TerminalBuffer, lineObject: TerminalRow, columns: Int, y: Float) {
        for (column in 0 until columns) {
            val style = lineObject.getStyle(column)
            if (!TextStyle.isTerminalBitmap(style)) continue
            drawSliceStack(canvas, screen, style, column, y, 0)
        }
    }

    /** Draw the slice [style] names, after the layers under it (see [TerminalBitmap.underlays]). */
    private fun drawSliceStack(canvas: Canvas, screen: TerminalBuffer, style: Long, column: Int, y: Float, depth: Int) {
        val terminalBitmap = screen.getTerminalBitmap(style) ?: return
        val x = TextStyle.getTerminalBitmapX(style)
        val sliceY = TextStyle.getTerminalBitmapY(style)
        if (x >= terminalBitmap.columns || sliceY >= terminalBitmap.rows) return
        val below = terminalBitmap.underlay(x, sliceY)
        if (below != 0L && depth < TerminalBitmap.MAX_LAYERS) drawSliceStack(canvas, screen, below, column, y, depth + 1)
        if (!terminalBitmap.sliceRects(x, sliceY, mSliceRects)) return
        drawSlice(canvas, terminalBitmap.image, column, y)
    }

    /**
     * Draw the kitty Unicode placeholders of one row: each placeholder cell shows the piece of its image's virtual
     * placement its diacritics name, the image fitted into the placement's cells as kitty does.
     */
    private fun drawKittyPlaceholders(canvas: Canvas, screen: TerminalBuffer, lineObject: TerminalRow, columns: Int, y: Float) {
        if (mPlaceholderIds.size < columns) {
            mPlaceholderIds = LongArray(columns)
            mPlaceholderRows = IntArray(columns)
            mPlaceholderColumns = IntArray(columns)
        }
        if (!KittyPlaceholder.resolveRow(lineObject, columns, mPlaceholderIds, mPlaceholderRows, mPlaceholderColumns)) {
            lineObject.mHasKittyPlaceholder = false
            return
        }
        val cellWidth = Math.max(1, Math.round(mFontWidth))
        val cellHeight = Math.max(1, mFontLineSpacing)
        var lastId = -1L
        var kittyImage: KittyImage? = null
        var placement: IntArray? = null
        for (column in 0 until columns) {
            val id = mPlaceholderIds[column]
            if (id <= 0) continue
            if (id != lastId) {
                lastId = id
                kittyImage = screen.getKittyImage(id)
                placement = kittyImage?.virtualPlacement(0)
            }
            val image = kittyImage?.image ?: continue
            val virtual = placement ?: continue
            val placementColumns = if (virtual[0] > 0) virtual[0] else (image.width + cellWidth - 1) / cellWidth
            val placementRows = if (virtual[1] > 0) virtual[1] else (image.height + cellHeight - 1) / cellHeight
            KittyImage.fit(image.width, image.height, placementColumns, placementRows, cellWidth, cellHeight, mFitBox)
            if (!TerminalBitmap.sliceRects(
                    0, 0, image.width, image.height, mFitBox[0], mFitBox[1], mFitBox[2], mFitBox[3],
                    mPlaceholderColumns[column], mPlaceholderRows[column], mSliceRects
                )
            ) continue
            drawSlice(canvas, image, column, y)
        }
    }

    /** Draw [image] into the cell at [column] of the row with baseline [y], as [mSliceRects] says. */
    private fun drawSlice(canvas: Canvas, image: TerminalImage, column: Int, y: Float) {
        val bitmap = androidBitmap(image) ?: return
        val top = y - mFontLineSpacingAndAscent + mFontAscent
        val cellHeight = y - top
        val left = column * mFontWidth
        val r = mSliceRects
        mBitmapSrcRect.set(r[4].toInt(), r[5].toInt(), Math.ceil(r[6].toDouble()).toInt(), Math.ceil(r[7].toDouble()).toInt())
        mBitmapDestRect.set(left + r[0] * mFontWidth, top + r[1] * cellHeight, left + r[2] * mFontWidth, top + r[3] * cellHeight)
        canvas.drawBitmap(bitmap, mBitmapSrcRect, mBitmapDestRect, null)
    }

    /** The platform bitmap for [image], made once from its pixels, which are then released. */
    private fun androidBitmap(image: TerminalImage): Bitmap? {
        (image.renderCache as? Bitmap)?.let { return it }
        val pixels = image.pixels ?: return null
        return try {
            Bitmap.createBitmap(pixels, image.width, image.height, Bitmap.Config.ARGB_8888).also {
                image.renderCache = it
                image.pixels = null
            }
        } catch (t: Throwable) {
            // Out of memory or a bad size: the slices stay blank rather than taking the view down.
            null
        }
    }

    @Suppress("NewApi")
    private fun drawTextRun(
        canvas: Canvas, text: CharArray, palette: IntArray, y: Float, startColumn: Int, runWidthColumns: Int,
        startCharIndex: Int, runWidthChars: Int, mes: Float, cursor: Int, cursorStyle: Int,
        textStyle: Long, reverseVideo: Boolean
    ) {
        var foreColor = TextStyle.decodeForeColor(textStyle)
        val effect = TextStyle.decodeEffect(textStyle)
        var backColor = TextStyle.decodeBackColor(textStyle)
        val bold = (effect and (TextStyle.CHARACTER_ATTRIBUTE_BOLD or TextStyle.CHARACTER_ATTRIBUTE_BLINK)) != 0
        val underline = (effect and TextStyle.CHARACTER_ATTRIBUTE_UNDERLINE) != 0
        val italic = (effect and TextStyle.CHARACTER_ATTRIBUTE_ITALIC) != 0
        val strikeThrough = (effect and TextStyle.CHARACTER_ATTRIBUTE_STRIKETHROUGH) != 0
        val dim = (effect and TextStyle.CHARACTER_ATTRIBUTE_DIM) != 0

        if ((foreColor and 0xff000000.toInt()) != 0xff000000.toInt()) {
            // Let bold have bright colors if applicable (one of the first 8):
            if (bold && foreColor >= 0 && foreColor < 8) foreColor += 8
            foreColor = palette[foreColor]
        }

        if ((backColor and 0xff000000.toInt()) != 0xff000000.toInt()) {
            backColor = palette[backColor]
        }

        // Reverse video here if _one and only one_ of the reverse flags are set:
        val reverseVideoHere = reverseVideo xor ((effect and TextStyle.CHARACTER_ATTRIBUTE_INVERSE) != 0)
        if (reverseVideoHere) {
            val tmp = foreColor
            foreColor = backColor
            backColor = tmp
        }

        var left = startColumn * mFontWidth
        var right = left + runWidthColumns * mFontWidth

        var mesScaled = mes / mFontWidth
        var savedMatrix = false
        if (Math.abs(mesScaled - runWidthColumns) > 0.01) {
            canvas.save()
            canvas.scale(runWidthColumns / mesScaled, 1f)
            left *= mesScaled / runWidthColumns
            right *= mesScaled / runWidthColumns
            savedMatrix = true
        }

        if (backColor != palette[TextStyle.COLOR_INDEX_BACKGROUND]) {
            // Only draw non-default background.
            mTextPaint.color = backColor
            canvas.drawRect(left, y - mFontLineSpacingAndAscent + mFontAscent, right, y, mTextPaint)
        }

        if (cursor != 0) {
            mTextPaint.color = cursor
            var cursorHeight = (mFontLineSpacingAndAscent - mFontAscent).toFloat()
            if (cursorStyle == TerminalEmulator.TERMINAL_CURSOR_STYLE_UNDERLINE) cursorHeight /= 4f
            else if (cursorStyle == TerminalEmulator.TERMINAL_CURSOR_STYLE_BAR) right -= ((right - left) * 3) / 4f
            canvas.drawRect(left, y - cursorHeight, right, y, mTextPaint)
        }

        if ((effect and TextStyle.CHARACTER_ATTRIBUTE_INVISIBLE) == 0) {
            var actualForeColor = foreColor
            if (dim) {
                var red = 0xFF and (foreColor shr 16)
                var green = 0xFF and (foreColor shr 8)
                var blue = 0xFF and foreColor
                // Dim color handling used by libvte which in turn took it from xterm
                // (https://bug735245.bugzilla-attachments.gnome.org/attachment.cgi?id=284267):
                red = red * 2 / 3
                green = green * 2 / 3
                blue = blue * 2 / 3
                actualForeColor = 0xFF000000.toInt() + (red shl 16) + (green shl 8) + blue
            }

            mTextPaint.isFakeBoldText = bold
            mTextPaint.isUnderlineText = underline
            mTextPaint.textSkewX = if (italic) -0.35f else 0f
            mTextPaint.isStrikeThruText = strikeThrough
            mTextPaint.color = actualForeColor

            // The text alignment is the default Paint.Align.LEFT.
            canvas.drawTextRun(text, startCharIndex, runWidthChars, startCharIndex, runWidthChars, left, y - mFontLineSpacingAndAscent, false, mTextPaint)
        }

        if (savedMatrix) canvas.restore()
    }

    fun getFontWidth(): Float {
        return mFontWidth
    }

    fun getFontLineSpacing(): Int {
        return mFontLineSpacing
    }
}
