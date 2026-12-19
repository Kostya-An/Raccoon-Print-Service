package com.raccoon.printservice;

import android.graphics.Bitmap;

import java.io.IOException;
import java.io.OutputStream;
import java.util.Arrays;
import java.util.Locale;

/**
 * PWG Raster ({@code image/pwg-raster}) encoder for IPP Everywhere printers
 * (HP, Canon, Epson, Brother, Kyocera, Ricoh, Lexmark, Xerox and others).
 *
 * <p>Wire format follows PWG 5102.4 / CUPS {@code raster-stream.c}: the file
 * starts with the {@code "RaS2"} sync word, every page has a 1796-byte
 * big-endian page header and compressed scanlines using modified PackBits
 * with a row repeat counter.  The implementation emits 8-bit grayscale
 * ({@code sgray_8} / {@code black_8}) or grayscale placed into
 * {@code srgb_8}, which every PWG printer accepting one of those types can
 * consume.</p>
 */
public final class PwgRasterEncoder {

    public static final int HEADER_SIZE = 1796;
    private static final int CUPS_CSPACE_K = 3;
    private static final int CUPS_CSPACE_SW = 18;
    private static final int CUPS_CSPACE_SRGB = 19;

    private PwgRasterEncoder() {
    }

    /** Writes the PWG Raster document sync word. */
    public static void writeDocumentHeader(OutputStream out) throws IOException {
        out.write(new byte[]{'R', 'a', 'S', '2'});
    }

