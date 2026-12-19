package com.raccoon.printservice;

import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ConnectException;
import java.net.HttpURLConnection;
import java.net.NoRouteToHostException;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Tiny IPP/1.1 client speaking directly to a printer's IPP endpoint.
 * No external libraries, so the APK stays self-contained.
 *
 * <p>Supports Get-Printer-Attributes (to discover capabilities of printers
 * from any vendor) and Print-Job with PDF, Apple Raster (URF) or PWG Raster
 * documents.</p>
 */
public final class IppClient {

    private static final int OP_PRINT_JOB = 0x0002;
    private static final int OP_GET_PRINTER_ATTRIBUTES = 0x000B;

    private static final int TAG_OPERATION_ATTRIBUTES = 0x01;
    private static final int TAG_END_OF_ATTRIBUTES = 0x03;

    private static final int TAG_INTEGER = 0x21;
    private static final int TAG_BOOLEAN = 0x22;
    private static final int TAG_ENUM = 0x23;
    private static final int TAG_RESOLUTION = 0x32;
    private static final int TAG_RANGE = 0x33;
    private static final int TAG_TEXT_WITH_LANGUAGE = 0x35;
    private static final int TAG_NAME_WITH_LANGUAGE = 0x36;
    private static final int TAG_TEXT = 0x41;
    private static final int TAG_NAME = 0x42;
    private static final int TAG_KEYWORD = 0x44;
    private static final int TAG_URI = 0x45;
    private static final int TAG_CHARSET = 0x47;
    private static final int TAG_NATURAL_LANGUAGE = 0x48;
    private static final int TAG_MIME_TYPE = 0x49;

    private IppClient() {
    }

    public static final class Result {
        public final boolean ok;
        public final int statusCode;
        public final String message;
        public final int jobId;

        Result(boolean ok, int statusCode, String message, int jobId) {
            this.ok = ok;
            this.statusCode = statusCode;
            this.message = message == null ? "" : message;
            this.jobId = jobId;
        }
    }

    /** IPP Print-Job options selected by the user in Android's print dialog. */
    public static final class PrintOptions {
        public String media;
        public int copies = 1;
        public String sides = "one-sided";
        /** "", "color" or "monochrome". */
        public String colorMode = "";
        public int rasterDpi = 600;
    }

    public static final class PrinterStatus {
        public final boolean ok;
        public final int statusCode;
        public final String error;
        public final String model;
        public final int state;
        public final String stateMessage;
        public final String stateReasons;
        public final int queuedJobs;

        public final String info;
        public final String location;
        public final boolean colorSupported;
        public final List<String> formats;
        public final List<String> urfSupported;
        public final List<String> pwgTypes;
        public final List<String> pwgResolutions;
        public final List<String> sidesSupported;
        public final List<String> mediaSupported;
        public final String mediaDefault;
        public final String sidesDefault;
        public final List<String> colorModes;
        public final String colorDefault;

        PrinterStatus(boolean ok, int statusCode, String error, String model, int state,
                      String stateMessage, String stateReasons, int queuedJobs,
                      String info, String location, boolean colorSupported,
                      List<String> formats, List<String> urfSupported,
                      List<String> pwgTypes, List<String> pwgResolutions,
                      List<String> sidesSupported, List<String> mediaSupported,
                      String mediaDefault, String sidesDefault,
                      List<String> colorModes, String colorDefault) {
            this.ok = ok;
            this.statusCode = statusCode;
            this.error = error == null ? "" : error;
            this.model = model == null ? "" : model;
            this.state = state;
            this.stateMessage = stateMessage == null ? "" : stateMessage;
            this.stateReasons = stateReasons == null ? "" : stateReasons;
            this.queuedJobs = queuedJobs;
            this.info = info == null ? "" : info;
            this.location = location == null ? "" : location;
            this.colorSupported = colorSupported;
            this.formats = formats == null ? Collections.<String>emptyList() : formats;
            this.urfSupported = urfSupported == null ? Collections.<String>emptyList() : urfSupported;
            this.pwgTypes = pwgTypes == null ? Collections.<String>emptyList() : pwgTypes;
            this.pwgResolutions = pwgResolutions == null ? Collections.<String>emptyList() : pwgResolutions;
            this.sidesSupported = sidesSupported == null ? Collections.<String>emptyList() : sidesSupported;
            this.mediaSupported = mediaSupported == null ? Collections.<String>emptyList() : mediaSupported;
            this.mediaDefault = mediaDefault == null ? "" : mediaDefault;
            this.sidesDefault = sidesDefault == null ? "" : sidesDefault;
            this.colorModes = colorModes == null ? Collections.<String>emptyList() : colorModes;
            this.colorDefault = colorDefault == null ? "" : colorDefault;
        }

