package com.raccoon.printservice;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Paper profiles: IPP media keyword, human label, size in points and pixel
 * grids.  The static table covers the formats the Xerox WorkCentre 3025
 * understands; {@link #resolve(String)} additionally parses any other media
 * keyword reported by the printer in {@code media-supported}
 * (e.g. {@code na_letter_8.5x11in} or {@code iso_a3_297x420mm}) so printers
 * from other vendors can expose their real paper list to Android.
 */
public final class MediaProfiles {

    public static final int DPI = 600;
    public static final int DPI_300 = 300;

    private static final Pattern DIMENSIONS = Pattern.compile(
            "^(.*?)(?:_)?([0-9]+(?:\\.[0-9]+)?)x([0-9]+(?:\\.[0-9]+)?)(mm|in)(?:_.*)?$",
            Pattern.CASE_INSENSITIVE);

    private static final Map<String, String> KNOWN_LABELS = new HashMap<>();

    static {
        KNOWN_LABELS.put("iso_a3", "A3");
        KNOWN_LABELS.put("iso_a4", "A4");
        KNOWN_LABELS.put("iso_a5", "A5");
        KNOWN_LABELS.put("iso_a6", "A6");
        KNOWN_LABELS.put("iso_b4", "B4 (ISO)");
        KNOWN_LABELS.put("iso_b5", "B5 (ISO)");
        KNOWN_LABELS.put("iso_b6", "B6 (ISO)");
        KNOWN_LABELS.put("jis_b4", "B4 (JIS)");
        KNOWN_LABELS.put("jis_b5", "B5 (JIS)");
        KNOWN_LABELS.put("jis_b6", "B6 (JIS)");
        KNOWN_LABELS.put("na_letter", "Letter");
        KNOWN_LABELS.put("na_legal", "Legal");
        KNOWN_LABELS.put("na_executive", "Executive");
        KNOWN_LABELS.put("na_foolscap", "Foolscap");
        KNOWN_LABELS.put("na_number-10", "Конверт №10");
        KNOWN_LABELS.put("na_monarch", "Monarch");
        KNOWN_LABELS.put("na_index-3x5", "3×5");
        KNOWN_LABELS.put("na_index-4x6", "Фото 4×6");
        KNOWN_LABELS.put("na_index-5x8", "5×8");
        KNOWN_LABELS.put("na_8x10", "8×10");
        KNOWN_LABELS.put("na_5x7", "5×7");
        KNOWN_LABELS.put("iso_c5", "C5");
        KNOWN_LABELS.put("iso_c6", "C6");
        KNOWN_LABELS.put("iso_dl", "DL");
        KNOWN_LABELS.put("oe_photo-l", "Фото L");
        KNOWN_LABELS.put("oe_photo-2l", "Фото 2L");
        KNOWN_LABELS.put("om_photo-4x6", "Фото 4×6");
        KNOWN_LABELS.put("jpn_hagaki", "Открытка");
        KNOWN_LABELS.put("na_ledger", "Ledger");
        KNOWN_LABELS.put("na_tabloid", "Tabloid");
        KNOWN_LABELS.put("na_government-legal", "Government Legal");
        KNOWN_LABELS.put("na_arch-a", "Arch A");
        KNOWN_LABELS.put("na_arch-b", "Arch B");
    }

    public static final class Profile {
        public final String keyword;
        public final String label;
        public final double widthPt;
        public final double heightPt;
        public final int widthMils;
        public final int heightMils;
        public final int widthPx;
        public final int heightPx;

        Profile(String keyword, String label, double widthPt, double heightPt,
                int widthPx, int heightPx) {
            this.keyword = keyword;
            this.label = label == null || label.trim().isEmpty() ? keyword : label.trim();
            this.widthPt = widthPt;
            this.heightPt = heightPt;
            this.widthMils = Math.max(1, (int) Math.round(widthPt / 72.0 * 1000.0));
            this.heightMils = Math.max(1, (int) Math.round(heightPt / 72.0 * 1000.0));
            this.widthPx = widthPx;
            this.heightPx = heightPx;
        }
    }

    private static final Profile A4 =
            new Profile("iso_a4_210x297mm", "A4", 595.28, 841.89, 4960, 7016);

    private static final Profile[] PROFILES = {
            A4,
            new Profile("na_letter_8.5x11in", "Letter", 612, 792, 5100, 6600),
            new Profile("na_legal_8.5x14in", "Legal", 612, 1008, 5100, 8400),
            new Profile("iso_a5_148x210mm", "A5", 419.53, 595.28, 3496, 4960),
            new Profile("iso_b5_176x250mm", "B5 (ISO)", 498.90, 708.66, 4157, 5906),
            new Profile("jis_b5_182x257mm", "B5 (JIS)", 515.91, 728.50, 4299, 6071),
            new Profile("na_executive_7.25x10.5in", "Executive", 522, 756, 4350, 6300),
            new Profile("iso_dl_110x220mm", "DL", 311.81, 623.62, 2598, 5197),
            new Profile("iso_c5_162x229mm", "C5", 459.21, 649.13, 3827, 5409),
            new Profile("na_foolscap_8.5x13in", "Foolscap", 612, 936, 5100, 7800),
            new Profile("na_number-10_4.125x9.5in", "Конверт №10", 297, 684, 2476, 5700),
            new Profile("na_monarch_3.875x7.5in", "Monarch", 279, 540, 2324, 4500),
    };

    private MediaProfiles() {
    }

    public static Profile a4() {
        return A4;
    }

    /** All built-in profiles (used for the legacy fallback paper list). */
    public static Profile[] builtIn() {
        return PROFILES.clone();
    }

    /** Portrait pixel width at an arbitrary raster resolution. */
    public static int widthPx(Profile profile, int dpi) {
        if (profile == null) {
            profile = A4;
        }
        if (dpi == DPI) {
            return profile.widthPx;
        }
        return Math.max(1, (int) Math.round(profile.widthPx * (dpi / (double) DPI)));
    }

    /** Portrait pixel height at an arbitrary raster resolution. */
    public static int heightPx(Profile profile, int dpi) {
        if (profile == null) {
            profile = A4;
        }
        if (dpi == DPI) {
            return profile.heightPx;
        }
        return Math.max(1, (int) Math.round(profile.heightPx * (dpi / (double) DPI)));
    }

    /** Returns the built-in profile with exactly this IPP keyword. */
    public static Profile byKeyword(String keyword) {
        if (keyword == null) {
            return A4;
        }
        for (Profile p : PROFILES) {
            if (p.keyword.equalsIgnoreCase(keyword.trim())) {
                return p;
            }
        }
        return A4;
    }

    /**
     * Resolves an IPP media keyword ({@code media-supported} entry) to a
     * profile: built-in table first, then dimension parsing for any
     * {@code ..._<w>x<h>mm|in} keyword.  Returns {@code null} for keywords
     * without a usable size (e.g. roll media or {@code unknown}).
     */
    public static Profile resolve(String keyword) {
        if (keyword == null) {
            return null;
        }
        String kw = keyword.trim();
        if (kw.isEmpty()) {
            return null;
        }
        for (Profile p : PROFILES) {
            if (p.keyword.equalsIgnoreCase(kw)) {
                return p;
            }
        }
        Matcher m = DIMENSIONS.matcher(kw);
        if (!m.matches()) {
            return null;
        }
        double w;
        double h;
        try {
            w = Double.parseDouble(m.group(2));
            h = Double.parseDouble(m.group(3));
        } catch (NumberFormatException e) {
            return null;
        }
        if (w <= 0 || h <= 0 || w > 3000 || h > 3000) {
            return null;
        }
        boolean mm = "mm".equalsIgnoreCase(m.group(4));
        double wMm = mm ? w : w * 25.4;
        double hMm = mm ? h : h * 25.4;
        // Keep portrait orientation (Android MediaSize expects width <= height).
        if (wMm > hMm) {
            double t = wMm;
            wMm = hMm;
            hMm = t;
        }
        double wPt = wMm / 25.4 * 72.0;
        double hPt = hMm / 25.4 * 72.0;
        int wPx = Math.max(1, (int) Math.round(wPt / 72.0 * DPI));
        int hPx = Math.max(1, (int) Math.round(hPt / 72.0 * DPI));
        String base = m.group(1) == null ? "" : m.group(1).toLowerCase(Locale.ROOT);
        while (base.startsWith("_")) {
            base = base.substring(1);
        }
        while (base.endsWith("_")) {
            base = base.substring(0, base.length() - 1);
        }
        String label = KNOWN_LABELS.get(base);
        if (label == null) {
            label = (mm ? formatNumber(w) + " × " + formatNumber(h) + " мм"
                    : formatNumber(w * 25.4) + " × " + formatNumber(h * 25.4) + " мм");
        }
        return new Profile(kw, label, wPt, hPt, wPx, hPx);
    }

    private static String formatNumber(double value) {
        if (Math.abs(value - Math.rint(value)) < 0.01) {
            return String.valueOf((long) Math.rint(value));
        }
        return String.format(Locale.ROOT, "%.1f", value);
    }

    /**
     * Picks the built-in profile closest to a PDF page size given in points.
     * Both portrait and landscape pages can be passed; the orientation is ignored here.
     */
    public static Profile forPage(double widthPt, double heightPt) {
        double shortSide = Math.min(widthPt, heightPt);
        double longSide = Math.max(widthPt, heightPt);
        double pageAspect = longSide / shortSide;

        Profile best = A4;
        double bestScore = Double.MAX_VALUE;
        for (Profile p : PROFILES) {
            double sizeScore = Math.abs(p.widthPt - shortSide) + Math.abs(p.heightPt - longSide);
            double aspectScore = Math.abs((p.heightPt / p.widthPt) - pageAspect) * 250.0;
            double score = sizeScore + aspectScore;
            if (score < bestScore) {
                bestScore = score;
                best = p;
            }
        }
        return best;
    }

    /** Finds the profile among built-ins with matching dimensions in mils, or null. */
    public static Profile matchBuiltInByMils(int widthMils, int heightMils) {
        if (widthMils <= 0 || heightMils <= 0) {
            return null;
        }
        int w = Math.min(widthMils, heightMils);
        int h = Math.max(widthMils, heightMils);
        for (Profile p : PROFILES) {
            if (Math.abs(p.widthMils - w) <= 12 && Math.abs(p.heightMils - h) <= 12) {
                return p;
            }
        }
        return null;
    }
}
