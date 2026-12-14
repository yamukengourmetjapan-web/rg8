package com.rg8.mobile;

import org.junit.Test;

import static org.junit.Assert.*;

public final class FieldComparisonTest {
    private static FieldComparison compare(double design, double topo) {
        return FieldComparison.evaluateStates(GeometryEngine.State.AVAILABLE, design, "",
                GeometryEngine.State.AVAILABLE, topo, "");
    }

    private static FieldComparison compare(double design, double topo, GeometryEngine.Mode mode) {
        return FieldComparison.evaluateStates(GeometryEngine.State.AVAILABLE, design, "",
                GeometryEngine.State.AVAILABLE, topo, "", mode);
    }

    @Test public void identifiedDesignRoleMapsAllFourSignedWorkStatuses() {
        assertEquals("UNDERCUT", compare(100, 102, GeometryEngine.Mode.CUT).label);
        assertEquals("OVERCUT", compare(100, 98, GeometryEngine.Mode.CUT).label);
        assertEquals("OVERFILL", compare(100, 102, GeometryEngine.Mode.FILL).label);
        assertEquals("UNDERFILL", compare(100, 98, GeometryEngine.Mode.FILL).label);
        assertEquals("Topo di atas desain", compare(100, 102, GeometryEngine.Mode.UNSET).label);
        assertEquals("Topo di bawah desain", compare(100, 98, null).label);
        // The color continues to mean signed elevation relation, regardless of work type.
        assertEquals(FieldComparison.ABOVE_COLOR, compare(100, 102, GeometryEngine.Mode.FILL).colorArgb);
        assertEquals(FieldComparison.BELOW_COLOR, compare(100, 98, GeometryEngine.Mode.CUT).colorArgb);
        assertTrue(compare(100, 102, GeometryEngine.Mode.FILL).description.contains("disposal"));
        assertTrue(compare(100, 98, GeometryEngine.Mode.CUT).description.contains("pit"));
    }

    @Test public void knownContextNeverAddsAcceptanceToleranceOrLabelsUnavailableResults() {
        for (GeometryEngine.Mode mode : GeometryEngine.Mode.values()) {
            assertEquals("Perbedaan mendekati nol", compare(100, 100, mode).label);
            assertEquals(FieldComparison.State.NEAR_ZERO, compare(100, 100 + 5e-8, mode).state);
            assertEquals(FieldComparison.State.ABOVE, compare(100, 100.05, mode).state);
            assertEquals(FieldComparison.State.BELOW, compare(100, 99.95, mode).state);
            assertEquals("Perbandingan belum tersedia", compare(Double.NaN, 100, mode).label);
        }
        assertEquals("Konflik permukaan", FieldComparison.evaluateStates(
                GeometryEngine.State.SURFACE_CONFLICT, 10, "", GeometryEngine.State.AVAILABLE, 20, "",
                GeometryEngine.Mode.FILL).label);
    }

    @Test public void positiveAndNegativeDifferencesRemainNeutralModelDescriptions() {
        FieldComparison above = compare(56.666666667, 61.0);
        assertEquals(FieldComparison.State.ABOVE, above.state);
        assertEquals(4.333333333, above.dz, 1e-10);
        assertEquals("Topo di atas desain", above.label);
        assertEquals("+4.333 m", above.differenceText());
        assertEquals(FieldComparison.ABOVE_COLOR, above.colorArgb);
        FieldComparison below = compare(90.0, 87.625);
        assertEquals(FieldComparison.State.BELOW, below.state);
        assertEquals(-2.375, below.dz, 0);
        assertEquals("Topo di bawah desain", below.label);
        assertEquals("-2.375 m", below.differenceText());
        assertEquals(FieldComparison.BELOW_COLOR, below.colorArgb);
    }

    @Test public void smallRealDifferencesAreNotHiddenByAnUnapprovedWorkTolerance() {
        assertEquals(FieldComparison.State.ABOVE, compare(80.0, 80.001).state);
        assertEquals(FieldComparison.State.BELOW, compare(80.0, 79.999).state);
        assertEquals(FieldComparison.State.ABOVE, compare(80.0, 80.1).state);
        assertEquals(FieldComparison.State.BELOW, compare(80.0, 79.9).state);
    }

