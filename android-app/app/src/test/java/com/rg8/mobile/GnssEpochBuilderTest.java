package com.rg8.mobile;

import org.junit.Test;
import java.util.Map;
import static org.junit.Assert.*;

public final class GnssEpochBuilderTest {
    private static final int LOCKED = 1 | 8;
    private GnssEpochBuilder epoch(int week, long tow, double bias) {
        long hardware = 87654321000L;
        return GnssEpochBuilder.begin(hardware, hardware - (week * GnssEpochBuilder.WEEK_NANOS + tow), bias);
    }
    private boolean add(GnssEpochBuilder e, int svid, long tx, double cn0) {
        return e.addGpsL1(svid, LOCKED, tx, 10, 0, GnssEpochBuilder.GPS_L1_HZ, cn0,
                -123.4, 0.1, 20, 1);
    }
    @Test public void exactIntegerDifferencePreservesFractionalBiasAtLargeAbsoluteGpsTime() {
        long tow = 599999123456789L;
        GnssEpochBuilder e = epoch(2430, tow, .35);
        assertTrue(e.addGpsL1(7, LOCKED, tow - 75000000L, 10, .1, GnssEpochBuilder.GPS_L1_HZ,
                35, -123.4, .1, 20, 1));
        assertEquals(2430, e.gpsWeek);
        assertEquals((75000000.0 - .25) * 1e-9 * GnssEpochBuilder.LIGHT_SPEED, e.measurements()[1], 1e-6);
        assertEquals(123.4 / (GnssEpochBuilder.LIGHT_SPEED / GnssEpochBuilder.GPS_L1_HZ), e.measurements()[2], 1e-9);
    }
    @Test public void weekRolloverUsesPreviousWeekTransmitTime() {
        GnssEpochBuilder e = epoch(2430, 20000000L, 0);
        assertTrue(add(e, 2, GnssEpochBuilder.WEEK_NANOS - 50000000L, 40));
        assertEquals(.07 * GnssEpochBuilder.LIGHT_SPEED, e.measurements()[1], 1e-6);
        assertEquals(2430, e.gpsWeek);
        assertEquals(.02, e.towSeconds, 1e-9);
    }
    @Test public void fractionalBiasCrossingWeekNormalizesObservationEpoch() {
        GnssEpochBuilder e = epoch(2430, 0, .5);
        assertEquals(2429, e.gpsWeek);
        assertTrue(e.towSeconds < 604800.0);
        assertEquals(604800.0 - .5e-9, e.towSeconds, 1e-10);
        assertTrue(add(e, 1, GnssEpochBuilder.WEEK_NANOS - 70000000L, 40));
        assertEquals((70000000.0 - .5) * 1e-9 * GnssEpochBuilder.LIGHT_SPEED, e.measurements()[1], 1e-6);
    }
    @Test public void missingTimeSyncAndMillisecondAmbiguityAreRejected() {
        GnssEpochBuilder e = epoch(2430, 100000000000L, 0);
        assertFalse(e.addGpsL1(1, 1, 99930000000L, 10, 0, GnssEpochBuilder.GPS_L1_HZ, 35, 0, 1, 0, 0));
        assertFalse(e.addGpsL1(1, LOCKED | 16, 99930000000L, 10, 0, GnssEpochBuilder.GPS_L1_HZ, 35, 0, 1, 0, 0));
        assertTrue(e.addGpsL1(1, 1 | 16384, 99930000000L, 10, 0, GnssEpochBuilder.GPS_L1_HZ, 35, 0, 1, 0, 0));
    }
    @Test public void unsupportedFrequencyAndUnsynchronizedMeasurementOffsetAreRejected() {
        GnssEpochBuilder e = epoch(2430, 100000000000L, 0);
        assertFalse(e.addGpsL1(1, LOCKED, 99930000000L, 10, 0, 1176450000.0, 35, 0, 1, 0, 0));
        assertFalse(e.addGpsL1(1, LOCKED, 99930000000L, 10, 100000, GnssEpochBuilder.GPS_L1_HZ, 35, 0, 1, 0, 0));
        assertFalse(e.addGpsL1(1, LOCKED, 99930000000L, 10, 0, Double.NaN, 35, 0, 1, 0, 0));
    }
    @Test public void badRangeAndLowSignalAreNotForwardedToSolver() {
        GnssEpochBuilder e = epoch(2430, 100000000000L, 0);
        assertFalse(add(e, 1, 100000000001L, 35));
        assertFalse(add(e, 1, 99000000000L, 35));
        assertFalse(add(e, 1, 99930000000L, 19.9));
        assertEquals(0, e.count());
    }
    @Test public void duplicateSatellitesSelectStrongestAndReturnIndependentArray() {
        GnssEpochBuilder e = epoch(2430, 100000000000L, 0);
        add(e, 9, 99930000000L, 30);
        add(e, 9, 99920000000L, 40);
        add(e, 9, 99910000000L, 20);
        add(e, 2, 99930000000L, 35);
        assertEquals(2, e.count());
        double[] rows = e.measurements();
        assertEquals(2, rows[0], 0);
        assertEquals(9, rows[5], 0);
        assertEquals(.08 * GnssEpochBuilder.LIGHT_SPEED, rows[6], 1e-6);
        assertTrue(Double.isNaN(rows[9]));
        rows[0] = 31;
        assertEquals(2, e.measurements()[0], 0);
    }
    @Test public void unavailableDopplerDoesNotInventVelocityOrCarrier() {
        GnssEpochBuilder e = epoch(2430, 100000000000L, 0);
        assertTrue(e.addGpsL1(1, LOCKED, 99930000000L, 10, 0, GnssEpochBuilder.GPS_L1_HZ, 35,
                Double.NaN, Double.NaN, 20, 1));
        assertEquals(0, e.measurements()[2], 0);
        assertTrue(Double.isNaN(e.measurements()[4]));
    }
    @Test public void invalidClockOverflowAndNonfiniteBiasAreRejected() {
        assertNull(GnssEpochBuilder.begin(Long.MAX_VALUE, -1, 0));
        assertNull(GnssEpochBuilder.begin(1, 0, 0));
        assertNull(GnssEpochBuilder.begin(1, -1000000000000000000L, Double.NaN));
    }
    @Test public void nativeSolutionPreferredOnlyWhileFreshAndContemporaneous() {
        long now = 100_000_000_000L;
        assertEquals(2, GnssEpochBuilder.preferredSource(now, now, now - 1_000_000_000L));
        assertEquals(1, GnssEpochBuilder.preferredSource(now, now, now - 2_000_000_001L));
        assertEquals(1, GnssEpochBuilder.preferredSource(now, now - 5_000_000_000L, now - 3_000_000_001L));
        assertEquals(2, GnssEpochBuilder.preferredSource(now, 0, now - 3_000_000_000L));
    }
    @Test public void expiredFutureAndAbsentFixesCannotBecomeCurrent() {
        long now = 100_000_000_000L;
        assertEquals(0, GnssEpochBuilder.preferredSource(now, now - 30_000_000_001L, 0));
        assertEquals(0, GnssEpochBuilder.preferredSource(now, now + 1, now + 1));
        assertEquals(0, GnssEpochBuilder.preferredSource(now, 0, 0));
        assertEquals(1, GnssEpochBuilder.preferredSource(now, now - 30_000_000_000L, 0));
    }

