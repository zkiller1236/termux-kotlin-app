package com.termux.terminal;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.Base64;
import java.util.zip.Deflater;

/**
 * The kitty graphics protocol ({@link KittyGraphics}): transmission, placement, deletion, replies and Unicode
 * placeholders. Cell size in these tests is 13x15 pixels (see {@link TerminalTestCase}).
 */
public class KittyGraphicsTest extends TerminalTestCase {

    private static final String PLACEHOLDER = new String(Character.toChars(KittyPlaceholder.PLACEHOLDER));

    private static String kitty(String control, byte[] data) {
        if (data == null) return "\033_G" + control + "\033\\";
        return "\033_G" + control + ";" + Base64.getEncoder().encodeToString(data) + "\033\\";
    }

    private static String ok(String keys) {
        return "\033_G" + keys + ";OK\033\\";
    }

    /** RGB bytes for a [width] x [height] image of one colour. */
    private static byte[] rgb(int width, int height, int r, int g, int b) {
        byte[] data = new byte[width * height * 3];
        for (int i = 0; i < data.length; i += 3) {
            data[i] = (byte) r;
            data[i + 1] = (byte) g;
            data[i + 2] = (byte) b;
        }
        return data;
    }

    private static byte[] deflate(byte[] input) {
        Deflater deflater = new Deflater();
        deflater.setInput(input);
        deflater.finish();
        byte[] buffer = new byte[input.length + 64];
        int length = deflater.deflate(buffer);
        deflater.end();
        return Arrays.copyOf(buffer, length);
    }

    private TerminalBitmap bitmapAt(int row, int column) {
        return mTerminal.getScreen().getTerminalBitmap(getStyleAt(row, column));
    }

    public void testQueryRepliesOkAndStoresNothing() {
        withTerminalSized(10, 5);
        assertEnteringStringGivesResponse(kitty("i=31,s=1,v=1,a=q,t=d,f=24", new byte[]{0, 0, 0}), ok("i=31"));
        assertEquals(0, mTerminal.getScreen().getKittyImageCount());
    }

    public void testEchoedRepliesAreNotAnswered() {
        withTerminalSized(10, 5);
        // A reply the tty echoed back must not start a reply loop.
        assertEnteringStringGivesResponse("\033_Gi=31;OK\033\\", "");
        assertEnteringStringGivesResponse("\033_Gi=31;EINVAL:Missing image size\033\\", "");
        assertEnteringStringGivesResponse("\033_Gi=99,I=13;OK\033\\", "");
        assertEnteringStringGivesResponse("\033_Gi=16,p=7;OK\033\\", "");
        assertEquals(0, mTerminal.getScreen().getKittyImageCount());
    }

    public void testFeatureQueryEchoesSupportedKeys() {
        withTerminalSized(10, 5);
        enterString(kitty("a=q,i=31,e=T,U=1,C=1,z=-1", null));
        String reply = mOutput.getOutputAndClear();
        assertTrue(reply, reply.startsWith("\033_Gi=31,e=T"));
        assertTrue(reply, reply.contains(",U=1") && reply.contains(",C=1"));
        enterString(kitty("a=q,i=34,e=p,X=3,Y=4", null));
        String offsets = mOutput.getOutputAndClear();
        assertTrue(offsets, offsets.contains(",X=3") && offsets.contains(",Y=4"));
        // Layering is not supported, so a non-default z is left out.
        assertFalse(reply, reply.contains("z="));
        assertTrue(reply, reply.endsWith(";OK\033\\"));
    }

    public void testFeatureQueryForAnimationReportsNoSupport() {
        withTerminalSized(10, 5);
        assertEnteringStringGivesResponse(kitty("a=q,i=33,e=f", null), ok("i=33"));
    }

    public void testTransmitAndDisplayRgb() {
        withTerminalSized(10, 5);
        // 26x15 pixels: 2 columns by 1 row.
        assertEnteringStringGivesResponse(kitty("a=T,i=1,f=24,s=26,v=15", rgb(26, 15, 255, 0, 0)), ok("i=1"));
        TerminalBitmap bitmap = bitmapAt(0, 0);
        assertNotNull(bitmap);
        assertEquals(1L, bitmap.kittyImageId);
        assertEquals(2, bitmap.columns);
        assertEquals(1, bitmap.rows);
        assertSame(bitmap, bitmapAt(0, 1));
        assertFalse(TextStyle.isTerminalBitmap(getStyleAt(0, 2)));
        assertEquals(0xFFFF0000, bitmap.image.pixels[0]);
        // kitty moves the cursor right by the columns, staying on the image's last row.
        assertCursorAt(0, 2);
    }

