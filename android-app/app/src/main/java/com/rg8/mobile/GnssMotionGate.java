package com.rg8.mobile;

import java.util.ArrayDeque;

/** Conservative qualification for stationary aggregation, not proof of physical stationarity.
 *
 * <p>Raw accelerometer vectors (including gravity) must remain quiet AND a recent GNSS
 * speed with a usable uncertainty must support low motion. Acceleration alone cannot
 * identify constant-velocity travel. Missing sensors, speed, or timing leave raw positions
 * available but disable aggregation. Thresholds are engineering gates, not accuracy claims.
 * All timestamps use Android elapsed-realtime nanoseconds; wall time is never accepted.
 */
public final class GnssMotionGate {
    public static final long WINDOW_NANOS = 3_000_000_000L;
    public static final long MIN_COVERAGE_NANOS = 2_000_000_000L;
    public static final long QUIET_NANOS = 10_000_000_000L;
    public static final long SENSOR_MAX_AGE_NANOS = 750_000_000L;
    public static final long SENSOR_MAX_GAP_NANOS = 500_000_000L;
    public static final long SPEED_MAX_AGE_NANOS = 3_000_000_000L;
    public static final double MAX_SPEED_UPPER_MPS = 0.35;
    public static final double MAX_SPEED_SIGMA_MPS = 0.25;
    public static final double MAX_ACCEL_RMS_MPS2 = 0.12;
    private static final double MAX_ACCEL_DEVIATION_MPS2 = 0.35;
    private static final double MAX_ACCEL_STEP_MPS2 = 0.40;
    private static final long SAMPLE_INTERVAL_NANOS = 40_000_000L;
    private static final int MIN_SAMPLES = 20;
    private static final int MAX_SAMPLES = 80;

    private final ArrayDeque<Acceleration> samples = new ArrayDeque<>();
    private long lastAccelerationNanos, lastStoredNanos, speedNanos, quietSince, lastEvaluation;
    private double lastX, lastY, lastZ, speed = Double.NaN, speedSigma = Double.NaN;
    private double accelerationRms = Double.NaN;
    private String accelerationState = "SENSOR_UNAVAILABLE", state = "SENSOR_UNAVAILABLE";

    /** Clear qualification after lifecycle, provider, clock, or measurement-context changes. */
    public synchronized void reset() {
        samples.clear();
        lastAccelerationNanos = lastStoredNanos = speedNanos = quietSince = lastEvaluation = 0;
        speed = speedSigma = accelerationRms = Double.NaN;
        lastX = lastY = lastZ = 0;
        accelerationState = state = "SENSOR_UNAVAILABLE";
    }

    /** Supply TYPE_ACCELEROMETER values in m/s^2, including gravity. */
    public synchronized void addAcceleration(long elapsedNanos, double x, double y, double z) {
        if (elapsedNanos <= 0 || !finite(x) || !finite(y) || !finite(z)) {
            invalidateAcceleration("SENSOR_INVALID");
            return;
        }
        if (lastAccelerationNanos > 0 && elapsedNanos <= lastAccelerationNanos) {
            invalidateAcceleration("SENSOR_TIME_INVALID");
            return;
        }
        double magnitude = Math.sqrt(x * x + y * y + z * z);
        if (!finite(magnitude) || magnitude < 8.5 || magnitude > 11.2) {
            invalidateAcceleration("ACCELERATION_MOTION");
            return;
        }
        if (lastAccelerationNanos > 0) {
            if (elapsedNanos - lastAccelerationNanos > SENSOR_MAX_GAP_NANOS) {
                invalidateAcceleration("SENSOR_GAP");
            } else if (distance(x, y, z, lastX, lastY, lastZ) > MAX_ACCEL_STEP_MPS2) {
                // Evaluate every callback, including callbacks skipped by the rate limiter.
                invalidateAcceleration("ACCELERATION_MOTION");
            }
        }
        lastAccelerationNanos = elapsedNanos;
        lastX = x; lastY = y; lastZ = z;
        if (lastStoredNanos > 0 && elapsedNanos - lastStoredNanos < SAMPLE_INTERVAL_NANOS) return;
        lastStoredNanos = elapsedNanos;
        samples.addLast(new Acceleration(elapsedNanos, x, y, z));
        trim(elapsedNanos);
        accelerationState = "SENSOR_WARMUP";
        if (!quietAcceleration()) quietSince = 0;
    }