    @Test public void fullAndroidEventAccountingSeparatesRejectedAndDuplicateSatellites() {
        GnssEpochBuilder e = epoch(2430, 100000000000L, 0);
        e.recordRejected(GnssEpochBuilder.Rejection.UNSUPPORTED_CONSTELLATION);
        e.recordRejected(GnssEpochBuilder.Rejection.MISSING_CARRIER_FREQUENCY);
        e.recordRejected(GnssEpochBuilder.Rejection.UNSUPPORTED_SIGNAL_CODE);
        assertFalse(add(e, 0, 99930000000L, 35));
        assertFalse(add(e, 2, 99930000000L, 19));
        assertTrue(add(e, 5, 99930000000L, 35));
        assertTrue(add(e, 5, 99920000000L, 42));
        assertTrue(add(e, 5, 99910000000L, 20));
        assertTrue(add(e, 7, 99930000000L, 40));
        assertEquals(9, e.inputCount());
        assertEquals(5, e.rejectedCount());
        assertEquals(4, e.acceptedCount());
        assertEquals(2, e.count());
        assertEquals(2, e.duplicateCount());
        assertEquals(1, e.replacedDuplicateCount());
        assertEquals(e.inputCount(), e.acceptedCount() + e.rejectedCount());
        assertEquals(e.acceptedCount(), e.count() + e.duplicateCount());
        assertEquals(.08 * GnssEpochBuilder.LIGHT_SPEED, e.measurements()[1], 1e-6);
        assertNull(e.lastRejection());
        assertTrue(e.diagnosticSummary().contains("input=9;accepted=4;unique=2;duplicates=2"));
        assertTrue(e.diagnosticSummary().contains("MISSING_CARRIER_FREQUENCY=1"));
        assertTrue(e.diagnosticSummary().contains("SIGNAL_STRENGTH=1"));
    }

