package com.rg8.mobile;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Bounded, per-source aggregation for externally qualified stationary observations.
 * This does not decide whether the handset is physically stationary. The caller must
 * supply recent inertial and credible speed evidence and reset on lifecycle/clock
 * changes. A numerically stable result is not proof of survey accuracy.
 *
 * <p>Only complete samples enter a joint robust gate; the same inliers contribute
 * all three ECEF coordinates. Source uncertainty is never divided by sample count
 * or its square root. The original source estimate and observed scatter remain an
 * envelope, not a new calibrated confidence interval. No synthetic carrier phase,
 * map elevation, or surveyed height is used here.
 */
public final class GnssStationaryFilter {
    public static final long SECOND_NANOS = 1_000_000_000L;
    public static final long WINDOW_NANOS = 60 * SECOND_NANOS;
    public static final long WARMUP_NANOS = 30 * SECOND_NANOS;
    public static final long MIN_INPUT_SPACING_NANOS = SECOND_NANOS;
    public static final long MAX_INPUT_AGE_NANOS = 3 * SECOND_NANOS;
    public static final long MAX_GAP_NANOS = 3 * SECOND_NANOS;
    public static final int MIN_SAMPLES = 20;
    // Conservative guards are fixed physical distances, never enlarged by a bad
    // GNSS accuracy estimate. They may decline aggregation of a stationary device.
    public static final double MAX_HORIZONTAL_TREND_METERS = 1.5;
    public static final double MAX_VERTICAL_TREND_METERS = 3.0;
    private static final long MIN_TREND_SPAN_NANOS = 15 * SECOND_NANOS;
    private static final double WGS84_A = 6378137.0;
    private static final double WGS84_E2 = 6.6943799901413165e-3;

    public enum Reason {
        COLLECTING, AVERAGED, MOTION_NOT_QUALIFIED, INVALID_SAMPLE,
        SOURCE_MISMATCH, STALE_OR_FUTURE, OUT_OF_ORDER, DUPLICATE,
        RATE_LIMITED, GAP_RESET, CURRENT_OUTLIER, UNSTABLE_WINDOW, POSITION_TREND
    }

    public static final class Sample {
        public final String source;
        public final long elapsedNanos;
        public final double latitude, longitude, ellipsoidZ, horizontalMeters, verticalMeters;

        public Sample(String source, long elapsedNanos, double latitude, double longitude,
                      double ellipsoidZ, double horizontalMeters, double verticalMeters) {
            this.source = source;
            this.elapsedNanos = elapsedNanos;
            this.latitude = latitude;
            this.longitude = longitude;
            this.ellipsoidZ = ellipsoidZ;
            this.horizontalMeters = horizontalMeters;
            this.verticalMeters = verticalMeters;
        }
    }

    public static final class Result {
        public final boolean averaged;
        public final Reason reason;
        public final String source;
        public final long elapsedNanos, startNanos, endNanos, spanNanos;
        public final double latitude, longitude, ellipsoidZ, horizontalMeters, verticalMeters;
        /** RMS spread of retained samples, not uncertainty of their mean. */
        public final double horizontalSpread, verticalSpread;
        public final int count, inliers;

        private Result(Sample current, Reason reason, double[] lla,
                       double horizontal, double vertical, int count, int inliers,
                       long startNanos, double horizontalSpread, double verticalSpread) {
            averaged = reason == Reason.AVERAGED;
            this.reason = reason;
            source = current == null ? null : current.source;
            elapsedNanos = current == null ? 0 : current.elapsedNanos;
            endNanos = elapsedNanos;
            this.startNanos = startNanos;
            latitude = lla == null ? current == null ? Double.NaN : current.latitude : lla[0];
            longitude = lla == null ? current == null ? Double.NaN : current.longitude : lla[1];
            ellipsoidZ = lla == null ? current == null ? Double.NaN : current.ellipsoidZ : lla[2];
            horizontalMeters = horizontal;
            verticalMeters = vertical;
            this.count = count;
            this.inliers = inliers;
            spanNanos = startNanos > 0 ? Math.max(0, endNanos - startNanos) : 0;
            this.horizontalSpread = horizontalSpread;
            this.verticalSpread = verticalSpread;
        }
    }

    private final String source;
    private final List<Sample> samples = new ArrayList<>();
    private long lastInputNanos;

    public GnssStationaryFilter(String source) {
        if (source == null || source.isEmpty()) throw new IllegalArgumentException("source required");
        this.source = source;
    }

    public void reset() {
        samples.clear();
        lastInputNanos = 0;
    }

