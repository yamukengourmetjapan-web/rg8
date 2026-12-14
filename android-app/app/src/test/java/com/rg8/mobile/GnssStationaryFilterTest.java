package com.rg8.mobile;

import org.junit.Test;
import static org.junit.Assert.*;

/** Tests use synthetic motion/measurement scenarios, not a claim of field accuracy. */
public final class GnssStationaryFilterTest {
    private static final String ANDROID = "ANDROID_GNSS", NATIVE = "RTKLIB_SPP";
    private static final long S = 1_000_000_000L, BASE = 100 * S;
    private static final double LAT = -1.135, LON = 114.581;

    private GnssStationaryFilter.Sample sample(String source, long time, double latitude,
                                              double longitude, double z, double h, double v) {
        return new GnssStationaryFilter.Sample(source, time, latitude, longitude, z, h, v);
    }

    private GnssStationaryFilter.Sample at(int second, double z) {
        return sample(ANDROID, BASE + second * S, LAT, LON, z, 9.9, 12);
    }

    private GnssStationaryFilter.Result add(GnssStationaryFilter filter, int second, double z) {
        GnssStationaryFilter.Sample s = at(second, z);
        return filter.add(s, s.elapsedNanos, true);
    }

    private GnssStationaryFilter.Result warmed(GnssStationaryFilter filter) {
        GnssStationaryFilter.Result result = null;
        for (int i = 0; i <= 30; i++) result = add(filter, i, 81);
        assertTrue(result.averaged);
        return result;
    }

    @Test public void firstObservationIsNotPresentedAsAveraged() {
        GnssStationaryFilter.Result r = add(new GnssStationaryFilter(ANDROID), 0, 79.56);
        assertFalse(r.averaged);
        assertEquals(79.56, r.ellipsoidZ, 0);
        assertEquals(1, r.count);
        assertEquals(GnssStationaryFilter.Reason.COLLECTING, r.reason);
    }

    @Test public void requiresThirtySecondsAndIndependentSamples() {
        GnssStationaryFilter filter = new GnssStationaryFilter(ANDROID);
        for (int i = 0; i < 30; i++) assertFalse(add(filter, i, 81).averaged);
        GnssStationaryFilter.Result r = add(filter, 30, 81);
        assertTrue(r.averaged);
        assertEquals(31, r.inliers);
        assertEquals(BASE, r.startNanos);
        assertEquals(BASE + 30 * S, r.endNanos);
        assertEquals(r.endNanos, r.elapsedNanos);
        assertEquals(30 * S, r.spanNanos);
    }

    @Test public void longButSparseStreamStillNeedsTwentySamples() {
        GnssStationaryFilter filter = new GnssStationaryFilter(ANDROID);
        for (int i = 0; i < 19; i++) assertFalse(add(filter, i * 2, 81).averaged);
        assertTrue(add(filter, 38, 81).averaged);
    }

    @Test public void duplicateCallsCannotManufactureWarmupOrInliers() {
        GnssStationaryFilter filter = new GnssStationaryFilter(ANDROID);
        add(filter, 0, 81);
        for (int i = 0; i < 200; i++) {
            GnssStationaryFilter.Result r = filter.add(at(0, 81), BASE + S, true);
            assertEquals(GnssStationaryFilter.Reason.DUPLICATE, r.reason);
            assertEquals(1, r.count);
            assertFalse(r.averaged);
        }
        assertFalse(add(filter, 1, 81).averaged);
    }

    @Test public void highFrequencyCallbacksAreNotIndependentOneSecondSamples() {
        GnssStationaryFilter filter = new GnssStationaryFilter(ANDROID);
        GnssStationaryFilter.Result r = null;
        for (int i = 0; i <= 1000; i++) {
            long time = BASE + i * 10_000_000L;
            r = filter.add(sample(ANDROID, time, LAT, LON, 81, 9.9, 12), time, true);
            assertFalse(r.averaged);
        }
        assertEquals(11, r.count);
    }

    @Test public void syntheticZeroMeanNoiseIsAveragedButUncertaintyDoesNotShrink() {
        GnssStationaryFilter filter = new GnssStationaryFilter(ANDROID);
        GnssStationaryFilter.Result r = null;
        for (int i = 0; i <= 30; i++) {
            double noise = Math.sin(i * Math.PI / 5);
            GnssStationaryFilter.Sample s = sample(ANDROID, BASE + i * S,
                    LAT + noise * 0.000003, LON - noise * 0.000003,
                    81 + noise, i == 3 ? 15 : 9.9, i == 4 ? 18 : 12);
            r = filter.add(s, s.elapsedNanos, true);
        }
        assertTrue(r.averaged);
        assertEquals(81, r.ellipsoidZ, 1e-6);
        assertEquals(LAT, r.latitude, 1e-10);
        assertEquals(LON, r.longitude, 1e-10);
        assertEquals(15, r.horizontalMeters, 0);
        assertEquals(18, r.verticalMeters, 0);
        assertTrue(r.verticalSpread > 0.5);
        assertEquals(ANDROID, r.source);
    }

