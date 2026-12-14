package com.rg8.mobile;

import org.junit.Test;
import static org.junit.Assert.*;

public final class SectionAccessPolicyTest {
    private static final long NOW = 100_000_000_000L;
    private static final long FRESH = NOW - 1_000_000_000L;

    private SectionAccessPolicy.Result position(long fix, long now, boolean inside) {
        return SectionAccessPolicy.evaluate(true, true, true, true, true, fix, now, inside);
    }

    private void denied(SectionAccessPolicy.Result result, String reason) {
        assertFalse(result.allowed());
        assertTrue(result.message().startsWith("Penampang belum tersedia. "));
        assertTrue(result.message(), result.message().contains(reason));
    }

    @Test public void currentGpsInsideActiveMapAllowsSectionWithoutWarning() {
        SectionAccessPolicy.Result result = position(FRESH, NOW, true);
        assertTrue(result.allowed());
        assertEquals("", result.message());
    }

    @Test public void crossingMapBoundaryChangesAccessWithoutStickyPermission() {
        denied(position(FRESH, NOW, false), "di luar cakupan peta");
        assertTrue(position(FRESH, NOW, true).allowed());
        denied(position(FRESH, NOW, false), "di luar cakupan peta");
    }

    @Test public void exactlyThirtySecondsIsAcceptedButOneNanosecondOlderIsNot() {
        long boundary = NOW - SectionAccessPolicy.MAX_FIX_AGE_NANOS;
        assertTrue(position(boundary, NOW, true).allowed());
        denied(position(boundary - 1, NOW, true), "kedaluwarsa");
    }

    @Test public void previouslyUsableFixExpiresEvenWithoutNewLocationEvents() {
        assertTrue(position(FRESH, NOW, true).allowed());
        denied(position(FRESH, FRESH + SectionAccessPolicy.MAX_FIX_AGE_NANOS + 1, true), "kedaluwarsa");
        assertTrue(position(NOW + 31_000_000_000L, NOW + 31_000_000_000L, true).allowed());
    }

    @Test public void missingPrecisionPermissionBlocksAnOtherwiseFreshInsideFix() {
        denied(SectionAccessPolicy.evaluate(false, true, true, true, true, FRESH, NOW, true),
                "akses lokasi presisi");
    }

    @Test public void disabledLocationServiceBlocksItsCachedInsideFix() {
        denied(SectionAccessPolicy.evaluate(true, false, true, true, true, FRESH, NOW, true),
                "Aktifkan layanan lokasi perangkat");
    }

    @Test public void mapLoadingBlocksUntilItsCoverageCanBeVerified() {
        denied(SectionAccessPolicy.evaluate(true, true, false, true, true, FRESH, NOW, true),
                "georeferensi peta belum siap");
    }

    @Test public void noFixAndNetworkOnlyPositionsCannotUnlockSection() {
        denied(SectionAccessPolicy.evaluate(true, true, true, false, true, FRESH, NOW, true),
                "Menunggu posisi GPS terkini");
        denied(SectionAccessPolicy.evaluate(true, true, true, true, false, FRESH, NOW, true),
                "Menunggu posisi GPS terkini");
    }

    @Test public void zeroNegativeAndFutureMonotonicTimestampsAreRejected() {
        for (long fix : new long[] {0, -1, Long.MIN_VALUE, NOW + 1, Long.MAX_VALUE})
            denied(position(fix, NOW, true), "Informasi waktu posisi GPS tidak valid");
        for (long now : new long[] {0, -1, Long.MIN_VALUE})
            denied(position(FRESH, now, true), "Informasi waktu posisi GPS tidak valid");
    }

    @Test public void VeryOldTimestampDoesNotOverflowIntoFreshness() {
        denied(position(1, Long.MAX_VALUE, true), "kedaluwarsa");
    }

    @Test public void staleOutsideFixRequestsFreshLocationBeforeClaimingCurrentCoverage() {
        denied(position(NOW - SectionAccessPolicy.MAX_FIX_AGE_NANOS - 1, NOW, false), "kedaluwarsa");
    }

    @Test public void orthoCoverageDoesNotReplaceBothTriangleHits() {
        SectionAccessPolicy.Result gps=position(FRESH,NOW,true);
        assertTrue(SectionAccessPolicy.evaluateTriangles(gps,GeometryEngine.State.AVAILABLE,GeometryEngine.State.AVAILABLE).allowed());
        denied(SectionAccessPolicy.evaluateTriangles(gps,GeometryEngine.State.DATA_UNAVAILABLE,GeometryEngine.State.AVAILABLE),"di luar cakupan Triangle Desain");
        denied(SectionAccessPolicy.evaluateTriangles(gps,GeometryEngine.State.AVAILABLE,GeometryEngine.State.DATA_UNAVAILABLE),"di luar cakupan Triangle Topo");
        denied(SectionAccessPolicy.evaluateTriangles(gps,GeometryEngine.State.DATA_UNAVAILABLE,GeometryEngine.State.DATA_UNAVAILABLE),"Triangle Desain dan Triangle Topo");
    }

    @Test public void ambiguousElevationAndStaleGpsCannotGrantTriangleAccess() {
        SectionAccessPolicy.Result gps=position(FRESH,NOW,true);
        denied(SectionAccessPolicy.evaluateTriangles(gps,GeometryEngine.State.SURFACE_CONFLICT,GeometryEngine.State.AVAILABLE),"tumpang tindih elevasi");
        denied(SectionAccessPolicy.evaluateTriangles(gps,GeometryEngine.State.AVAILABLE,GeometryEngine.State.SURFACE_CONFLICT),"tumpang tindih elevasi");
        denied(SectionAccessPolicy.evaluateTriangles(position(1,NOW,true),GeometryEngine.State.AVAILABLE,GeometryEngine.State.AVAILABLE),"kedaluwarsa");
    }
}
