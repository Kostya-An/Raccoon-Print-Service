package com.raccoon.printservice;

/**
 * Paper profiles understood by the Xerox WorkCentre 3025 firmware.
 *
 * <p>The printer advertises exactly one raster resolution (600x600 dpi) in
 * "urf-supported: W8, RS600".  Every profile therefore stores the portrait pixel grid at
 * 600 dpi alongside the IPP media keyword.  Pages are always emitted as portrait rasters;
 * landscape documents are rotated by the encoder before packing.</p>
 */
public final class MediaProfiles {

    public static final int DPI = 600;
    public static final int DPI_300 = 300;

    public static final class Profile {
        public final String keyword;
        public final double widthPt;
        public final double heightPt;
        public final int widthPx;
        public final int heightPx;

        Profile(String keyword, double widthPt, double heightPt, int widthPx, int heightPx) {
            this.keyword = keyword;
            this.widthPt = widthPt;
            this.heightPt = heightPt;
            this.widthPx = widthPx;
            this.heightPx = heightPx;
        }
    }

    private static final Profile A4 =
            new Profile("iso_a4_210x297mm", 595.28, 841.89, 4960, 7016);

    private static final Profile[] PROFILES = {
            A4,
            new Profile("na_letter_8.5x11in", 612, 792, 5100, 6600),
            new Profile("na_legal_8.5x14in", 612, 1008, 5100, 8400),
            new Profile("iso_a5_148x210mm", 419.53, 595.28, 3496, 4960),
            new Profile("iso_b5_176x250mm", 498.90, 708.66, 4157, 5906),
            new Profile("jis_b5_182x257mm", 515.91, 728.50, 4299, 6071),
            new Profile("na_executive_7.25x10.5in", 522, 756, 4350, 6300),
            new Profile("iso_dl_110x220mm", 311.81, 623.62, 2598, 5197),
            new Profile("iso_c5_162x229mm", 459.21, 649.13, 3827, 5409),
            new Profile("na_foolscap_8.5x13in", 612, 936, 5100, 7800),
            new Profile("na_number-10_4.125x9.5in", 297, 684, 2476, 5700),
            new Profile("na_monarch_3.875x7.5in", 279, 540, 2324, 4500),
    };

    private MediaProfiles() {
    }

    public static Profile a4() {
        return A4;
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

    /** Returns the profile previously chosen for the first page of a job. */
    public static Profile byKeyword(String keyword) {
        for (Profile p : PROFILES) {
            if (p.keyword.equals(keyword)) {
                return p;
            }
        }
        return A4;
    }

    /**
     * Picks the supported paper profile closest to a PDF page size given in points.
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
}