    @Test public void perfectRepeatabilityDoesNotTurnBiasedSamplesIntoSurveyAccuracy() {
        GnssStationaryFilter filter = new GnssStationaryFilter(ANDROID);
        GnssStationaryFilter.Result r = null;
        for (int i = 0; i <= 60; i++) r = add(filter, i, 82.2);
        assertTrue(r.averaged);
        assertEquals(82.2, r.ellipsoidZ, 1e-8);
        assertEquals(9.9, r.horizontalMeters, 0);
        assertEquals(12, r.verticalMeters, 0);
    }

    @Test public void observedSpreadCanOnlyIncreaseTheEnvelope() {
        GnssStationaryFilter filter = new GnssStationaryFilter(ANDROID);
        GnssStationaryFilter.Result r = null;
        for (int i = 0; i <= 30; i++) {
            GnssStationaryFilter.Sample s = sample(ANDROID, BASE + i * S,
                    LAT, LON, 81 + Math.sin(i * Math.PI / 5), 0.1, 0.1);
            r = filter.add(s, s.elapsedNanos, true);
        }
        assertTrue(r.averaged);
        assertTrue(r.verticalMeters > 0.5);
        assertTrue(r.horizontalMeters >= 0.1);
    }

    @Test public void unqualifiedMotionImmediatelyReturnsCurrentRawAndClearsHistory() {
        GnssStationaryFilter filter = new GnssStationaryFilter(ANDROID);
        warmed(filter);
        GnssStationaryFilter.Result r = filter.add(at(31, 82.2), BASE + 31 * S, false);
        assertEquals(GnssStationaryFilter.Reason.MOTION_NOT_QUALIFIED, r.reason);
        assertFalse(r.averaged);
        assertEquals(82.2, r.ellipsoidZ, 0);
        assertEquals(0, r.count);
        assertEquals(1, add(filter, 32, 82.2).count);
    }

    @Test public void sameSourceRequiredAndIndependentInstancesNeverCombineSources() {
        GnssStationaryFilter android = new GnssStationaryFilter(ANDROID);
        GnssStationaryFilter nativeFilter = new GnssStationaryFilter(NATIVE);
        GnssStationaryFilter.Result a = null, n = null;
        for (int i = 0; i <= 30; i++) {
            a = add(android, i, 80);
            long time = BASE + i * S;
            n = nativeFilter.add(sample(NATIVE, time, LAT, LON, 100, 25, 30), time, true);
        }
        assertEquals(80, a.ellipsoidZ, 1e-8);
        assertEquals(100, n.ellipsoidZ, 1e-8);
        assertEquals(ANDROID, a.source);
        assertEquals(NATIVE, n.source);
        GnssStationaryFilter.Result wrong = android.add(sample(NATIVE, BASE + 31 * S,
                LAT, LON, 100, 25, 30), BASE + 31 * S, true);
        assertEquals(GnssStationaryFilter.Reason.SOURCE_MISMATCH, wrong.reason);
        assertEquals(0, wrong.count);
    }

    @Test public void currentVerticalOutlierNeverReturnsOldAverage() {
        GnssStationaryFilter filter = new GnssStationaryFilter(ANDROID);
        warmed(filter);
        GnssStationaryFilter.Result r = add(filter, 31, 200);
        assertEquals(GnssStationaryFilter.Reason.CURRENT_OUTLIER, r.reason);
        assertEquals(200, r.ellipsoidZ, 0);
        assertFalse(r.averaged);
        assertEquals(0, r.count);
        assertFalse(add(filter, 32, 81).averaged);
    }

    @Test public void currentHorizontalOutlierClearsWholeXyzWindow() {
        GnssStationaryFilter filter = new GnssStationaryFilter(ANDROID);
        warmed(filter);
        GnssStationaryFilter.Result r = filter.add(sample(ANDROID, BASE + 31 * S,
                LAT, LON + 0.001, 81, 9.9, 12), BASE + 31 * S, true);
        assertEquals(GnssStationaryFilter.Reason.CURRENT_OUTLIER, r.reason);
        assertEquals(LON + 0.001, r.longitude, 0);
        assertEquals(0, r.count);
    }

