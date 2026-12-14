package com.rg8.mobile;

import org.junit.Test;
import static org.junit.Assert.*;

public class GnssMotionGateTest {
    private static final long START = 100_000_000_000L;
    private static final long STEP = 100_000_000L;

    @Test public void quietAccelerometerAndCredibleSpeedRequireFullQualification() {
        GnssMotionGate gate = new GnssMotionGate();
        feed(gate, START, 110, 0.02, 0.10, true);
        assertFalse(gate.isStationary(START + 11 * 1_000_000_000L));
        feed(gate, START + 111 * STEP, 20, 0.02, 0.10, true);
        assertTrue(gate.isStationary(START + 131 * STEP));
    }

    @Test public void quietAccelerationAloneNeverAllowsConstantVelocityTravel() {
        GnssMotionGate gate = new GnssMotionGate();
        feed(gate, START, 200, 1.0, 0.1, true);
        assertFalse(gate.isStationary(START + 200 * STEP));
        assertEquals("GNSS_MOTION", gate.reason(START + 200 * STEP));
    }

    @Test public void missingSpeedLeavesRawMode() {
        GnssMotionGate gate = new GnssMotionGate();
        feed(gate, START, 200, 0, 0, false);
        assertFalse(gate.isStationary(START + 200 * STEP));
        assertEquals("SPEED_UNAVAILABLE", gate.reason(START + 200 * STEP));
    }

    @Test public void uncertainSpeedCannotMasqueradeAsStationary() {
        GnssMotionGate gate = new GnssMotionGate();
        feed(gate, START, 200, 0.0, 0.5, true);
        assertFalse(gate.isStationary(START + 200 * STEP));
        assertEquals("SPEED_UNCERTAIN", gate.reason(START + 200 * STEP));
    }

    @Test public void absentAccelerometerFailsClosed() {
        GnssMotionGate gate = new GnssMotionGate();
        gate.addSpeed(START, 0.0, 0.1);
        assertFalse(gate.isStationary(START));
        assertEquals("SENSOR_UNAVAILABLE", gate.reason(START));
    }

    @Test public void speedUncertaintyBoundaryIsConservative() {
        GnssMotionGate gate = new GnssMotionGate();
        feed(gate, START, 140, 0.10, 0.25, true);
        assertTrue(gate.isStationary(START + 140 * STEP));
        gate.addSpeed(START + 141 * STEP, 0.1001, 0.25);
        assertFalse(gate.isStationary(START + 141 * STEP));
    }

    @Test public void motionImmediatelyRevokesAndRequiresNewQuietPeriod() {
        GnssMotionGate gate = ready();
        long time = START + 141 * STEP;
        gate.addAcceleration(time, 1.0, 0, 9.80665);
        gate.addSpeed(time, 0, 0.1);
        assertFalse(gate.isStationary(time));
        feed(gate, time + STEP, 50, 0, 0.1, true);
        assertFalse(gate.isStationary(time + 51 * STEP));
    }

    @Test public void nonZeroMeanGravityOrientationMayBeStationary() {
        GnssMotionGate gate = new GnssMotionGate();
        for (int i = 0; i <= 140; i++) {
            long time = START + i * STEP;
            gate.addAcceleration(time, 0, 9.80665, 0);
            if (i % 10 == 0) gate.addSpeed(time, 0, 0.1);
            gate.isStationary(time);
        }
        assertTrue(gate.isStationary(START + 140 * STEP));
    }

    @Test public void vibrationDisablesEvenWhenSpeedReportsZero() {
        GnssMotionGate gate = new GnssMotionGate();
        for (int i = 0; i <= 180; i++) {
            long time = START + i * STEP;
            gate.addAcceleration(time, (i % 2 == 0 ? 0.18 : -0.18), 0, 9.80665);
            if (i % 10 == 0) gate.addSpeed(time, 0, 0.1);
            gate.isStationary(time);
        }
        assertFalse(gate.isStationary(START + 180 * STEP));
        assertEquals("ACCELERATION_MOTION", gate.reason(START + 180 * STEP));
    }

    @Test public void staleAccelerationImmediatelyDisablesQualification() {
        GnssMotionGate gate = ready();
        long now = START + 150 * STEP;
        gate.addSpeed(now, 0, 0.1);
        assertFalse(gate.isStationary(now));
        assertEquals("SENSOR_STALE", gate.reason(now));
    }

    @Test public void staleSpeedDisablesDespiteFreshQuietAccelerometer() {
        GnssMotionGate gate = ready();
        feed(gate, START + 141 * STEP, 35, 0, 0, false);
        assertFalse(gate.isStationary(START + 176 * STEP));
        assertEquals("SPEED_STALE", gate.reason(START + 176 * STEP));
    }