    public void testRgbaIsConvertedToArgb() {
        withTerminalSized(10, 5);
        enterString(kitty("a=t,i=2,f=32,s=1,v=1", new byte[]{10, 20, 30, 40}));
        assertEquals(0x280A141E, mTerminal.getScreen().getKittyImage(2).image.pixels[0]);
    }

    public void testChunkedTransmission() {
        withTerminalSized(10, 5);
        String encoded = Base64.getEncoder().encodeToString(rgb(4, 4, 0, 255, 0));
        String first = encoded.substring(0, 16);
        String rest = encoded.substring(16);
        enterString("\033_Ga=T,i=3,f=24,s=4,v=4,m=1;" + first + "\033\\");
        assertEquals(0, mTerminal.getScreen().getKittyImageCount());
        assertEquals("", mOutput.getOutputAndClear());
        assertEnteringStringGivesResponse("\033_Gm=0;" + rest + "\033\\", ok("i=3"));
        assertEquals(0xFF00FF00, mTerminal.getScreen().getKittyImage(3).image.pixels[15]);
        assertNotNull(bitmapAt(0, 0));
    }

    public void testZlibCompression() {
        withTerminalSized(10, 5);
        enterString(kitty("a=t,i=4,f=24,s=3,v=2,o=z", deflate(rgb(3, 2, 0, 0, 255))));
        assertEquals(0xFF0000FF, mTerminal.getScreen().getKittyImage(4).image.pixels[5]);
    }

    public void testPngGoesThroughTheImageDecoder() {
        KittyGraphics.ImageDecoder original = KittyGraphics.getImageDecoder();
        try {
            KittyGraphics.setImageDecoder((data, length, maxPixels) ->
                length == 3 ? new TerminalImage(new int[]{1, 2, 3, 4}, 2, 2) : null);
            withTerminalSized(10, 5);
            assertEnteringStringGivesResponse(kitty("a=t,i=5,f=100", new byte[]{1, 2, 3}), ok("i=5"));
            assertEquals(2, mTerminal.getScreen().getKittyImage(5).image.width);
            enterString(kitty("a=t,i=6,f=100", new byte[]{1, 2}));
            assertTrue(mOutput.getOutputAndClear().startsWith("\033_Gi=6;EBADPNG"));
        } finally {
            KittyGraphics.setImageDecoder(original);
        }
    }