        static PrinterStatus error(String message) {
            return new PrinterStatus(false, -1, message, "", 0, "", "", -1,
                    "", "", false,
                    null, null, null, null, null, null, null, null, null, null);
        }

        public String stateText() {
            switch (state) {
                case 3:
                    return "готов";
                case 4:
                    return "печатает";
                case 5:
                    return "остановлен";
                default:
                    return "неизвестно";
            }
        }
    }

    /** Sends an Apple Raster (URF) file; kept for compatibility with existing callers. */
    public static Result sendPrintJob(String host, int port, String path, File urfFile,
                                      String media, String jobName, String user, int copies) {
        return sendPrintJob(host, port, path, urfFile, PrinterEndpoint.FORMAT_URF, media,
                jobName, user, copies);
    }

    /**
     * Sends a Print-Job request with any document format supported by the
     * printer (application/pdf, image/urf, image/pwg-raster).
     */
    public static Result sendPrintJob(String host, int port, String path, File documentFile,
                                      String documentFormat, String media, String jobName,
                                      String user, int copies) {
        int dpi = PrinterEndpoint.FORMAT_PWG.equalsIgnoreCase(documentFormat) ? 300 : 600;
        return sendPrintJob(host, port, path, documentFile, documentFormat, media, jobName,
                user, copies, dpi);
    }

    /**
     * Same as above with an explicit raster resolution for URf/PWG jobs
     * (ignored for PDF).
     */
    public static Result sendPrintJob(String host, int port, String path, File documentFile,
                                      String documentFormat, String media, String jobName,
                                      String user, int copies, int rasterDpi) {
        PrintOptions options = new PrintOptions();
        options.media = media;
        options.copies = copies;
        options.rasterDpi = rasterDpi <= 0 ? 600 : rasterDpi;
        return sendPrintJob(host, port, path, documentFile, documentFormat, options,
                jobName, user);
    }

