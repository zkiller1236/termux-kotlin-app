package com.termux.terminal;

/**
 * Sixel images: the decoder ({@link TerminalSixel}), their placement in the cell grid ({@link TerminalBuffer#addSixel})
 * and the escape sequences around them. Cell size in these tests is 13x15 pixels (see {@link TerminalTestCase}).
 */
public class SixelTest extends TerminalTestCase {

    private static TerminalSixel decode(String data) {
        return decode(data, TerminalBitmap.MAX_BITMAP_PIXELS);
    }

    private static TerminalSixel decode(String data, int maxPixels) {
        TerminalSixel sixel = new TerminalSixel(maxPixels);
        for (int i = 0; i < data.length(); i++) sixel.feed(data.charAt(i));
        return sixel;
    }

    public void testDecodeRgbColorAndSize() {
        TerminalSixel sixel = decode("#0;2;100;0;0#0~~");
        assertFalse(sixel.getFailed());
        assertEquals(2, sixel.getWidth());
        assertEquals(6, sixel.getHeight());
        assertEquals(0xFFFF0000, sixel.getPixel(0, 0));
        assertEquals(0xFFFF0000, sixel.getPixel(1, 5));
    }

    public void testDecodeBitsArePerRow() {
        // '@' is 0x40 - 0x3F = 1: only the top pixel of the sixel is set.
        TerminalSixel sixel = decode("#0;2;0;0;100#0@");
        assertEquals(0xFF0000FF, sixel.getPixel(0, 0));
        assertEquals(0, sixel.getPixel(0, 1));
    }

    public void testDecodeRepeatAndNewLine() {
        TerminalSixel sixel = decode("!5~-~");
        assertEquals(5, sixel.getWidth());
        assertEquals(12, sixel.getHeight());
    }

    public void testDecodeRepeatIsClamped() {
        TerminalSixel sixel = decode("!99999~");
        assertFalse(sixel.getFailed());
        assertEquals(TerminalSixel.MAX_REPEAT, sixel.getWidth());
    }

    public void testRasterAttributesSetTheImageSize() {
        TerminalSixel sixel = decode("\"1;1;10;4~");
        assertEquals(10, sixel.getWidth());
        // The drawn sixel is 6 tall, the declared raster height of 4 crops it.
        assertEquals(4, sixel.getHeight());
    }

    public void testHlsColor() {
        // Sixel HLS has red at hue 120.
        TerminalSixel sixel = decode("#1;1;120;50;100#1~");
        assertEquals(0xFFFF0000, sixel.getPixel(0, 0));
    }

    public void testGraphicsCarriageReturnOverprints() {
        TerminalSixel sixel = decode("#0;2;100;0;0#0@$#1;2;0;100;0#1B");
        // '@' sets bit 0 red, then '$' returns and 'B' (bits 0 and 1) paints both green.
        assertEquals(0xFF00FF00, sixel.getPixel(0, 0));
        assertEquals(0xFF00FF00, sixel.getPixel(0, 1));
        assertEquals(1, sixel.getWidth());
    }

    public void testTooLargeImageFails() {
        TerminalSixel sixel = decode("!200~", 100);
        assertTrue(sixel.getFailed());
    }

    public void testImageIsPlacedInCellsAndCursorMovesBelow() {
        withTerminalSized(10, 5);
        // 26x12 pixels: 2 columns (13 px each) by 1 row (15 px).
        enterString("\033Pq#0;2;0;100;0!26~-!26~\033\\");
        assertCursorAt(1, 0);
        long style = getStyleAt(0, 0);
        assertTrue(TextStyle.isTerminalBitmap(style));
        assertEquals(0, TextStyle.getTerminalBitmapX(style));
        assertEquals(1, TextStyle.getTerminalBitmapX(getStyleAt(0, 1)));
        assertFalse(TextStyle.isTerminalBitmap(getStyleAt(0, 2)));
        TerminalBitmap bitmap = mTerminal.getScreen().getTerminalBitmap(style);
        assertNotNull(bitmap);
        assertEquals(26, bitmap.width);
        assertEquals(15, bitmap.height);
        assertEquals(1, mTerminal.getScreen().getTerminalBitmapCount());
        // The cells read as blanks, so copied text stays clean.
        assertLineIs(0, "          ");
    }