    @Test public void firstFailureIdentifiesTimeSyncInsteadOfCallingEveryFailureWeakSignal() {
        GnssEpochBuilder e = epoch(2430, 100000000000L, 0);
        assertFalse(e.addGpsL1(1, 0, 99930000000L, 10, 0, GnssEpochBuilder.GPS_L1_HZ, 5, 0, 1, 0, 0));
        assertEquals(GnssEpochBuilder.Rejection.CODE_NOT_LOCKED, e.lastRejection());
        assertFalse(e.addGpsL1(1, 1, 99930000000L, 10, 0, GnssEpochBuilder.GPS_L1_HZ, 35, 0, 1, 0, 0));
        assertEquals(GnssEpochBuilder.Rejection.TOW_UNAVAILABLE, e.lastRejection());
        assertFalse(e.addGpsL1(1, LOCKED | 16, 99930000000L, 10, 0, GnssEpochBuilder.GPS_L1_HZ, 35, 0, 1, 0, 0));
        assertEquals(GnssEpochBuilder.Rejection.MSEC_AMBIGUITY, e.lastRejection());
        assertEquals(0, e.rejectedCount(GnssEpochBuilder.Rejection.SIGNAL_STRENGTH));
        assertEquals(3, e.rejectedCount());
    }

    @Test public void rejectedTransmitTimeAndUncertaintyHaveDifferentDiagnosticReasons() {
        GnssEpochBuilder e = epoch(2430, 100000000000L, 0);
        assertFalse(e.addGpsL1(1, LOCKED, -1, 10, 0, GnssEpochBuilder.GPS_L1_HZ, 35, 0, 1, 0, 0));
        assertEquals(GnssEpochBuilder.Rejection.TRANSMIT_TIME_OUT_OF_RANGE, e.lastRejection());
        assertFalse(e.addGpsL1(1, LOCKED, 99930000000L, 101, 0, GnssEpochBuilder.GPS_L1_HZ, 35, 0, 1, 0, 0));
        assertEquals(GnssEpochBuilder.Rejection.TRANSMIT_TIME_UNCERTAINTY, e.lastRejection());
        assertTrue(e.addGpsL1(1, LOCKED, 99930000000L, 100, 1000, GnssEpochBuilder.GPS_L1_HZ, 20, 0, 1, 0, 0));
        assertEquals(.070001 * GnssEpochBuilder.LIGHT_SPEED, e.measurements()[1], 1e-6);
    }

    @Test public void nonfiniteFrequencyOffsetSignalAndWrongRangeCannotReachSolver() {
        GnssEpochBuilder e = epoch(2430, 100000000000L, 0);
        assertFalse(e.addGpsL1(1, LOCKED, 99930000000L, 10, Double.NaN, GnssEpochBuilder.GPS_L1_HZ, 35, 0, 1, 0, 0));
        assertEquals(GnssEpochBuilder.Rejection.MEASUREMENT_TIME_OFFSET, e.lastRejection());
        assertFalse(e.addGpsL1(1, LOCKED, 99930000000L, 10, 0, Double.NaN, 35, 0, 1, 0, 0));
        assertEquals(GnssEpochBuilder.Rejection.INVALID_CARRIER_FREQUENCY, e.lastRejection());
        assertFalse(e.addGpsL1(1, LOCKED, 99930000000L, 10, 0, 1176450000.0, 35, 0, 1, 0, 0));
        assertEquals(GnssEpochBuilder.Rejection.UNSUPPORTED_FREQUENCY, e.lastRejection());
        assertFalse(add(e, 1, 99930000000L, Double.POSITIVE_INFINITY));
        assertEquals(GnssEpochBuilder.Rejection.SIGNAL_STRENGTH, e.lastRejection());
        assertFalse(add(e, 1, 100000000001L, 35));
        assertEquals(GnssEpochBuilder.Rejection.PSEUDORANGE_OUT_OF_RANGE, e.lastRejection());
        assertEquals(0, e.count());
        assertEquals(5, e.rejectedCount());
    }

