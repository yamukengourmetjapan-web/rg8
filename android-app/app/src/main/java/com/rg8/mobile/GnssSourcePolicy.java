package com.rg8.mobile;

/** Selects one whole position; it never combines coordinates from different sources.
 *
 * <p>The comparison is a conservative display policy for contemporaneous estimates,
 * not a calibrated accuracy ranking. Android reports 68% horizontal/vertical estimates;
 * RTKLIB reports formal horizontal DRMS and vertical sigma. Their numerical values
 * have different definitions and neither proves error against a surveyed reference.
 * RTKLIB computation and diagnostic logging may continue when Android is selected.
 *
 * <p>Epochs are original elapsed-realtime timestamps, not callback delivery times.
 * A newer result more than two seconds away is not compared with an older position
 * of a potentially moving receiver. Consequently this policy cannot exclude every
 * inaccurate native result, especially when Android is unavailable or not contemporary.
 */
public final class GnssSourcePolicy {
    public static final int NONE = 0, ANDROID = 1, RTKLIB = 2;
    public static final long COMPARISON_WINDOW_NANOS = 2_000_000_000L;

    public enum Reason {
        NO_CURRENT_POSITION,
        ANDROID_ONLY_CURRENT,
        NATIVE_QUALITY_UNAVAILABLE,
        NATIVE_ONLY_CURRENT,
        ANDROID_NEWER_EPOCH,
        NATIVE_NEWER_EPOCH,
        ANDROID_ALTITUDE_UNAVAILABLE,
        ANDROID_QUALITY_UNAVAILABLE,
        NATIVE_REPORTED_UNCERTAINTY_PREFERRED,
        NATIVE_REPORTED_UNCERTAINTY_WORSE,
        REPORTED_UNCERTAINTY_TIED
    }

    public static final class Decision {
        public final int source;
        public final Reason reason;

        private Decision(int source, Reason reason) {
            this.source = source;
            this.reason = reason;
        }
    }

    private GnssSourcePolicy() { }

    /** The caller validates native coordinates/altitude before providing its epoch.
     * Missing candidates use epoch zero. Quality values are metres; missing values
     * use NaN. A missing/zero estimate never acts as perfect accuracy.
     * Android may remain selected without altitude; the UI must then show Z unavailable.
     */
    public static Decision select(long nowNanos,
                                  long androidNanos, boolean androidHasFiniteAltitude,
                                  double androidHorizontal, double androidVertical,
                                  long nativeNanos, double nativeHorizontal, double nativeVertical) {
        boolean androidFresh = GnssEpochBuilder.fresh(androidNanos, nowNanos,
                GnssEpochBuilder.ANDROID_MAX_AGE_NANOS);
        boolean nativeFresh = GnssEpochBuilder.fresh(nativeNanos, nowNanos,
                GnssEpochBuilder.RTKLIB_MAX_AGE_NANOS);
        if (!nativeFresh) return decision(androidFresh ? ANDROID : NONE,
                androidFresh ? Reason.ANDROID_ONLY_CURRENT : Reason.NO_CURRENT_POSITION);

        // Apply this to every branch, including native-only and newer-native cases.
        if (!positive(nativeHorizontal) || !positive(nativeVertical))
            return decision(androidFresh ? ANDROID : NONE, Reason.NATIVE_QUALITY_UNAVAILABLE);
        if (!androidFresh) return decision(RTKLIB, Reason.NATIVE_ONLY_CURRENT);

        // Both timestamps are positive and <= now, so their subtraction cannot overflow.
        long epochDifference = nativeNanos - androidNanos;
        if (epochDifference < -COMPARISON_WINDOW_NANOS)
            return decision(ANDROID, Reason.ANDROID_NEWER_EPOCH);
        if (epochDifference > COMPARISON_WINDOW_NANOS)
            return decision(RTKLIB, Reason.NATIVE_NEWER_EPOCH);

        if (!androidHasFiniteAltitude)
            return decision(RTKLIB, Reason.ANDROID_ALTITUDE_UNAVAILABLE);
        if (!positive(androidHorizontal) || !positive(androidVertical))
            return decision(ANDROID, Reason.ANDROID_QUALITY_UNAVAILABLE);

        if (nativeHorizontal > androidHorizontal || nativeVertical > androidVertical)
            return decision(ANDROID, Reason.NATIVE_REPORTED_UNCERTAINTY_WORSE);
        if (nativeHorizontal < androidHorizontal || nativeVertical < androidVertical)
            return decision(RTKLIB, Reason.NATIVE_REPORTED_UNCERTAINTY_PREFERRED);
        return decision(ANDROID, Reason.REPORTED_UNCERTAINTY_TIED);
    }

    private static Decision decision(int source, Reason reason) { return new Decision(source, reason); }
    private static boolean positive(double value) { return Double.isFinite(value) && value > 0.0; }
}