    /**
     * Sends a Print-Job request with all user-selected options (paper, copies,
     * duplex sides, colour mode, raster resolution).
     */
    public static Result sendPrintJob(String host, int port, String path, File documentFile,
                                      String documentFormat, PrintOptions options,
                                      String jobName, String user) {
        HttpURLConnection conn = null;
        try {
            int safeCopies = Math.max(1, Math.min(
                    options == null ? 1 : options.copies, 999));
            String format = documentFormat == null || documentFormat.trim().isEmpty()
                    ? PrinterEndpoint.FORMAT_URF : documentFormat.trim();
            boolean raster = !PrinterEndpoint.FORMAT_PDF.equalsIgnoreCase(format);
            byte[] header = buildPrintJobHeader(host, port, path, format,
                    options == null ? null : options.media, jobName, user,
                    safeCopies, raster,
                    options == null ? 600 : (options.rasterDpi <= 0 ? 600 : options.rasterDpi),
                    options == null ? "one-sided" : options.sides,
                    options == null ? "" : options.colorMode);
            long total = header.length + documentFile.length();

            conn = open(host, port, path, total, 180000, 8000);
            try (OutputStream os = new BufferedOutputStream(conn.getOutputStream(), 65536);
                 InputStream in = new FileInputStream(documentFile)) {
                os.write(header);
                byte[] buffer = new byte[65536];
                int n;
                while ((n = in.read(buffer)) > 0) {
                    os.write(buffer, 0, n);
                }
            }

            int http = conn.getResponseCode();
            byte[] payload = readResponse(conn, http);
            if (payload == null || payload.length < 8) {
                return new Result(false, -1, "Принтер вернул пустой ответ (HTTP " + http + ")", -1);
            }
            int status = u16(payload, 2);
            Map<String, List<String>> attrs = parseAttributesMulti(payload);
            String statusMessage = first(attrs, "status-message");
            int jobId = parseInt(first(attrs, "job-id"), -1);

            if (http == 200 && status < 0x0100) {
                return new Result(true, status, statusMessage, jobId);
            }
            String reason = statusText(status);
            String text = "Принтер отклонил задание: " + reason;
            if (!statusMessage.isEmpty()) {
                text += " — " + statusMessage;
            }
            if (http != 200) {
                text += " (HTTP " + http + ")";
            }
            return new Result(false, status, text, -1);
        } catch (Exception e) {
            return new Result(false, -1, networkError(e), -1);
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    /** Performs Get-Printer-Attributes to test connectivity and learn capabilities. */
    public static PrinterStatus getPrinterStatus(String host, int port, String path) {
        return getPrinterStatus(host, port, path, 7000, 12000);
    }

    /** Same as {@link #getPrinterStatus(String, int, String)} with custom timeouts. */
    public static PrinterStatus getPrinterStatus(String host, int port, String path,
                                                 int connectTimeoutMs, int readTimeoutMs) {
        HttpURLConnection conn = null;
        try {
            ByteArrayOutputStream body = new ByteArrayOutputStream(256);
            body.write(0x01);
            body.write(0x01);
            writeShort(body, OP_GET_PRINTER_ATTRIBUTES);
            body.write(0);
            body.write(0);
            body.write(0);
            body.write(1);
            body.write(TAG_OPERATION_ATTRIBUTES);
            attrString(body, TAG_CHARSET, "attributes-charset", "utf-8");
            attrString(body, TAG_NATURAL_LANGUAGE, "attributes-natural-language", "en");
            attrString(body, TAG_URI, "printer-uri", printerUri(host, port, path));
            attrString(body, TAG_NAME, "requesting-user-name", "Raccoon");
            body.write(TAG_END_OF_ATTRIBUTES);
            byte[] request = body.toByteArray();

            conn = open(host, port, path, request.length, readTimeoutMs, connectTimeoutMs);
            try (OutputStream os = conn.getOutputStream()) {
                os.write(request);
            }

            int http = conn.getResponseCode();
            byte[] payload = readResponse(conn, http);
            if (payload == null || payload.length < 8) {
                return PrinterStatus.error("Принтер вернул пустой ответ (HTTP " + http + ")");
            }
            int status = u16(payload, 2);
            Map<String, List<String>> attrs = parseAttributesMulti(payload);
            if (http != 200 || status >= 0x0100) {
                String sm = first(attrs, "status-message");
                String text = "Принтер вернул ошибку: " + statusText(status);
                if (!sm.isEmpty()) {
                    text += " — " + sm;
                }
                if (http != 200) {
                    text += " (HTTP " + http + ")";
                }
                return PrinterStatus.error(text);
            }

            String model = first(attrs, "printer-make-and-model");
            if (model.isEmpty()) {
                model = first(attrs, "printer-info");
            }
            String info = first(attrs, "printer-info");
            String location = first(attrs, "printer-location");
            int state = parseInt(first(attrs, "printer-state"), 0);
            String stateMessage = first(attrs, "printer-state-message");
            String reasons = firstNonEmpty(attrs, "printer-state-reasons");
            int queued = parseInt(first(attrs, "queued-job-count"), -1);

            List<String> formats = lowerValues(attrs, "document-format-supported");
            List<String> urf = tokenValues(attrs, "urf-supported", false);
            List<String> pwgTypes = tokenValues(attrs, "pwg-raster-document-type-supported", true);
            List<String> pwgRes = values(attrs, "pwg-raster-document-resolution-supported");
            List<String> sides = lowerValues(attrs, "sides-supported");
            List<String> media = lowerValues(attrs, "media-supported");
            String mediaDefault = first(attrs, "media-default").toLowerCase(Locale.ROOT);
            if (mediaDefault.isEmpty()) {
                List<String> ready = lowerValues(attrs, "media-ready");
                if (!ready.isEmpty()) {
                    mediaDefault = ready.get(0);
                }
            }
            String sidesDefault = first(attrs, "sides-default").toLowerCase(Locale.ROOT);
            List<String> colorModes = tokenValues(attrs, "print-color-mode-supported", true);
            String colorDefault = first(attrs, "print-color-mode-default").toLowerCase(Locale.ROOT);

            boolean color = "true".equalsIgnoreCase(first(attrs, "color-supported"));
            if (!color) {
                for (String mode : colorModes) {
                    if (mode.equals("color") || mode.equals("auto") || mode.equals("auto-color")) {
                        color = true;
                        break;
                    }
                }
            }

            // Infer MIME formats from attribute families when the list is incomplete.
            if (!urf.isEmpty() && !formats.contains(PrinterEndpoint.FORMAT_URF)) {
                formats.add(PrinterEndpoint.FORMAT_URF);
            }
            if ((!pwgTypes.isEmpty() || !pwgRes.isEmpty())
                    && !formats.contains(PrinterEndpoint.FORMAT_PWG)) {
                formats.add(PrinterEndpoint.FORMAT_PWG);
            }
            if (!pwgTypes.isEmpty()) {
                // "pwg-raster-document-type-supported" is authoritative.
            }
            // Some devices list "application/octet-stream" instead of image/pwg-raster.
            // Only the explicit families above are trusted for automatic selection.

            return new PrinterStatus(true, status, "", model, state,
                    stateMessage, reasons, queued,
                    info, location, color, formats, urf, pwgTypes, pwgRes, sides, media,
                    mediaDefault, sidesDefault, colorModes, colorDefault);
        } catch (Exception e) {
            return PrinterStatus.error(networkError(e));
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    private static byte[] buildPrintJobHeader(String host, int port, String path,
                                              String documentFormat, String media,
                                              String jobName, String user,
                                              int copies, boolean raster, int rasterDpi,
                                              String sides, String colorMode)
            throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(512);
        out.write(0x01);
        out.write(0x01);
        writeShort(out, OP_PRINT_JOB);
        out.write(0);
        out.write(0);
        out.write(0);
        out.write(1);
        out.write(TAG_OPERATION_ATTRIBUTES);
        attrString(out, TAG_CHARSET, "attributes-charset", "utf-8");
        attrString(out, TAG_NATURAL_LANGUAGE, "attributes-natural-language", "en");
        attrString(out, TAG_URI, "printer-uri", printerUri(host, port, path));
        attrString(out, TAG_NAME, "requesting-user-name", user);
        attrString(out, TAG_NAME, "job-name", jobName);
        attrString(out, TAG_MIME_TYPE, "document-format", documentFormat);
        if (media != null && !media.trim().isEmpty()) {
            attrString(out, TAG_KEYWORD, "media", media.trim());
        }
        if (raster) {
            attrResolution(out, "printer-resolution", rasterDpi, rasterDpi);
        }
        if (colorMode != null && !colorMode.trim().isEmpty()) {
            attrString(out, TAG_KEYWORD, "print-color-mode", colorMode.trim());
        }
        if (sides != null && !sides.trim().isEmpty()) {
            attrString(out, TAG_KEYWORD, "sides", sides.trim());
        }
        attrInt(out, "copies", copies);
        out.write(TAG_END_OF_ATTRIBUTES);
        return out.toByteArray();
    }

    private static String printerUri(String host, int port, String path) {
        return "ipp://" + Prefs.authority(host, port) + path;
    }

    private static HttpURLConnection open(String host, int port, String path, long contentLength,
                                          int readTimeout, int connectTimeout) throws IOException {
        URL url = new URL("http://" + Prefs.authority(host, port) + path);
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        conn.setConnectTimeout(connectTimeout);
        conn.setReadTimeout(readTimeout);
        conn.setRequestMethod("POST");
        conn.setDoOutput(true);
        conn.setUseCaches(false);
        conn.setRequestProperty("Content-Type", "application/ipp");
        conn.setRequestProperty("Accept", "application/ipp");
        conn.setRequestProperty("Accept-Encoding", "identity");
        conn.setFixedLengthStreamingMode(contentLength);
        return conn;
    }

    private static byte[] readResponse(HttpURLConnection conn, int http) throws IOException {
        InputStream in;
        if (http >= 400) {
            in = conn.getErrorStream();
            if (in == null) {
                return null;
            }
        } else {
            in = conn.getInputStream();
        }
        if (in == null) {
            return null;
        }
        try (InputStream stream = in; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int n;
            while ((n = stream.read(buffer)) > 0) {
                out.write(buffer, 0, n);
                if (out.size() > 4_000_000) {
                    break;
                }
            }
            return out.toByteArray();
        }
    }

    private static Map<String, String> parseAttributes(byte[] payload) {
        Map<String, List<String>> multi = parseAttributesMulti(payload);
        Map<String, String> map = new HashMap<>();
        for (Map.Entry<String, List<String>> e : multi.entrySet()) {
            if (e.getValue() != null && !e.getValue().isEmpty()) {
                map.put(e.getKey(), e.getValue().get(0));
            }
        }
        return map;
    }

    private static Map<String, List<String>> parseAttributesMulti(byte[] payload) {
        Map<String, List<String>> map = new HashMap<>();
        int i = 8;
        int limit = payload.length;
        String lastName = "";
        while (i < limit) {
            int tag = payload[i++] & 0xFF;
            if (tag == TAG_END_OF_ATTRIBUTES) {
                break;
            }
            if (tag < 0x10) {
                lastName = "";
                continue; // delimiter / group tag
            }
            if (i + 2 > limit) {
                break;
            }
            int nameLen = u16(payload, i);
            i += 2;
            if (nameLen > 0) {
                if (i + nameLen > limit) {
                    break;
                }
                lastName = new String(payload, i, nameLen, StandardCharsets.UTF_8);
                i += nameLen;
            }
            if (i + 2 > limit) {
                break;
            }
            int valueLen = u16(payload, i);
            i += 2;
            if (i + valueLen > limit) {
                break;
            }
            String value = parseValue(tag, payload, i, valueLen);
            i += valueLen;

            // IPP encodes additional values of a multi-valued attribute with
            // an empty attribute name: reuse the previous name instead of
            // dropping the value.  This matters for media-supported,
            // sides-supported, pwg-raster-* and other list attributes.
            if (!lastName.isEmpty() && value != null) {
                List<String> list = map.get(lastName);
                if (list == null) {
                    list = new ArrayList<>();
                    map.put(lastName, list);
                }
                if (list.size() < 512) {
                    list.add(value);
                }
            }
        }
        return map;
    }

    private static String parseValue(int tag, byte[] data, int offset, int length) {
        if (tag == TAG_INTEGER || tag == TAG_ENUM) {
            return length == 4 ? String.valueOf(s32(data, offset)) : "";
        }
        if (tag == TAG_BOOLEAN) {
            return length >= 1 && data[offset] != 0 ? "true" : "false";
        }
        if (tag == TAG_RESOLUTION) {
            if (length >= 9) {
                int x = s32(data, offset);
                int y = s32(data, offset + 4);
                int units = data[offset + 8] & 0xFF;
                if (units == 3 || units == 4) {
                    return x + "x" + y;
                }
                return x + "x" + y;
            }
            return "";
        }
        if (tag == TAG_RANGE) {
            if (length >= 8) {
                return s32(data, offset) + "-" + s32(data, offset + 4);
            }
            return "";
        }
        if (tag == TAG_TEXT_WITH_LANGUAGE || tag == TAG_NAME_WITH_LANGUAGE) {
            // 2-byte language length, language, 2-byte text length, text
            try {
                if (length < 4) {
                    return "";
                }
                int langLen = u16(data, offset);
                int pos = offset + 2 + langLen;
                if (pos + 2 > offset + length) {
                    return "";
                }
                int textLen = u16(data, pos);
                pos += 2;
                if (pos + textLen > offset + length) {
                    textLen = Math.max(0, offset + length - pos);
                }
                return new String(data, pos, textLen, StandardCharsets.UTF_8);
            } catch (RuntimeException e) {
                return "";
            }
        }
        if (tag == TAG_TEXT || tag == TAG_NAME || tag == TAG_KEYWORD || tag == TAG_URI
                || tag == TAG_CHARSET || tag == TAG_NATURAL_LANGUAGE || tag == TAG_MIME_TYPE) {
            return new String(data, offset, length, StandardCharsets.UTF_8);
        }
        // Unknown value tag: try UTF-8 text, drop binary garbage.
        String text = new String(data, offset, length, StandardCharsets.UTF_8);
        for (int k = 0; k < text.length(); k++) {
            char c = text.charAt(k);
            if (c < 0x20 && c != '\t' && c != '\n' && c != '\r') {
                return "";
            }
        }
        return text;
    }

    private static String first(Map<String, List<String>> attrs, String name) {
        if (attrs == null) {
            return "";
        }
        List<String> list = attrs.get(name);
        if (list == null) {
            // Case-insensitive fallback (some devices use different casing).
            for (Map.Entry<String, List<String>> e : attrs.entrySet()) {
                if (e.getKey() != null && e.getKey().equalsIgnoreCase(name)) {
                    list = e.getValue();
                    break;
                }
            }
        }
        if (list == null || list.isEmpty()) {
            return "";
        }
        String v = list.get(0);
        return v == null ? "" : v.trim();
    }

    private static String firstNonEmpty(Map<String, List<String>> attrs, String name) {
        List<String> list = attrs.get(name);
        if (list == null) {
            return "";
        }
        String fallback = "";
        for (String v : list) {
            if (v == null || v.trim().isEmpty()) {
                continue;
            }
            String t = v.trim();
            if (fallback.isEmpty()) {
                fallback = t;
            }
            if (!t.equalsIgnoreCase("none")) {
                return t;
            }
        }
        return fallback;
    }

    private static List<String> values(Map<String, List<String>> attrs, String name) {
        List<String> result = new ArrayList<>();
        if (attrs == null) {
            return result;
        }
        List<String> list = attrs.get(name);
        if (list == null) {
            for (Map.Entry<String, List<String>> e : attrs.entrySet()) {
                if (e.getKey() != null && e.getKey().equalsIgnoreCase(name)) {
                    list = e.getValue();
                    break;
                }
            }
        }
        if (list != null) {
            for (String v : list) {
                if (v != null && !v.trim().isEmpty()) {
                    result.add(v.trim());
                }
            }
        }
        return result;
    }

    private static List<String> lowerValues(Map<String, List<String>> attrs, String name) {
        List<String> out = new ArrayList<>();
        for (String v : values(attrs, name)) {
            for (String part : v.split(",")) {
                String lower = part.trim().toLowerCase(Locale.ROOT);
                if (!lower.isEmpty() && !out.contains(lower)) {
                    out.add(lower);
                }
            }
        }
        return out;
    }

    /**
     * Reads keyword list attributes where each IPP attribute value may itself
     * be a comma-separated list (older devices report "urf-supported" token per value).
     */
    private static List<String> tokenValues(Map<String, List<String>> attrs, String name,
                                            boolean lowerCase) {
        List<String> out = new ArrayList<>();
        for (String v : values(attrs, name)) {
            for (String token : v.split(",")) {
                String t = token.trim();
                if (t.isEmpty()) {
                    continue;
                }
                if (lowerCase) {
                    t = t.toLowerCase(Locale.ROOT);
                }
                if (!out.contains(t)) {
                    out.add(t);
                }
            }
        }
        return out;
    }

    private static void attrString(ByteArrayOutputStream out, int tag, String name, String value)
            throws IOException {
        attr(out, tag, name, value.getBytes(StandardCharsets.UTF_8));
    }

    private static void attrInt(ByteArrayOutputStream out, String name, int value) throws IOException {
        byte[] bytes = new byte[]{
                (byte) (value >>> 24), (byte) (value >>> 16), (byte) (value >>> 8), (byte) value
        };
        attr(out, TAG_INTEGER, name, bytes);
    }

    private static void attrResolution(ByteArrayOutputStream out, String name, int x, int y)
            throws IOException {
        byte[] bytes = new byte[]{
                (byte) (x >>> 24), (byte) (x >>> 16), (byte) (x >>> 8), (byte) x,
                (byte) (y >>> 24), (byte) (y >>> 16), (byte) (y >>> 8), (byte) y,
                3 // dots per inch
        };
        attr(out, TAG_RESOLUTION, name, bytes);
    }

    private static void attr(ByteArrayOutputStream out, int tag, String name, byte[] value)
            throws IOException {
        byte[] nameBytes = name.getBytes(StandardCharsets.UTF_8);
        out.write(tag);
        writeShort(out, nameBytes.length);
        out.write(nameBytes);
        writeShort(out, value.length);
        out.write(value);
    }

    private static void writeShort(ByteArrayOutputStream out, int value) {
        out.write((value >>> 8) & 0xFF);
        out.write(value & 0xFF);
    }

    private static int u16(byte[] data, int offset) {
        return ((data[offset] & 0xFF) << 8) | (data[offset + 1] & 0xFF);
    }

    private static int s32(byte[] data, int offset) {
        return ((data[offset] & 0xFF) << 24) | ((data[offset + 1] & 0xFF) << 16)
                | ((data[offset + 2] & 0xFF) << 8) | (data[offset + 3] & 0xFF);
    }

    private static int parseInt(String value, int fallback) {
        if (value == null || value.isEmpty()) {
            return fallback;
        }
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static String statusText(int code) {
        switch (code) {
            case 0x0400:
                return "некорректный запрос (client-error-bad-request)";
            case 0x0401:
                return "доступ запрещён (client-error-forbidden)";
            case 0x0403:
                return "требуется авторизация (client-error-not-authenticated)";
            case 0x0405:
                return "операция невозможна (client-error-not-possible)";
            case 0x0406:
                return "тайм-аут (client-error-timeout)";
            case 0x040A:
                return "формат документа не поддерживается (client-error-document-format-not-supported)";
            case 0x0500:
                return "внутренняя ошибка принтера (server-error-internal-error)";
            case 0x0502:
                return "сервис недоступен (server-error-service-unavailable)";
            case 0x0505:
                return "версия IPP не поддерживается (server-error-version-not-supported)";
            case 0x0506:
                return "ошибка устройства (server-error-device-error)";
            case 0x0507:
                return "временная ошибка (server-error-temporary-error)";
            case 0x0509:
                return "ошибка доступа к документу (server-error-document-access-error)";
            default:
                return String.format(Locale.ROOT, "ошибка IPP 0x%04X", code);
        }
    }

    private static String networkError(Throwable t) {
        if (t instanceof UnknownHostException) {
            return "Не удалось найти адрес принтера. Проверьте IP-адрес.";
        }
        if (t instanceof ConnectException || t instanceof NoRouteToHostException) {
            return "Нет связи с принтером. Проверьте, что телефон подключён к той же Wi-Fi сети, принтер включён, а IP-адрес верный.";
        }
        if (t instanceof SocketTimeoutException) {
            return "Принтер не ответил вовремя. Проверьте Wi-Fi и повторите попытку.";
        }
        String msg = t.getMessage();
        if (msg == null || msg.trim().isEmpty()) {
            msg = t.getClass().getSimpleName();
        }
        return "Сетевая ошибка: " + msg;
    }
}
