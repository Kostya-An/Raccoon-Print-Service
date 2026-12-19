package com.raccoon.printservice;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Builds a minimal one-page PDF containing a single JPEG image.
 * Used for printers that accept {@code application/pdf} but not raster
 * formats, so images can still be printed on them.
 */
public final class PdfImageBuilder {

    private PdfImageBuilder() {
    }

    /** One page of a generated PDF: a JPEG covering the full MediaBox. */
    public static final class PageImage {
        public final File jpegFile;
        public final int width;
        public final int height;

        public PageImage(File jpegFile, int width, int height) {
            this.jpegFile = jpegFile;
            this.width = width;
            this.height = height;
        }
    }

    /**
     * Writes a one-page PDF (MediaBox pageW x pageH points) displaying the
     * given JPEG across the whole page.
     */
    public static void writeImagePdf(File jpegFile, int imgW, int imgH,
                                     double pageW, double pageH, File outFile) throws IOException {
        List<PageImage> pages = new ArrayList<>();
        pages.add(new PageImage(jpegFile, imgW, imgH));
        writeImagesPdf(pages, pageW, pageH, outFile);
    }

    /**
     * Writes a multi-page PDF where every page has the same MediaBox and one
     * JPEG image stretched over it (used for selected PDF page ranges and
     * for wrapping images).
     */
    public static void writeImagesPdf(List<PageImage> pages, double pageW, double pageH,
                                      File outFile) throws IOException {
        if (pages == null || pages.isEmpty()) {
            throw new IOException("Нет страниц для PDF");
        }
        final int n = pages.size();
        final int objectCount = 3 * n + 2;
        long[] offsets = new long[objectCount + 1];
        String box = fmt(pageW) + " " + fmt(pageH);

        try (CountingOutputStream out = new CountingOutputStream(
                new BufferedOutputStream(new FileOutputStream(outFile), 1 << 16))) {
            writeAscii(out, "%PDF-1.4\n%");
            out.write(new byte[]{(byte) 0xE2, (byte) 0xE3, (byte) 0xCF, (byte) 0xD3});
            writeAscii(out, "\n");

            offsets[1] = out.count();
            writeAscii(out, "1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n");

            offsets[2] = out.count();
            StringBuilder kids = new StringBuilder();
            for (int i = 0; i < n; i++) {
                if (i > 0) {
                    kids.append(' ');
                }
                kids.append(3 + i * 3).append(" 0 R");
            }
            writeAscii(out, "2 0 obj\n<< /Type /Pages /Kids [" + kids
                    + "] /Count " + n + " >>\nendobj\n");

            for (int i = 0; i < n; i++) {
                PageImage page = pages.get(i);
                int pageObj = 3 + i * 3;
                int imageObj = 4 + i * 3;
                int contentObj = 5 + i * 3;

                offsets[pageObj] = out.count();
                writeAscii(out, pageObj + " 0 obj\n"
                        + "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 " + box + "]"
                        + " /Resources << /XObject << /Im0 " + imageObj + " 0 R >> >>"
                        + " /Contents " + contentObj + " 0 R >>\nendobj\n");

                offsets[imageObj] = out.count();
                writeAscii(out, imageObj + " 0 obj\n"
                        + "<< /Type /XObject /Subtype /Image /Width " + page.width
                        + " /Height " + page.height
                        + " /ColorSpace /DeviceRGB /BitsPerComponent 8"
                        + " /Filter /DCTDecode /Length " + page.jpegFile.length()
                        + " >>\nstream\n");
                try (InputStream in = new FileInputStream(page.jpegFile)) {
                    byte[] buf = new byte[65536];
                    int r;
                    while ((r = in.read(buf)) > 0) {
                        out.write(buf, 0, r);
                    }
                }
                writeAscii(out, "\nendstream\nendobj\n");

                String content = "q\n" + fmt(pageW) + " 0 0 " + fmt(pageH)
                        + " 0 0 cm\n/Im0 Do\nQ\n";
                byte[] contentBytes = content.getBytes(StandardCharsets.US_ASCII);
                offsets[contentObj] = out.count();
                writeAscii(out, contentObj + " 0 obj\n<< /Length " + contentBytes.length
                        + " >>\nstream\n");
                out.write(contentBytes);
                writeAscii(out, "endstream\nendobj\n");
            }

            long xref = out.count();
            writeAscii(out, "xref\n0 " + (objectCount + 1) + "\n");
            writeAscii(out, "0000000000 65535 f \n");
            for (int obj = 1; obj <= objectCount; obj++) {
                writeAscii(out, String.format(Locale.ROOT, "%010d 00000 n \n", offsets[obj]));
            }
            writeAscii(out, "trailer\n<< /Size " + (objectCount + 1)
                    + " /Root 1 0 R >>\nstartxref\n" + xref + "\n%%EOF\n");
        }
    }

    private static String fmt(double v) {
        return String.format(Locale.ROOT, "%.2f", v);
    }

    private static void writeAscii(OutputStream out, String s) throws IOException {
        out.write(s.getBytes(StandardCharsets.US_ASCII));
    }

    private static final class CountingOutputStream extends FilterOutputStream {
        private long count;

        CountingOutputStream(OutputStream out) {
            super(out);
        }

        long count() {
            return count;
        }

        @Override
        public void write(int b) throws IOException {
            out.write(b);
            count++;
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            out.write(b, off, len);
            count += len;
        }

        @Override
        public void flush() throws IOException {
            out.flush();
        }

        @Override
        public void close() throws IOException {
            out.close();
        }
    }
}
