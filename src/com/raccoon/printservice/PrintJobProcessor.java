package com.raccoon.printservice;

import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.pdf.PdfRenderer;
import android.media.ExifInterface;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.print.PageRange;
import android.print.PrintAttributes;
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
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;

/**
 * Background worker for one queued Android print job.
 *
 * <p>Resolves the selected Android printer to a {@link PrinterEndpoint},
 * reads the job options chosen in the system print dialog (paper size,
 * copies, duplex, colour mode, resolution, page ranges), chooses the best
 * format the device understands (PDF passthrough, Apple Raster / URF or PWG
 * Raster), rasterises the document when needed and uploads the result over
 * IPP.</p>
 *
 * <p>All {@link PrintJob} / {@link PrintDocument} methods must be called on the
 * Android main thread, so every call into the framework is bounced through
 * {@link #onMain(Callable)}.</p>
 */
final class PrintJobProcessor implements Runnable {

    private static final String TAG = "RaccoonPrint";
    private static final int SOURCE_DPI = 300;
    private static final long MAX_SOURCE_PIXELS = 16_000_000L;
    private static final int MAX_COPIES = 999;
    private static final long MANUAL_DUPLEX_TIMEOUT_MS = 15L * 60L * 1000L;

    private interface MainAction {
        void run();
    }

    /** Options selected by the user in Android's print dialog. */
    private static final class JobSettings {
        int copies = 1;
        int colorMode = PrintAttributes.COLOR_MODE_MONOCHROME;
        int duplexMode = 0;
        String mediaId = "";
        int mediaWidthMils;
        int mediaHeightMils;
        int resolutionH;
        int resolutionV;
        List<PageRange> pageRanges;
        int pageParity = Prefs.PARITY_ALL;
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
        File secondOutput = null;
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

            JobSettings settings = readJobSettings();
            settings.pageParity = Prefs.getPageParity(prefs);
            MediaProfiles.Profile paper = resolvePaper(endpoint, settings);
            String sides = resolveSides(endpoint, settings);
            boolean colorRequested = settings.colorMode == PrintAttributes.COLOR_MODE_COLOR;
            boolean pdfFormat = PrinterEndpoint.FORMAT_PDF.equals(format);
            boolean pwgFormat = PrinterEndpoint.FORMAT_PWG.equals(format);

            boolean colorOutput;
            String pwgType = null;
            if (pdfFormat) {
                colorOutput = colorRequested && endpoint.colorSupported;
            } else if (pwgFormat) {
                colorOutput = colorRequested && endpoint.supportsPwgColor();
                pwgType = endpoint.pwgTypeFor(colorOutput);
            } else {
                colorOutput = false;
            }

            int rasterDpi = pdfFormat ? 600 : resolveRasterDpi(endpoint, format, settings, colorOutput);
            String ippColorMode = resolveIppColorMode(endpoint, format, colorOutput);

            boolean pdfDocument = isPdf(input);
            List<PageRange> ranges = settings.pageRanges;
            String media = paper.keyword;

            boolean duplexRequested = Build.VERSION.SDK_INT >= 23
                    && settings.duplexMode != PrintAttributes.DUPLEX_MODE_NONE;
            boolean hardwareDuplex = !"one-sided".equals(sides);
            // Printers without automatic duplex still get the duplex choice:
            // print even pages first, ask the user to flip the stack, then
            // print odd pages (manual two-pass duplex).
            // If a parity filter is active, we cannot do manual duplex because
            // we would need both even and odd pages in the document.
            boolean manualDuplex = duplexRequested && !hardwareDuplex
                    && settings.pageParity == Prefs.PARITY_ALL;
            if (duplexRequested && !manualDuplex && settings.pageParity != Prefs.PARITY_ALL) {
                status("Двусторонняя печать с фильтром чётности недоступна. "
                        + "Выберите «Все страницы» в параметрах печати Raccoon.");
                progress(0.3f);
            }
            if (manualDuplex) {
                int evenCount = countSelectedPages(input, pdfDocument, ranges, Prefs.PARITY_EVEN);
                int oddCount = countSelectedPages(input, pdfDocument, ranges, Prefs.PARITY_ODD);
                if (evenCount == 0 || oddCount == 0) {
                    manualDuplex = false;
                }
            }