    @Test public void rejectionSnapshotCannotBeMutatedOrChangedByLaterMeasurements() {
        GnssEpochBuilder e = epoch(2430, 100000000000L, 0);
        assertFalse(add(e, 0, 99930000000L, 35));
        Map<GnssEpochBuilder.Rejection, Integer> snapshot = e.rejectionCounts();
        assertFalse(add(e, 0, 99930000000L, 35));
        assertEquals(Integer.valueOf(1), snapshot.get(GnssEpochBuilder.Rejection.INVALID_SVID));
        assertEquals(2, e.rejectedCount(GnssEpochBuilder.Rejection.INVALID_SVID));
        try {
            snapshot.clear();
            fail("The diagnostic snapshot is immutable");
        } catch (UnsupportedOperationException expected) { }
    }

    @Test public void normalizedWeekMustStayInsideNativeAcceptedRange() {
        assertNull(epoch(1, 0, .5));
        assertNull(epoch(10000, GnssEpochBuilder.WEEK_NANOS - 1, -2));
        assertNotNull(epoch(1, 0, 0));
        assertNotNull(epoch(10000, GnssEpochBuilder.WEEK_NANOS - 1, 0));
        assertEquals(GnssEpochBuilder.ClockRejection.TIME_OVERFLOW,
                GnssEpochBuilder.clockRejection(Long.MAX_VALUE, -1, 0));
        assertEquals(GnssEpochBuilder.ClockRejection.BIAS_NOT_FINITE,
                GnssEpochBuilder.clockRejection(1, -1000000000000000000L, Double.NaN));
        assertEquals(GnssEpochBuilder.ClockRejection.BIAS_RANGE,
                GnssEpochBuilder.clockRejection(1, -1000000000000000000L, 1e10));
        assertEquals(GnssEpochBuilder.ClockRejection.GPS_WEEK_RANGE,
                GnssEpochBuilder.clockRejection(1, 0, 0));
    }

    @Test public void receiverClockCounterChangeRequiresResetEvenAfterCounterWrap() {
        assertFalse(GnssEpochBuilder.resetForClockDiscontinuity(Integer.MIN_VALUE, 0));
        assertFalse(GnssEpochBuilder.resetForClockDiscontinuity(4, 4));
        assertTrue(GnssEpochBuilder.resetForClockDiscontinuity(4, 5));
        assertTrue(GnssEpochBuilder.resetForClockDiscontinuity(Integer.MAX_VALUE, 0));
        assertTrue(GnssEpochBuilder.resetForClockDiscontinuity(15, 0));
    }

    @Test public void unboundedDopplerIsOmittedWithoutLosingValidPseudorange() {
        GnssEpochBuilder e = epoch(2430, 100000000000L, 0);
        assertTrue(e.addGpsL1(1, LOCKED, 99930000000L, 10, 0, GnssEpochBuilder.GPS_L1_HZ, 35,
                Double.MAX_VALUE, 0.1, 20, 1));
        assertEquals(0, e.measurements()[2], 0);
        assertTrue(Double.isFinite(e.measurements()[1]));
        assertTrue(Double.isNaN(e.measurements()[4]));
        assertEquals(1, e.count());
    }

    @Test public void freshnessRejectsNegativeWindowAndDoesNotOverflowAtLongLimit() {
        assertFalse(GnssEpochBuilder.fresh(1, 1, -1));
        assertFalse(GnssEpochBuilder.fresh(0, Long.MAX_VALUE, Long.MAX_VALUE));
        assertFalse(GnssEpochBuilder.fresh(Long.MAX_VALUE, 1, Long.MAX_VALUE));
        assertTrue(GnssEpochBuilder.fresh(Long.MAX_VALUE - 10, Long.MAX_VALUE, 10));
    }
}
