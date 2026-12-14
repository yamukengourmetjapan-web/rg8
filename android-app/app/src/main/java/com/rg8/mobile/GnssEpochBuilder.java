package com.rg8.mobile;

import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;
import java.util.TreeMap;

/** Converts one Android receiver-clock epoch into GPS L1 C/A and Galileo E1 observations.
 * Integer nanoseconds are differenced before conversion to double to preserve precision.
 * This initial SPP path deliberately excludes unknown signals and ambiguous transmit times.
 */
public final class GnssEpochBuilder {
    public static final long WEEK_NANOS = 604800_000_000_000L;
    public static final double LIGHT_SPEED = 299792458.0;
    public static final double GPS_L1_HZ = 1575420000.0;
    public static final int CONSTELLATION_GPS = 1, CONSTELLATION_GALILEO = 6;
    public static final int SIGNAL_C = 1, SIGNAL_B = 2, SIGNAL_X = 3;
    public static final long ANDROID_MAX_AGE_NANOS = 30_000_000_000L;
    public static final long RTKLIB_MAX_AGE_NANOS = 3_000_000_000L;
    private static final int CODE_LOCK = 1, TOW_DECODED = 8, MSEC_AMBIGUOUS = 16, TOW_KNOWN = 16384;
    private static final int GAL_E1BC_CODE_LOCK = 1024, GAL_E1C_2ND_CODE_LOCK = 2048;

    /** One first-failure reason for each rejected observation. Adapter-only reasons
     * are recorded before addGpsL1 so totals describe the complete Android event. */
    public enum Rejection {
        UNSUPPORTED_CONSTELLATION, MISSING_CARRIER_FREQUENCY, INVALID_CARRIER_FREQUENCY,
        UNSUPPORTED_SIGNAL_CODE,
        INVALID_SVID, CODE_NOT_LOCKED, TOW_UNAVAILABLE, GALILEO_PARTIAL_TOW, MSEC_AMBIGUITY,
        TRANSMIT_TIME_OUT_OF_RANGE, TRANSMIT_TIME_UNCERTAINTY,
        MEASUREMENT_TIME_OFFSET, UNSUPPORTED_FREQUENCY, SIGNAL_STRENGTH,
        PSEUDORANGE_OUT_OF_RANGE
    }

    public enum ClockRejection { BIAS_NOT_FINITE, BIAS_RANGE, TIME_OVERFLOW, GPS_WEEK_RANGE }

    public final int gpsWeek;
    public final double towSeconds;
    private final long integerTowNanos;
    private final double biasNanos;
    // Key includes constellation: GPS 12 and Galileo 12 are different satellites.
    // Each stored row follows the explicit mixedMeasurements() eight-column contract.
    private final Map<Integer, double[]> observations = new TreeMap<>();
    private final EnumMap<Rejection, Integer> rejections = new EnumMap<>(Rejection.class);
    private int inputCount, acceptedCount, duplicateCount, replacedDuplicateCount;
    private Rejection lastRejection;

    private GnssEpochBuilder(int week, long tow, double bias) {
        integerTowNanos = tow;
        biasNanos = bias;
        double seconds = (tow - bias) * 1e-9;
        if (seconds < 0) { week--; seconds += 604800.0; }
        if (seconds >= 604800.0) { week++; seconds -= 604800.0; }
        gpsWeek = week;
        towSeconds = seconds;
    }

    public static GnssEpochBuilder begin(long timeNanos, long fullBiasNanos, double biasNanos) {
        if (clockRejection(timeNanos, fullBiasNanos, biasNanos) != null) return null;
        final long gpsNanos;
        try { gpsNanos = Math.subtractExact(timeNanos, fullBiasNanos); }
        catch (ArithmeticException overflow) { return null; }
        long week = Math.floorDiv(gpsNanos, WEEK_NANOS);
        return new GnssEpochBuilder((int) week, Math.floorMod(gpsNanos, WEEK_NANOS), biasNanos);
    }