            if (manualDuplex) {
                output = buildOutput(input, pdfDocument, format, paper, rasterDpi, pwgType,
                        colorOutput, "one-sided", ranges, Prefs.PARITY_EVEN);
                if (cancelled()) {
                    cancelJob();
                    return;
                }
                secondOutput = buildOutput(input, pdfDocument, format, paper, rasterDpi, pwgType,
                        colorOutput, "one-sided", ranges, Prefs.PARITY_ODD);
                if (cancelled()) {
                    cancelJob();
                    return;
                }
            } else {
                output = buildOutput(input, pdfDocument, format, paper, rasterDpi, pwgType,
                        colorOutput, sides, ranges, settings.pageParity);
                if (cancelled()) {
                    cancelJob();
                    return;
                }
            }
            if (output == null || (manualDuplex && secondOutput == null) || media == null) {
                failJob("Не удалось подготовить документ к печати");
                return;
            }

            IppClient.PrintOptions options = new IppClient.PrintOptions();
            options.media = media;
            options.copies = Math.max(1, Math.min(settings.copies, MAX_COPIES));
            options.colorMode = ippColorMode;
            options.rasterDpi = rasterDpi;

            if (manualDuplex) {
                options.sides = "one-sided";
                status("Печать чётных страниц на " + endpoint.name + " ("
                        + Prefs.authority(endpoint.host, endpoint.port) + ")…");
                progress(0.45f);
                IppClient.Result first = IppClient.sendPrintJob(endpoint.host, endpoint.port,
                        endpoint.path, output, format, options, label + " (чётные)", "Raccoon");
                if (cancelled()) {
                    cancelJob();
                    return;
                }
                if (!first.ok) {
                    failJob("Не удалось напечатать чётные страницы: " + first.message);
                    return;
                }

                final String token = ManualDuplexGate.create();
                boolean shortEdge = settings.duplexMode == PrintAttributes.DUPLEX_MODE_SHORT_EDGE;
                try {
                    ManualDuplexNotification.show(service, token, shortEdge);
                    if (ManualDuplexGate.canUseFullScreenIntents(service)) {
                        status("Чётные страницы напечатаны. На экране появится запрос: "
                                + "переверните листы и нажмите «Продолжить».");
                    } else {
                        status("Чётные страницы напечатаны. Переверните листы и нажмите "
                                + "«Продолжить» в уведомлении Raccoon.");
                    }
                    progress(0.6f);
                    int gateResult = waitForDuplexConfirmation(token);
                    if (cancelled() || gateResult == ManualDuplexGate.RESULT_CANCELLED) {
                        cancelJob();
                        return;
                    }
                    if (gateResult != ManualDuplexGate.RESULT_CONFIRMED) {
                        failJob("Ожидание продолжения ручной двусторонней печати истекло. "
                                + "Задание отменено.");
                        return;
                    }
                } finally {
                    ManualDuplexNotification.cancel(service, token);
                    ManualDuplexGate.remove(token);
                }
                if (cancelled()) {
                    cancelJob();
                    return;
                }
                status("Печать нечётных страниц на " + endpoint.name + " ("
                        + Prefs.authority(endpoint.host, endpoint.port) + ")…");
                progress(0.85f);
                IppClient.Result second = IppClient.sendPrintJob(endpoint.host, endpoint.port,
                        endpoint.path, secondOutput, format, options, label + " (нечётные)", "Raccoon");
                if (cancelled()) {
                    cancelJob();
                    return;
                }
                if (second.ok) {
                    progress(1.0f);
                    status(second.jobId > 0
                            ? "Напечатано вручную с двух сторон (задание принтера №" + second.jobId + ")"
                            : "Напечатано вручную с двух сторон");
                    completeJob();
                } else {
                    failJob("Не удалось напечатать нечётные страницы: " + second.message);
                }
            } else {
                options.sides = sides;
                status("Отправка на " + endpoint.name + " ("
                        + Prefs.authority(endpoint.host, endpoint.port) + ")…");
                progress(0.9f);
                IppClient.Result result = IppClient.sendPrintJob(endpoint.host, endpoint.port,
                        endpoint.path, output, format, options, label, "Raccoon");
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
            if (secondOutput != null && secondOutput != input) {
                //noinspection ResultOfMethodCallIgnored
                secondOutput.delete();
            }
            service.clearCancel(jobId);
        }
    }

