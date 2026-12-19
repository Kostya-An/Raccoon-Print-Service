package com.raccoon.printservice;

import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.pdf.PdfRenderer;
import android.media.ExifInterface;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.print.PrintJobId;
import android.print.PrintJobInfo;
import android.printservice.PrintDocument;
import android.printservice.PrintJob;
import android.util.Log;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;

/**
 * Background worker for one queued Android print job.
 *
 * <p>Resolves the selected Android printer to a {@link PrinterEndpoint},
 * chooses the best format the device understands (PDF passthrough, Apple
 * Raster / URF or PWG Raster), rasterises the document when needed and
 * uploads the result over IPP.</p>
 *
 * <p>All {@link PrintJob} / {@link PrintDocument} methods must be called on the
 * Android main thread, so every call into the framework is bounced through
 * {@link #onMain(Callable)}.</p>
 */
final class PrintJobProcessor implements Runnable {

    private static final String TAG = "RaccoonPrint";
    private static final int SOURCE_DPI = 300;
    /** A4 at 300 dpi in portrait orientation; source canvas for images. */
    private static final int PAGE_LONG_300 = 3508;
    private static final int PAGE_SHORT_300 = 2480;
    private static final long MAX_SOURCE_PIXELS = 16_000_000L;

    private interface MainAction {
        void run();
    }

    private final RaccoonPrintService service;
    private final PrintJob job;
    private final PrintJobId jobId;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    PrintJobProcessor(RaccoonPrintService service, PrintJob job) {
        this.service = service;
        this.job = job;
        this.jobId = job.getId();
    }