    /** Does not infer missing FullBiasNanos: the Android adapter must check its presence.
     * Bounds apply after fractional bias normalization, including week rollover. */
    public static ClockRejection clockRejection(long timeNanos, long fullBiasNanos, double biasNanos) {
        if (!Double.isFinite(biasNanos)) return ClockRejection.BIAS_NOT_FINITE;
        if (Math.abs(biasNanos) > 1_000_000_000.0) return ClockRejection.BIAS_RANGE;
        final long gpsNanos;
        try { gpsNanos = Math.subtractExact(timeNanos, fullBiasNanos); }
        catch (ArithmeticException overflow) { return ClockRejection.TIME_OVERFLOW; }
        long week = Math.floorDiv(gpsNanos, WEEK_NANOS);
        double tow = Math.floorMod(gpsNanos, WEEK_NANOS) - biasNanos;
        if (tow < 0) week--;
        else if (tow >= WEEK_NANOS) week++;
        return week < 1 || week > 10000 ? ClockRejection.GPS_WEEK_RANGE : null;
    }

    /** Adds only synchronous GPS L1 C/A signals (the Android adapter checks constellation/code).
     * Larger per-signal time offsets need separate observation epochs, which this bridge does not
     * support; they are rejected rather than silently assigned the common epoch.
     */
    public boolean addGpsL1(int svid, int state, long transmitTowNanos, long transmitUncertaintyNanos,
                            double timeOffsetNanos, double frequencyHz, double cn0,
                            double pseudorangeRateMetersPerSecond, double rateUncertaintyMetersPerSecond,
                            double accumulatedDeltaRangeMeters, int adrState) {
        return addCodeSignal(CONSTELLATION_GPS, svid, SIGNAL_C, state, transmitTowNanos,
                transmitUncertaintyNanos, timeOffsetNanos, frequencyHz, cn0,
                pseudorangeRateMetersPerSecond, rateUncertaintyMetersPerSecond);
    }

    /** Accepts identified Galileo E1 B/C/X with a complete transmitted time of week.
     * Android's E1BC code lock alone provides only 4 ms; E1C secondary-code lock
     * alone provides only 100 ms. Neither is expanded into a guessed TOW.
     *
     * The receiver epoch from GnssClock remains GPST. GST has a different week
     * origin, but its nominal TOW is aligned with GPST, with no leap-second shift.
     * The native mixed solver must estimate a Galileo inter-system clock bias;
     * this adapter does not assume the physical GST-GPST offset is exactly zero.
     * See Android GnssMeasurement.getReceivedSvTimeNanos() and GSC GST definition.
     */
    public boolean addGalileoE1(int svid, int state, String signalCode,
                                long transmitTowNanos, long transmitUncertaintyNanos,
                                double timeOffsetNanos, double frequencyHz, double cn0,
                                double pseudorangeRateMetersPerSecond, double rateUncertaintyMetersPerSecond,
                                double accumulatedDeltaRangeMeters, int adrState) {
        final int code;
        if ("C".equals(signalCode)) code = SIGNAL_C;
        else if ("B".equals(signalCode)) code = SIGNAL_B;
        else if ("X".equals(signalCode)) code = SIGNAL_X;
        else return reject(Rejection.UNSUPPORTED_SIGNAL_CODE);
        return addCodeSignal(CONSTELLATION_GALILEO, svid, code, state, transmitTowNanos,
                transmitUncertaintyNanos, timeOffsetNanos, frequencyHz, cn0,
                pseudorangeRateMetersPerSecond, rateUncertaintyMetersPerSecond);
    }