    /**
     * Builds the document for one print pass from the cached input file.
     * Returns {@code input} itself for PDF passthrough, otherwise a new
     * temporary file in the cache directory.
     */
    private File buildOutput(File input, boolean pdfDocument, String format,
                             MediaProfiles.Profile paper, int rasterDpi, String pwgType,
                             boolean colorOutput, String ippSides, List<PageRange> ranges,
                             int parity) throws Exception {
        boolean pdfFormat = PrinterEndpoint.FORMAT_PDF.equals(format);
        boolean pwgFormat = PrinterEndpoint.FORMAT_PWG.equals(format);
        if (pdfFormat && pdfDocument && parity == Prefs.PARITY_ALL && isAllPages(ranges)) {
            progress(0.85f);
            return input;
        }
        String ext = pdfFormat ? ".pdf" : (pwgFormat ? ".pwg" : ".urf");
        File out = File.createTempFile("raccoon_job_", ext, service.getCacheDir());
        try {
            if (pdfDocument) {
                if (pdfFormat) {
                    encodePdfSubsetToPdf(input, out, paper, ranges, parity, colorOutput);
                } else if (pwgFormat) {
                    encodePdf(input, out, true, paper, rasterDpi, pwgType, colorOutput,
                            ippSides, ranges, parity);
                } else {
                    encodePdf(input, out, false, paper, rasterDpi, null, false,
                            ippSides, ranges, parity);
                }
            } else {
                if (pdfFormat) {
                    encodeImageToPdf(input, out, paper, colorOutput, ranges, parity);
                } else if (pwgFormat) {
                    encodeImage(input, out, true, paper, rasterDpi, pwgType, colorOutput,
                            ippSides, ranges, parity);
                } else {
                    encodeImage(input, out, false, paper, rasterDpi, null, false,
                            ippSides, ranges, parity);
                }
            }
            if (cancelled()) {
                //noinspection ResultOfMethodCallIgnored
                out.delete();
                return null;
            }
            return out;
        } catch (Exception e) {
            //noinspection ResultOfMethodCallIgnored
            out.delete();
            throw e;
        }
    }