    public void testTemporaryFileIsReadAndDeleted() throws IOException {
        withTerminalSized(10, 5);
        File file = File.createTempFile("tty-graphics-protocol-", ".rgb");
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(rgb(2, 2, 255, 255, 255));
        }
        String path = file.getAbsolutePath();
        assertEnteringStringGivesResponse(kitty("a=t,i=7,f=24,s=2,v=2,t=t", path.getBytes()), ok("i=7"));
        assertEquals(0xFFFFFFFF, mTerminal.getScreen().getKittyImage(7).image.pixels[3]);
        assertFalse(file.exists());
    }

    public void testFileIsReadButKeptAndOffsetHonoured() throws IOException {
        withTerminalSized(10, 5);
        File file = File.createTempFile("kitty-image-", ".rgb");
        try {
            try (FileOutputStream out = new FileOutputStream(file)) {
                out.write(new byte[]{9, 9});
                out.write(rgb(1, 1, 1, 2, 3));
            }
            enterString(kitty("a=t,i=8,f=24,s=1,v=1,t=t,O=2,S=3", file.getAbsolutePath().getBytes()));
            assertEquals(0xFF010203, mTerminal.getScreen().getKittyImage(8).image.pixels[0]);
            // Not deleted: the name lacks tty-graphics-protocol.
            assertTrue(file.exists());
        } finally {
            file.delete();
        }
    }

    public void testUnreadableFilesAllGiveTheSameReply() {
        withTerminalSized(10, 5);
        String expected = "\033_Gi=9;EBADF:Failed to read image file\033\\";
        assertEnteringStringGivesResponse(kitty("a=t,i=9,f=24,s=1,v=1,t=f", "/nonexistent/image".getBytes()), expected);
        assertEnteringStringGivesResponse(kitty("a=t,i=9,f=24,s=1,v=1,t=f", "/proc/self/status".getBytes()), expected);
        assertEnteringStringGivesResponse(kitty("a=t,i=9,f=24,s=1,v=1,t=f", "relative/path".getBytes()), expected);
        assertEnteringStringGivesResponse(kitty("a=t,i=9,f=24,s=1,v=1,t=f", System.getProperty("java.io.tmpdir").getBytes()), expected);
    }

    public void testSharedMemoryIsRefused() {
        withTerminalSized(10, 5);
        enterString(kitty("a=t,i=10,f=24,s=1,v=1,t=s", "/shm-name".getBytes()));
        assertTrue(mOutput.getOutputAndClear().startsWith("\033_Gi=10;EBADF"));
    }

    public void testTempFileDeleteRule() {
        assertTrue(KittyGraphics.isDeletableTempFile("/data/data/com.termux/files/usr/tmp/tty-graphics-protocol-1.png"));
        assertTrue(KittyGraphics.isDeletableTempFile("/data/user/10/com.termux/files/usr/tmp/x/tty-graphics-protocol"));
        assertFalse(KittyGraphics.isDeletableTempFile("/data/data/com.termux/files/home/tty-graphics-protocol.png"));
        assertFalse(KittyGraphics.isDeletableTempFile("/data/data/com.termux/files/usr/tmp/image.png"));
    }

    public void testPutOfMissingImageIsAnError() {
        withTerminalSized(10, 5);
        enterString(kitty("a=p,i=99", null));
        assertTrue(mOutput.getOutputAndClear().startsWith("\033_Gi=99;ENOENT"));
    }

    public void testColumnsAndRowsScaleTheImage() {
        withTerminalSized(10, 5);
        enterString(kitty("a=t,i=11,f=24,s=1,v=1,q=1", rgb(1, 1, 0, 0, 0)));
        enterString(kitty("a=p,i=11,c=4,r=2,q=1", null));
        TerminalBitmap bitmap = bitmapAt(0, 0);
        assertEquals(4, bitmap.columns);
        assertEquals(2, bitmap.rows);
        assertSame(bitmap, bitmapAt(1, 3));
        // A square image in a 52x30 pixel area is letterboxed: 30 pixels wide, centred.
        assertEquals(30f / 13, bitmap.boxWidth, 0.001f);
        assertEquals(2f, bitmap.boxHeight, 0.001f);
        assertEquals((4 - 30f / 13) / 2, bitmap.boxX, 0.001f);
        assertCursorAt(1, 4);
    }

    public void testOnlyColumnsKeepsTheAspectRatio() {
        withTerminalSized(10, 5);
        // 26x30 pixels shown 1 column wide: 13x15 pixels, one row.
        enterString(kitty("a=T,i=12,f=24,s=26,v=30,c=1,q=1", rgb(26, 30, 0, 0, 0)));
        TerminalBitmap bitmap = bitmapAt(0, 0);
        assertEquals(1, bitmap.columns);
        assertEquals(1, bitmap.rows);
    }

    public void testCursorStaysWithC1AndImageIsCutAtTheBottom() {
        withTerminalSized(10, 3);
        enterString("\r\n\r\n");
        enterString(kitty("a=T,i=13,f=24,s=13,v=45,C=1,q=1", rgb(13, 45, 0, 0, 0)));
        assertCursorAt(2, 0);
        assertNotNull(bitmapAt(2, 0));
        // No scrolling: the image's first slice row stays on the last screen row, the rest is cut off.
        assertEquals(0, TextStyle.getTerminalBitmapY(getStyleAt(2, 0)));
        assertFalse(TextStyle.isTerminalBitmap(getStyleAt(0, 0)));
    }

    public void testTallImageScrollsAndCursorEndsOnItsLastRow() {
        withTerminalSized(10, 3);
        enterString("\r\n\r\n");
        // 3 rows tall from the last row: the screen scrolls by 2.
        enterString(kitty("a=T,i=14,f=24,s=13,v=45,q=1", rgb(13, 45, 0, 0, 0)));
        assertEquals(0, TextStyle.getTerminalBitmapY(getStyleAt(0, 0)));
        assertEquals(2, TextStyle.getTerminalBitmapY(getStyleAt(2, 0)));
        assertCursorAt(2, 1);
    }

    public void testSourceRectangle() {
        withTerminalSized(10, 5);
        enterString(kitty("a=T,i=15,f=24,s=40,v=30,x=10,y=5,w=13,h=15,q=1", rgb(40, 30, 0, 0, 0)));
        TerminalBitmap bitmap = bitmapAt(0, 0);
        assertEquals(10, bitmap.srcX);
        assertEquals(5, bitmap.srcY);
        assertEquals(13, bitmap.srcWidth);
        assertEquals(15, bitmap.srcHeight);
        assertEquals(1, bitmap.columns);
    }

    public void testPlacementWithSameIdIsReplaced() {
        withTerminalSized(10, 5);
        enterString(kitty("a=t,i=16,f=24,s=13,v=15,q=1", rgb(13, 15, 0, 0, 0)));
        enterString(kitty("a=p,i=16,p=7,q=1", null));
        enterString("\r\n\r\n");
        assertEnteringStringGivesResponse(kitty("a=p,i=16,p=7", null), ok("i=16,p=7"));
        assertNull(bitmapAt(0, 0));
        assertFalse(TextStyle.isTerminalBitmap(getStyleAt(0, 0)));
        assertNotNull(bitmapAt(2, 0));
    }

    public void testDeleteVisibleKeepsDataUnlessUppercase() {
        withTerminalSized(10, 5);
        enterString(kitty("a=T,i=17,f=24,s=13,v=15,q=1", rgb(13, 15, 0, 0, 0)));
        enterString(kitty("a=d", null));
        assertFalse(TextStyle.isTerminalBitmap(getStyleAt(0, 0)));
        assertEquals(1, mTerminal.getScreen().getKittyImageCount());
        enterString(kitty("a=p,i=17,q=1", null));
        enterString(kitty("a=d,d=A", null));
        assertEquals(0, mTerminal.getScreen().getKittyImageCount());
        assertEquals("", mOutput.getOutputAndClear());
    }

    public void testDeleteByIdAndByNumber() {
        withTerminalSized(10, 5);
        enterString(kitty("a=T,i=18,f=24,s=13,v=15,q=1", rgb(13, 15, 0, 0, 0)));
        enterString(kitty("a=d,d=I,i=18", null));
        assertNull(mTerminal.getScreen().getKittyImage(18));
        assertFalse(TextStyle.isTerminalBitmap(getStyleAt(0, 0)));

        enterString(kitty("a=T,I=5,f=24,s=13,v=15,q=1", rgb(13, 15, 0, 0, 0)));
        assertEquals(1, mTerminal.getScreen().getKittyImageCount());
        enterString(kitty("a=d,d=N,I=5", null));
        assertEquals(0, mTerminal.getScreen().getKittyImageCount());
    }

    public void testDeleteByCellColumnRowAndCursor() {
        withTerminalSized(10, 5);
        enterString(kitty("a=t,i=19,f=24,s=13,v=15,q=1", rgb(13, 15, 0, 0, 0)));
        enterString(kitty("a=p,i=19,q=1", null)); // at (0, 0), cursor to (0, 1)
        enterString("\r\n");
        enterString(kitty("a=p,i=19,q=1", null)); // at (1, 0)
        enterString(kitty("a=d,d=p,x=1,y=1", null));
        assertNull(bitmapAt(0, 0));
        assertNotNull(bitmapAt(1, 0));
        enterString(kitty("a=d,d=y,y=2", null));
        assertNull(bitmapAt(1, 0));

        enterString("\033[1;1H");
        enterString(kitty("a=p,i=19,q=1,C=1", null));
        enterString(kitty("a=d,d=c", null));
        assertNull(bitmapAt(0, 0));
        enterString(kitty("a=p,i=19,q=1,C=1", null));
        enterString(kitty("a=d,d=x,x=1", null));
        assertNull(bitmapAt(0, 0));
        // Still stored: only lowercase deletes.
        assertNotNull(mTerminal.getScreen().getKittyImage(19));
    }

    public void testDeleteRange() {
        withTerminalSized(10, 5);
        for (int id = 20; id <= 23; id++) enterString(kitty("a=t,i=" + id + ",f=24,s=1,v=1,q=1", rgb(1, 1, 0, 0, 0)));
        enterString(kitty("a=d,d=R,x=21,y=22", null));
        assertNotNull(mTerminal.getScreen().getKittyImage(20));
        assertNull(mTerminal.getScreen().getKittyImage(21));
        assertNull(mTerminal.getScreen().getKittyImage(22));
        assertNotNull(mTerminal.getScreen().getKittyImage(23));
    }

    public void testNumberGetsAnAssignedIdAndPutFindsTheNewest() {
        withTerminalSized(10, 5);
        enterString(kitty("a=t,I=13,f=24,s=1,v=1", rgb(1, 1, 0, 0, 0)));
        String reply = mOutput.getOutputAndClear();
        assertTrue(reply, reply.matches("\033_Gi=\\d+,I=13;OK\033\\\\"));
        enterString(kitty("a=t,I=13,f=24,s=1,v=1,q=1", rgb(1, 1, 0, 0, 0)));
        assertEquals(2, mTerminal.getScreen().getKittyImageCount());
        enterString(kitty("a=p,I=13,q=1", null));
        TerminalBitmap bitmap = bitmapAt(0, 0);
        assertEquals(mTerminal.getScreen().getKittyImageByNumber(13).id, bitmap.kittyImageId);
    }

    public void testIdAndNumberTogetherIsAnError() {
        withTerminalSized(10, 5);
        enterString(kitty("a=t,i=1,I=2,f=24,s=1,v=1", rgb(1, 1, 0, 0, 0)));
        assertTrue(mOutput.getOutputAndClear().startsWith("\033_Gi=1,I=2;EINVAL"));
    }

    public void testQuietSuppressesReplies() {
        withTerminalSized(10, 5);
        assertEnteringStringGivesResponse(kitty("a=t,i=24,f=24,s=1,v=1,q=1", rgb(1, 1, 0, 0, 0)), "");
        enterString(kitty("a=p,i=999,q=1", null));
        assertTrue(mOutput.getOutputAndClear().contains("ENOENT"));
        assertEnteringStringGivesResponse(kitty("a=p,i=999,q=2", null), "");
    }

    public void testMissingSizeAndShortDataAreErrors() {
        withTerminalSized(10, 5);
        enterString(kitty("a=t,i=25,f=24", rgb(1, 1, 0, 0, 0)));
        assertTrue(mOutput.getOutputAndClear().startsWith("\033_Gi=25;EINVAL"));
        enterString(kitty("a=t,i=25,f=24,s=2,v=2", rgb(1, 1, 0, 0, 0)));
        assertTrue(mOutput.getOutputAndClear().startsWith("\033_Gi=25;ENODATA"));
    }

    public void testOtherApcStringsAreIgnored() {
        withTerminalSized(10, 5);
        enterString("\033_Xhello\033\\A");
        assertLineIs(0, "A         ");
        assertEquals("", mOutput.getOutputAndClear());
    }

    public void testUnicodePlaceholders() {
        withTerminalSized(10, 5);
        assertEquals(1, WcWidth.width(KittyPlaceholder.PLACEHOLDER));
        assertEquals(0, WcWidth.width(0x0305));
        enterString(kitty("a=T,U=1,i=42,f=24,s=2,v=2,c=3,r=2,q=2", rgb(2, 2, 0, 0, 0)));
        assertArrayEquals(new int[]{3, 2}, mTerminal.getScreen().getKittyImage(42).virtualPlacement(0));
        // A virtual placement writes no cells and keeps the cursor still.
        assertFalse(TextStyle.isTerminalBitmap(getStyleAt(0, 0)));
        assertCursorAt(0, 0);

        // Row 1 given by diacritic; the first cell names its column, the next two are inferred from the left.
        enterString("\033[38;5;42m" + PLACEHOLDER + "\u030D\u0305" + PLACEHOLDER + PLACEHOLDER + "\033[39m");
        TerminalRow row = mTerminal.getScreen().allocateFullLineIfNecessary(mTerminal.getScreen().externalToInternalRow(0));
        assertTrue(row.mHasKittyPlaceholder);
        long[] ids = new long[10];
        int[] rows = new int[10];
        int[] columns = new int[10];
        assertTrue(KittyPlaceholder.resolveRow(row, 10, ids, rows, columns));
        assertEquals(42L, ids[0]);
        assertEquals(1, rows[0]);
        assertEquals(0, columns[0]);
        assertEquals(42L, ids[2]);
        assertEquals(1, rows[2]);
        assertEquals(2, columns[2]);
        assertEquals(-1L, ids[3]);
    }

    public void testPlaceholderTruecolorIdAndHighByte() {
        withTerminalSized(10, 5);
        // Image id 42 + (2 << 24): low 24 bits in the RGB colour, the high byte in the third diacritic (U+030E = 2).
        enterString("\033[38;2;0;0;42m" + PLACEHOLDER + "\u0305\u0305\u030E");
        TerminalRow row = mTerminal.getScreen().allocateFullLineIfNecessary(mTerminal.getScreen().externalToInternalRow(0));
        long[] ids = new long[10];
        assertTrue(KittyPlaceholder.resolveRow(row, 10, ids, new int[10], new int[10]));
        assertEquals(42L + (2L << 24), ids[0]);
    }

    public void testDiacriticTable() {
        assertEquals(0, KittyPlaceholder.diacriticValue(0x0305));
        assertEquals(1, KittyPlaceholder.diacriticValue(0x030D));
        assertEquals(296, KittyPlaceholder.diacriticValue(0x1D244));
        assertEquals(-1, KittyPlaceholder.diacriticValue('a'));
    }

    public void testSliceRectsAtNaturalSize() {
        // A 20 pixel wide image at 13 pixel cells: the second cell shows pixels 13..20 over 7/13 of its width.
        float[] out = new float[8];
        assertTrue(TerminalBitmap.sliceRects(0, 0, 20, 15, 0f, 0f, 20f / 13, 1f, 1, 0, out));
        assertEquals(0f, out[0], 0.001f);
        assertEquals(7f / 13, out[2], 0.001f);
        assertEquals(13f, out[4], 0.001f);
        assertEquals(20f, out[6], 0.001f);
        assertFalse(TerminalBitmap.sliceRects(0, 0, 20, 15, 0f, 0f, 20f / 13, 1f, 2, 0, out));
    }

    public void testAlternateScreenHasItsOwnImagesAndClearsThem() {
        withTerminalSized(10, 5);
        enterString(kitty("a=t,i=26,f=24,s=1,v=1,q=1", rgb(1, 1, 0, 0, 0)));
        enterString("\033[?1049h");
        assertNull(mTerminal.getScreen().getKittyImage(26));
        enterString(kitty("a=t,i=27,f=24,s=1,v=1,q=1", rgb(1, 1, 0, 0, 0)));
        enterString("\033[?1049l");
        assertNotNull(mTerminal.getScreen().getKittyImage(26));
        enterString("\033[?1049h");
        assertNull("entering the alternate screen clears its images", mTerminal.getScreen().getKittyImage(27));
    }

    public void testResetClearsImages() {
        withTerminalSized(10, 5);
        enterString(kitty("a=T,i=28,f=24,s=1,v=1,q=1", rgb(1, 1, 0, 0, 0)));
        enterString("\033c");
        assertEquals(0, mTerminal.getScreen().getKittyImageCount());
    }

    public void testMemoryBudgetEvictsOldImages() {
        withTerminalSized(10, 5);
        // 2048x2048 RGBA is 16 MiB each; zlib keeps the escape codes small. 20 of them would be 320 MiB.
        byte[] compressed = deflate(new byte[2048 * 2048 * 4]);
        for (int i = 0; i < 20; i++) {
            enterString(kitty("a=t,i=" + (100 + i) + ",f=32,s=2048,v=2048,o=z,q=1", compressed));
            assertTrue(mTerminal.getScreen().getImageBytes() <= TerminalBitmap.MAX_TOTAL_BYTES);
        }
        assertNotNull("the newest image is kept", mTerminal.getScreen().getKittyImage(119));
        assertNull("the oldest image was evicted", mTerminal.getScreen().getKittyImage(100));
    }

    public void testSixelStillWorksAlongside() {
        withTerminalSized(10, 5);
        enterString(kitty("a=T,i=29,f=24,s=13,v=15,q=1", rgb(13, 15, 0, 0, 0)));
        enterString("\033Pq#0;2;0;100;0!13~-!13~\033\\");
        TerminalBitmap sixel = bitmapAt(0, 1);
        assertNotNull(sixel);
        assertEquals(0L, sixel.kittyImageId);
        assertTrue(sixel.ownsImage);
        // Deleting kitty images leaves the sixel alone.
        enterString(kitty("a=d,d=A", null));
        assertNotNull(bitmapAt(0, 1));
    }

    // Stacking, as kb draws: a base frame, then small patches placed with pixel offsets over it.

    /** A base frame of 2x2 cells (26x30 pixels) at the top left, cursor kept. */
    private void baseFrame() {
        enterString(kitty("a=T,i=70,p=1,f=24,s=26,v=30,C=1,q=2", rgb(26, 30, 255, 255, 255)));
    }

    private void patch(int id, int width, int height, String keys) {
        enterString(kitty("a=t,i=" + id + ",f=24,s=" + width + ",v=" + height + ",q=2", rgb(width, height, 255, 0, 0)));
        enterString("\033[1;1H" + kitty("a=p,i=" + id + ",p=1," + keys + ",C=1,q=2", null));
    }

    public void testPatchWithOffsetStacksOverTheBase() {
        withTerminalSized(10, 5);
        baseFrame();
        patch(71, 5, 5, "X=3,Y=4,z=1");
        TerminalBitmap top = bitmapAt(0, 0);
        assertEquals(71L, top.kittyImageId);
        assertEquals(3f / 13, top.boxX, 0.001f);
        assertEquals(4f / 15, top.boxY, 0.001f);
        assertEquals(1, top.columns);
        // The part of the cell the patch does not cover still shows the base.
        long below = top.underlay(0, 0);
        assertEquals(70L, mTerminal.getScreen().getTerminalBitmap(below).kittyImageId);
        // The next cell is untouched base.
        assertEquals(70L, bitmapAt(0, 1).kittyImageId);
    }

    public void testOpaquePatchCoveringTheCellKeepsNothingUnder() {
        withTerminalSized(10, 5);
        baseFrame();
        patch(72, 13, 15, "z=1");
        assertEquals(0L, bitmapAt(0, 0).underlay(0, 0));
    }

    public void testTransparentPatchKeepsTheBaseUnder() {
        withTerminalSized(10, 5);
        baseFrame();
        enterString(kitty("a=t,i=73,f=32,s=13,v=15,q=2", new byte[13 * 15 * 4]));
        enterString("\033[1;1H" + kitty("a=p,i=73,p=1,C=1,q=2", null));
        assertTrue(bitmapAt(0, 0).underlay(0, 0) != 0L);
    }

    public void testRepeatedPatchesDoNotPileUp() {
        withTerminalSized(10, 5);
        baseFrame();
        for (int i = 0; i < 20; i++) patch(80 + i, 5, 5, "X=3,Y=4");
        TerminalBitmap top = bitmapAt(0, 0);
        assertEquals(99L, top.kittyImageId);
        // Earlier patches at the same spot are hidden by the newest one: only the base is kept under it.
        TerminalBitmap under = mTerminal.getScreen().getTerminalBitmap(top.underlay(0, 0));
        assertEquals(70L, under.kittyImageId);
        assertEquals(0L, under.underlay(0, 0));
        mTerminal.getScreen().gcTerminalBitmaps(true);
        assertTrue(mTerminal.getScreen().getTerminalBitmapCount() <= 3);
    }

    public void testDeletingAPatchRevealsTheBase() {
        withTerminalSized(10, 5);
        baseFrame();
        patch(74, 5, 5, "X=3,Y=4");
        enterString(kitty("a=d,d=i,i=74", null));
        assertEquals(70L, bitmapAt(0, 0).kittyImageId);
    }

    public void testLayersUnderAShownSliceSurviveGc() {
        withTerminalSized(10, 5);
        baseFrame();
        patch(75, 5, 5, "X=3,Y=4");
        mTerminal.getScreen().gcTerminalBitmaps(true);
        long below = bitmapAt(0, 0).underlay(0, 0);
        assertNotNull(mTerminal.getScreen().getTerminalBitmap(below));
    }

    public void testCellsOutsideALetterboxedImageKeepWhatTheyShow() {
        withTerminalSized(10, 5);
        baseFrame();
        // A 1x3 image letterboxed into 3x1 cells (39x15 px) is 5 px wide at 17..22: inside the middle column only.
        enterString(kitty("a=t,i=76,f=24,s=1,v=3,q=2", rgb(1, 3, 0, 0, 255)));
        enterString("\033[1;1H" + kitty("a=p,i=76,p=1,c=3,r=1,C=1,q=2", null));
        assertEquals(70L, bitmapAt(0, 0).kittyImageId);
        assertEquals(76L, bitmapAt(0, 1).kittyImageId);
    }

    private static void assertArrayEquals(int[] expected, int[] actual) {
        assertTrue(Arrays.toString(actual), Arrays.equals(expected, actual));
    }
}
