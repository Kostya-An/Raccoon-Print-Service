package com.raccoon.printservice;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * One printer known to Raccoon: either the manually configured printer or a
 * printer found on the LAN (mDNS / subnet scan).
 *
 * <p>The capabilities cached here come from IPP Get-Printer-Attributes and
 * from the mDNS TXT record.  They let the print service pick the best document
 * format the device understands: PDF (passthrough), Apple Raster (URF) or
 * PWG Raster.</p>
 */
public final class PrinterEndpoint {

    public static final String MANUAL_ID = "raccoon_manual";
    public static final String SOURCE_MANUAL = "manual";
    public static final String SOURCE_MDNS = "mdns";
    public static final String SOURCE_SCAN = "scan";

    public static final String FORMAT_PDF = "application/pdf";
    public static final String FORMAT_URF = "image/urf";
    public static final String FORMAT_PWG = "image/pwg-raster";

    public static final String PWG_SGRAY_8 = "sgray_8";
    public static final String PWG_BLACK_8 = "black_8";
    public static final String PWG_SRGB_8 = "srgb_8";

    public String id;
    public String name;
    public String host;
    public int port = 631;
    public String path = "/ipp/print";
    public String model = "";
    public String source = SOURCE_MANUAL;
    public String location = "";
    public boolean reachable = true;
    public boolean colorSupported = false;
    public boolean duplexSupported = false;
    public long updatedAt = 0L;

    /** MIME types the printer accepts (lower-case). */
    public List<String> formats = new ArrayList<>();
    /** Values of the IPP urf-supported attribute (W8, RS600, ...). */
    public List<String> urfSupported = new ArrayList<>();
    /** Values of pwg-raster-document-type-supported (sgray_8, srgb_8, ...). */
    public List<String> pwgTypes = new ArrayList<>();
    /** Values of pwg-raster-document-resolution-supported (300x300, 600x600, ...). */
    public List<String> pwgResolutions = new ArrayList<>();
    public List<String> sidesSupported = new ArrayList<>();
    public List<String> mediaSupported = new ArrayList<>();
    /** Default IPP media keyword (media-default), empty if unknown. */
    public String mediaDefault = "";
    /** Default IPP sides keyword (sides-default), empty if unknown. */
    public String sidesDefault = "";
    /** print-color-mode-supported values (color, monochrome, auto, ...). */
    public List<String> colorModes = new ArrayList<>();
    /** print-color-mode-default value, empty if unknown. */
    public String colorDefault = "";

    public PrinterEndpoint() {
    }

    public static PrinterEndpoint manual(String host, int port, String path, String name) {
        PrinterEndpoint ep = new PrinterEndpoint();
        ep.id = MANUAL_ID;
        ep.name = name;
        ep.host = host;
        ep.port = port;
        ep.path = path;
        ep.source = SOURCE_MANUAL;
        ep.reachable = !host.isEmpty();
        return ep;
    }

    public static String networkId(String host, int port, String path) {
        String safeHost = host == null ? "" : host.trim().replace(':', '_');
        int hash = path == null ? 0 : path.hashCode();
        return "raccoon_net_" + safeHost + "_" + port + "_" + Integer.toHexString(hash);
    }

    public boolean sameAddress(String otherHost, int otherPort, String otherPath) {
        return host != null && host.equalsIgnoreCase(otherHost == null ? "" : otherHost.trim())
                && port == otherPort
                && normalizePath(path).equals(normalizePath(otherPath));
    }

    private static String normalizePath(String p) {
        if (p == null || p.trim().isEmpty()) {
            return "/ipp/print";
        }
        p = p.trim();
        return p.startsWith("/") ? p : "/" + p;
    }

    // ---------------------------------------------------------------------
    // Capabilities
    // ---------------------------------------------------------------------