    @Test public void historicalOutlierIsExcludedJointlyAndCannotLengthenWarmup() {
        GnssStationaryFilter filter = new GnssStationaryFilter(ANDROID);
        filter.add(sample(ANDROID, BASE, LAT, LON + 0.001, 200, 100, 200), BASE, true);
        GnssStationaryFilter.Result r = null;
        for (int i = 1; i <= 30; i++) r = add(filter, i, 81);
        assertFalse(r.averaged); // First valid inlier is at second one, not zero.
        r = add(filter, 31, 81);
        assertTrue(r.averaged);
        assertEquals(32, r.count);
        assertEquals(31, r.inliers);
        assertEquals(BASE + S, r.startNanos);
        assertEquals(81, r.ellipsoidZ, 1e-8);
        assertEquals(LON, r.longitude, 1e-10);
        assertEquals(9.9, r.horizontalMeters, 0);
        assertEquals(12, r.verticalMeters, 0);
    }

    @Test public void widespreadOutliersRejectWindowInsteadOfClaimingStableAverage() {
        GnssStationaryFilter filter = new GnssStationaryFilter(ANDROID);
        GnssStationaryFilter.Result r = null;
        for (int i = 0; i < 10; i++) r = add(filter, i, i < 3 ? 200 : 81);
        assertEquals(GnssStationaryFilter.Reason.UNSTABLE_WINDOW, r.reason);
        assertFalse(r.averaged);
        assertEquals(0, r.count);
    }

    @Test public void persistentSlowHorizontalDriftIsRejectedEvenWhenExternalGateSaysStill() {
        GnssStationaryFilter filter = new GnssStationaryFilter(ANDROID);
        boolean trendDetected = false;
        for (int i = 0; i <= 60; i++) {
            // About 0.11 m/s north; do not allow this trend to trail the receiver.
            GnssStationaryFilter.Result r = filter.add(sample(ANDROID, BASE + i * S,
                    LAT + i * 0.000001, LON, 81, 100, 100), BASE + i * S, true);
            trendDetected |= r.reason == GnssStationaryFilter.Reason.POSITION_TREND;
            assertFalse(r.averaged);
        }
        assertTrue(trendDetected);
    }

    @Test public void persistentVerticalDriftIsRejectedInsteadOfHiddenByAveraging() {
        GnssStationaryFilter filter = new GnssStationaryFilter(ANDROID);
        boolean trendDetected = false;
        for (int i = 0; i <= 60; i++) {
            GnssStationaryFilter.Result r = add(filter, i, 81 + i * 0.3);
            trendDetected |= r.reason == GnssStationaryFilter.Reason.POSITION_TREND;
            assertFalse(r.averaged);
        }
        assertTrue(trendDetected);
    }

    @Test public void uncertaintyDoesNotEnlargeTheMotionGate() {
        assertEquals(1.5, GnssStationaryFilter.MAX_HORIZONTAL_TREND_METERS, 0);
        GnssStationaryFilter filter = new GnssStationaryFilter(ANDROID);
        boolean rejected = false;
        for (int i = 0; i < 30; i++) {
            GnssStationaryFilter.Result r = filter.add(sample(ANDROID, BASE + i * S,
                    LAT + i * 0.000002, LON, 81, 10000, 10000), BASE + i * S, true);
            rejected |= r.reason == GnssStationaryFilter.Reason.POSITION_TREND;
            assertFalse(r.averaged);
        }
        assertTrue(rejected);
    }

    @Test public void staleFutureAndOutOfOrderInputsReset() {
        GnssStationaryFilter filter = new GnssStationaryFilter(ANDROID);
        warmed(filter);
        assertEquals(GnssStationaryFilter.Reason.STALE_OR_FUTURE,
                filter.add(at(31, 81), BASE + 35 * S, true).reason);
        assertEquals(1, add(filter, 36, 81).count);
        assertEquals(GnssStationaryFilter.Reason.STALE_OR_FUTURE,
                filter.add(at(38, 81), BASE + 37 * S, true).reason);
        add(filter, 39, 81);
        assertEquals(GnssStationaryFilter.Reason.OUT_OF_ORDER,
                filter.add(at(38, 81), BASE + 39 * S, true).reason);
        assertEquals(1, add(filter, 40, 81).count);
    }

    @Test public void exactAgeAndGapBoundaryAreAllowedButLongerGapRestarts() {
        GnssStationaryFilter filter = new GnssStationaryFilter(ANDROID);
        assertEquals(1, filter.add(at(0, 81), BASE + 3 * S, true).count);
        assertEquals(2, add(filter, 3, 81).count);
        GnssStationaryFilter.Result gap = add(filter, 7, 81);
        assertEquals(GnssStationaryFilter.Reason.GAP_RESET, gap.reason);
        assertEquals(1, gap.count);
        assertFalse(gap.averaged);
    }

