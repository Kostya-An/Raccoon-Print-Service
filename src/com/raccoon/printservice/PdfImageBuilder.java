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
import java.util.Locale;

/**
 * Builds a minimal one-page PDF containing a single JPEG image.
 * Used for printers that accept {@code application/pdf} but not raster
 * formats, so images can still be printed on them.
 */
public final class PdfImageBuilder {

    private PdfImageBuilder() {
    }

    /**
     * Writes a one-page PDF (MediaBox pageW x pageH points) displaying the
     * given JPEG across the whole page.
     */
    public static void writeImagePdf(File jpegFile, int imgW, int imgH,
                                     double pageW, double pageH, File outFile) throws IOException {
        long[] offsets = new long[6];
        try (CountingOutputStream out = new CountingOutputStream(
                new BufferedOutputStream(new FileOutputStream(outFile), 1 << 16))) {
            writeAscii(out, "%PDF-1.4\n%");
            out.write(new byte[]{(byte) 0xE2, (byte) 0xE3, (byte) 0xCF, (byte) 0xD3});
            writeAscii(out, "\n");

            offsets[1] = out.count();
            writeAscii(out, "1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n");

            offsets[2] = out.count();
            writeAscii(out, "2 0 obj\n<< /Type /Pages /Kids [3 0 R] /Count 1 >>\nendobj\n");

            offsets[3] = out.count();
            writeAscii(out, "3 0 obj\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 "
                    + fmt(pageW) + " " + fmt(pageH)
                    + "] /Resources << /XObject << /Im0 4 0 R >> >> /Contents 5 0 R >>\nendobj\n");

            long jpegLen = jpegFile.length();
            offsets[4] = out.count();
            writeAscii(out, "4 0 obj\n<< /Type /XObject /Subtype /Image /Width " + imgW
                    + " /Height " + imgH
                    + " /ColorSpace /DeviceRGB /BitsPerComponent 8 /Filter /DCTDecode /Length "
                    + jpegLen + " >>\nstream\n");
            try (InputStream in = new FileInputStream(jpegFile)) {
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                }
            }
            writeAscii(out, "\nendstream\nendobj\n");

            String content = "q\n" + fmt(pageW) + " 0 0 " + fmt(pageH) + " 0 0 cm\n/Im0 Do\nQ\n";
            byte[] contentBytes = content.getBytes(StandardCharsets.US_ASCII);
            offsets[5] = out.count();
            writeAscii(out, "5 0 obj\n<< /Length " + contentBytes.length + " >>\nstream\n");
            out.write(contentBytes);
            writeAscii(out, "endstream\nendobj\n");

            long xref = out.count();
            writeAscii(out, "xref\n0 6\n");
            writeAscii(out, "0000000000 65535 f \n");
            for (int i = 1; i <= 5; i++) {
                writeAscii(out, String.format(Locale.ROOT, "%010d 00000 n \n", offsets[i]));
            }
            writeAscii(out, "trailer\n<< /Size 6 /Root 1 0 R >>\nstartxref\n" + xref + "\n%%EOF\n");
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
