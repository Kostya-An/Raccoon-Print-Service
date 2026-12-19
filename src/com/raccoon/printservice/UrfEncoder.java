package com.raccoon.printservice;

import android.graphics.Bitmap;

import java.io.IOException;
import java.io.OutputStream;
import java.util.Arrays;
import java.util.Locale;

/**
 * Apple Raster (URF) encoder for the Xerox WorkCentre 3025.
 *
 * <p>The printer advertises {@code urf-supported: W8, RS600, ...}: 8-bit grayscale
 * ({@code W8}) at 600 dpi.  URF streams start with {@code "UNIRAST\0"} and a page count,
 * followed by a 32-byte page header and PackBits-compressed scanlines.  Each encoded
 * scanline also carries a repeat count so identical consecutive rows are stored once.</p>
 *
 * <p>The layout and compression below are a direct port of CUPS' Apple Raster writer
 * ({@code cups/raster-stream.c}, {@code _cupsRasterWriteHeader} / {@code cups_raster_write})
 * verified against this printer with IPP Print-Job tests.</p>
 */
public final class UrfEncoder {

    public static final int DPI = 600;
    private static final int BITS_PER_PIXEL = 8;
    private static final int CSPACE_SGRAY = 0;   // W8 -> CUPS_CSPACE_SW (sGray)
    private static final int DUPLEX_SIMPLEX = 1;
    private static final int DUPLEX_SHORT_EDGE = 2;
    private static final int DUPLEX_LONG_EDGE = 3;
    private static final int PRINT_QUALITY_NORMAL = 4;

    private UrfEncoder() {
    }

    /** Writes "UNIRAST\0" + big-endian 32-bit page count. */
    public static void writeDocumentHeader(OutputStream out, int pageCount) throws IOException {
        out.write(new byte[]{'U', 'N', 'I', 'R', 'A', 'S', 'T', 0});
        writeInt(out, pageCount);
    }

    /**
     * Encodes one page and appends it to the stream.
     *
     * @param bitmap          page raster in ARGB_8888; it is read as 300 dpi page content
     * @param rotateClockwise true for landscape documents that must be placed on a portrait sheet
     * @param targetW         portrait media width in pixels at 600 dpi
     * @param targetH         portrait media height in pixels at 600 dpi
     */
    public static void writePage(OutputStream out, Bitmap bitmap, boolean rotateClockwise,
                                 int targetW, int targetH) throws IOException {
        writePage(out, bitmap, rotateClockwise, targetW, targetH, DPI);
    }

    /**
     * Same as {@link #writePage(OutputStream, Bitmap, boolean, int, int)} with
     * a configurable raster resolution (printers advertising RS300 / RS600).
     */
    public static void writePage(OutputStream out, Bitmap bitmap, boolean rotateClockwise,
                                 int targetW, int targetH, int dpi) throws IOException {
        writePage(out, bitmap, rotateClockwise, targetW, targetH, dpi, "one-sided");
    }

    /**
     * Same as above with an explicit IPP {@code sides} value; duplex and
     * tumble flags are reflected in the URF page header (1 = simplex,
     * 3 = two-sided long edge, 2 = two-sided short edge).
     */
    public static void writePage(OutputStream out, Bitmap bitmap, boolean rotateClockwise,
                                 int targetW, int targetH, int dpi, String sides)
            throws IOException {
        writePageHeader(out, targetW, targetH, dpi, sides);

        final int srcW = bitmap.getWidth();
        final int srcH = bitmap.getHeight();
        if (srcW <= 0 || srcH <= 0) {
            throw new IOException("Пустая страница документа");
        }

        // Size of the not-yet-rotated content in the output orientation.
        final int contentWsrc = rotateClockwise ? srcH : srcW;
        final int contentHsrc = rotateClockwise ? srcW : srcH;

        // Fit the page inside the paper while preserving aspect ratio (letterbox if needed).
        // The source bitmap is rendered at 300 dpi, while the URF grid is 600 dpi.
        double scale = Math.min(targetW / (double) contentWsrc, targetH / (double) contentHsrc);
        int contentW = Math.max(1, (int) Math.round(contentWsrc * scale));
        int contentH = Math.max(1, (int) Math.round(contentHsrc * scale));
        if (contentW > targetW) {
            contentW = targetW;
        }
        if (contentH > targetH) {
            contentH = targetH;
        }
        final int offX = (targetW - contentW) / 2;
        final int offY = (targetH - contentH) / 2;

        final RowSink sink = new RowSink(out, targetW);
        final int[] rows = new int[srcW];

        if (!rotateClockwise) {
            // Portrait: one output row reads one source row.
            final int[] xMap = new int[contentW];
            for (int x = 0; x < contentW; x++) {
                xMap[x] = (int) ((long) x * srcW / contentW);
            }
            int cachedSy = -1;
            for (int y = 0; y < targetH; y++) {
                byte[] line = sink.current();
                Arrays.fill(line, (byte) 0xFF);
                if (y >= offY && y < offY + contentH) {
                    int sy = (int) ((long) (y - offY) * srcH / contentH);
                    if (sy != cachedSy) {
                        bitmap.getPixels(rows, 0, srcW, 0, sy, srcW, 1);
                        cachedSy = sy;
                    }
                    for (int x = 0; x < contentW; x++) {
                        int p = rows[xMap[x]];
                        line[offX + x] = (byte) gray(p);
                    }
                }
                sink.offer();
            }
        } else {
            // Landscape -> portrait: rotate the page 90 degrees clockwise into an 8-bit buffer.
            // rot[ry][rx] = source[x = ry][y = srcH - 1 - rx]
            final byte[][] rot = new byte[srcW][srcH];
            for (int sy = 0; sy < srcH; sy++) {
                bitmap.getPixels(rows, 0, srcW, 0, sy, srcW, 1);
                int rx = srcH - 1 - sy;
                for (int x = 0; x < srcW; x++) {
                    rot[x][rx] = (byte) gray(rows[x]);
                }
            }
            final int[] xMap = new int[contentW];
            for (int x = 0; x < contentW; x++) {
                xMap[x] = (int) ((long) x * srcH / contentW);
            }
            for (int y = 0; y < targetH; y++) {
                byte[] line = sink.current();
                Arrays.fill(line, (byte) 0xFF);
                if (y >= offY && y < offY + contentH) {
                    int ry = (int) ((long) (y - offY) * srcW / contentH);
                    byte[] rotRow = rot[ry];
                    for (int x = 0; x < contentW; x++) {
                        line[offX + x] = rotRow[xMap[x]];
                    }
                }
                sink.offer();
            }
        }
        sink.finish();
    }