    /**
     * Encodes one page.
     *
     * @param bitmap          page content rendered at ~300 dpi
     * @param rotateClockwise landscape page that must be rotated onto a portrait sheet
     * @param targetW         portrait sheet width in pixels at {@code dpi}
     * @param targetH         portrait sheet height in pixels at {@code dpi}
     * @param dpi             HWResolution (e.g. 300 or 600)
     * @param rasterType      PWG type: {@code sgray_8}, {@code black_8} or {@code srgb_8}
     * @param pageSizeName    PWG media keyword, e.g. {@code iso_a4_210x297mm}
     * @param pageWidthPt     page width in points (for the page header)
     * @param pageHeightPt    page height in points
     * @param totalPages      total pages in the document (cupsInteger[0])
     */
    public static void writePage(OutputStream out, Bitmap bitmap, boolean rotateClockwise,
                                 int targetW, int targetH, int dpi, String rasterType,
                                 String pageSizeName, double pageWidthPt, double pageHeightPt,
                                 int totalPages) throws IOException {
        final int srcW = bitmap.getWidth();
        final int srcH = bitmap.getHeight();
        if (srcW <= 0 || srcH <= 0) {
            throw new IOException("Пустая страница документа");
        }

        final String type = rasterType == null ? PrinterEndpoint.PWG_SGRAY_8
                : rasterType.trim().toLowerCase(Locale.ROOT);
        final int bpp;
        final int colorSpace;
        final boolean invertForK;
        if (PrinterEndpoint.PWG_BLACK_8.equals(type)) {
            bpp = 1;
            colorSpace = CUPS_CSPACE_K;
            invertForK = true;
        } else if (PrinterEndpoint.PWG_SRGB_8.equals(type)) {
            bpp = 3;
            colorSpace = CUPS_CSPACE_SRGB;
            invertForK = false;
        } else {
            bpp = 1;
            colorSpace = CUPS_CSPACE_SW;
            invertForK = false;
        }
        final byte whiteByte = invertForK ? (byte) 0x00 : (byte) 0xFF;

        writePageHeader(out, targetW, targetH, dpi, bpp, colorSpace,
                pageSizeName, pageWidthPt, pageHeightPt, totalPages);

        // Content area in the not-yet-rotated orientation.
        final int contentWsrc = rotateClockwise ? srcH : srcW;
        final int contentHsrc = rotateClockwise ? srcW : srcH;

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

        final RowSink sink = new RowSink(out, targetW * bpp, bpp);
        final int[] rows = new int[srcW];

        if (!rotateClockwise) {
            final int[] xMap = new int[contentW];
            for (int x = 0; x < contentW; x++) {
                xMap[x] = (int) ((long) x * srcW / contentW);
            }
            int cachedSy = -1;
            for (int y = 0; y < targetH; y++) {
                byte[] line = sink.current();
                Arrays.fill(line, whiteByte);
                if (y >= offY && y < offY + contentH) {
                    int sy = (int) ((long) (y - offY) * srcH / contentH);
                    if (sy != cachedSy) {
                        bitmap.getPixels(rows, 0, srcW, 0, sy, srcW, 1);
                        cachedSy = sy;
                    }
                    for (int x = 0; x < contentW; x++) {
                        int g = gray(rows[xMap[x]]);
                        if (invertForK) {
                            g = 255 - g;
                        }
                        int offset = (offX + x) * bpp;
                        if (bpp == 1) {
                            line[offset] = (byte) g;
                        } else {
                            line[offset] = (byte) g;
                            line[offset + 1] = (byte) g;
                            line[offset + 2] = (byte) g;
                        }
                    }
                }
                sink.offer();
            }
        } else {
            // Landscape content rotated 90 degrees clockwise into portrait orientation.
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
                Arrays.fill(line, whiteByte);
                if (y >= offY && y < offY + contentH) {
                    int ry = (int) ((long) (y - offY) * srcW / contentH);
                    byte[] rotRow = rot[ry];
                    for (int x = 0; x < contentW; x++) {
                        int g = rotRow[xMap[x]] & 0xFF;
                        if (invertForK) {
                            g = 255 - g;
                        }
                        int offset = (offX + x) * bpp;
                        if (bpp == 1) {
                            line[offset] = (byte) g;
                        } else {
                            line[offset] = (byte) g;
                            line[offset + 1] = (byte) g;
                            line[offset + 2] = (byte) g;
                        }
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

    private static void writePageHeader(OutputStream out, int width, int height, int dpi,
                                        int bpp, int colorSpace, String pageSizeName,
                                        double pageWidthPt, double pageHeightPt,
                                        int totalPages) throws IOException {
        byte[] h = new byte[HEADER_SIZE];
        putAscii(h, 0, "PwgRaster");
        putAscii(h, 64, "white");
        // 128 MediaType, 192 OutputType stay empty.

        int pageW = (int) Math.max(1, Math.round(pageWidthPt));
        int pageH = (int) Math.max(1, Math.round(pageHeightPt));
        int bytesPerLine = width * bpp;

        putInt(h, 268, 0);               // CutMedia
        putInt(h, 272, 0);               // Duplex = simplex
        putInt(h, 276, dpi);             // HWResolution[0]
        putInt(h, 280, dpi);             // HWResolution[1]
        putInt(h, 284, 0);               // ImagingBoundingBox[0]
        putInt(h, 288, 0);               // ImagingBoundingBox[1]
        putInt(h, 292, pageW);           // ImagingBoundingBox[2]
        putInt(h, 296, pageH);           // ImagingBoundingBox[3]
        putInt(h, 340, 1);               // NumCopies
        putInt(h, 344, 0);               // Orientation: portrait
        putInt(h, 352, pageW);           // PageSize[0]
        putInt(h, 356, pageH);           // PageSize[1]

        putInt(h, 372, width);           // cupsWidth
        putInt(h, 376, height);          // cupsHeight
        putInt(h, 380, 0);               // cupsMediaType
        putInt(h, 384, 8);               // cupsBitsPerColor
        putInt(h, 388, bpp * 8);         // cupsBitsPerPixel
        putInt(h, 392, bytesPerLine);    // cupsBytesPerLine
        putInt(h, 396, 0);               // cupsColorOrder = CHUNKED
        putInt(h, 400, colorSpace);      // cupsColorSpace
        putInt(h, 404, 0);               // cupsCompression
        putInt(h, 420, bpp);             // cupsNumColors

        // PWG-defined entries in cupsInteger[] (offset 452).
        putInt(h, 452, totalPages);      // TotalPageCount
        putInt(h, 456, 1);               // CrossFeedTransform
        putInt(h, 460, 1);               // FeedTransform
        putInt(h, 464, 0);               // ImageBoxLeft
        putInt(h, 468, 0);               // ImageBoxTop
        putInt(h, 472, width);           // ImageBoxRight
        putInt(h, 476, height);          // ImageBoxBottom
        putInt(h, 480, 0x00FFFFFF);      // AlternatePrimary

        putAscii(h, 1732, pageSizeName == null ? "" : pageSizeName);
        out.write(h);
    }

    private static void putAscii(byte[] dst, int offset, String value) {
        if (value == null) {
            return;
        }
        byte[] b = value.getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        int n = Math.min(b.length, 63);
        System.arraycopy(b, 0, dst, offset, n);
    }

    private static void putInt(byte[] dst, int offset, int value) {
        dst[offset] = (byte) (value >>> 24);
        dst[offset + 1] = (byte) (value >>> 16);
        dst[offset + 2] = (byte) (value >>> 8);
        dst[offset + 3] = (byte) value;
    }

    /**
     * Modified PackBits over pixels (CUPS {@code cups_raster_write}):
     * 0..127 = repeat next pixel n+1 times, 129..255 = copy 257-n literal pixels,
     * 128 = no-op. Works for 1 byte (gray) and 3 byte (RGB) pixels.
     */
    private static int packBits(byte[] line, int pixels, int bpp, byte[] dest) {
        final int end = pixels * bpp;
        final int plast = end - bpp;
        int o = 0;
        int p = 0;
        while (p < end) {
            int start = p;
            p += bpp;
            if (p == end) {
                dest[o++] = 0;
                System.arraycopy(line, start, dest, o, bpp);
                o += bpp;
            } else if (pixelEquals(line, start, p, bpp)) {
                int count;
                for (count = 2; count < 128 && p < plast; count++, p += bpp) {
                    if (!pixelEquals(line, p, p + bpp, bpp)) {
                        break;
                    }
                }
                dest[o++] = (byte) (count - 1);
                System.arraycopy(line, p, dest, o, bpp);
                o += bpp;
                p += bpp;
            } else {
                int count;
                for (count = 1; count < 128 && p < plast; count++, p += bpp) {
                    if (pixelEquals(line, p, p + bpp, bpp)) {
                        break;
                    }
                }
                if (p >= plast && count < 128) {
                    count++;
                    p += bpp;
                }
                dest[o++] = (byte) (257 - count);
                int bytes = count * bpp;
                System.arraycopy(line, start, dest, o, bytes);
                o += bytes;
            }
        }
        return o;
    }

    private static boolean pixelEquals(byte[] data, int a, int b, int bpp) {
        for (int i = 0; i < bpp; i++) {
            if (data[a + i] != data[b + i]) {
                return false;
            }
        }
        return true;
    }

    /** Buffers scanlines; identical consecutive rows are stored once with repeat count. */
    private static final class RowSink {
        private final OutputStream out;
        private final int lineBytes;
        private final int pixels;
        private final int bpp;
        private final byte[] encoded;
        private byte[] pending;
        private byte[] current;
        private int repeat;

        RowSink(OutputStream out, int lineBytes) {
            this(out, lineBytes, 1);
        }

        RowSink(OutputStream out, int lineBytes, int bpp) {
            this.out = out;
            this.lineBytes = lineBytes;
            this.bpp = bpp;
            this.pixels = lineBytes / bpp;
            this.pending = new byte[lineBytes];
            this.current = new byte[lineBytes];
            this.encoded = new byte[lineBytes + lineBytes / 32 + 64];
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
            int length = packBits(pending, pixels, bpp, encoded);
            out.write(encoded, 0, length);
            repeat = 0;
        }
    }
}
