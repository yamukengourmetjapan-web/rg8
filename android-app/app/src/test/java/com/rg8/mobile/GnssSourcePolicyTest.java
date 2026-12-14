package com.rg8.mobile;

import org.junit.Test;
import static org.junit.Assert.*;

public final class GnssSourcePolicyTest {
    private static final long NOW = 100_000_000_000L;

    private GnssSourcePolicy.Decision sameEpoch(double ah, double av, double nh, double nv) {
        return GnssSourcePolicy.select(NOW, NOW, true, ah, av, NOW, nh, nv);
    }

    private void expect(int source, GnssSourcePolicy.Reason reason, GnssSourcePolicy.Decision actual) {
        assertEquals(source, actual.source);
        assertEquals(reason, actual.reason);
    }

    @Test public void observedFiveSatelliteLargeVerticalUncertaintyCannotDisplaceAndroid() {
        // Actual saved 2026-11-16 epochs, 414.961459 ms apart. Native ellipsoid height
        // was -148.719260887 m versus Android 125.534851074 m. Neither is survey truth;
        // the regression guards promotion of the much larger reported uncertainty.
        long nativeEpoch = 615008687554376L;
        long androidEpoch = 615008272592917L;
        expect(GnssSourcePolicy.ANDROID, GnssSourcePolicy.Reason.NATIVE_REPORTED_UNCERTAINTY_WORSE,
                GnssSourcePolicy.select(nativeEpoch + 50_000_000L,
                        androidEpoch, true, 4.390405, 3.229605,
                        nativeEpoch, 28.0024, 150.0258));
    }

    @Test public void nativeMustBeNoWorseOnBothAxesAndBetterOnAtLeastOne() {
        expect(GnssSourcePolicy.RTKLIB, GnssSourcePolicy.Reason.NATIVE_REPORTED_UNCERTAINTY_PREFERRED,
                sameEpoch(10, 20, 9, 19));
        expect(GnssSourcePolicy.RTKLIB, GnssSourcePolicy.Reason.NATIVE_REPORTED_UNCERTAINTY_PREFERRED,
                sameEpoch(10, 20, 10, 19));
        expect(GnssSourcePolicy.RTKLIB, GnssSourcePolicy.Reason.NATIVE_REPORTED_UNCERTAINTY_PREFERRED,
                sameEpoch(10, 20, 9, 20));
    }

    @Test public void aBetterHorizontalEstimateCannotHideWorseVerticalOrViceVersa() {
        expect(GnssSourcePolicy.ANDROID, GnssSourcePolicy.Reason.NATIVE_REPORTED_UNCERTAINTY_WORSE,
                sameEpoch(10, 20, 1, 21));
        expect(GnssSourcePolicy.ANDROID, GnssSourcePolicy.Reason.NATIVE_REPORTED_UNCERTAINTY_WORSE,
                sameEpoch(10, 20, 11, 1));
    }

    @Test public void equalEstimatesKeepAndroidWithoutClaimingAnImprovement() {
        expect(GnssSourcePolicy.ANDROID, GnssSourcePolicy.Reason.REPORTED_UNCERTAINTY_TIED,
                sameEpoch(10, 20, 10, 20));
    }

    @Test public void missingNativeQualityIsNeverPerfectEvenWithoutAndroid() {
        for (double bad : new double[]{Double.NaN, Double.POSITIVE_INFINITY,
                Double.NEGATIVE_INFINITY, 0, -0.0, -1}) {
            expect(GnssSourcePolicy.ANDROID, GnssSourcePolicy.Reason.NATIVE_QUALITY_UNAVAILABLE,
                    sameEpoch(10, 20, bad, 1));
            expect(GnssSourcePolicy.ANDROID, GnssSourcePolicy.Reason.NATIVE_QUALITY_UNAVAILABLE,
                    sameEpoch(10, 20, 1, bad));
            expect(GnssSourcePolicy.NONE, GnssSourcePolicy.Reason.NATIVE_QUALITY_UNAVAILABLE,
                    GnssSourcePolicy.select(NOW, 0, false, Double.NaN, Double.NaN, NOW, bad, 1));
            expect(GnssSourcePolicy.NONE, GnssSourcePolicy.Reason.NATIVE_QUALITY_UNAVAILABLE,
                    GnssSourcePolicy.select(NOW, 0, false, Double.NaN, Double.NaN, NOW, 1, bad));
        }
    }