    /**
     * Return a result for this exact input epoch, never a held prior average.
     * motionQualified must be false if the motion evidence is stale or unavailable.
     */
    public Result add(Sample current, long nowNanos, boolean motionQualified) {
        if (!motionQualified) return resetResult(current, Reason.MOTION_NOT_QUALIFIED);
        if (!valid(current)) return resetResult(current, Reason.INVALID_SAMPLE);
        if (!source.equals(current.source)) return resetResult(current, Reason.SOURCE_MISMATCH);
        if (nowNanos < current.elapsedNanos || nowNanos - current.elapsedNanos > MAX_INPUT_AGE_NANOS)
            return resetResult(current, Reason.STALE_OR_FUTURE);
        if (lastInputNanos > current.elapsedNanos) return resetResult(current, Reason.OUT_OF_ORDER);
        if (lastInputNanos == current.elapsedNanos) return raw(current, Reason.DUPLICATE, 0);
        boolean gap = lastInputNanos > 0 && current.elapsedNanos - lastInputNanos > MAX_GAP_NANOS;
        if (gap) reset();
        lastInputNanos = current.elapsedNanos;
        if (!samples.isEmpty() && current.elapsedNanos - samples.get(samples.size() - 1).elapsedNanos
                < MIN_INPUT_SPACING_NANOS) return raw(current, Reason.RATE_LIMITED, 0);
        samples.add(current);
        while (current.elapsedNanos - samples.get(0).elapsedNanos > WINDOW_NANOS) samples.remove(0);
        int count = samples.size();
        if (count < 10) return raw(current, gap ? Reason.GAP_RESET : Reason.COLLECTING, count);

        Sample anchor = samples.get(0);
        double[] origin = toEcef(anchor.latitude, anchor.longitude, anchor.ellipsoidZ);
        double[][] xyz = new double[count][];
        double[] east = new double[count], north = new double[count], height = new double[count];
        for (int i = 0; i < count; i++) {
            Sample sample = samples.get(i);
            xyz[i] = toEcef(sample.latitude, sample.longitude, sample.ellipsoidZ);
            double[] enu = toEnu(xyz[i], origin, anchor.latitude, anchor.longitude);
            east[i] = enu[0];
            north[i] = enu[1];
            height[i] = sample.ellipsoidZ;
        }
        double me = median(east), mn = median(north), mh = median(height);
        double[] radial = new double[count], verticalDeviation = new double[count];
        for (int i = 0; i < count; i++) {
            radial[i] = Math.hypot(east[i] - me, north[i] - mn);
            verticalDeviation[i] = Math.abs(height[i] - mh);
        }
        double mr = median(radial);
        double[] radialDeviation = new double[count];
        for (int i = 0; i < count; i++) radialDeviation[i] = Math.abs(radial[i] - mr);
        double horizontalGate = Math.max(1.5, mr + 3 * 1.4826 * median(radialDeviation));
        double verticalGate = Math.max(1.5, 3 * 1.4826 * median(verticalDeviation));
        boolean[] include = new boolean[count];
        int inliers = 0;
        for (int i = 0; i < count; i++) {
            include[i] = radial[i] <= horizontalGate && verticalDeviation[i] <= verticalGate;
            if (include[i]) inliers++;
        }
        // Never return yesterday's centre for a current incompatible observation.
        if (!include[count - 1]) return resetResult(current, Reason.CURRENT_OUTLIER);
        if (inliers * 5 < count * 4) return resetResult(current, Reason.UNSTABLE_WINDOW);

        int firstInlier = 0;
        while (!include[firstInlier]) firstInlier++;
        long startNanos = samples.get(firstInlier).elapsedNanos;
        long span = current.elapsedNanos - startNanos;
        if (span >= MIN_TREND_SPAN_NANOS && count >= 15) {
            int third = count / 3;
            double de = rangeMedian(east, count - third, count) - rangeMedian(east, 0, third);
            double dn = rangeMedian(north, count - third, count) - rangeMedian(north, 0, third);
            double dh = rangeMedian(height, count - third, count) - rangeMedian(height, 0, third);
            if (Math.hypot(de, dn) > MAX_HORIZONTAL_TREND_METERS
                    || Math.abs(dh) > MAX_VERTICAL_TREND_METERS)
                return resetResult(current, Reason.POSITION_TREND);
        }
        if (span < WARMUP_NANOS || inliers < MIN_SAMPLES) return raw(current, Reason.COLLECTING, inliers);

        double[] mean = new double[3];
        double horizontalEnvelope = current.horizontalMeters, verticalEnvelope = current.verticalMeters;
        for (int i = 0; i < count; i++) if (include[i]) {
            for (int axis = 0; axis < 3; axis++) mean[axis] += (xyz[i][axis] - origin[axis]) / inliers;
            horizontalEnvelope = Math.max(horizontalEnvelope, samples.get(i).horizontalMeters);
            verticalEnvelope = Math.max(verticalEnvelope, samples.get(i).verticalMeters);
        }
        for (int axis = 0; axis < 3; axis++) mean[axis] += origin[axis];
        double[] lla = fromEcef(mean);
        double horizontalSquare = 0, verticalSquare = 0;
        for (int i = 0; i < count; i++) if (include[i]) {
            double[] delta = toEnu(xyz[i], mean, lla[0], lla[1]);
            horizontalSquare += (delta[0] * delta[0] + delta[1] * delta[1]) / inliers;
            verticalSquare += delta[2] * delta[2] / inliers;
        }
        double hs = Math.sqrt(horizontalSquare), vs = Math.sqrt(verticalSquare);
        return new Result(current, Reason.AVERAGED, lla, Math.max(horizontalEnvelope, hs),
                Math.max(verticalEnvelope, vs), count, inliers, startNanos, hs, vs);
    }

