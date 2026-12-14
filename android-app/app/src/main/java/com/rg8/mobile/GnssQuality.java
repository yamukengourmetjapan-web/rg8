package com.rg8.mobile;

import java.util.Locale;

/** A target-relative indicator of reported uncertainty, never a probability or surveyed accuracy.
 * Android's H/V estimates and RTKLIB's formal DRMS/Up sigma retain their source definitions.
 * Taking their maximum deliberately does not claim a 3D confidence interval.
 */
public final class GnssQuality {
    public static final double TARGET_METERS = 0.20;
    private GnssQuality() { }

    /** -1 means unknown. Missing/zero uncertainty must never produce a perfect score. */
    public static int percent(boolean usableXyz, double horizontalMeters, double verticalMeters) {
        if (!usableXyz || !positive(horizontalMeters) || !positive(verticalMeters)) return -1;
        double worst = Math.max(horizontalMeters, verticalMeters);
        // Floor avoids rounding an estimate just outside the target up to 100.
        // The tiny allowance covers Android float representation of the 0.20 m boundary.
        return Math.min(100, (int) Math.floor(100.0 * (TARGET_METERS / worst) + 1e-5));
    }

    public static String badge(boolean usableXyz, double horizontalMeters, double verticalMeters) {
        int value = percent(usableXyz, horizontalMeters, verticalMeters);
        return value < 0 ? "—" : value + "%";
    }

    public static String explanation(boolean usableXyz, double horizontalMeters, double verticalMeters) {
        return "Skor mutu estimasi XYZ: " + badge(usableXyz, horizontalMeters, verticalMeters)
                + "\nTarget pembanding: 0,20 m."
                + "\nKetidakpastian horizontal sumber: " + meters(horizontalMeters)
                + "\nKetidakpastian vertikal sumber: " + meters(verticalMeters)
                + "\nSkor = 100 × min(1; 0,20 / nilai terbesar H dan V), dibulatkan ke bawah."
                + "\nIni indeks terhadap target, bukan peluang posisi benar atau persentase akurasi terukur."
                + "\n100% hanya berarti kedua estimasi sumber tidak melebihi target; belum membuktikan ketelitian 20 cm."
                + "\n— berarti XYZ terkini atau estimasi H/V yang layak belum tersedia."
                + "\nEstimasi belum mencakup seluruh galat geoid, datum proyek, atau tinggi HP terhadap tanah."
                + "\nKetelitian aktual perlu dibandingkan dengan titik RTK survei pada acuan yang sama.";
    }

    private static boolean positive(double value) { return Double.isFinite(value) && value > 0.0; }
    private static String meters(double value) {
        return positive(value) ? String.format(Locale.ROOT, "%.3f m", value) : "Tidak tersedia";
    }
}