    @Test public void missingAndroidQualityDoesNotProvideEvidenceOfNativeImprovement() {
        for (double bad : new double[]{Double.NaN, Double.POSITIVE_INFINITY,
                Double.NEGATIVE_INFINITY, 0, -1}) {
            expect(GnssSourcePolicy.ANDROID, GnssSourcePolicy.Reason.ANDROID_QUALITY_UNAVAILABLE,
                    sameEpoch(bad, 20, 1, 1));
            expect(GnssSourcePolicy.ANDROID, GnssSourcePolicy.Reason.ANDROID_QUALITY_UNAVAILABLE,
                    sameEpoch(10, bad, 1, 1));
        }
    }

    @Test public void missingAndroidAltitudeSelectsOneWholeNativePosition() {
        expect(GnssSourcePolicy.RTKLIB, GnssSourcePolicy.Reason.ANDROID_ALTITUDE_UNAVAILABLE,
                GnssSourcePolicy.select(NOW, NOW, false, 1, Double.NaN, NOW, 20, 30));
    }

    @Test public void missingAndroidAltitudeDoesNotBypassNativeQualityOrEpochChecks() {
        expect(GnssSourcePolicy.ANDROID, GnssSourcePolicy.Reason.NATIVE_QUALITY_UNAVAILABLE,
                GnssSourcePolicy.select(NOW, NOW, false, 1, Double.NaN, NOW, 20, Double.NaN));
        expect(GnssSourcePolicy.ANDROID, GnssSourcePolicy.Reason.ANDROID_NEWER_EPOCH,
                GnssSourcePolicy.select(NOW, NOW, false, 1, Double.NaN,
                        NOW - 2_000_000_001L, 20, 30));
    }

    @Test public void nativeOnlyStillRequiresOriginalEpochFreshness() {
        expect(GnssSourcePolicy.RTKLIB, GnssSourcePolicy.Reason.NATIVE_ONLY_CURRENT,
                GnssSourcePolicy.select(NOW, 0, false, Double.NaN, Double.NaN,
                        NOW - 3_000_000_000L, 20, 30));
        expect(GnssSourcePolicy.NONE, GnssSourcePolicy.Reason.NO_CURRENT_POSITION,
                GnssSourcePolicy.select(NOW, 0, false, Double.NaN, Double.NaN,
                        NOW - 3_000_000_001L, 20, 30));
    }

    @Test public void androidOnlyIsAvailableThroughThirtySecondsWithoutInventingAltitude() {
        expect(GnssSourcePolicy.ANDROID, GnssSourcePolicy.Reason.ANDROID_ONLY_CURRENT,
                GnssSourcePolicy.select(NOW, NOW - 30_000_000_000L, false, 5, Double.NaN,
                        0, Double.NaN, Double.NaN));
        expect(GnssSourcePolicy.NONE, GnssSourcePolicy.Reason.NO_CURRENT_POSITION,
                GnssSourcePolicy.select(NOW, NOW - 30_000_000_001L, false, 5, Double.NaN,
                        0, Double.NaN, Double.NaN));
    }

    @Test public void exactTwoSecondDifferenceIsComparedInBothDirections() {
        expect(GnssSourcePolicy.ANDROID, GnssSourcePolicy.Reason.NATIVE_REPORTED_UNCERTAINTY_WORSE,
                GnssSourcePolicy.select(NOW, NOW, true, 5, 5, NOW - 2_000_000_000L, 10, 10));
        expect(GnssSourcePolicy.ANDROID, GnssSourcePolicy.Reason.NATIVE_REPORTED_UNCERTAINTY_WORSE,
                GnssSourcePolicy.select(NOW, NOW - 2_000_000_000L, true, 5, 5, NOW, 10, 10));
    }