    @Test public void sensorGapResetsEvenWithoutInterveningEvaluation() {
        GnssMotionGate gate = ready();
        long resumed = START + 160 * STEP;
        gate.addAcceleration(resumed, 0, 0, 9.80665);
        gate.addSpeed(resumed, 0, 0.1);
        assertFalse(gate.isStationary(resumed));
        assertEquals("SENSOR_WARMUP", gate.reason(resumed));
    }

    @Test public void speedGapResetsEvenWithoutInterveningEvaluation() {
        GnssMotionGate gate = ready();
        for (int i = 141; i <= 180; i++) gate.addAcceleration(START + i * STEP, 0, 0, 9.80665);
        gate.addSpeed(START + 180 * STEP, 0, 0.1);
        assertFalse(gate.isStationary(START + 180 * STEP));
        assertEquals("QUIET_WARMUP", gate.reason(START + 180 * STEP));
    }

    @Test public void missingZeroAndNonfiniteSpeedUncertaintyAreNotPerfect() {
        for (double sigma : new double[]{0, -0.1, Double.NaN, Double.POSITIVE_INFINITY}) {
            GnssMotionGate gate = ready();
            gate.addSpeed(START + 141 * STEP, 0, sigma);
            assertFalse(gate.isStationary(START + 141 * STEP));
        }
    }

    @Test public void invalidAccelerometerAndLinearAccelerationFailClosed() {
        for (double value : new double[]{0, Double.NaN, Double.POSITIVE_INFINITY, 30}) {
            GnssMotionGate gate = ready();
            gate.addAcceleration(START + 141 * STEP, 0, 0, value);
            assertFalse(gate.isStationary(START + 141 * STEP));
        }
    }

    @Test public void duplicateAndRegressingSensorTimesCannotAccumulateSamples() {
        GnssMotionGate gate = new GnssMotionGate();
        for (int i = 0; i < 100; i++) gate.addAcceleration(START, 0, 0, 9.80665);
        gate.addSpeed(START, 0, 0.1);
        assertFalse(gate.isStationary(START));
        assertTrue(gate.sampleCount() <= 1);
        gate.addAcceleration(START - STEP, 0, 0, 9.80665);
        assertFalse(gate.isStationary(START));
    }

    @Test public void futureSensorAndSpeedCannotQualify() {
        GnssMotionGate gate = ready();
        gate.addSpeed(START + 150 * STEP, 0, 0.1);
        assertFalse(gate.isStationary(START + 140 * STEP));
        GnssMotionGate other = ready();
        other.addAcceleration(START + 141 * STEP, 0, 0, 9.80665);
        assertFalse(other.isStationary(START + 140 * STEP));
    }

    @Test public void lifecycleResetRequiresNewSamples() {
        GnssMotionGate gate = ready();
        gate.reset();
        assertFalse(gate.isStationary(START + 140 * STEP));
        assertEquals(0, gate.sampleCount());
        assertTrue(Double.isNaN(gate.accelerationRms()));
    }

    @Test public void highRateStreamStaysBoundedAndChecksSkippedMotion() {
        GnssMotionGate gate = new GnssMotionGate();
        for (int i = 0; i <= 15_000; i++) {
            long time = START + i * 1_000_000L;
            gate.addAcceleration(time, 0, 0, 9.80665);
            if (i % 1000 == 0) gate.addSpeed(time, 0, 0.1);
            if (i % 100 == 0) gate.isStationary(time);
        }
        assertTrue(gate.isStationary(START + 15_000_000_000L));
        assertTrue(gate.sampleCount() <= 80);
        gate.addAcceleration(START + 15_001_000_000L, 1.0, 0, 9.80665);
        assertFalse(gate.isStationary(START + 15_001_000_000L));
    }

    private static GnssMotionGate ready() {
        GnssMotionGate gate = new GnssMotionGate();
        feed(gate, START, 140, 0.02, 0.1, true);
        assertTrue(gate.isStationary(START + 140 * STEP));
        return gate;
    }

    private static void feed(GnssMotionGate gate, long start, int count, double speed, double sigma, boolean speedAvailable) {
        for (int i = 0; i <= count; i++) {
            long time = start + i * STEP;
            gate.addAcceleration(time, (i % 2 == 0 ? 0.01 : -0.01), 0, 9.80665);
            if (speedAvailable && i % 10 == 0) gate.addSpeed(time, speed, sigma);
            gate.isStationary(time);
        }
    }
}