    private boolean addCodeSignal(int constellation, int svid, int code, int state,
                                  long transmitTowNanos, long transmitUncertaintyNanos,
                                  double timeOffsetNanos, double frequencyHz, double cn0,
                                  double pseudorangeRateMetersPerSecond, double rateUncertaintyMetersPerSecond) {
        boolean galileo = constellation == CONSTELLATION_GALILEO;
        if (svid < 1 || svid > (galileo ? 36 : 32)) return reject(Rejection.INVALID_SVID);
        int lock = CODE_LOCK;
        if (galileo) {
            lock |= GAL_E1BC_CODE_LOCK;
            if (code != SIGNAL_B) lock |= GAL_E1C_2ND_CODE_LOCK;
        }
        if ((state & lock) == 0) return reject(Rejection.CODE_NOT_LOCKED);
        if ((state & (TOW_DECODED | TOW_KNOWN)) == 0)
            return reject(galileo ? Rejection.GALILEO_PARTIAL_TOW : Rejection.TOW_UNAVAILABLE);
        if ((state & MSEC_AMBIGUOUS) != 0) return reject(Rejection.MSEC_AMBIGUITY);
        if (transmitTowNanos < 0 || transmitTowNanos >= WEEK_NANOS)
            return reject(Rejection.TRANSMIT_TIME_OUT_OF_RANGE);
        if (transmitUncertaintyNanos < 0 || transmitUncertaintyNanos > 100)
            return reject(Rejection.TRANSMIT_TIME_UNCERTAINTY);
        if (!Double.isFinite(timeOffsetNanos) || Math.abs(timeOffsetNanos) > 1000.0)
            return reject(Rejection.MEASUREMENT_TIME_OFFSET);
        if (!Double.isFinite(frequencyHz)) return reject(Rejection.INVALID_CARRIER_FREQUENCY);
        if (Math.abs(frequencyHz - GPS_L1_HZ) > 1_000_000.0)
            return reject(Rejection.UNSUPPORTED_FREQUENCY);
        if (!Double.isFinite(cn0) || cn0 < 20.0 || cn0 > 65.0)
            return reject(Rejection.SIGNAL_STRENGTH);
        long integerDelta = integerTowNanos - transmitTowNanos;
        if (integerDelta < -WEEK_NANOS / 2) integerDelta += WEEK_NANOS;
        if (integerDelta > WEEK_NANOS / 2) integerDelta -= WEEK_NANOS;
        double pseudorange = (integerDelta - biasNanos + timeOffsetNanos) * 1e-9 * LIGHT_SPEED;
        if (!Double.isFinite(pseudorange) || pseudorange < 10_000_000.0 || pseudorange > 40_000_000.0)
            return reject(Rejection.PSEUDORANGE_OUT_OF_RANGE);
        double wavelength = LIGHT_SPEED / GPS_L1_HZ;
        // A missing Doppler does not invalidate code positioning. Zero is RTKLIB's missing value.
        boolean hasDoppler = Double.isFinite(pseudorangeRateMetersPerSecond)
                && Double.isFinite(rateUncertaintyMetersPerSecond) && rateUncertaintyMetersPerSecond >= 0
                && rateUncertaintyMetersPerSecond <= 10.0
                && Math.abs(pseudorangeRateMetersPerSecond / wavelength) < 100000.0;
        double doppler = hasDoppler ? -pseudorangeRateMetersPerSecond / wavelength : 0.0;
        double sigmaP = transmitUncertaintyNanos * 1e-9 * LIGHT_SPEED;
        double sigmaD = hasDoppler ? rateUncertaintyMetersPerSecond / wavelength : Double.NaN;
        // These are reported measurement uncertainties, not position accuracy. Zero
        // remains reported zero; native weighting retains its nonzero base model.
        // No carrier phase is supplied: this path solves code/Doppler SPP, not RTK.
        double[] row = new double[]{constellation, svid, pseudorange, doppler, cn0, code, sigmaP, sigmaD};
        int key = constellation * 256 + svid;
        double[] previous = observations.get(key);
        boolean replace = previous == null || sigmaP < previous[6]
                || (sigmaP == previous[6] && cn0 > previous[4]);
        inputCount++;
        acceptedCount++;
        lastRejection = null;
        if (previous != null) {
            duplicateCount++;
            if (replace) replacedDuplicateCount++;
        }
        if (replace) observations.put(key, row);
        return true;
    }

    /** Records an observation excluded by the Android adapter. Call once, and do
     * not also pass that observation to addGpsL1. This preserves input accounting. */
    public void recordRejected(Rejection reason) {
        if (reason == null) throw new IllegalArgumentException("A rejection needs a reason");
        inputCount++;
        rejections.put(reason, rejectedCount(reason) + 1);
        lastRejection = reason;
    }

    private boolean reject(Rejection reason) { recordRejected(reason); return false; }

    public int inputCount() { return inputCount; }
    /** Valid observations, including duplicates; count() is unique satellites. */
    public int acceptedCount() { return acceptedCount; }
    public int duplicateCount() { return duplicateCount; }
    public int replacedDuplicateCount() { return replacedDuplicateCount; }
    public int rejectedCount() { return inputCount - acceptedCount; }
    public int rejectedCount(Rejection reason) { return rejections.getOrDefault(reason, 0); }
    public Rejection lastRejection() { return lastRejection; }
    public Map<Rejection, Integer> rejectionCounts() {
        return Collections.unmodifiableMap(new EnumMap<>(rejections));
    }