    @Test public void numericalEqualityDoesNotClaimWorkAcceptance() {
        FieldComparison same = compare(80.0, 80.0);
        assertEquals(FieldComparison.State.NEAR_ZERO, same.state);
        assertEquals("Perbedaan mendekati nol", same.label);
        assertEquals(FieldComparison.NEAR_ZERO_COLOR, same.colorArgb);
        assertTrue(same.available());
        assertEquals("+0.000 m", same.differenceText());
        assertEquals(FieldComparison.State.NEAR_ZERO, compare(0, 5e-8).state);
        assertEquals(FieldComparison.State.NEAR_ZERO, compare(0, -5e-8).state);
        assertEquals(FieldComparison.State.ABOVE, compare(0, 2e-7).state);
        assertEquals(FieldComparison.State.BELOW, compare(0, -2e-7).state);
    }

    @Test public void unavailableSurfaceNeverProducesAComparisonButPreservesOtherElevation() {
        FieldComparison missing = FieldComparison.evaluateStates(GeometryEngine.State.DATA_UNAVAILABLE,
                0.0, "Lubang model.", GeometryEngine.State.AVAILABLE, 61.0, "");
        assertEquals(FieldComparison.State.UNAVAILABLE, missing.state);
        assertFalse(missing.available());
        assertTrue(Double.isNaN(missing.designZ));
        assertEquals(61.0, missing.topoZ, 0);
        assertTrue(Double.isNaN(missing.dz));
        assertEquals("—", missing.differenceText());
        assertEquals("Desain —  ·  Topo 61.000 m", missing.elevationsText());
        assertTrue(missing.description.contains("desain"));
        assertTrue(missing.description.contains("Lubang model."));
    }

    @Test public void conflictsTakePrecedenceOverMissingDataInEitherSurface() {
        FieldComparison designConflict = FieldComparison.evaluateStates(GeometryEngine.State.SURFACE_CONFLICT,
                10, "Dua elevasi.", GeometryEngine.State.DATA_UNAVAILABLE, 0, "");
        assertEquals(FieldComparison.State.CONFLICT, designConflict.state);
        assertTrue(Double.isNaN(designConflict.dz));
        assertFalse(designConflict.available());
        assertTrue(designConflict.description.contains("desain"));
        FieldComparison topoConflict = FieldComparison.evaluateStates(GeometryEngine.State.DATA_UNAVAILABLE,
                10, "", GeometryEngine.State.SURFACE_CONFLICT, 20, "Dua elevasi.");
        assertEquals(FieldComparison.State.CONFLICT, topoConflict.state);
        assertTrue(topoConflict.description.contains("topografi"));
    }

    @Test public void missingSamplesAndNonFiniteElevationsDoNotLeakNumericResults() {
        assertEquals(FieldComparison.State.UNAVAILABLE, FieldComparison.evaluate(null, null).state);
        for (double invalid : new double[] {Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY}) {
            assertFalse(compare(invalid, 80).available());
            assertFalse(compare(80, invalid).available());
            assertTrue(Double.isNaN(compare(80, invalid).dz));
        }
        FieldComparison overflow = compare(-Double.MAX_VALUE, Double.MAX_VALUE);
        assertEquals(FieldComparison.State.UNAVAILABLE, overflow.state);
        assertTrue(Double.isNaN(overflow.dz));
    }

    @Test public void simultaneousMissingOrConflictingSurfacesNameBothModels() {
        FieldComparison missing = FieldComparison.evaluateStates(GeometryEngine.State.DATA_UNAVAILABLE,
                Double.NaN, "", GeometryEngine.State.DATA_UNAVAILABLE, Double.NaN, "");
        assertTrue(missing.description.contains("desain dan topografi"));
        FieldComparison conflict = FieldComparison.evaluateStates(GeometryEngine.State.SURFACE_CONFLICT,
                Double.NaN, "Sama", GeometryEngine.State.SURFACE_CONFLICT, Double.NaN, "Sama");
        assertTrue(conflict.description.contains("desain dan topografi"));
        assertEquals(conflict.description.indexOf("Sama"), conflict.description.lastIndexOf("Sama"));
    }
}