    @Override
    public void run() {
        File input = null;
        File output = null;
        try {
            SharedPreferences prefs = Prefs.get(service);

            String label = onMain(new Callable<String>() {
                @Override
                public String call() {
                    PrintJobInfo info = job.getInfo();
                    String l = info == null ? null : info.getLabel();
                    return l == null ? "" : l.trim();
                }
            });
            if (label.isEmpty()) {
                label = "Документ";
            }

            status("Подготовка документа…");
            progress(0.02f);
            if (cancelled()) {
                cancelJob();
                return;
            }

            final PrintDocument document = onMain(new Callable<PrintDocument>() {
                @Override
                public PrintDocument call() {
                    return job.getDocument();
                }
            });
            if (document == null) {
                failJob("Не удалось получить документ от Android");
                return;
            }

            File cache = service.getCacheDir();
            input = File.createTempFile("raccoon_in_", ".tmp", cache);

            ParcelFileDescriptor pfd = onMain(new Callable<ParcelFileDescriptor>() {
                @Override
                public ParcelFileDescriptor call() {
                    return document.getData();
                }
            });
            if (pfd == null) {
                failJob("Не удалось прочитать документ из очереди печати");
                return;
            }
            try (ParcelFileDescriptor descriptor = pfd;
                 InputStream in = new FileInputStream(descriptor.getFileDescriptor());
                 OutputStream out = new FileOutputStream(input)) {
                copyStream(in, out);
            }

            if (cancelled()) {
                cancelJob();
                return;
            }
            if (input.length() == 0) {
                failJob("Документ пустой");
                return;
            }

            // Find out which printer the user selected in Android's print dialog.
            String localId = onMain(new Callable<String>() {
                @Override
                public String call() {
                    PrintJobInfo info = job.getInfo();
                    if (info == null || info.getPrinterId() == null) {
                        return null;
                    }
                    return info.getPrinterId().getLocalId();
                }
            });
            PrinterEndpoint endpoint = Prefs.findPrinter(prefs, localId);
            if (endpoint == null || endpoint.host == null || endpoint.host.trim().isEmpty()) {
                failJob("Не указан адрес принтера. Откройте Raccoon Print Service и укажите адрес "
                        + "или найдите принтер в сети.");
                return;
            }

            // Discovered endpoints already carry capabilities; the manual one
            // may not have been probed yet.
            if (endpoint.formats == null || endpoint.formats.isEmpty()) {
                status("Опрос принтера " + endpoint.name + "…");
                progress(0.05f);
                IppClient.PrinterStatus st = IppClient.getPrinterStatus(
                        endpoint.host, endpoint.port, endpoint.path, 5000, 8000);
                endpoint.applyStatus(st);
                if (st.ok && !endpoint.formats.isEmpty()) {
                    Prefs.updatePrinter(prefs, endpoint);
                }
            }
            if (cancelled()) {
                cancelJob();
                return;
            }

            String format = endpoint.chooseFormat();
            if (format == null) {
                failJob("Принтер «" + endpoint.name + "» не поддерживает PDF, Apple Raster (URF/W8) "
                        + "или PWG Raster. Поддерживаемые форматы: "
                        + endpoint.describeSupportedFormats());
                return;
            }

            boolean pdfDocument = isPdf(input);
            File sendFile;
            String media;

            if (PrinterEndpoint.FORMAT_PDF.equals(format)) {
                if (pdfDocument) {
                    media = pdfFirstPageProfile(input).keyword;
                    sendFile = input;
                    if (cancelled()) {
                        cancelJob();
                        return;
                    }
                    progress(0.85f);
                } else {
                    output = File.createTempFile("raccoon_job_", ".pdf", cache);
                    media = encodeImageToPdf(input, output);
                    if (cancelled()) {
                        cancelJob();
                        return;
                    }
                    sendFile = output;
                }
            } else if (PrinterEndpoint.FORMAT_PWG.equals(format)) {
                output = File.createTempFile("raccoon_job_", ".pwg", cache);
                if (pdfDocument) {
                    media = encodePdf(input, output, endpoint, true);
                } else {
                    media = encodeImage(input, output, endpoint, true);
                }
                if (cancelled()) {
                    cancelJob();
                    return;
                }
                sendFile = output;
            } else {
                output = File.createTempFile("raccoon_job_", ".urf", cache);
                if (pdfDocument) {
                    media = encodePdf(input, output, endpoint, false);
                } else {
                    media = encodeImage(input, output, endpoint, false);
                }
                if (cancelled()) {
                    cancelJob();
                    return;
                }
                sendFile = output;
            }
            if (media == null) {
                failJob("Не удалось подготовить документ к печати");
                return;
            }

            status("Отправка на " + endpoint.name + " ("
                    + Prefs.authority(endpoint.host, endpoint.port) + ")…");
            progress(0.9f);
            int rasterDpi = PrinterEndpoint.FORMAT_PWG.equals(format)
                    ? endpoint.pwgDpi() : endpoint.urfDpi();
            IppClient.Result result = IppClient.sendPrintJob(endpoint.host, endpoint.port,
                    endpoint.path, sendFile, format, media, label, "Raccoon", 1, rasterDpi);
            if (cancelled()) {
                cancelJob();
                return;
            }
            if (result.ok) {
                progress(1.0f);
                status(result.jobId > 0
                        ? "Напечатано (задание принтера №" + result.jobId + ")"
                        : "Напечатано");
                completeJob();
            } else {
                failJob(result.message);
            }
        } catch (OutOfMemoryError e) {
            Log.w(TAG, "out of memory while processing job", e);
            failJob("Недостаточно памяти для обработки документа");
        } catch (Exception e) {
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            Log.w(TAG, "print job failed", cause);
            String message = cause.getMessage();
            if (message == null || message.trim().isEmpty()) {
                message = "Ошибка обработки документа (" + cause.getClass().getSimpleName() + ")";
            }
            failJob(message);
        } finally {
            if (input != null) {
                //noinspection ResultOfMethodCallIgnored
                input.delete();
            }
            if (output != null && output != input) {
                //noinspection ResultOfMethodCallIgnored
                output.delete();
            }
            service.clearCancel(jobId);
        }
    }

    // ---------------------------------------------------------------------
    // PDF -> raster (URF or PWG)
    // ---------------------------------------------------------------------

