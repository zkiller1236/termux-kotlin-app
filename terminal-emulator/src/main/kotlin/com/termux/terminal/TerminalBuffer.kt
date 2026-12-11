package com.termux.terminal

import java.util.Arrays

/**
 * A circular buffer of [TerminalRow]s which keeps notes about what is visible on a logical screen and the scroll
 * history.
 *
 * See [externalToInternalRow] for how to map from logical screen rows to array indices.
 */
class TerminalBuffer(
    columns: Int,
    totalRows: Int,
    screenRows: Int
) {
    @JvmField
    var mLines: Array<TerminalRow?>

    /** The length of [mLines]. */
    @JvmField
    var mTotalRows: Int

    /** The number of rows and columns visible on the screen. */
    @JvmField
    var mScreenRows: Int

    @JvmField
    var mColumns: Int

    /** The number of rows kept in history. */
    private var mActiveTranscriptRows = 0

    /** The index in the circular buffer where the visible screen starts. */
    private var mScreenFirstRow = 0

    init {
        mColumns = columns
        mTotalRows = totalRows
        mScreenRows = screenRows
        mLines = arrayOfNulls(totalRows)
        blockSet(0, 0, columns, screenRows, ' '.code, TextStyle.NORMAL)
    }

    fun getTranscriptText(): String {
        return getSelectedText(0, -activeTranscriptRows, mColumns, mScreenRows).trim()
    }

    fun getTranscriptTextWithoutJoinedLines(): String {
        return getSelectedText(0, -activeTranscriptRows, mColumns, mScreenRows, false).trim()
    }

    fun getTranscriptTextWithFullLinesJoined(): String {
        return getSelectedText(0, -activeTranscriptRows, mColumns, mScreenRows, joinBackLines = true, joinFullLines = true).trim()
    }

    fun getSelectedText(selX1: Int, selY1: Int, selX2: Int, selY2: Int): String {
        return getSelectedText(selX1, selY1, selX2, selY2, joinBackLines = true)
    }

    fun getSelectedText(selX1: Int, selY1: Int, selX2: Int, selY2: Int, joinBackLines: Boolean): String {
        return getSelectedText(selX1, selY1, selX2, selY2, joinBackLines, joinFullLines = false)
    }

    fun getSelectedText(
        selX1: Int,
        selY1: Int,
        selX2: Int,
        selY2: Int,
        joinBackLines: Boolean,
        joinFullLines: Boolean
    ): String {
        val builder = StringBuilder()
        val columns = mColumns

        var y1 = selY1
        var y2 = selY2
        if (y1 < -activeTranscriptRows) y1 = -activeTranscriptRows
        if (y2 >= mScreenRows) y2 = mScreenRows - 1

        for (row in y1..y2) {
            val x1 = if (row == y1) selX1 else 0
            var x2: Int
            if (row == y2) {
                x2 = selX2 + 1
                if (x2 > columns) x2 = columns
            } else {
                x2 = columns
            }
            val lineObject = mLines[externalToInternalRow(row)]!!
            val x1Index = lineObject.findStartOfColumn(x1)
            val x2Index = if (x2 < mColumns) lineObject.findStartOfColumn(x2) else lineObject.spaceUsed
            val finalX2Index = if (x2Index == x1Index) {
                // Selected the start of a wide character.
                lineObject.findStartOfColumn(x2 + 1)
            } else {
                x2Index
            }
            val line = lineObject.mText
            var lastPrintingCharIndex = -1
            val rowLineWrap = getLineWrap(row)
            if (rowLineWrap && x2 == columns) {
                // If the line was wrapped, we shouldn't lose trailing space:
                lastPrintingCharIndex = finalX2Index - 1
            } else {
                for (i in x1Index until finalX2Index) {
                    val c = line[i]
                    if (c != ' ') lastPrintingCharIndex = i
                }
            }

            val len = lastPrintingCharIndex - x1Index + 1
            if (lastPrintingCharIndex != -1 && len > 0)
                builder.append(line, x1Index, len)

            val lineFillsWidth = lastPrintingCharIndex == finalX2Index - 1
            if ((!joinBackLines || !rowLineWrap) && (!joinFullLines || !lineFillsWidth)
                && row < y2 && row < mScreenRows - 1
            ) builder.append('\n')
        }
        return builder.toString()
    }

    fun getWordAtLocation(x: Int, y: Int): String {
        // Set y1 and y2 to the lines where the wrapped line starts and ends.
        // I.e. if a line that is wrapped to 3 lines starts at line 4, and this
        // is called with y=5, then y1 would be set to 4 and y2 would be set to 6.
        var y1 = y
        var y2 = y
        while (y1 > 0 && !getSelectedText(0, y1 - 1, mColumns, y, joinBackLines = true, joinFullLines = true).contains("\n")) {
            y1--
        }
        while (y2 < mScreenRows && !getSelectedText(0, y, mColumns, y2 + 1, joinBackLines = true, joinFullLines = true).contains("\n")) {
            y2++
        }

        // Get the text for the whole wrapped line
        val text = getSelectedText(0, y1, mColumns, y2, joinBackLines = true, joinFullLines = true)
        // The index of x in text
        val textOffset = (y - y1) * mColumns + x

        if (textOffset >= text.length) {
            // The click was to the right of the last word on the line, so
            // there's no word to return
            return ""
        }

        // Set x1 and x2 to the indices of the last space before x and the
        // first space after x in text respectively
        val x1 = text.lastIndexOf(' ', textOffset)
        var x2 = text.indexOf(' ', textOffset)
        if (x2 == -1) {
            x2 = text.length
        }

        if (x1 == x2) {
            // The click was on a space, so there's no word to return
            return ""
        }
        return text.substring(x1 + 1, x2)
    }

    val activeTranscriptRows: Int
        get() = mActiveTranscriptRows

    val activeRows: Int
        get() = mActiveTranscriptRows + mScreenRows

    /**
     * Convert a row value from the public external coordinate system to our internal private coordinate system.
     *
     * ```
     * - External coordinate system: -mActiveTranscriptRows to mScreenRows-1, with the screen being 0..mScreenRows-1.
     * - Internal coordinate system: the mScreenRows lines starting at mScreenFirstRow comprise the screen, while the
     *   mActiveTranscriptRows lines ending at mScreenFirstRow-1 form the transcript (as a circular buffer).
     *
     * External ↔ Internal:
     *
     * [ ...                            ]     [ ...                                     ]
     * [ -mActiveTranscriptRows         ]     [ mScreenFirstRow - mActiveTranscriptRows ]
     * [ ...                            ]     [ ...                                     ]
     * [ 0 (visible screen starts here) ]  ↔  [ mScreenFirstRow                         ]
     * [ ...                            ]     [ ...                                     ]
     * [ mScreenRows-1                  ]     [ mScreenFirstRow + mScreenRows-1         ]
     * ```
     *
     * @param externalRow a row in the external coordinate system.
     * @return The row corresponding to the input argument in the private coordinate system.
     */
    fun externalToInternalRow(externalRow: Int): Int {
        if (externalRow < -mActiveTranscriptRows || externalRow > mScreenRows)
            throw IllegalArgumentException("extRow=$externalRow, mScreenRows=$mScreenRows, mActiveTranscriptRows=$mActiveTranscriptRows")
        val internalRow = mScreenFirstRow + externalRow
        return if (internalRow < 0) (mTotalRows + internalRow) else (internalRow % mTotalRows)
    }

    fun setLineWrap(row: Int) {
        mLines[externalToInternalRow(row)]!!.mLineWrap = true
    }

    fun getLineWrap(row: Int): Boolean {
        return mLines[externalToInternalRow(row)]!!.mLineWrap
    }

    fun clearLineWrap(row: Int) {
        mLines[externalToInternalRow(row)]!!.mLineWrap = false
    }

    /**
     * Resize the screen which this transcript backs. Currently, this only works if the number of columns does not
     * change or the rows expand (that is, it only works when shrinking the number of rows).
     *
     * @param newColumns The number of columns the screen should have.
     * @param newRows    The number of rows the screen should have.
     * @param cursor     An int[2] containing the (column, row) cursor location.
     */
    fun resize(
        newColumns: Int,
        newRows: Int,
        newTotalRows: Int,
        cursor: IntArray,
        currentStyle: Long,
        altScreen: Boolean
    ) {
        // newRows > mTotalRows should not normally happen since mTotalRows is TRANSCRIPT_ROWS (10000):
        if (newColumns == mColumns && newRows <= mTotalRows) {
            // Fast resize where just the rows changed.
            var shiftDownOfTopRow = mScreenRows - newRows
            if (shiftDownOfTopRow > 0 && shiftDownOfTopRow < mScreenRows) {
                // Shrinking. Check if we can skip blank rows at bottom below cursor.
                for (i in mScreenRows - 1 downTo 1) {
                    if (cursor[1] >= i) break
                    val r = externalToInternalRow(i)
                    if (mLines[r] == null || mLines[r]!!.isBlank()) {
                        if (--shiftDownOfTopRow == 0) break
                    }
                }
            } else if (shiftDownOfTopRow < 0) {
                // Negative shift down = expanding. Only move screen up if there is transcript to show:
                val actualShift = maxOf(shiftDownOfTopRow, -mActiveTranscriptRows)
                if (shiftDownOfTopRow != actualShift) {
                    // The new lines revealed by the resizing are not all from the transcript. Blank the below ones.
                    for (i in 0 until actualShift - shiftDownOfTopRow)
                        allocateFullLineIfNecessary((mScreenFirstRow + mScreenRows + i) % mTotalRows).clear(currentStyle)
                    shiftDownOfTopRow = actualShift
                }
            }
            mScreenFirstRow += shiftDownOfTopRow
            mScreenFirstRow = if (mScreenFirstRow < 0) (mScreenFirstRow + mTotalRows) else (mScreenFirstRow % mTotalRows)
            mTotalRows = newTotalRows
            mActiveTranscriptRows = if (altScreen) 0 else maxOf(0, mActiveTranscriptRows + shiftDownOfTopRow)
            cursor[1] -= shiftDownOfTopRow
            mScreenRows = newRows
        } else {
            // Copy away old state and update new:
            val oldLines = mLines
            mLines = arrayOfNulls(newTotalRows)
            for (i in 0 until newTotalRows)
                mLines[i] = TerminalRow(newColumns, currentStyle)

            val oldActiveTranscriptRows = mActiveTranscriptRows
            val oldScreenFirstRow = mScreenFirstRow
            val oldScreenRows = mScreenRows
            val oldTotalRows = mTotalRows
            mTotalRows = newTotalRows
            mScreenRows = newRows
            mActiveTranscriptRows = 0
            mScreenFirstRow = 0
            mColumns = newColumns

            var newCursorRow = -1
            var newCursorColumn = -1
            val oldCursorRow = cursor[1]
            val oldCursorColumn = cursor[0]
            var newCursorPlaced = false

            var currentOutputExternalRow = 0
            var currentOutputExternalColumn = 0

            // Loop over every character in the initial state.
            // Blank lines should be skipped only if at end of transcript (just as is done in the "fast" resize), so we
            // keep track how many blank lines we have skipped if we later on find a non-blank line.
            var skippedBlankLines = 0
            for (externalOldRow in -oldActiveTranscriptRows until oldScreenRows) {
                // Do what externalToInternalRow() does but for the old state:
                var internalOldRow = oldScreenFirstRow + externalOldRow
                internalOldRow = if (internalOldRow < 0) (oldTotalRows + internalOldRow) else (internalOldRow % oldTotalRows)

                val oldLine = oldLines[internalOldRow]
                val cursorAtThisRow = externalOldRow == oldCursorRow
                // The cursor may only be on a non-null line, which we should not skip:
                if (oldLine == null || (!(!newCursorPlaced && cursorAtThisRow)) && oldLine.isBlank()) {
                    skippedBlankLines++
                    continue
                } else if (skippedBlankLines > 0) {
                    // After skipping some blank lines we encounter a non-blank line. Insert the skipped blank lines.
                    for (i in 0 until skippedBlankLines) {
                        if (currentOutputExternalRow == mScreenRows - 1) {
                            scrollDownOneLine(0, mScreenRows, currentStyle)
                        } else {
                            currentOutputExternalRow++
                        }
                        currentOutputExternalColumn = 0
                    }
                    skippedBlankLines = 0
                }

                var lastNonSpaceIndex = 0
                var justToCursor = false
                if (cursorAtThisRow || oldLine.mLineWrap) {
                    // Take the whole line, either because of cursor on it, or if line wrapping.
                    lastNonSpaceIndex = oldLine.spaceUsed
                    if (cursorAtThisRow) justToCursor = true
                } else {
                    for (i in 0 until oldLine.spaceUsed) {
                        // NEWLY INTRODUCED BUG! Should not index oldLine.mStyle with char indices
                        if (oldLine.mText[i] != ' ' /* || oldLine.mStyle[i] != currentStyle */)
                            lastNonSpaceIndex = i + 1
                    }
                }

                var currentOldCol = 0
                var styleAtCol: Long = 0
                var i = 0
                while (i < lastNonSpaceIndex) {
                    // Note that looping over java character, not cells.
                    val c = oldLine.mText[i]
                    val codePoint = if (Character.isHighSurrogate(c)) Character.toCodePoint(c, oldLine.mText[++i]) else c.code
                    val displayWidth = WcWidth.width(codePoint)
                    // Use the last style if this is a zero-width character:
                    if (displayWidth > 0) styleAtCol = oldLine.getStyle(currentOldCol)

                    // Line wrap as necessary:
                    if (currentOutputExternalColumn + displayWidth > mColumns) {
                        setLineWrap(currentOutputExternalRow)
                        if (currentOutputExternalRow == mScreenRows - 1) {
                            if (newCursorPlaced) newCursorRow--
                            scrollDownOneLine(0, mScreenRows, currentStyle)
                        } else {
                            currentOutputExternalRow++
                        }
                        currentOutputExternalColumn = 0
                    }

                    val offsetDueToCombiningChar = if (displayWidth <= 0 && currentOutputExternalColumn > 0) 1 else 0
                    val outputColumn = currentOutputExternalColumn - offsetDueToCombiningChar
                    setChar(outputColumn, currentOutputExternalRow, codePoint, styleAtCol)

                    if (displayWidth > 0) {
                        if (oldCursorRow == externalOldRow && oldCursorColumn == currentOldCol) {
                            newCursorColumn = currentOutputExternalColumn
                            newCursorRow = currentOutputExternalRow
                            newCursorPlaced = true
                        }
                        currentOldCol += displayWidth
                        currentOutputExternalColumn += displayWidth
                        if (justToCursor && newCursorPlaced) break
                    }
                    i++
                }
                // Old row has been copied. Check if we need to insert newline if old line was not wrapping:
                if (externalOldRow != (oldScreenRows - 1) && !oldLine.mLineWrap) {
                    if (currentOutputExternalRow == mScreenRows - 1) {
                        if (newCursorPlaced) newCursorRow--
                        scrollDownOneLine(0, mScreenRows, currentStyle)
                    } else {
                        currentOutputExternalRow++
                    }
                    currentOutputExternalColumn = 0
                }
            }

            cursor[0] = newCursorColumn
            cursor[1] = newCursorRow
        }

        // Handle cursor scrolling off screen:
        if (cursor[0] < 0 || cursor[1] < 0) {
            cursor[0] = 0
            cursor[1] = 0
        }
    }

    /**
     * Block copy lines and associated metadata from one location to another in the circular buffer, taking wraparound
     * into account.
     *
     * @param srcInternal The first line to be copied.
     * @param len         The number of lines to be copied.
     */
    private fun blockCopyLinesDown(srcInternal: Int, len: Int) {
        if (len == 0) return
        val totalRows = mTotalRows

        val start = len - 1
        // Save away line to be overwritten:
        val lineToBeOverWritten = mLines[(srcInternal + start + 1) % totalRows]
        // Do the copy from bottom to top.
        for (i in start downTo 0)
            mLines[(srcInternal + i + 1) % totalRows] = mLines[(srcInternal + i) % totalRows]
        // Put back overwritten line, now above the block:
        mLines[srcInternal % totalRows] = lineToBeOverWritten
    }

    /**
     * Scroll the screen down one line. To scroll the whole screen of a 24 line screen, the arguments would be (0, 24).
     *
     * @param topMargin    First line that is scrolled.
     * @param bottomMargin One line after the last line that is scrolled.
     * @param style        the style for the newly exposed line.
     */
    fun scrollDownOneLine(topMargin: Int, bottomMargin: Int, style: Long) {
        if (topMargin > bottomMargin - 1 || topMargin < 0 || bottomMargin > mScreenRows)
            throw IllegalArgumentException("topMargin=$topMargin, bottomMargin=$bottomMargin, mScreenRows=$mScreenRows")

        // Copy the fixed topMargin lines one line down so that they remain on screen in same position:
        blockCopyLinesDown(mScreenFirstRow, topMargin)
        // Copy the fixed mScreenRows-bottomMargin lines one line down so that they remain on screen in same
        // position:
        blockCopyLinesDown(externalToInternalRow(bottomMargin), mScreenRows - bottomMargin)

        // Update the screen location in the ring buffer:
        mScreenFirstRow = (mScreenFirstRow + 1) % mTotalRows
        // Note that the history has grown if not already full:
        if (mActiveTranscriptRows < mTotalRows - mScreenRows) mActiveTranscriptRows++

        // Blank the newly revealed line above the bottom margin:
        val blankRow = externalToInternalRow(bottomMargin - 1)
        if (mLines[blankRow] == null) {
            mLines[blankRow] = TerminalRow(mColumns, style)
        } else {
            mLines[blankRow]!!.clear(style)
        }
    }

    /**
     * Block copy characters from one position in the screen to another. The two positions can overlap. All characters
     * of the source and destination must be within the bounds of the screen, or else an InvalidParameterException will
     * be thrown.
     *
     * @param sx source X coordinate
     * @param sy source Y coordinate
     * @param w  width
     * @param h  height
     * @param dx destination X coordinate
     * @param dy destination Y coordinate
     */
    fun blockCopy(sx: Int, sy: Int, w: Int, h: Int, dx: Int, dy: Int) {
        if (w == 0) return
        if (sx < 0 || sx + w > mColumns || sy < 0 || sy + h > mScreenRows || dx < 0 || dx + w > mColumns || dy < 0 || dy + h > mScreenRows)
            throw IllegalArgumentException()
        val copyingUp = sy > dy
        for (y in 0 until h) {
            val y2 = if (copyingUp) y else (h - (y + 1))
            val sourceRow = allocateFullLineIfNecessary(externalToInternalRow(sy + y2))
            allocateFullLineIfNecessary(externalToInternalRow(dy + y2)).copyInterval(sourceRow, sx, sx + w, dx)
        }
    }

    /**
     * Block set characters. All characters must be within the bounds of the screen, or else and
     * InvalidParemeterException will be thrown. Typically this is called with a "val" argument of 32 to clear a block
     * of characters.
     */
    fun blockSet(sx: Int, sy: Int, w: Int, h: Int, `val`: Int, style: Long) {
        if (sx < 0 || sx + w > mColumns || sy < 0 || sy + h > mScreenRows) {
            throw IllegalArgumentException(
                "Illegal arguments! blockSet($sx, $sy, $w, $h, $`val`, $mColumns, $mScreenRows)"
            )
        }
        for (y in 0 until h)
            for (x in 0 until w)
                setChar(sx + x, sy + y, `val`, style)
    }

    fun allocateFullLineIfNecessary(row: Int): TerminalRow {
        return mLines[row] ?: TerminalRow(mColumns, 0).also { mLines[row] = it }
    }

    fun setChar(column: Int, row: Int, codePoint: Int, style: Long) {
        if (row < 0 || row >= mScreenRows || column < 0 || column >= mColumns)
            throw IllegalArgumentException("TerminalBuffer.setChar(): row=$row, column=$column, mScreenRows=$mScreenRows, mColumns=$mColumns")
        val internalRow = externalToInternalRow(row)
        allocateFullLineIfNecessary(internalRow).setChar(column, codePoint, style)
    }

    fun getStyleAt(externalRow: Int, column: Int): Long {
        return allocateFullLineIfNecessary(externalToInternalRow(externalRow)).getStyle(column)
    }

    /** Support for http://vt100.net/docs/vt510-rm/DECCARA and http://vt100.net/docs/vt510-rm/DECCARA */
    fun setOrClearEffect(
        bits: Int,
        setOrClear: Boolean,
        reverse: Boolean,
        rectangular: Boolean,
        leftMargin: Int,
        rightMargin: Int,
        top: Int,
        left: Int,
        bottom: Int,
        right: Int
    ) {
        for (y in top until bottom) {
            val line = mLines[externalToInternalRow(y)]!!
            val startOfLine = if (rectangular || y == top) left else leftMargin
            val endOfLine = if (rectangular || y + 1 == bottom) right else rightMargin
            for (x in startOfLine until endOfLine) {
                val currentStyle = line.getStyle(x)
                val foreColor = TextStyle.decodeForeColor(currentStyle)
                val backColor = TextStyle.decodeBackColor(currentStyle)
                var effect = TextStyle.decodeEffect(currentStyle)
                effect = if (reverse) {
                    // Clear out the bits to reverse and add them back in reversed:
                    (effect and bits.inv()) or (bits and effect.inv())
                } else if (setOrClear) {
                    effect or bits
                } else {
                    effect and bits.inv()
                }
                line.mStyle[x] = TextStyle.encode(foreColor, backColor, effect)
            }
        }
    }

    fun clearTranscript() {
        if (mScreenFirstRow < mActiveTranscriptRows) {
            Arrays.fill(mLines, mTotalRows + mScreenFirstRow - mActiveTranscriptRows, mTotalRows, null)
            Arrays.fill(mLines, 0, mScreenFirstRow, null)
        } else {
            Arrays.fill(mLines, mScreenFirstRow - mActiveTranscriptRows, mScreenFirstRow, null)
        }
        mActiveTranscriptRows = 0
        // Images still on screen keep their cells; the ones only in the cleared history go.
        gcTerminalBitmaps(force = true)
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Images (sixel and kitty). See [TerminalBitmap] for how a placement lives in the cell grid.

    /** The placements referenced by cells of this buffer, by bitmap number, oldest first. */
    private val mTerminalBitmaps = LinkedHashMap<Int, TerminalBitmap>()

    /** The bytes held by [mTerminalBitmaps] (sixel images; kitty placements share their image and count 0). */
    private var mTerminalBitmapsBytes = 0L

    /** The number to try first for the next placement. */
    private var mNextTerminalBitmapNum = 0

    /** [System.nanoTime] of the last unforced [gcTerminalBitmaps] scan. */
    private var mLastTerminalBitmapsGc = 0L

    /** Stored kitty images by id, oldest first. Freed only by delete commands, a new image with the same id, or eviction. */
    private val mKittyImages = LinkedHashMap<Long, KittyImage>()

    /** The bytes held by [mKittyImages]. */
    private var mKittyImagesBytes = 0L

    /** The id to try first for a kitty image the client gave only a number to. */
    private var mNextKittyImageId = FIRST_ASSIGNED_KITTY_IMAGE_ID

    /** The placement a bitmap-slice [style] refers to, or null if it is not a slice or the image was dropped. */
    @Synchronized
    fun getTerminalBitmap(style: Long): TerminalBitmap? {
        val num = TextStyle.getTerminalBitmapNum(style)
        return if (num < 0) null else mTerminalBitmaps[num]
    }

    /** The number of placements this buffer holds. */
    val terminalBitmapCount: Int
        @Synchronized get() = mTerminalBitmaps.size

    /** The number of stored kitty images. */
    val kittyImageCount: Int
        @Synchronized get() = mKittyImages.size

    /** The bytes all images of this buffer hold. */
    val imageBytes: Long
        @Synchronized get() = mTerminalBitmapsBytes + mKittyImagesBytes

    /**
     * Place a decoded [sixel] with its top-left corner at ([column], [row]), scrolling the screen up when the image
     * runs past the bottom. Returns how many line feeds put the cursor on the line below the image, 0 if the image
     * could not be placed.
     */
    @Synchronized
    fun addSixel(sixel: TerminalSixel, column: Int, row: Int, cellWidth: Int, cellHeight: Int): Int {
        if (column !in 0 until mColumns || row !in 0 until mScreenRows) return 0
        val num = nextFreeTerminalBitmapNum()
        val bitmap = TerminalBitmap.fromSixel(num, sixel, cellWidth, cellHeight, mColumns - column) ?: return 0
        makeRoomForImage(bitmap.byteCount)
        mTerminalBitmaps[num] = bitmap
        mTerminalBitmapsBytes += bitmap.byteCount

        val rows = minOf(bitmap.rows, MAX_SLICE_ROWS, mTotalRows)
        val scrolled = writeSlices(num, column, row, bitmap.columns, rows, scroll = true)
        return rows - scrolled
    }

    /**
     * Write the slices of placement [num], [columns] x [rows] cells from ([column], [row]). With [scroll] the screen
     * scrolls up when the placement runs past the bottom; otherwise the rows below the screen are cut off. Returns how
     * many times the screen scrolled.
     */
    private fun writeSlices(
        num: Int, column: Int, row: Int, columns: Int, rows: Int, scroll: Boolean, layered: TerminalBitmap? = null
    ): Int {
        var scrolled = 0
        val sliceColumns = minOf(columns, mColumns - column)
        val rect = FloatArray(8)
        for (i in 0 until rows) {
            if (row + i - scrolled == mScreenRows) {
                if (!scroll) break
                scrollDownOneLine(0, mScreenRows, TextStyle.NORMAL)
                scrolled++
            }
            val screenRow = row + i - scrolled
            for (j in 0 until sliceColumns) {
                if (layered != null) {
                    // A cell the image does not reach (outside its box) keeps what it shows.
                    if (!layered.sliceRects(j, i, rect)) continue
                    val below = getStyleAt(screenRow, column + j)
                    layered.setUnderlay(j, i, visibleUnder(below, rect, layered.image.opaque))
                }
                setChar(column + j, screenRow, ' '.code, TextStyle.encodeTerminalBitmap(num, j, i))
            }
        }
        return scrolled
    }

    /**
     * What a new slice drawing over the cell part [rect] (fractions, as [TerminalBitmap.sliceRects] gives) leaves
     * visible of the cell's current [style]: the slice to keep under it, or 0. Layers an opaque new slice hides
     * completely are skipped, so repeatedly patching the same spot does not pile up; the stack is cut at
     * [TerminalBitmap.MAX_LAYERS].
     */
    private fun visibleUnder(style: Long, rect: FloatArray, opaque: Boolean): Long {
        var current = style
        val below = FloatArray(8)
        var guard = 0
        while (TextStyle.isTerminalBitmap(current) && guard++ < TerminalBitmap.MAX_LAYERS) {
            val bitmap = getTerminalBitmap(current) ?: return 0L
            val x = TextStyle.getTerminalBitmapX(current)
            val y = TextStyle.getTerminalBitmapY(current)
            if (!bitmap.sliceRects(x, y, below)) {
                current = bitmap.underlay(x, y)
                continue
            }
            val hidden = opaque && rect[0] <= below[0] + EPSILON && rect[1] <= below[1] + EPSILON &&
                rect[2] >= below[2] - EPSILON && rect[3] >= below[3] - EPSILON
            if (!hidden) break
            current = bitmap.underlay(x, y)
        }
        if (!TextStyle.isTerminalBitmap(current)) return 0L
        // Cut the stack: the layer at the maximum depth loses what is under it.
        var layer = current
        for (depth in 1 until TerminalBitmap.MAX_LAYERS) {
            val bitmap = getTerminalBitmap(layer) ?: break
            val next = bitmap.underlay(TextStyle.getTerminalBitmapX(layer), TextStyle.getTerminalBitmapY(layer))
            if (!TextStyle.isTerminalBitmap(next)) break
            if (depth == TerminalBitmap.MAX_LAYERS - 1) {
                bitmap.setUnderlay(TextStyle.getTerminalBitmapX(layer), TextStyle.getTerminalBitmapY(layer), 0L)
            }
            layer = next
        }
        return current
    }

    private fun nextFreeTerminalBitmapNum(): Int {
        if (mTerminalBitmaps.size > TextStyle.TERMINAL_BITMAP_MAX_NUM) {
            gcTerminalBitmaps(force = true)
            if (mTerminalBitmaps.size > TextStyle.TERMINAL_BITMAP_MAX_NUM) removeTerminalBitmap(mTerminalBitmaps.keys.first())
        }
        var num = mNextTerminalBitmapNum
        while (mTerminalBitmaps.containsKey(num)) num = (num + 1) and TextStyle.TERMINAL_BITMAP_MAX_NUM
        mNextTerminalBitmapNum = (num + 1) and TextStyle.TERMINAL_BITMAP_MAX_NUM
        return num
    }

    /**
     * Free memory until [bytes] more fit in [TerminalBitmap.MAX_TOTAL_BYTES]: first images no cell shows, then kitty
     * images nothing shows, then the oldest sixel images, then the oldest kitty images.
     */
    private fun makeRoomForImage(bytes: Long) {
        fun fits() = mTerminalBitmapsBytes + mKittyImagesBytes + bytes <= TerminalBitmap.MAX_TOTAL_BYTES
        if (fits()) return
        gcTerminalBitmaps(force = true)
        if (fits()) return
        val shown = kittyImageIdsWithPlacements()
        for (image in mKittyImages.values.toList()) {
            if (fits()) return
            if (image.id !in shown && image.virtualPlacements.isEmpty()) removeKittyImage(image.id)
        }
        for (bitmap in mTerminalBitmaps.values.toList()) {
            if (fits()) return
            if (bitmap.ownsImage) removeTerminalBitmap(bitmap.num)
        }
        for (id in mKittyImages.keys.toList()) {
            if (fits()) return
            removeKittyImage(id)
        }
    }

    private fun removeTerminalBitmap(num: Int) {
        val removed = mTerminalBitmaps.remove(num) ?: return
        mTerminalBitmapsBytes -= removed.byteCount
    }

    /**
     * Drop every placement no cell refers to any more: scrolled out of the history, overwritten or erased. Unless
     * [force]d, scans at most every few seconds, so it can be called after every chunk of output. Stored kitty images
     * stay: a client may place them again.
     */
    @Synchronized
    fun gcTerminalBitmaps(force: Boolean) {
        if (mTerminalBitmaps.isEmpty()) return
        val now = System.nanoTime()
        if (!force && now - mLastTerminalBitmapsGc < 5_000_000_000L) return
        mLastTerminalBitmapsGc = now

        val referenced = HashSet<Int>()
        for (line in mLines) {
            if (line == null || !line.mHasTerminalBitmap) continue
            var found = false
            for (column in 0 until minOf(mColumns, line.mStyle.size)) {
                val num = TextStyle.getTerminalBitmapNum(line.mStyle[column])
                if (num >= 0) {
                    referenced.add(num)
                    found = true
                }
            }
            line.mHasTerminalBitmap = found
        }
        // Layers under a shown slice stay too.
        val pending = ArrayDeque(referenced)
        while (pending.isNotEmpty()) {
            val underlays = mTerminalBitmaps[pending.removeFirst()]?.underlays ?: continue
            for (style in underlays.values) {
                val num = TextStyle.getTerminalBitmapNum(style)
                if (num >= 0 && referenced.add(num)) pending.add(num)
            }
        }
        for (num in mTerminalBitmaps.keys.toList()) {
            if (num !in referenced) removeTerminalBitmap(num)
        }
    }

    // Kitty graphics protocol ---------------------------------------------------------------------------------------

    @Synchronized
    fun getKittyImage(id: Long): KittyImage? = mKittyImages[id]

    /** The newest kitty image with [number], or null. */
    @Synchronized
    fun getKittyImageByNumber(number: Long): KittyImage? = mKittyImages.values.lastOrNull { it.number == number }

    /**
     * Store a kitty image under [id], or under a new id if [id] is 0. An older image with the same id is deleted
     * first, with all its placements, as the protocol requires.
     */
    @Synchronized
    fun addKittyImage(id: Long, number: Long, image: TerminalImage): KittyImage {
        var imageId = id
        if (imageId == 0L) {
            while (mKittyImages.containsKey(mNextKittyImageId)) mNextKittyImageId++
            imageId = mNextKittyImageId++
            if (mNextKittyImageId > MAX_KITTY_IMAGE_ID) mNextKittyImageId = FIRST_ASSIGNED_KITTY_IMAGE_ID
        } else {
            deleteKittyImage(imageId)
        }
        makeRoomForImage(image.byteCount)
        val kittyImage = KittyImage(imageId, number, image)
        mKittyImages[imageId] = kittyImage
        mKittyImagesBytes += kittyImage.byteCount
        return kittyImage
    }

    /**
     * Show (part of) [kittyImage] with its top-left corner at ([column], [row]).
     *
     * The source rectangle ([srcX], [srcY], [srcWidth], [srcHeight]) must lie inside the image. [columns] and
     * [rows] of 0 mean "from the image": both 0 is the natural pixel size; one given keeps the aspect ratio; both
     * given letterboxes the image into that area. A placement with the same image id and a non-zero [placementId]
     * is replaced. With [scroll] the screen scrolls when the image runs past the bottom, otherwise it is cut off.
     *
     * Returns the screen row the image starts on after scrolling, its columns and its rows, or null if it could
     * not be placed.
     */
    @Synchronized
    fun addKittyPlacement(
        kittyImage: KittyImage, placementId: Long, column: Int, row: Int,
        srcX: Int, srcY: Int, srcWidth: Int, srcHeight: Int,
        columns: Int, rows: Int, cellWidth: Int, cellHeight: Int, scroll: Boolean,
        offsetX: Int = 0, offsetY: Int = 0
    ): IntArray? {
        if (column !in 0 until mColumns || row !in 0 until mScreenRows) return null
        if (cellWidth <= 0 || cellHeight <= 0 || srcWidth <= 0 || srcHeight <= 0) return null
        val box = FloatArray(4)
        val placedColumns: Int
        val placedRows: Int
        if (columns > 0 && rows > 0) {
            placedColumns = columns
            placedRows = rows
            KittyImage.fit(srcWidth, srcHeight, columns, rows, cellWidth, cellHeight, box)
        } else {
            val widthPx: Double
            val heightPx: Double
            when {
                columns > 0 -> {
                    widthPx = columns.toDouble() * cellWidth
                    heightPx = widthPx * srcHeight / srcWidth
                }
                rows > 0 -> {
                    heightPx = rows.toDouble() * cellHeight
                    widthPx = heightPx * srcWidth / srcHeight
                }
                else -> {
                    widthPx = srcWidth.toDouble()
                    heightPx = srcHeight.toDouble()
                }
            }
            placedColumns = if (columns > 0) columns else Math.ceil((offsetX + widthPx) / cellWidth).toInt()
            placedRows = if (rows > 0) rows else Math.ceil((offsetY + heightPx) / cellHeight).toInt()
            box[2] = (widthPx / cellWidth).toFloat()
            box[3] = (heightPx / cellHeight).toFloat()
        }
        // Pixel offsets inside the first cell shift the image; kitty does not count them in given columns/rows.
        box[0] += offsetX.toFloat() / cellWidth
        box[1] += offsetY.toFloat() / cellHeight
        if (placedColumns <= 0 || placedRows <= 0) return null

        if (placementId != 0L) {
            deleteKittyPlacements { it.kittyImageId == kittyImage.id && it.kittyPlacementId == placementId }
        }
        val num = nextFreeTerminalBitmapNum()
        val sliceRows = minOf(placedRows, MAX_SLICE_ROWS, mTotalRows)
        val bitmap = TerminalBitmap(
            num, kittyImage.image, srcX, srcY, srcWidth, srcHeight,
            minOf(placedColumns, MAX_SLICE_ROWS), sliceRows, box[0], box[1], box[2], box[3],
            ownsImage = false, kittyImageId = kittyImage.id, kittyPlacementId = placementId
        )
        mTerminalBitmaps[num] = bitmap
        val scrolled = writeSlices(num, column, row, bitmap.columns, sliceRows, scroll, layered = bitmap)
        return intArrayOf(row - scrolled, placedColumns, placedRows)
    }

    /**
     * Remove every kitty placement [match] accepts from the whole buffer, history included: its cells become blank.
     * Returns the image ids whose placements were removed.
     */
    @Synchronized
    fun deleteKittyPlacements(match: (TerminalBitmap) -> Boolean): Set<Long> {
        val nums = HashSet<Int>()
        val ids = HashSet<Long>()
        for (bitmap in mTerminalBitmaps.values) {
            if (bitmap.kittyImageId != 0L && match(bitmap)) {
                nums.add(bitmap.num)
                ids.add(bitmap.kittyImageId)
            }
        }
        if (nums.isEmpty()) return ids
        for (line in mLines) {
            if (line == null || !line.mHasTerminalBitmap) continue
            for (column in 0 until minOf(mColumns, line.mStyle.size)) {
                var style = line.mStyle[column]
                if (TextStyle.getTerminalBitmapNum(style) !in nums) continue
                // Reveal what the deleted layers were drawn over.
                var guard = 0
                while (TextStyle.getTerminalBitmapNum(style) in nums && guard++ < TerminalBitmap.MAX_LAYERS) {
                    val bitmap = mTerminalBitmaps[TextStyle.getTerminalBitmapNum(style)] ?: break
                    style = bitmap.underlay(TextStyle.getTerminalBitmapX(style), TextStyle.getTerminalBitmapY(style))
                }
                if (!TextStyle.isTerminalBitmap(style) || TextStyle.getTerminalBitmapNum(style) in nums) style = TextStyle.NORMAL
                line.setChar(column, ' '.code, style)
            }
        }
        for (num in nums) removeTerminalBitmap(num)
        return ids
    }

    /** The kitty placements with a slice on a screen cell [cell] (column, screen row) accepts. */
    @Synchronized
    fun kittyPlacementsOnScreen(cell: (Int, Int) -> Boolean): Set<TerminalBitmap> {
        val found = HashSet<TerminalBitmap>()
        for (row in 0 until mScreenRows) {
            val line = mLines[externalToInternalRow(row)] ?: continue
            if (!line.mHasTerminalBitmap) continue
            for (column in 0 until minOf(mColumns, line.mStyle.size)) {
                val bitmap = getTerminalBitmap(line.mStyle[column]) ?: continue
                if (bitmap.kittyImageId != 0L && cell(column, row)) found.add(bitmap)
            }
        }
        return found
    }

    /** Delete kitty image [id], its placements and its virtual placements. */
    @Synchronized
    fun deleteKittyImage(id: Long) {
        if (!mKittyImages.containsKey(id)) return
        deleteKittyPlacements { it.kittyImageId == id }
        removeKittyImage(id)
    }

    /** Free the data of kitty image [id] if nothing shows it any more: no placement and no virtual placement. */
    @Synchronized
    fun freeKittyImageIfUnused(id: Long) {
        val image = mKittyImages[id] ?: return
        if (image.virtualPlacements.isEmpty() && id !in kittyImageIdsWithPlacements()) removeKittyImage(id)
    }

    /** Delete all kitty images and their placements, as on a terminal reset. */
    @Synchronized
    fun clearKittyImages() {
        deleteKittyPlacements { true }
        mKittyImages.clear()
        mKittyImagesBytes = 0
    }

    private fun kittyImageIdsWithPlacements(): Set<Long> =
        mTerminalBitmaps.values.mapNotNullTo(HashSet()) { if (it.kittyImageId != 0L) it.kittyImageId else null }

    private fun removeKittyImage(id: Long) {
        val removed = mKittyImages.remove(id) ?: return
        mKittyImagesBytes -= removed.byteCount
        // Placements cannot outlive their image: their cells render empty until overwritten.
        for (bitmap in mTerminalBitmaps.values.toList()) {
            if (bitmap.kittyImageId == id) removeTerminalBitmap(bitmap.num)
        }
    }

    companion object {
        /** Tolerance when comparing which part of a cell two slices cover. */
        private const val EPSILON = 0.001f

        /** Slice rows and columns are addressed with 12 bits in a style. */
        private const val MAX_SLICE_ROWS = 0xfff

        /** Ids the terminal gives images sent with only a number start here, away from small client-chosen ids. */
        private const val FIRST_ASSIGNED_KITTY_IMAGE_ID = 0xF000_0000L
        private const val MAX_KITTY_IMAGE_ID = 0xFFFF_FFFFL
    }
}