    public boolean supportsFormat(String format) {
        if (formats == null || format == null) {
            return false;
        }
        String needle = format.trim().toLowerCase(Locale.ROOT);
        for (String f : formats) {
            if (f != null && f.trim().toLowerCase(Locale.ROOT).equals(needle)) {
                return true;
            }
        }
        return false;
    }

    public boolean supportsPdf() {
        return supportsFormat(FORMAT_PDF);
    }

    public boolean supportsUrf() {
        return supportsFormat(FORMAT_URF);
    }

    public boolean supportsPwg() {
        return supportsFormat(FORMAT_PWG);
    }

    /** True when the URF output stream can be 8-bit sGray (W8). */
    public boolean urfSupportsW8() {
        if (urfSupported == null || urfSupported.isEmpty()) {
            // No URF details (e.g. only TXT pdl="image/urf"): Apple Raster
            // devices are required to accept W8, so assume it.
            return true;
        }
        for (String token : urfSupported) {
            String t = token == null ? "" : token.trim().toUpperCase(Locale.ROOT);
            if (t.equals("W8") || t.startsWith("W8,")) {
                return true;
            }
            if (t.contains("W8")) {
                return true;
            }
        }
        return false;
    }

    public int urfDpi() {
        boolean rs600 = false;
        boolean rs300 = false;
        if (urfSupported != null) {
            for (String token : urfSupported) {
                String t = token == null ? "" : token.trim().toUpperCase(Locale.ROOT);
                if (t.contains("RS600")) {
                    rs600 = true;
                }
                if (t.contains("RS300")) {
                    rs300 = true;
                }
            }
        }
        if (rs600) {
            return 600;
        }
        if (rs300) {
            return 300;
        }
        return 600;
    }

    public int pwgDpi() {
        if (pwgResolutions == null || pwgResolutions.isEmpty()) {
            return 300;
        }
        boolean has300 = false;
        int best = 0;
        for (String r : pwgResolutions) {
            if (r == null) {
                continue;
            }
            String value = r.trim().toLowerCase(Locale.ROOT);
            int x = parseFirstInt(value, -1);
            if (x == 300) {
                has300 = true;
            }
            // Prefer the lowest resolution >= 300: sharp text and modest memory use.
            if (x >= 300 && (best == 0 || x < best)) {
                best = x;
            }
        }
        if (has300) {
            return 300;
        }
        return best > 0 ? best : 300;
    }

    public String pwgType() {
        if (pwgTypes == null || pwgTypes.isEmpty()) {
            return PWG_SGRAY_8;
        }
        boolean black = false;
        boolean srgb = false;
        for (String t : pwgTypes) {
            if (t == null) {
                continue;
            }
            String v = t.trim().toLowerCase(Locale.ROOT);
            if (v.equals(PWG_SGRAY_8) || v.equals("sgray_16")) {
                return PWG_SGRAY_8;
            }
            if (v.equals(PWG_BLACK_8) || v.equals("black_16") || v.equals("black_1")) {
                black = true;
            }
            if (v.equals(PWG_SRGB_8) || v.equals("srgb_16") || v.equals("rgb_8")) {
                srgb = true;
            }
        }
        if (black) {
            return PWG_BLACK_8;
        }
        if (srgb) {
            return PWG_SRGB_8;
        }
        return PWG_SGRAY_8;
    }

    /** True when the printer can produce colour for the format we will send. */
    public boolean supportsColorOutput() {
        if (!colorSupported) {
            return false;
        }
        if (supportsPdf()) {
            return true;
        }
        return supportsPwgColor();
    }