    /** Use unmodified GPS-provider speed and its reported speed accuracy, never an average. */
    public synchronized void addSpeed(long elapsedNanos, double speedMps, double sigmaMps) {
        if (elapsedNanos <= 0 || (speedNanos > 0 && elapsedNanos <= speedNanos)
                || !finite(speedMps) || speedMps < 0 || !finite(sigmaMps) || sigmaMps <= 0) {
            speedNanos = 0; speed = speedSigma = Double.NaN; quietSince = 0;
            state = "SPEED_INVALID";
            return;
        }
        // A callback gap invalidates accumulated quiet time even if evaluation was paused.
        if (speedNanos > 0 && elapsedNanos - speedNanos > SPEED_MAX_AGE_NANOS) quietSince = 0;
        speedNanos = elapsedNanos; speed = speedMps; speedSigma = sigmaMps;
        if (speedSigma > MAX_SPEED_SIGMA_MPS || speed + speedSigma > MAX_SPEED_UPPER_MPS)
            quietSince = 0;
    }

    public synchronized boolean isStationary(long nowNanos) {
        evaluate(nowNanos);
        return "STATIONARY".equals(state);
    }

    /** Compact diagnostic explanation; no sensor samples or location coordinates exposed. */
    public synchronized String reason(long nowNanos) {
        evaluate(nowNanos);
        return state;
    }

    public synchronized int sampleCount() { return samples.size(); }
    public synchronized double accelerationRms() { return accelerationRms; }
    public synchronized double speedUpperBound() {
        return finite(speed) && finite(speedSigma) ? speed + speedSigma : Double.NaN;
    }

    private void evaluate(long now) {
        if (now <= 0 || (lastEvaluation > 0 && now < lastEvaluation)) {
            quietSince = 0; state = "EVALUATION_TIME_INVALID"; return;
        }
        lastEvaluation = now;
        if (lastAccelerationNanos <= 0) { reject(accelerationState); return; }
        if (lastAccelerationNanos > now) { reject("SENSOR_TIME_INVALID"); return; }
        if (now - lastAccelerationNanos > SENSOR_MAX_AGE_NANOS) { reject("SENSOR_STALE"); return; }
        trim(now);
        if (!quietAcceleration()) { reject(accelerationState); return; }
        if (speedNanos <= 0 || !finite(speed) || !finite(speedSigma)) { reject("SPEED_UNAVAILABLE"); return; }
        if (speedNanos > now) { reject("SPEED_TIME_INVALID"); return; }
        if (now - speedNanos > SPEED_MAX_AGE_NANOS) { reject("SPEED_STALE"); return; }
        if (speedSigma > MAX_SPEED_SIGMA_MPS) { reject("SPEED_UNCERTAIN"); return; }
        if (speed + speedSigma > MAX_SPEED_UPPER_MPS) { reject("GNSS_MOTION"); return; }
        if (quietSince == 0) quietSince = now;
        state = now - quietSince >= QUIET_NANOS ? "STATIONARY" : "QUIET_WARMUP";
    }

    private void reject(String reason) { quietSince = 0; state = reason; }

    private void invalidateAcceleration(String reason) {
        samples.clear(); lastAccelerationNanos = lastStoredNanos = quietSince = 0;
        accelerationRms = Double.NaN; accelerationState = state = reason;
    }

    private void trim(long now) {
        while (!samples.isEmpty() && now - samples.peekFirst().time > WINDOW_NANOS) samples.removeFirst();
        while (samples.size() > MAX_SAMPLES) samples.removeFirst();
    }

    private boolean quietAcceleration() {
        if (samples.size() < MIN_SAMPLES
                || samples.peekLast().time - samples.peekFirst().time < MIN_COVERAGE_NANOS) {
            accelerationRms = Double.NaN; accelerationState = "SENSOR_WARMUP"; return false;
        }
        double x = 0, y = 0, z = 0;
        for (Acceleration a : samples) { x += a.x; y += a.y; z += a.z; }
        x /= samples.size(); y /= samples.size(); z /= samples.size();
        double variance = 0, largest = 0;
        for (Acceleration a : samples) {
            double d = distance(a.x, a.y, a.z, x, y, z);
            variance += d * d; largest = Math.max(largest, d);
        }
        accelerationRms = Math.sqrt(variance / samples.size());
        if (accelerationRms > MAX_ACCEL_RMS_MPS2 || largest > MAX_ACCEL_DEVIATION_MPS2) {
            accelerationState = "ACCELERATION_MOTION"; return false;
        }
        accelerationState = "SENSOR_QUIET"; return true;
    }

    private static boolean finite(double value) { return Double.isFinite(value); }
    private static double distance(double x, double y, double z, double a, double b, double c) {
        double dx = x - a, dy = y - b, dz = z - c;
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }
    private static final class Acceleration {
        final long time; final double x, y, z;
        Acceleration(long time, double x, double y, double z) { this.time = time; this.x = x; this.y = y; this.z = z; }
    }
}