    public void testBackslashInSixelDataDoesNotEndTheString() {
        withTerminalSized(10, 5);
        // '\' (0x5C) is a valid sixel data byte; only ESC '\' ends the string.
        enterString("\033Pq\\\\\\\033\\A");
        assertEquals(1, mTerminal.getScreen().getTerminalBitmapCount());
        assertLineIs(1, "A         ");
    }

    public void testLineFeedInsideSixelIsNotACursorMotion() {
        withTerminalSized(10, 5);
        enterString("\033Pq~\r\n~\033\\");
        assertCursorAt(1, 0);
        // CR LF did not move the image: both sixels sit side by side, 2 pixels wide in one cell.
        TerminalBitmap bitmap = mTerminal.getScreen().getTerminalBitmap(getStyleAt(0, 0));
        assertEquals(1, bitmap.getColumns());
        assertEquals(1, bitmap.getRows());
    }

    public void testEscapeCancelsTheImage() {
        withTerminalSized(10, 5);
        enterString("\033Pq~~\033[2CA");
        assertEquals(0, mTerminal.getScreen().getTerminalBitmapCount());
        assertLineIs(0, "  A       ");
    }

    public void testTallImageScrollsTheScreen() {
        withTerminalSized(5, 3);
        enterString("X\r\n");
        // 90 pixels = 6 rows of 15 px, on a 3 row screen starting at row 1.
        StringBuilder data = new StringBuilder("\033Pq");
        for (int i = 0; i < 15; i++) data.append("~-");
        enterString(data.append("\033\\").toString());
        assertCursorAt(2, 0);
        assertTrue(TextStyle.isTerminalBitmap(getStyleAt(1, 0)));
        assertFalse(TextStyle.isTerminalBitmap(getStyleAt(2, 0)));
    }

    public void testOverwrittenImageIsFreed() {
        withTerminalSized(10, 5);
        enterString("\033Pq!26~\033\\");
        assertEquals(1, mTerminal.getScreen().getTerminalBitmapCount());
        enterString("\033[HXY");
        mTerminal.getScreen().gcTerminalBitmaps(true);
        assertEquals(0, mTerminal.getScreen().getTerminalBitmapCount());
    }

    public void testImageScrolledOutOfHistoryIsFreed() {
        withTerminalSized(10, 3);
        enterString("\033Pq~\033\\");
        assertEquals(1, mTerminal.getScreen().getTerminalBitmapCount());
        // Push the image past the whole history.
        int lines = mTerminal.getScreen().mTotalRows + 5;
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < lines; i++) text.append("line\r\n");
        enterString(text.toString());
        mTerminal.getScreen().gcTerminalBitmaps(true);
        assertEquals(0, mTerminal.getScreen().getTerminalBitmapCount());
    }

    public void testManyImagesStayWithinTheMemoryBudget() {
        withTerminalSized(80, 24);
        // 1040x360 pixels each = 1.5 MB; 200 of them would be 300 MB without the budget.
        StringBuilder image = new StringBuilder("\033Pq\"1;1;1040;360");
        for (int i = 0; i < 60; i++) image.append("!1040~-");
        image.append("\033\\");
        String sequence = image.toString();
        for (int i = 0; i < 200; i++) enterString(sequence);
        TerminalBuffer screen = mTerminal.getScreen();
        assertTrue(screen.getTerminalBitmapCount() > 0);
        assertTrue(screen.getTerminalBitmapCount() * 1040L * 360 * 4 <= TerminalBitmap.MAX_TOTAL_BYTES);
    }

    public void testPrimaryDeviceAttributesAdvertiseSixel() {
        withTerminalSized(10, 5);
        assertEnteringStringGivesResponse("\033[c", "\033[?64;1;2;4;6;9;15;18;21;22c");
    }

    public void testGraphicsAttributesQuery() {
        withTerminalSized(10, 5);
        assertEnteringStringGivesResponse("\033[?1;1;0S", "\033[?1;0;256S");
        assertEnteringStringGivesResponse("\033[?2;1;0S", "\033[?2;0;130;75S");
        assertEnteringStringGivesResponse("\033[?3;1;0S", "\033[?3;1;0S");
    }

    public void testOtherDeviceControlStringsStillWork() {
        withTerminalSized(10, 5);
        // DECRQSS conformance level must not be mistaken for sixel.
        assertEnteringStringGivesResponse("\033P$q\"p\033\\", "\033P1$r64;1\"p\033\\");
    }
}