    /** Stable keys for diagnostic records; counts are not an accuracy score. */
    public String diagnosticSummary() {
        StringBuilder out = new StringBuilder("input=").append(inputCount)
                .append(";accepted=").append(acceptedCount).append(";unique=").append(count())
                .append(";duplicates=").append(duplicateCount)
                .append(";replaced_duplicates=").append(replacedDuplicateCount)
                .append(";rejected=").append(rejectedCount())
                .append(";gps_unique=").append(gpsCount())
                .append(";galileo_unique=").append(galileoCount())
                .append(";minimum_observations=").append(minimumObservationCount());
        for (Rejection reason : Rejection.values()) {
            int count = rejectedCount(reason);
            if (count > 0) out.append(';').append(reason.name()).append('=').append(count);
        }
        return out.toString();
    }

    public int count() { return observations.size(); }

    public int gpsCount() { return constellationCount(CONSTELLATION_GPS); }
    public int galileoCount() { return constellationCount(CONSTELLATION_GALILEO); }
    private int constellationCount(int constellation) {
        int count = 0;
        for (double[] row : observations.values()) if ((int) row[0] == constellation) count++;
        return count;
    }

    /** One-system SPP needs five observations; two systems add an independent
     * clock-bias unknown and require six. This is a necessary, not sufficient gate. */
    public int minimumObservationCount() { return gpsCount() > 0 && galileoCount() > 0 ? 6 : 5; }

    /** Legacy GPS-only rows [svid,P,D,CN0,carrier]. Galileo is never mislabelled GPS.
     * Mixed callers must use mixedMeasurements(); no phase value is invented. */
    public double[] measurements() {
        double[] flattened = new double[gpsCount() * 5];
        int offset = 0;
        for (double[] row : observations.values()) {
            if ((int) row[0] != CONSTELLATION_GPS) continue;
            flattened[offset++] = row[1];
            flattened[offset++] = row[2];
            flattened[offset++] = row[3];
            flattened[offset++] = row[4];
            flattened[offset++] = Double.NaN;
        }
        return flattened;
    }

    /** Rows: [Android constellation (1 GPS/6 Galileo), svid, P metres, Doppler Hz,
     * C/N0 dBHz, code (1 C/2 B/3 X), reported sigmaP metres, reported sigmaD Hz].
     * Missing Doppler is zero with NaN sigmaD. Each call returns an independent array. */
    public double[] mixedMeasurements() {
        double[] flattened = new double[observations.size() * 8];
        int offset = 0;
        for (double[] row : observations.values()) {
            System.arraycopy(row, 0, flattened, offset, row.length);
            offset += row.length;
        }
        return flattened;
    }

    public static boolean fresh(long fixNanos, long nowNanos, long maxAgeNanos) {
        return maxAgeNanos >= 0 && fixNanos > 0 && nowNanos >= fixNanos && nowNanos - fixNanos <= maxAgeNanos;
    }

    /** The first received clock is not a discontinuity. A changed hardware count
     * invalidates receiver-clock continuity, even if the new count is smaller. */
    public static boolean resetForClockDiscontinuity(int previous, int current) {
        return previous != Integer.MIN_VALUE && previous != current;
    }

    /** 2 = native, 1 = Android, 0 = no current position. Never combine components of sources.
     * This is only an age/availability policy. It does not establish that native
     * formal uncertainty is calibrated, or that native is more accurate than Android.
     * Production display selection uses GnssSourcePolicy, which adds an uncertainty guard.
     */
    public static int preferredSource(long nowNanos, long androidNanos, long nativeNanos) {
        boolean androidFresh = fresh(androidNanos, nowNanos, ANDROID_MAX_AGE_NANOS);
        boolean nativeFresh = fresh(nativeNanos, nowNanos, RTKLIB_MAX_AGE_NANOS);
        if (nativeFresh && (!androidFresh || nativeNanos >= androidNanos - 2_000_000_000L)) return 2;
        return androidFresh ? 1 : 0;
    }
}