    private static int gray(int argb) {
        int r = (argb >> 16) & 0xFF;
        int g = (argb >> 8) & 0xFF;
        int b = argb & 0xFF;
        return (r * 77 + g * 150 + b * 29) >> 8;
    }

    /** 32-byte Apple Raster page header. */
    private static void writePageHeader(OutputStream out, int width, int height, int dpi,
                                        String sides) throws IOException {
        byte duplex = (byte) DUPLEX_SIMPLEX;
        if (sides != null) {
            String s = sides.trim().toLowerCase(Locale.ROOT);
            if (s.equals("two-sided-long-edge") || s.equals("two-sided")) {
                duplex = (byte) DUPLEX_LONG_EDGE;
            } else if (s.equals("two-sided-short-edge")) {
                duplex = (byte) DUPLEX_SHORT_EDGE;
            }
        }
        byte[] header = new byte[32];
        header[0] = (byte) BITS_PER_PIXEL;       // 8 bits per pixel
        header[1] = (byte) CSPACE_SGRAY;         // 0 = sGray (W8)
        header[2] = duplex;                      // 1 simplex, 2 short-edge, 3 long-edge
        header[3] = (byte) PRINT_QUALITY_NORMAL; // 4 = normal
        header[4] = 0;                           // media type
        header[5] = 0;                           // media position
        putInt(header, 12, width);
        putInt(header, 16, height);
        putInt(header, 20, dpi);
        out.write(header);
    }

    /**
     * Modified PackBits as written by CUPS:
     *   0..127   -> repeat the following pixel (n + 1) times
     *   128      -> no-op
     *   129..255 -> copy the following (257 - n) pixels literally
     */
    private static int packBits(byte[] line, int width, byte[] dest) {
        int o = 0;
        int i = 0;
        while (i < width) {
            int j = i + 1;
            while (j < width && line[j] == line[i] && (j - i) < 128) {
                j++;
            }
            int run = j - i;
            if (run >= 2) {
                dest[o++] = (byte) (run - 1);
                dest[o++] = line[i];
                i = j;
            } else {
                int start = i;
                i++;
                while (i < width && (i - start) < 128) {
                    if (i + 1 < width && line[i] == line[i + 1]) {
                        break;
                    }
                    i++;
                }
                int count = i - start;
                dest[o++] = (byte) ((257 - count) & 0xFF);
                System.arraycopy(line, start, dest, o, count);
                o += count;
            }
        }
        return o;
    }

    /**
     * Buffers scanlines so identical consecutive rows are written once with their repeat
     * count (0..255 meaning 1..256 rows), exactly like the run-length layer in CUPS.
     */
    private static final class RowSink {
        private final OutputStream out;
        private final int width;
        private final byte[] encoded;
        private byte[] pending;
        private byte[] current;
        private int repeat;

        RowSink(OutputStream out, int width) {
            this.out = out;
            this.width = width;
            this.pending = new byte[width];
            this.current = new byte[width];
            this.encoded = new byte[width + width / 32 + 64];
        }

        byte[] current() {
            return current;
        }

        void offer() throws IOException {
            if (repeat == 0) {
                swapBuffers();
                repeat = 1;
                return;
            }
            if (repeat < 256 && Arrays.equals(pending, current)) {
                repeat++;
                return;
            }
            flush();
            swapBuffers();
            repeat = 1;
        }

        void finish() throws IOException {
            flush();
        }

        private void swapBuffers() {
            byte[] tmp = pending;
            pending = current;
            current = tmp;
        }

        private void flush() throws IOException {
            if (repeat == 0) {
                return;
            }
            out.write(repeat - 1);
            int length = packBits(pending, width, encoded);
            out.write(encoded, 0, length);
            repeat = 0;
        }
    }

    private static void writeInt(OutputStream out, int value) throws IOException {
        out.write((value >>> 24) & 0xFF);
        out.write((value >>> 16) & 0xFF);
        out.write((value >>> 8) & 0xFF);
        out.write(value & 0xFF);
    }

    private static void putInt(byte[] dst, int offset, int value) {
        dst[offset] = (byte) (value >>> 24);
        dst[offset + 1] = (byte) (value >>> 16);
        dst[offset + 2] = (byte) (value >>> 8);
        dst[offset + 3] = (byte) value;
    }
}