    @Test public void explicitResetNeedsNewWarmup() {
        GnssStationaryFilter filter = new GnssStationaryFilter(ANDROID);
        warmed(filter);
        filter.reset();
        assertEquals(1, add(filter, 31, 81).count);
        assertFalse(add(filter, 32, 81).averaged);
    }

    @Test public void invalidInputsCannotBecomePerfectMeasurements() {
        for (double bad : new double[]{Double.NaN, Double.POSITIVE_INFINITY,
                Double.NEGATIVE_INFINITY, 0, -1}) {
            GnssStationaryFilter filter = new GnssStationaryFilter(ANDROID);
            assertEquals(GnssStationaryFilter.Reason.INVALID_SAMPLE,
                    filter.add(sample(ANDROID, BASE, LAT, LON, 81, bad, 12), BASE, true).reason);
            assertEquals(GnssStationaryFilter.Reason.INVALID_SAMPLE,
                    filter.add(sample(ANDROID, BASE, LAT, LON, 81, 9.9, bad), BASE, true).reason);
        }
        GnssStationaryFilter filter = new GnssStationaryFilter(ANDROID);
        for (double z : new double[]{Double.NaN, Double.POSITIVE_INFINITY, -1001, 20001})
            assertEquals(GnssStationaryFilter.Reason.INVALID_SAMPLE,
                    filter.add(sample(ANDROID, BASE, LAT, LON, z, 9.9, 12), BASE, true).reason);
        assertEquals(GnssStationaryFilter.Reason.INVALID_SAMPLE, filter.add(null, BASE, true).reason);
        assertEquals(GnssStationaryFilter.Reason.INVALID_SAMPLE,
                filter.add(sample(ANDROID, 0, LAT, LON, 81, 9.9, 12), BASE, true).reason);
        assertEquals(GnssStationaryFilter.Reason.INVALID_SAMPLE,
                filter.add(sample(ANDROID, BASE, 91, LON, 81, 9.9, 12), BASE, true).reason);
        assertEquals(GnssStationaryFilter.Reason.INVALID_SAMPLE,
                filter.add(sample(ANDROID, BASE, LAT, 181, 81, 9.9, 12), BASE, true).reason);
    }

    @Test public void sixtySecondWindowBoundsMemoryAndProvenance() {
        GnssStationaryFilter filter = new GnssStationaryFilter(ANDROID);
        GnssStationaryFilter.Result r = null;
        for (int i = 0; i <= 180; i++) r = add(filter, i, 81);
        assertTrue(r.averaged);
        assertEquals(61, r.count);
        assertEquals(61, r.inliers);
        assertEquals(60 * S, r.spanNanos);
        assertEquals(BASE + 120 * S, r.startNanos);
        assertEquals(BASE + 180 * S, r.endNanos);
    }

    @Test public void geodeticRoundTripIncludesDatelinePolesAndProjectLatitude() {
        for (double lat : new double[]{-90, -89.999999, -60, LAT, 0, 45, 89.999999, 90})
            for (double lon : new double[]{-180, -179.999999, 0, LON, 179.999999, 180})
                for (double h : new double[]{-1000, 0, 81, 20000}) {
                    double[] actual = GnssStationaryFilter.fromEcef(GnssStationaryFilter.toEcef(lat, lon, h));
                    assertEquals(lat, actual[0], 1e-10);
                    if (Math.abs(lat) < 90) assertEquals(0,
                            Math.IEEEremainder(actual[1] - lon, 360), 1e-10);
                    assertEquals(h, actual[2], 1e-7);
                }
    }

    @Test public void averagingAcrossDatelineDoesNotMoveToGreenwich() {
        GnssStationaryFilter filter = new GnssStationaryFilter(ANDROID);
        GnssStationaryFilter.Result r = null;
        for (int i = 0; i <= 30; i++) {
            double lon = i % 2 == 0 ? 179.999999 : -179.999999;
            r = filter.add(sample(ANDROID, BASE + i * S, 0, lon, 81, 9.9, 12), BASE + i * S, true);
        }
        assertTrue(r.averaged);
        assertTrue(Math.abs(r.longitude) > 179.99999);
        assertEquals(81, r.ellipsoidZ, 1e-7);
    }

    @Test public void averagingAtPoleRemainsFinite() {
        GnssStationaryFilter filter = new GnssStationaryFilter(ANDROID);
        GnssStationaryFilter.Result r = null;
        for (int i = 0; i <= 30; i++) r = filter.add(sample(ANDROID, BASE + i * S,
                90, i % 2 == 0 ? 0 : 180, 81, 9.9, 12), BASE + i * S, true);
        assertTrue(r.averaged);
        assertEquals(90, r.latitude, 1e-10);
        assertTrue(Double.isFinite(r.longitude));
        assertEquals(81, r.ellipsoidZ, 1e-7);
    }
}