    @Test public void olderNativeCannotReplaceNewerAndroidEvenWithSmallerUncertainty() {
        expect(GnssSourcePolicy.ANDROID, GnssSourcePolicy.Reason.ANDROID_NEWER_EPOCH,
                GnssSourcePolicy.select(NOW, NOW, true, 5, 5, NOW - 2_000_000_001L, 1, 1));
    }

    @Test public void noncontemporaryNewerNativeIsNotComparedWithAnOlderMovingPosition() {
        // Explicit limitation: this branch does not establish that the newer estimate is accurate.
        expect(GnssSourcePolicy.RTKLIB, GnssSourcePolicy.Reason.NATIVE_NEWER_EPOCH,
                GnssSourcePolicy.select(NOW, NOW - 2_000_000_001L, true, 5, 5, NOW, 28, 150));
        expect(GnssSourcePolicy.ANDROID, GnssSourcePolicy.Reason.NATIVE_QUALITY_UNAVAILABLE,
                GnssSourcePolicy.select(NOW, NOW - 2_000_000_001L, true, 5, 5, NOW, 28, Double.NaN));
    }

    @Test public void expiredAndroidDoesNotVetoANewNativeEstimate() {
        expect(GnssSourcePolicy.RTKLIB, GnssSourcePolicy.Reason.NATIVE_ONLY_CURRENT,
                GnssSourcePolicy.select(NOW, NOW - 30_000_000_001L, true, 1, 1, NOW, 20, 30));
    }

    @Test public void zeroNegativeAndFutureEpochsNeverBecomeCurrent() {
        for (long bad : new long[]{0, -1, Long.MIN_VALUE, NOW + 1, Long.MAX_VALUE}) {
            expect(GnssSourcePolicy.NONE, GnssSourcePolicy.Reason.NO_CURRENT_POSITION,
                    GnssSourcePolicy.select(NOW, bad, true, 1, 1, bad, 1, 1));
            expect(GnssSourcePolicy.ANDROID, GnssSourcePolicy.Reason.ANDROID_ONLY_CURRENT,
                    GnssSourcePolicy.select(NOW, NOW, true, 1, 1, bad, 1, 1));
            expect(GnssSourcePolicy.RTKLIB, GnssSourcePolicy.Reason.NATIVE_ONLY_CURRENT,
                    GnssSourcePolicy.select(NOW, bad, true, 1, 1, NOW, 1, 1));
        }
    }

    @Test public void nativeExpiryCannotBeExtendedByRepeatingTheSameDecision() {
        long epoch = NOW;
        expect(GnssSourcePolicy.RTKLIB, GnssSourcePolicy.Reason.NATIVE_REPORTED_UNCERTAINTY_PREFERRED,
                GnssSourcePolicy.select(epoch + 3_000_000_000L, epoch, true, 10, 20, epoch, 5, 10));
        expect(GnssSourcePolicy.ANDROID, GnssSourcePolicy.Reason.ANDROID_ONLY_CURRENT,
                GnssSourcePolicy.select(epoch + 3_000_000_001L, epoch, true, 10, 20, epoch, 5, 10));
    }

    @Test public void validClockNearLongLimitDoesNotOverflowTheAgeComparison() {
        expect(GnssSourcePolicy.RTKLIB, GnssSourcePolicy.Reason.NATIVE_REPORTED_UNCERTAINTY_PREFERRED,
                GnssSourcePolicy.select(Long.MAX_VALUE, Long.MAX_VALUE - 100, true, 10, 20,
                        Long.MAX_VALUE - 50, 5, 10));
        expect(GnssSourcePolicy.NONE, GnssSourcePolicy.Reason.NO_CURRENT_POSITION,
                GnssSourcePolicy.select(Long.MAX_VALUE, 1, true, 10, 20, 1, 5, 10));
    }
}