    private String encodePdf(File input, File rasterOut, PrinterEndpoint endpoint, boolean pwg)
            throws Exception {
        String mediaKeyword = null;
        final int dpi = pwg ? endpoint.pwgDpi() : endpoint.urfDpi();
        try (ParcelFileDescriptor pfd =
                     ParcelFileDescriptor.open(input, ParcelFileDescriptor.MODE_READ_ONLY)) {
            PdfRenderer renderer;
            try {
                renderer = new PdfRenderer(pfd);
            } catch (IOException | SecurityException e) {
                throw new IOException("Не удалось открыть PDF (возможно, файл повреждён или защищён паролем)");
            }
            try {
                final int pageCount = renderer.getPageCount();
                if (pageCount <= 0) {
                    throw new IOException("В PDF нет страниц");
                }
                MediaProfiles.Profile profile = null;
                try (OutputStream out = new BufferedOutputStream(new FileOutputStream(rasterOut), 1 << 16)) {
                    if (pwg) {
                        PwgRasterEncoder.writeDocumentHeader(out);
                    } else {
                        UrfEncoder.writeDocumentHeader(out, pageCount);
                    }
                    for (int i = 0; i < pageCount; i++) {
                        if (cancelled()) {
                            return null;
                        }
                        status("Обработка страницы " + (i + 1) + " из " + pageCount + "…");
                        progress(0.05f + 0.80f * i / pageCount);
                        try (PdfRenderer.Page page = renderer.openPage(i)) {
                            final int pw = page.getWidth();   // points, 1/72 inch
                            final int ph = page.getHeight();
                            if (pw <= 0 || ph <= 0) {
                                throw new IOException("Страница " + (i + 1) + " пустая");
                            }
                            if (profile == null) {
                                profile = MediaProfiles.forPage(Math.min(pw, ph), Math.max(pw, ph));
                                mediaKeyword = profile.keyword;
                            }
                            final boolean rotate = pw > ph;

                            double scale = SOURCE_DPI / 72.0;
                            double estimated = Math.round(pw * scale) * (double) Math.round(ph * scale);
                            if (estimated > MAX_SOURCE_PIXELS) {
                                scale *= Math.sqrt(MAX_SOURCE_PIXELS / estimated);
                            }
                            int bmpW = Math.max(1, (int) Math.round(pw * scale));
                            int bmpH = Math.max(1, (int) Math.round(ph * scale));

                            Bitmap bitmap = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888);
                            try {
                                bitmap.eraseColor(Color.WHITE);
                                Matrix matrix = new Matrix();
                                matrix.setScale(bmpW / (float) pw, bmpH / (float) ph);
                                page.render(bitmap, null, matrix, PdfRenderer.Page.RENDER_MODE_FOR_PRINT);
                                if (cancelled()) {
                                    return null;
                                }
                                int targetW = MediaProfiles.widthPx(profile, dpi);
                                int targetH = MediaProfiles.heightPx(profile, dpi);
                                if (pwg) {
                                    PwgRasterEncoder.writePage(out, bitmap, rotate, targetW, targetH,
                                            dpi, endpoint.pwgType(), profile.keyword,
                                            profile.widthPt, profile.heightPt, pageCount);
                                } else {
                                    UrfEncoder.writePage(out, bitmap, rotate, targetW, targetH, dpi);
                                }
                            } finally {
                                bitmap.recycle();
                            }
                        }
                    }
                    out.flush();
                }
            } finally {
                renderer.close();
            }
        }
        return mediaKeyword;
    }

    /** Best paper profile for a PDF, used when the PDF itself is sent to the printer. */
    private static MediaProfiles.Profile pdfFirstPageProfile(File input) {
        try (ParcelFileDescriptor pfd =
                     ParcelFileDescriptor.open(input, ParcelFileDescriptor.MODE_READ_ONLY)) {
            PdfRenderer renderer = new PdfRenderer(pfd);
            try {
                if (renderer.getPageCount() > 0) {
                    try (PdfRenderer.Page page = renderer.openPage(0)) {
                        int pw = page.getWidth();
                        int ph = page.getHeight();
                        if (pw > 0 && ph > 0) {
                            return MediaProfiles.forPage(Math.min(pw, ph), Math.max(pw, ph));
                        }
                    }
                }
            } finally {
                renderer.close();
            }
        } catch (Exception ignored) {
            // Unusual/encrypted PDF: let the printer decide, default to A4.
        }
        return MediaProfiles.a4();
    }

    // ---------------------------------------------------------------------
    // Images (JPG / PNG / WebP / BMP ...) -> raster (URF or PWG)
    // ---------------------------------------------------------------------

    private String encodeImage(File input, File rasterOut, PrinterEndpoint endpoint, boolean pwg)
            throws Exception {
        status("Обработка изображения…");
        progress(0.08f);

        Bitmap decoded = decodeImage(input);
        if (cancelled()) {
            decoded.recycle();
            return null;
        }

        final int dw = decoded.getWidth();
        final int dh = decoded.getHeight();
        final boolean rotate = dw > dh; // landscape picture is rotated onto a portrait sheet
        final int canvasW = rotate ? PAGE_LONG_300 : PAGE_SHORT_300;
        final int canvasH = rotate ? PAGE_SHORT_300 : PAGE_LONG_300;

        Bitmap pageBmp = Bitmap.createBitmap(canvasW, canvasH, Bitmap.Config.ARGB_8888);
        try {
            Canvas canvas = new Canvas(pageBmp);
            canvas.drawColor(Color.WHITE);
            float scale = Math.min(canvasW / (float) dw, canvasH / (float) dh);
            float drawW = dw * scale;
            float drawH = dh * scale;
            float left = (canvasW - drawW) / 2f;
            float top = (canvasH - drawH) / 2f;
            Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
            canvas.drawBitmap(decoded, null, new RectF(left, top, left + drawW, top + drawH), paint);

            if (cancelled()) {
                return null;
            }
            MediaProfiles.Profile a4 = MediaProfiles.a4();
            final int dpi = pwg ? endpoint.pwgDpi() : endpoint.urfDpi();
            status(pwg ? "Кодирование в PWG Raster…" : "Кодирование в Apple Raster (URF)…");
            progress(0.5f);
            try (OutputStream out = new BufferedOutputStream(new FileOutputStream(rasterOut), 1 << 16)) {
                if (pwg) {
                    PwgRasterEncoder.writeDocumentHeader(out);
                    PwgRasterEncoder.writePage(out, pageBmp, rotate,
                            MediaProfiles.widthPx(a4, dpi), MediaProfiles.heightPx(a4, dpi),
                            dpi, endpoint.pwgType(), a4.keyword, a4.widthPt, a4.heightPt, 1);
                } else {
                    UrfEncoder.writeDocumentHeader(out, 1);
                    UrfEncoder.writePage(out, pageBmp, rotate,
                            MediaProfiles.widthPx(a4, dpi), MediaProfiles.heightPx(a4, dpi), dpi);
                }
            }
            return a4.keyword;
        } finally {
            pageBmp.recycle();
            decoded.recycle();
        }
    }

    // ---------------------------------------------------------------------
    // Image -> one-page PDF (for PDF-capable printers without raster support)
    // ---------------------------------------------------------------------

    private String encodeImageToPdf(File input, File pdfOut) throws Exception {
        status("Обработка изображения…");
        progress(0.08f);

        Bitmap decoded = decodeImage(input);
        if (cancelled()) {
            decoded.recycle();
            return null;
        }
        final int canvasW = PAGE_SHORT_300;
        final int canvasH = PAGE_LONG_300;
        File jpeg = File.createTempFile("raccoon_img_", ".jpg", service.getCacheDir());
        try {
            Bitmap pageBmp = Bitmap.createBitmap(canvasW, canvasH, Bitmap.Config.ARGB_8888);
            try {
                Canvas canvas = new Canvas(pageBmp);
                canvas.drawColor(Color.WHITE);
                int dw = decoded.getWidth();
                int dh = decoded.getHeight();
                float scale = Math.min(canvasW / (float) dw, canvasH / (float) dh);
                float drawW = dw * scale;
                float drawH = dh * scale;
                float left = (canvasW - drawW) / 2f;
                float top = (canvasH - drawH) / 2f;
                Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
                canvas.drawBitmap(decoded, null, new RectF(left, top, left + drawW, top + drawH), paint);
                if (cancelled()) {
                    return null;
                }
                status("Подготовка PDF…");
                progress(0.5f);
                try (OutputStream jpgOut = new BufferedOutputStream(new FileOutputStream(jpeg), 1 << 16)) {
                    if (!pageBmp.compress(Bitmap.CompressFormat.JPEG, 90, jpgOut)) {
                        throw new IOException("Не удалось сжать изображение");
                    }
                }
            } finally {
                pageBmp.recycle();
                decoded.recycle();
            }
            if (cancelled()) {
                return null;
            }
            MediaProfiles.Profile a4 = MediaProfiles.a4();
            PdfImageBuilder.writeImagePdf(jpeg, canvasW, canvasH,
                    a4.widthPt, a4.heightPt, pdfOut);
            return a4.keyword;
        } finally {
            //noinspection ResultOfMethodCallIgnored
            jpeg.delete();
        }
    }

    private static Bitmap decodeImage(File input) throws IOException {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(input.getAbsolutePath(), bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            throw new IOException("Формат файла не поддерживается. Печать возможна для PDF, JPG, PNG и WebP.");
        }

        int sample = 1;
        int maxSide = Math.max(bounds.outWidth, bounds.outHeight);
        while (maxSide / sample > PAGE_LONG_300) {
            sample *= 2;
        }
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inSampleSize = sample;
        options.inPreferredConfig = Bitmap.Config.ARGB_8888;
        Bitmap decoded = BitmapFactory.decodeFile(input.getAbsolutePath(), options);
        if (decoded == null) {
            throw new IOException("Не удалось декодировать изображение");
        }
        return applyExifOrientation(input, decoded);
    }

    /** Applies the EXIF orientation tag of a camera photo so it is not printed sideways. */
    private static Bitmap applyExifOrientation(File file, Bitmap source) {
        int orientation = ExifInterface.ORIENTATION_NORMAL;
        try {
            ExifInterface exif = new ExifInterface(file.getAbsolutePath());
            orientation = exif.getAttributeInt(ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL);
        } catch (Exception e) {
            return source;
        }
        Matrix matrix = new Matrix();
        switch (orientation) {
            case ExifInterface.ORIENTATION_FLIP_HORIZONTAL:
                matrix.setScale(-1f, 1f);
                break;
            case ExifInterface.ORIENTATION_ROTATE_180:
                matrix.setRotate(180f);
                break;
            case ExifInterface.ORIENTATION_FLIP_VERTICAL:
                matrix.setRotate(180f);
                matrix.postScale(-1f, 1f);
                break;
            case ExifInterface.ORIENTATION_TRANSPOSE:
                matrix.setRotate(90f);
                matrix.postScale(-1f, 1f);
                break;
            case ExifInterface.ORIENTATION_ROTATE_90:
                matrix.setRotate(90f);
                break;
            case ExifInterface.ORIENTATION_TRANSVERSE:
                matrix.setRotate(270f);
                matrix.postScale(-1f, 1f);
                break;
            case ExifInterface.ORIENTATION_ROTATE_270:
                matrix.setRotate(270f);
                break;
            default:
                return source;
        }
        try {
            Bitmap transformed = Bitmap.createBitmap(source, 0, 0,
                    source.getWidth(), source.getHeight(), matrix, true);
            if (transformed != source) {
                source.recycle();
            }
            return transformed;
        } catch (OutOfMemoryError | IllegalArgumentException e) {
            return source;
        }
    }

    // ---------------------------------------------------------------------
    // Helpers
    // ---------------------------------------------------------------------

    private static boolean isPdf(File file) {
        byte[] head = new byte[5];
        try (InputStream in = new FileInputStream(file)) {
            int off = 0;
            while (off < head.length) {
                int n = in.read(head, off, head.length - off);
                if (n < 0) {
                    break;
                }
                off += n;
            }
            return off == 5 && head[0] == '%' && head[1] == 'P' && head[2] == 'D' && head[3] == 'F'
                    && head[4] == '-';
        } catch (IOException e) {
            return false;
        }
    }

    private static void copyStream(InputStream in, OutputStream out) throws IOException {
        byte[] buffer = new byte[65536];
        int n;
        while ((n = in.read(buffer)) > 0) {
            out.write(buffer, 0, n);
        }
    }

    private boolean cancelled() {
        return service.isJobCancelled(jobId);
    }

    private void status(final String text) {
        runOnMain(new MainAction() {
            @Override
            public void run() {
                try {
                    if (job.isStarted() || job.isBlocked()) {
                        job.setStatus(text);
                    }
                } catch (RuntimeException ignored) {
                }
            }
        });
    }

    private void progress(final float value) {
        runOnMain(new MainAction() {
            @Override
            public void run() {
                try {
                    if (job.isStarted() || job.isBlocked()) {
                        job.setProgress(Math.max(0f, Math.min(1f, value)));
                    }
                } catch (RuntimeException ignored) {
                }
            }
        });
    }

    private void completeJob() {
        runOnMain(new MainAction() {
            @Override
            public void run() {
                try {
                    job.complete();
                } catch (RuntimeException ignored) {
                }
            }
        });
    }

    private void cancelJob() {
        runOnMain(new MainAction() {
            @Override
            public void run() {
                try {
                    job.cancel();
                } catch (RuntimeException ignored) {
                }
            }
        });
    }

    private void failJob(final String message) {
        runOnMain(new MainAction() {
            @Override
            public void run() {
                try {
                    if (job.isQueued() || job.isStarted() || job.isBlocked()) {
                        job.fail(message);
                    }
                } catch (RuntimeException ignored) {
                }
            }
        });
    }

    /** Fire-and-forget on the main thread (safe to call from any thread). */
    private void runOnMain(final MainAction action) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            action.run();
        } else {
            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    action.run();
                }
            });
        }
    }

    /**
     * Runs a framework call on the main thread and waits for it to finish.
     * PrintJob / PrintDocument throw unless invoked on the main thread.
     */
    private <T> T onMain(final Callable<T> task) throws Exception {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return task.call();
        }
        final Object[] result = new Object[1];
        final Throwable[] error = new Throwable[1];
        final CountDownLatch latch = new CountDownLatch(1);
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                try {
                    result[0] = task.call();
                } catch (Throwable t) {
                    error[0] = t;
                } finally {
                    latch.countDown();
                }
            }
        });
        latch.await();
        if (error[0] != null) {
            if (error[0] instanceof Exception) {
                throw (Exception) error[0];
            }
            throw new Exception(error[0]);
        }
        @SuppressWarnings("unchecked")
        T value = (T) result[0];
        return value;
    }
}