    private Result resetResult(Sample sample, Reason reason) {
        reset();
        return raw(sample, reason, 0);
    }

    private Result raw(Sample sample, Reason reason, int inliers) {
        return new Result(sample, reason, null, sample == null ? Double.NaN : sample.horizontalMeters,
                sample == null ? Double.NaN : sample.verticalMeters, samples.size(), inliers,
                samples.isEmpty() ? 0 : samples.get(0).elapsedNanos,
                Double.NaN, Double.NaN);
    }

    private static boolean valid(Sample s) {
        return s != null && s.elapsedNanos > 0 && Double.isFinite(s.latitude) && Math.abs(s.latitude) <= 90
                && Double.isFinite(s.longitude) && Math.abs(s.longitude) <= 180
                && Double.isFinite(s.ellipsoidZ) && s.ellipsoidZ >= -1000 && s.ellipsoidZ <= 20000
                && Double.isFinite(s.horizontalMeters) && s.horizontalMeters > 0
                && Double.isFinite(s.verticalMeters) && s.verticalMeters > 0;
    }

    private static double median(double[] values) { return rangeMedian(values, 0, values.length); }

    private static double rangeMedian(double[] values, int start, int end) {
        double[] sorted = Arrays.copyOfRange(values, start, end);
        Arrays.sort(sorted);
        int n = sorted.length;
        return n % 2 == 0 ? (sorted[n / 2 - 1] + sorted[n / 2]) / 2 : sorted[n / 2];
    }

    static double[] toEcef(double latitude, double longitude, double height) {
        double lat = Math.toRadians(latitude), lon = Math.toRadians(longitude);
        double sin = Math.sin(lat), cos = Math.cos(lat);
        double n = WGS84_A / Math.sqrt(1 - WGS84_E2 * sin * sin);
        return new double[]{(n + height) * cos * Math.cos(lon), (n + height) * cos * Math.sin(lon),
                (n * (1 - WGS84_E2) + height) * sin};
    }

    static double[] fromEcef(double[] xyz) {
        double p = Math.hypot(xyz[0], xyz[1]);
        double lon = Math.atan2(xyz[1], xyz[0]);
        if (p < 1e-8) return new double[]{Math.copySign(90, xyz[2]), Math.toDegrees(lon),
                Math.abs(xyz[2]) - WGS84_A * Math.sqrt(1 - WGS84_E2)};
        double lat = Math.atan2(xyz[2], p * (1 - WGS84_E2));
        for (int i = 0; i < 12; i++) {
            double sin = Math.sin(lat);
            double n = WGS84_A / Math.sqrt(1 - WGS84_E2 * sin * sin);
            double next = Math.atan2(xyz[2] + WGS84_E2 * n * sin, p);
            if (Math.abs(next - lat) < 1e-15) { lat = next; break; }
            lat = next;
        }
        double sin = Math.sin(lat), cos = Math.cos(lat);
        double n = WGS84_A / Math.sqrt(1 - WGS84_E2 * sin * sin);
        double height = Math.abs(cos) > 0.1 ? p / cos - n : xyz[2] / sin - n * (1 - WGS84_E2);
        return new double[]{Math.toDegrees(lat), Math.toDegrees(lon), height};
    }

    private static double[] toEnu(double[] xyz, double[] origin, double latitude, double longitude) {
        double lat = Math.toRadians(latitude), lon = Math.toRadians(longitude);
        double sl = Math.sin(lon), cl = Math.cos(lon), sp = Math.sin(lat), cp = Math.cos(lat);
        double x = xyz[0] - origin[0], y = xyz[1] - origin[1], z = xyz[2] - origin[2];
        return new double[]{-sl * x + cl * y, -sp * cl * x - sp * sl * y + cp * z,
                cp * cl * x + cp * sl * y + sp * z};
    }
}
