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

    /**
     * Picks the document format to send to this printer.
     * PDF is preferred because it preserves colour and vector text; images are
     * wrapped into a one-page PDF when the device understands application/pdf.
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
        boolean duplex = false;
        if (sidesSupported != null) {
            for (String s : sidesSupported) {
                if (s != null && s.toLowerCase(Locale.ROOT).startsWith("two-sided")) {
                    duplex = true;
                    break;
                }
            }
        }
        duplexSupported = duplex;
        updatedAt = System.currentTimeMillis();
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