    public boolean pwgHasSrgb8() {
        if (pwgTypes != null) {
            for (String t : pwgTypes) {
                if (t != null && t.trim().equalsIgnoreCase(PWG_SRGB_8)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** PWG Raster can carry colour only when the printer accepts srgb_8. */
    public boolean supportsPwgColor() {
        return supportsPwg() && pwgHasSrgb8();
    }

    public boolean supportsTwoSidedLongEdge() {
        if (sidesSupported != null) {
            for (String s : sidesSupported) {
                if (s == null) {
                    continue;
                }
                String v = s.trim().toLowerCase(Locale.ROOT);
                if (v.equals("two-sided-long-edge") || v.equals("two-sided")) {
                    return true;
                }
            }
        }
        return false;
    }

    public boolean supportsTwoSidedShortEdge() {
        if (sidesSupported != null) {
            for (String s : sidesSupported) {
                if (s == null) {
                    continue;
                }
                String v = s.trim().toLowerCase(Locale.ROOT);
                if (v.equals("two-sided-short-edge") || v.equals("two-sided")) {
                    return true;
                }
            }
        }
        return false;
    }

    /** True when both long-edge and short-edge duplex are supported. */
    public boolean supportsDuplex() {
        return supportsTwoSidedLongEdge() || supportsTwoSidedShortEdge();
    }

    /**
     * Picks the PWG raster type for the selected colour mode.
     * Colour uses srgb_8 when the printer accepts it; monochrome keeps the
     * printer's preferred grayscale type.
     */
    public String pwgTypeFor(boolean colorRequested) {
        if (colorRequested && supportsColorOutput() && pwgHasSrgb8()) {
            return PWG_SRGB_8;
        }
        return pwgType();
    }

    /**
     * Picks the document format to send to this printer.
     * PDF is preferred because it preserves colour and vector text; images are
     * wrapped into PDF when the device understands application/pdf.
     * Empty formats means legacy/manual configuration: keep the historical URF
     * behaviour of Raccoon.
     */
    public String chooseFormat() {
        if (formats == null || formats.isEmpty()) {
            return FORMAT_URF;
        }
        if (supportsPdf()) {
            return FORMAT_PDF;
        }
        if (supportsUrf() && urfSupportsW8()) {
            return FORMAT_URF;
        }
        if (supportsPwg()) {
            return FORMAT_PWG;
        }
        return null;
    }

    /**
     * Merges live Get-Printer-Attributes results into this endpoint.
     * A failed probe only flips {@link #reachable}.
     */
    public void applyStatus(IppClient.PrinterStatus st) {
        if (st == null) {
            return;
        }
        reachable = st.ok;
        if (!st.ok) {
            return;
        }
        if (st.model != null && !st.model.trim().isEmpty()) {
            model = st.model.trim();
        }
        if (st.location != null && !st.location.trim().isEmpty()) {
            location = st.location.trim();
        }
        colorSupported = st.colorSupported;
        if (st.formats != null && !st.formats.isEmpty()) {
            formats = new ArrayList<>(st.formats);
        }
        if (st.urfSupported != null && !st.urfSupported.isEmpty()) {
            urfSupported = new ArrayList<>(st.urfSupported);
        }
        if (st.pwgTypes != null && !st.pwgTypes.isEmpty()) {
            pwgTypes = new ArrayList<>(st.pwgTypes);
        }
        if (st.pwgResolutions != null && !st.pwgResolutions.isEmpty()) {
            pwgResolutions = new ArrayList<>(st.pwgResolutions);
        }
        if (st.sidesSupported != null && !st.sidesSupported.isEmpty()) {
            sidesSupported = new ArrayList<>(st.sidesSupported);
        }
        if (st.mediaSupported != null && !st.mediaSupported.isEmpty()) {
            mediaSupported = new ArrayList<>(st.mediaSupported);
        }
        if (st.mediaDefault != null && !st.mediaDefault.trim().isEmpty()) {
            mediaDefault = st.mediaDefault.trim();
        }
        if (!mediaDefault.isEmpty() && !mediaSupported.isEmpty()
                && !containsIgnoreCase(mediaSupported, mediaDefault)) {
            mediaDefault = "";
        }
        if (st.sidesDefault != null && !st.sidesDefault.trim().isEmpty()) {
            sidesDefault = st.sidesDefault.trim().toLowerCase(Locale.ROOT);
        }
        if (!sidesDefault.isEmpty() && !sidesSupported.isEmpty()
                && !containsIgnoreCase(sidesSupported, sidesDefault)) {
            sidesDefault = "";
        }
        if (st.colorModes != null && !st.colorModes.isEmpty()) {
            colorModes = new ArrayList<>(st.colorModes);
        }
        if (st.colorDefault != null && !st.colorDefault.trim().isEmpty()) {
            colorDefault = st.colorDefault.trim().toLowerCase(Locale.ROOT);
        }
        boolean duplex = false;
        for (String s : sidesSupported) {
            if (s != null && s.toLowerCase(Locale.ROOT).startsWith("two-sided")) {
                duplex = true;
                break;
            }
        }
        duplexSupported = duplex;
        updatedAt = System.currentTimeMillis();
    }

    private static boolean containsIgnoreCase(List<String> list, String value) {
        if (list == null || value == null) {
            return false;
        }
        for (String s : list) {
            if (s != null && s.trim().equalsIgnoreCase(value.trim())) {
                return true;
            }
        }
        return false;
    }

    public String formatDescription() {
        if (formats == null || formats.isEmpty()) {
            return "URF";
        }
        if (supportsPdf()) {
            return "PDF";
        }
        if (supportsUrf() && urfSupportsW8()) {
            return "Apple Raster " + urfDpi() + " dpi";
        }
        if (supportsPwg()) {
            return "PWG Raster " + pwgDpi() + " dpi";
        }
        return "нет общих форматов";
    }

    /**
     * Multi-line human-readable summary of detected capabilities, shown on the
     * settings screen after a connection check.
     */
    public String describeCapabilities() {
        StringBuilder sb = new StringBuilder();
        int paperCount = 0;
        MediaProfiles.Profile defaultPaper = null;
        if (mediaSupported != null) {
            for (String keyword : mediaSupported) {
                MediaProfiles.Profile p = MediaProfiles.resolve(keyword);
                if (p == null) {
                    continue;
                }
                paperCount++;
                if (defaultPaper == null && mediaDefault != null
                        && p.keyword.equalsIgnoreCase(mediaDefault.trim())) {
                    defaultPaper = p;
                }
            }
        }
        if (paperCount > 0) {
            sb.append("Бумага: форматов — ").append(paperCount);
            if (defaultPaper != null) {
                sb.append(", по умолчанию ").append(defaultPaper.label);
            } else if (mediaDefault != null && !mediaDefault.trim().isEmpty()) {
                sb.append(", по умолчанию ").append(mediaDefault.trim());
            }
        } else {
            sb.append("Бумага: стандартный набор (A4 и др.)");
        }
        sb.append("\nЦвет: ").append(supportsColorOutput() ? "да" : "нет (ч/б)");
        if (supportsColorOutput() && !"monochrome".equalsIgnoreCase(colorDefault)) {
            sb.append(" · по умолчанию цветной");
        }
        boolean longEdge = supportsTwoSidedLongEdge();
        boolean shortEdge = supportsTwoSidedShortEdge();
        sb.append("\nДвусторонняя: ");
        if (!longEdge && !shortEdge) {
            sb.append("нет аппаратной (Raccoon умеет ручную: чётные, затем нечётные страницы)");
        } else if (longEdge && shortEdge) {
            sb.append("да (длинный и короткий край)");
        } else if (longEdge) {
            sb.append("да (длинный край)");
        } else {
            sb.append("да (короткий край)");
        }
        if (sidesDefault != null && !sidesDefault.trim().isEmpty()) {
            sb.append(" · по умолчанию ").append(sidesDefault.trim());
        }
        return sb.toString();
    }

    public String describeSupportedFormats() {
        if (formats == null || formats.isEmpty()) {
            return "не сообщены";
        }
        StringBuilder sb = new StringBuilder();
        for (String f : formats) {
            if (f == null || f.trim().isEmpty()) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append(", ");
            }
            sb.append(f.trim());
        }
        return sb.length() == 0 ? "не сообщены" : sb.toString();
    }

    private static int parseFirstInt(String value, int fallback) {
        int start = 0;
        while (start < value.length() && !Character.isDigit(value.charAt(start))) {
            start++;
        }
        int end = start;
        while (end < value.length() && Character.isDigit(value.charAt(end))) {
            end++;
        }
        if (end <= start) {
            return fallback;
        }
        try {
            return Integer.parseInt(value.substring(start, end));
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    // ---------------------------------------------------------------------
    // Serialisation (org.json is part of the Android framework)
    // ---------------------------------------------------------------------

    public JSONObject toJson() throws JSONException {
        JSONObject o = new JSONObject();
        o.put("id", id);
        o.put("name", name);
        o.put("host", host);
        o.put("port", port);
        o.put("path", path);
        o.put("model", model);
        o.put("source", source);
        o.put("location", location);
        o.put("reachable", reachable);
        o.put("colorSupported", colorSupported);
        o.put("duplexSupported", duplexSupported);
        o.put("updatedAt", updatedAt);
        o.put("formats", toArray(formats));
        o.put("urfSupported", toArray(urfSupported));
        o.put("pwgTypes", toArray(pwgTypes));
        o.put("pwgResolutions", toArray(pwgResolutions));
        o.put("sidesSupported", toArray(sidesSupported));
        o.put("mediaSupported", toArray(mediaSupported));
        o.put("mediaDefault", mediaDefault);
        o.put("sidesDefault", sidesDefault);
        o.put("colorModes", toArray(colorModes));
        o.put("colorDefault", colorDefault);
        return o;
    }

    public static PrinterEndpoint fromJson(JSONObject o) {
        PrinterEndpoint ep = new PrinterEndpoint();
        ep.id = o.optString("id", "");
        ep.name = o.optString("name", "");
        ep.host = o.optString("host", "");
        ep.port = o.optInt("port", 631);
        ep.path = normalizePath(o.optString("path", "/ipp/print"));
        ep.model = o.optString("model", "");
        ep.source = o.optString("source", SOURCE_MANUAL);
        ep.location = o.optString("location", "");
        ep.reachable = o.optBoolean("reachable", true);
        ep.colorSupported = o.optBoolean("colorSupported", false);
        ep.duplexSupported = o.optBoolean("duplexSupported", false);
        ep.updatedAt = o.optLong("updatedAt", 0L);
        ep.formats = fromArray(o.optJSONArray("formats"));
        ep.urfSupported = fromArray(o.optJSONArray("urfSupported"));
        ep.pwgTypes = fromArray(o.optJSONArray("pwgTypes"));
        ep.pwgResolutions = fromArray(o.optJSONArray("pwgResolutions"));
        ep.sidesSupported = fromArray(o.optJSONArray("sidesSupported"));
        ep.mediaSupported = fromArray(o.optJSONArray("mediaSupported"));
        ep.mediaDefault = o.optString("mediaDefault", "");
        ep.sidesDefault = o.optString("sidesDefault", "");
        ep.colorModes = fromArray(o.optJSONArray("colorModes"));
        ep.colorDefault = o.optString("colorDefault", "");
        if (ep.id.isEmpty()) {
            ep.id = SOURCE_MANUAL.equals(ep.source) ? MANUAL_ID : networkId(ep.host, ep.port, ep.path);
        }
        return ep;
    }

    private static JSONArray toArray(List<String> list) {
        JSONArray arr = new JSONArray();
        if (list != null) {
            for (String s : list) {
                if (s != null) {
                    arr.put(s);
                }
            }
        }
        return arr;
    }

    private static List<String> fromArray(JSONArray arr) {
        List<String> list = new ArrayList<>();
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                String value = arr.optString(i, null);
                if (value != null && !value.trim().isEmpty()) {
                    list.add(value.trim());
                }
            }
        }
        return list;
    }
}