    private int waitForDuplexConfirmation(String token) {
        long deadline = System.currentTimeMillis() + MANUAL_DUPLEX_TIMEOUT_MS;
        while (true) {
            int result = ManualDuplexGate.getResult(token);
            if (result != ManualDuplexGate.RESULT_PENDING) {
                return result;
            }
            if (cancelled()) {
                return ManualDuplexGate.RESULT_CANCELLED;
            }
            if (System.currentTimeMillis() >= deadline) {
                return ManualDuplexGate.RESULT_TIMEOUT;
            }
            try {
                Thread.sleep(200L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return ManualDuplexGate.RESULT_CANCELLED;
            }
        }
    }

    private int countSelectedPages(File input, boolean pdfDocument, List<PageRange> ranges,
                                   int parity) throws Exception {
        if (!pdfDocument) {
            return isPageSelected(ranges, 1, parity) ? 1 : 0;
        }
        try (ParcelFileDescriptor pfd =
                     ParcelFileDescriptor.open(input, ParcelFileDescriptor.MODE_READ_ONLY)) {
            PdfRenderer renderer;
            try {
                renderer = new PdfRenderer(pfd);
            } catch (IOException | SecurityException e) {
                throw new IOException("Не удалось открыть PDF (возможно, файл повреждён или защищён паролем)");
            }
            try {
                int count = 0;
                int pageCount = renderer.getPageCount();
                for (int i = 0; i < pageCount; i++) {
                    if (isPageSelected(ranges, i + 1, parity)) {
                        count++;
                    }
                }
                return count;
            } finally {
                renderer.close();
            }
        }
    }

    // ---------------------------------------------------------------------
    // Job options
    // ---------------------------------------------------------------------

    private JobSettings readJobSettings() throws Exception {
        return onMain(new Callable<JobSettings>() {
            @Override
            public JobSettings call() {
                JobSettings s = new JobSettings();
                PrintJobInfo info = job.getInfo();
                if (info == null) {
                    return s;
                }
                s.copies = Math.max(1, Math.min(info.getCopies(), MAX_COPIES));
                PageRange[] ranges = info.getPages();
                if (ranges != null && ranges.length > 0) {
                    List<PageRange> list = new ArrayList<>();
                    for (PageRange range : ranges) {
                        if (range != null) {
                            list.add(range);
                        }
                    }
                    if (!list.isEmpty()) {
                        s.pageRanges = list;
                    }
                }
                PrintAttributes attributes = info.getAttributes();
                if (attributes != null) {
                    int colorMode = attributes.getColorMode();
                    s.colorMode = colorMode == PrintAttributes.COLOR_MODE_COLOR
                            ? PrintAttributes.COLOR_MODE_COLOR
                            : PrintAttributes.COLOR_MODE_MONOCHROME;
                    PrintAttributes.MediaSize mediaSize = attributes.getMediaSize();
                    if (mediaSize != null) {
                        String id = mediaSize.getId();
                        s.mediaId = id == null ? "" : id.trim();
                        s.mediaWidthMils = mediaSize.getWidthMils();
                        s.mediaHeightMils = mediaSize.getHeightMils();
                    }
                    PrintAttributes.Resolution resolution = attributes.getResolution();
                    if (resolution != null) {
                        s.resolutionH = resolution.getHorizontalDpi();
                        s.resolutionV = resolution.getVerticalDpi();
                    }
                    if (Build.VERSION.SDK_INT >= 23) {
                        s.duplexMode = attributes.getDuplexMode();
                    }
                }
                return s;
            }
        });
    }

    private static MediaProfiles.Profile resolvePaper(PrinterEndpoint endpoint,
                                                      JobSettings settings) {
        List<String> supported = endpoint.mediaSupported;

        // 1. Exact match of the MediaSize id (we advertise IPP keywords as ids).
        if (settings.mediaId != null && !settings.mediaId.isEmpty()) {
            if (supported != null) {
                for (String keyword : supported) {
                    if (keyword != null && keyword.trim().equalsIgnoreCase(settings.mediaId)) {
                        MediaProfiles.Profile p = MediaProfiles.resolve(keyword);
                        if (p != null) {
                            return p;
                        }
                    }
                }
            }
            if (supported == null || supported.isEmpty()) {
                MediaProfiles.Profile p = MediaProfiles.resolve(settings.mediaId);
                if (p != null) {
                    return p;
                }
            }
        }

        // 2. Match by physical dimensions (in case the framework re-created the size).
        if (supported != null && !supported.isEmpty()
                && settings.mediaWidthMils > 0 && settings.mediaHeightMils > 0) {
            int selectedW = Math.min(settings.mediaWidthMils, settings.mediaHeightMils);
            int selectedH = Math.max(settings.mediaWidthMils, settings.mediaHeightMils);
            MediaProfiles.Profile best = null;
            int bestDiff = Integer.MAX_VALUE;
            for (String keyword : supported) {
                MediaProfiles.Profile p = MediaProfiles.resolve(keyword);
                if (p == null) {
                    continue;
                }
                int diff = Math.abs(p.widthMils - selectedW) + Math.abs(p.heightMils - selectedH);
                if (diff < bestDiff) {
                    bestDiff = diff;
                    best = p;
                }
            }
            if (best != null && bestDiff <= 80) {
                return best;
            }
        }

        // 3. Printer's media-default.
        if (endpoint.mediaDefault != null && !endpoint.mediaDefault.trim().isEmpty()) {
            MediaProfiles.Profile p = MediaProfiles.resolve(endpoint.mediaDefault);
            if (p != null) {
                return p;
            }
        }

        // 4. A4 if the printer reports it, otherwise its first usable paper.
        if (supported != null && !supported.isEmpty()) {
            MediaProfiles.Profile first = null;
            for (String keyword : supported) {
                MediaProfiles.Profile p = MediaProfiles.resolve(keyword);
                if (p == null) {
                    continue;
                }
                if (first == null) {
                    first = p;
                }
                if (p.keyword.equalsIgnoreCase("iso_a4_210x297mm")) {
                    return p;
                }
            }
            if (first != null) {
                return first;
            }
        }
        return MediaProfiles.a4();
    }

    private static String resolveSides(PrinterEndpoint endpoint, JobSettings settings) {
        if (Build.VERSION.SDK_INT >= 23) {
            if (settings.duplexMode == PrintAttributes.DUPLEX_MODE_LONG_EDGE
                    && endpoint.supportsTwoSidedLongEdge()) {
                return "two-sided-long-edge";
            }
            if (settings.duplexMode == PrintAttributes.DUPLEX_MODE_SHORT_EDGE
                    && endpoint.supportsTwoSidedShortEdge()) {
                return "two-sided-short-edge";
            }
        }
        return "one-sided";
    }

    private static String resolveIppColorMode(PrinterEndpoint endpoint, String format,
                                              boolean colorOutput) {
        List<String> modes = endpoint.colorModes;
        boolean modesKnown = modes != null && !modes.isEmpty();
        if (colorOutput) {
            if (!modesKnown || containsIgnoreCase(modes, "color")) {
                return "color";
            }
            if (containsIgnoreCase(modes, "auto") || containsIgnoreCase(modes, "auto-color")) {
                return "auto";
            }
            return "";
        }
        // Monochrome output: only send print-color-mode when the printer accepts it.
        boolean raster = PrinterEndpoint.FORMAT_PWG.equals(format)
                || PrinterEndpoint.FORMAT_URF.equals(format);
        if (raster || endpoint.supportsColorOutput()) {
            if (!modesKnown || containsIgnoreCase(modes, "monochrome")) {
                return "monochrome";
            }
            return "";
        }
        // PDF sent to a monochrome printer: the default is already black-and-white.
        return "";
    }

    private static boolean containsIgnoreCase(List<String> list, String value) {
        if (list == null || value == null) {
            return false;
        }
        for (String s : list) {
            if (s != null && s.trim().equalsIgnoreCase(value)) {
                return true;
            }
        }
        return false;
    }

    private static int resolveRasterDpi(PrinterEndpoint endpoint, String format,
                                        JobSettings settings, boolean colorOutput) {
        int fallback;
        List<Integer> supported = new ArrayList<>();
        if (PrinterEndpoint.FORMAT_PWG.equals(format)) {
            fallback = endpoint.pwgDpi();
            if (endpoint.pwgResolutions != null) {
                for (String resolution : endpoint.pwgResolutions) {
                    if (resolution == null) {
                        continue;
                    }
                    String value = resolution.trim().toLowerCase(java.util.Locale.ROOT);
                    int sep = value.indexOf('x');
                    if (sep <= 0) {
                        continue;
                    }
                    try {
                        int x = Integer.parseInt(value.substring(0, sep).trim());
                        int y = Integer.parseInt(value.substring(sep + 1).trim());
                        if (x == y && x >= 72 && x <= 1200 && !supported.contains(x)) {
                            supported.add(x);
                        }
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
        } else {
            fallback = endpoint.urfDpi();
            if (endpoint.urfSupported != null) {
                for (String token : endpoint.urfSupported) {
                    if (token == null) {
                        continue;
                    }
                    String t = token.trim().toUpperCase(java.util.Locale.ROOT);
                    if (t.contains("RS600") && !supported.contains(600)) {
                        supported.add(600);
                    }
                    if (t.contains("RS300") && !supported.contains(300)) {
                        supported.add(300);
                    }
                }
            }
        }
        java.util.Collections.sort(supported);

        int chosen = settings.resolutionH;
        if (chosen <= 0 || (settings.resolutionV > 0 && settings.resolutionV != chosen)) {
            chosen = settings.resolutionH > 0 ? settings.resolutionH : fallback;
        }
        if (!supported.isEmpty()) {
            if (supported.contains(chosen)) {
                return chosen;
            }
            return supported.contains(fallback) ? fallback : supported.get(0);
        }
        return chosen >= 72 && chosen <= 1200 ? chosen : fallback;
    }

    // ---------------------------------------------------------------------
    // Page ranges
    // ---------------------------------------------------------------------

    private static boolean isAllPages(List<PageRange> ranges) {
        if (ranges == null || ranges.isEmpty()) {
            return true;
        }
        for (PageRange range : ranges) {
            if (range.getStart() == 0) {
                return true;
            }
        }
        return false;
    }

    private static boolean matchesParity(int pageNumber1Based, int parity) {
        if (parity == Prefs.PARITY_ODD) {
            return (pageNumber1Based & 1) == 1;
        }
        if (parity == Prefs.PARITY_EVEN) {
            return (pageNumber1Based & 1) == 0;
        }
        return true;
    }

    private static String noSelectedPagesMessage(int parity) {
        if (parity == Prefs.PARITY_ODD) {
            return "В документе нет нечётных страниц для печати";
        }
        if (parity == Prefs.PARITY_EVEN) {
            return "В документе нет чётных страниц для печати";
        }
        return "В документе не выбрано ни одной страницы для печати";
    }

    private static boolean isPageSelected(List<PageRange> ranges, int pageNumber1Based, int parity) {
        if (!matchesParity(pageNumber1Based, parity)) {
            return false;
        }
        if (ranges == null || ranges.isEmpty()) {
            return true;
        }
        for (PageRange range : ranges) {
            if (range.getStart() == 0) {
                return true;
            }
            if (pageNumber1Based >= range.getStart() && pageNumber1Based <= range.getEnd()) {
                return true;
            }
        }
        return false;
    }

    // ---------------------------------------------------------------------
    // PDF -> raster (URF or PWG)
    // ---------------------------------------------------------------------

    private String encodePdf(File input, File rasterOut, boolean pwg,
                             MediaProfiles.Profile paper, int dpi, String pwgType,
                             boolean colorOutput, String sides, List<PageRange> ranges,
                             int parity) throws Exception {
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
                List<Integer> selected = new ArrayList<>();
                for (int i = 0; i < pageCount; i++) {
                    if (isPageSelected(ranges, i + 1, parity)) {
                        selected.add(i);
                    }
                }
                if (selected.isEmpty()) {
                    throw new IOException(noSelectedPagesMessage(parity));
                }
                final int total = selected.size();
                final int targetW = MediaProfiles.widthPx(paper, dpi);
                final int targetH = MediaProfiles.heightPx(paper, dpi);

                try (OutputStream out = new BufferedOutputStream(new FileOutputStream(rasterOut), 1 << 16)) {
                    if (pwg) {
                        PwgRasterEncoder.writeDocumentHeader(out);
                    } else {
                        UrfEncoder.writeDocumentHeader(out, total);
                    }
                    for (int n = 0; n < total; n++) {
                        if (cancelled()) {
                            return null;
                        }
                        final int pageIndex = selected.get(n);
                        status("Обработка страницы " + (n + 1) + " из " + total + "…");
                        progress(0.05f + 0.80f * n / total);
                        try (PdfRenderer.Page page = renderer.openPage(pageIndex)) {
                            final int pw = page.getWidth();   // points, 1/72 inch
                            final int ph = page.getHeight();
                            if (pw <= 0 || ph <= 0) {
                                throw new IOException("Страница " + (pageIndex + 1) + " пустая");
                            }
                            final boolean rotate = pw > ph;
                            Bitmap bitmap = renderPdfPage(page);
                            try {
                                if (cancelled()) {
                                    return null;
                                }
                                if (pwg) {
                                    PwgRasterEncoder.writePage(out, bitmap, rotate, targetW, targetH,
                                            dpi, pwgType, paper.keyword, paper.widthPt, paper.heightPt,
                                            total, colorOutput, sides);
                                } else {
                                    UrfEncoder.writePage(out, bitmap, rotate, targetW, targetH, dpi, sides);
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
        return paper.keyword;
    }

    private static Bitmap renderPdfPage(PdfRenderer.Page page) throws IOException {
        final int pw = page.getWidth();
        final int ph = page.getHeight();
        if (pw <= 0 || ph <= 0) {
            throw new IOException("Пустая страница PDF");
        }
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
            return bitmap;
        } catch (RuntimeException e) {
            bitmap.recycle();
            throw new IOException("Не удалось отрисовать страницу PDF");
        }
    }

    // ---------------------------------------------------------------------
    // Selected PDF pages -> multi-page PDF (for PDF-only printers)
    // ---------------------------------------------------------------------

    private String encodePdfSubsetToPdf(File input, File pdfOut, MediaProfiles.Profile paper,
                                        List<PageRange> ranges, int parity,
                                        boolean colorOutput) throws Exception {
        List<File> jpegs = new ArrayList<>();
        try (ParcelFileDescriptor pfd =
                     ParcelFileDescriptor.open(input, ParcelFileDescriptor.MODE_READ_ONLY)) {
            PdfRenderer renderer;
            try {
                renderer = new PdfRenderer(pfd);
            } catch (IOException | SecurityException e) {
                throw new IOException("Не удалось открыть PDF (возможно, файл повреждён или защищён паролем)");
            }
            try {
                int pageCount = renderer.getPageCount();
                if (pageCount <= 0) {
                    throw new IOException("В PDF нет страниц");
                }
                List<Integer> selected = new ArrayList<>();
                for (int i = 0; i < pageCount; i++) {
                    if (isPageSelected(ranges, i + 1, parity)) {
                        selected.add(i);
                    }
                }
                if (selected.isEmpty()) {
                    throw new IOException(noSelectedPagesMessage(parity));
                }
                final int total = selected.size();
                final int canvasW = MediaProfiles.widthPx(paper, SOURCE_DPI);
                final int canvasH = MediaProfiles.heightPx(paper, SOURCE_DPI);
                List<PdfImageBuilder.PageImage> images = new ArrayList<>();
                File cache = service.getCacheDir();
                Paint paint = createPaint(colorOutput);

                for (int n = 0; n < total; n++) {
                    if (cancelled()) {
                        return null;
                    }
                    int pageIndex = selected.get(n);
                    status("Подготовка страницы " + (n + 1) + " из " + total + "…");
                    progress(0.05f + 0.70f * n / total);
                    try (PdfRenderer.Page page = renderer.openPage(pageIndex)) {
                        final int pw = page.getWidth();
                        final int ph = page.getHeight();
                        if (pw <= 0 || ph <= 0) {
                            throw new IOException("Страница " + (pageIndex + 1) + " пустая");
                        }
                        boolean rotate = pw > ph;
                        Bitmap src = renderPdfPage(page);
                        Bitmap pageBmp = Bitmap.createBitmap(canvasW, canvasH, Bitmap.Config.ARGB_8888);
                        try {
                            Canvas canvas = new Canvas(pageBmp);
                            canvas.drawColor(Color.WHITE);
                            if (rotate) {
                                canvas.save();
                                canvas.translate(canvasW, 0f);
                                canvas.rotate(90f);
                                drawFitted(canvas, src, 0f, 0f, canvasH, canvasW, paint);
                                canvas.restore();
                            } else {
                                drawFitted(canvas, src, 0f, 0f, canvasW, canvasH, paint);
                            }
                        } finally {
                            src.recycle();
                        }
                        File jpeg = File.createTempFile("raccoon_pg_", ".jpg", cache);
                        jpegs.add(jpeg);
                        try (OutputStream jpgOut = new BufferedOutputStream(
                                new FileOutputStream(jpeg), 1 << 16)) {
                            if (!pageBmp.compress(Bitmap.CompressFormat.JPEG, 88, jpgOut)) {
                                throw new IOException("Не удалось сжать страницу документа");
                            }
                        } finally {
                            pageBmp.recycle();
                        }
                        images.add(new PdfImageBuilder.PageImage(jpeg, canvasW, canvasH));
                    }
                }
                status("Сборка PDF…");
                progress(0.82f);
                PdfImageBuilder.writeImagesPdf(images, paper.widthPt, paper.heightPt, pdfOut);
            } finally {
                renderer.close();
            }
        } finally {
            for (File jpeg : jpegs) {
                //noinspection ResultOfMethodCallIgnored
                jpeg.delete();
            }
        }
        return paper.keyword;
    }

    // ---------------------------------------------------------------------
    // Images (JPG / PNG / WebP / BMP ...) -> raster (URF or PWG)
    // ---------------------------------------------------------------------

    private String encodeImage(File input, File rasterOut, boolean pwg,
                               MediaProfiles.Profile paper, int dpi, String pwgType,
                               boolean colorOutput, String sides, List<PageRange> ranges,
                               int parity) throws Exception {
        if (!isPageSelected(ranges, 1, parity)) {
            throw new IOException(noSelectedPagesMessage(parity));
        }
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
        final int portraitW = MediaProfiles.widthPx(paper, SOURCE_DPI);
        final int portraitH = MediaProfiles.heightPx(paper, SOURCE_DPI);
        final int canvasW = rotate ? portraitH : portraitW;
        final int canvasH = rotate ? portraitW : portraitH;

        Bitmap pageBmp = Bitmap.createBitmap(canvasW, canvasH, Bitmap.Config.ARGB_8888);
        try {
            Canvas canvas = new Canvas(pageBmp);
            canvas.drawColor(Color.WHITE);
            drawFitted(canvas, decoded, 0f, 0f, canvasW, canvasH, createPaint(colorOutput));

            if (cancelled()) {
                return null;
            }
            status(pwg ? "Кодирование в PWG Raster…" : "Кодирование в Apple Raster (URF)…");
            progress(0.5f);
            try (OutputStream out = new BufferedOutputStream(new FileOutputStream(rasterOut), 1 << 16)) {
                if (pwg) {
                    PwgRasterEncoder.writeDocumentHeader(out);
                    PwgRasterEncoder.writePage(out, pageBmp, rotate,
                            MediaProfiles.widthPx(paper, dpi), MediaProfiles.heightPx(paper, dpi),
                            dpi, pwgType, paper.keyword, paper.widthPt, paper.heightPt, 1,
                            colorOutput, sides);
                } else {
                    UrfEncoder.writeDocumentHeader(out, 1);
                    UrfEncoder.writePage(out, pageBmp, rotate,
                            MediaProfiles.widthPx(paper, dpi), MediaProfiles.heightPx(paper, dpi),
                            dpi, sides);
                }
            }
            return paper.keyword;
        } finally {
            pageBmp.recycle();
            decoded.recycle();
        }
    }

    // ---------------------------------------------------------------------
    // Image -> one-page PDF
    // ---------------------------------------------------------------------

    private String encodeImageToPdf(File input, File pdfOut, MediaProfiles.Profile paper,
                                    boolean colorOutput, List<PageRange> ranges,
                                    int parity) throws Exception {
        if (!isPageSelected(ranges, 1, parity)) {
            throw new IOException(noSelectedPagesMessage(parity));
        }
        status("Обработка изображения…");
        progress(0.08f);

        Bitmap decoded = decodeImage(input);
        if (cancelled()) {
            decoded.recycle();
            return null;
        }
        final int canvasW = MediaProfiles.widthPx(paper, SOURCE_DPI);
        final int canvasH = MediaProfiles.heightPx(paper, SOURCE_DPI);
        File jpeg = File.createTempFile("raccoon_img_", ".jpg", service.getCacheDir());
        try {
            Bitmap pageBmp = Bitmap.createBitmap(canvasW, canvasH, Bitmap.Config.ARGB_8888);
            try {
                Canvas canvas = new Canvas(pageBmp);
                canvas.drawColor(Color.WHITE);
                drawFitted(canvas, decoded, 0f, 0f, canvasW, canvasH, createPaint(colorOutput));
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
            PdfImageBuilder.writeImagePdf(jpeg, canvasW, canvasH,
                    paper.widthPt, paper.heightPt, pdfOut);
            return paper.keyword;
        } finally {
            //noinspection ResultOfMethodCallIgnored
            jpeg.delete();
        }
    }

    // ---------------------------------------------------------------------
    // Drawing helpers
    // ---------------------------------------------------------------------

    /** Paint for bitmaps: bitmap filtering, and grayscale when mono was requested. */
    private static Paint createPaint(boolean colorOutput) {
        Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
        if (!colorOutput) {
            ColorMatrix matrix = new ColorMatrix();
            matrix.setSaturation(0f);
            paint.setColorFilter(new ColorMatrixColorFilter(matrix));
        }
        return paint;
    }

    private static void drawFitted(Canvas canvas, Bitmap bitmap, float left, float top,
                                   float width, float height, Paint paint) {
        int bw = bitmap.getWidth();
        int bh = bitmap.getHeight();
        if (bw <= 0 || bh <= 0) {
            return;
        }
        float scale = Math.min(width / bw, height / bh);
        float drawW = bw * scale;
        float drawH = bh * scale;
        float x = left + (width - drawW) / 2f;
        float y = top + (height - drawH) / 2f;
        canvas.drawBitmap(bitmap, null, new RectF(x, y, x + drawW, y + drawH), paint);
    }

    private static Bitmap decodeImage(File input) throws IOException {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(input.getAbsolutePath(), bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            throw new IOException("Формат файла не поддерживается. Печать возможна для PDF, JPG, PNG и WebP.");
        }

        int maxSideLimit = Math.max(MediaProfiles.widthPx(MediaProfiles.a4(), SOURCE_DPI),
                MediaProfiles.heightPx(MediaProfiles.a4(), SOURCE_DPI));
        int sample = 1;
        int maxSide = Math.max(bounds.outWidth, bounds.outHeight);
        while (maxSide / sample > maxSideLimit) {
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
