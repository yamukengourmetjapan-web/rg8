package com.rg8.mobile;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.Test;

/** Pure geometry tests: Android View is never instantiated. */
public final class SectionProfileViewTest {
    private static final double EPSILON = 1e-10;

    @Test public void splitsAtExactCrossingAndAssignsNeutralSigns() {
        List<SectionProfileView.DifferenceBand> bands = SectionProfileView.differenceBands(
                profile(segment(0, 10, 12, 16)), profile(segment(0, 8, 12, 20)));

        assertEquals(2, bands.size());
        assertBand(bands.get(0), 0, 4, 10, 12, 8, 12, false);
        assertBand(bands.get(1), 4, 12, 12, 16, 12, 20, true);

        List<SectionProfileView.DifferenceBand> reversed = SectionProfileView.differenceBands(
                profile(segment(0, 8, 12, 20)), profile(segment(0, 10, 12, 16)));
        assertEquals(2, reversed.size());
        assertTrue(reversed.get(0).above);
        assertFalse(reversed.get(1).above);
        assertEquals(4, reversed.get(0).end, EPSILON);
    }

    @Test public void neverFillsAcrossDesignGap() {
        List<SectionProfileView.DifferenceBand> bands = SectionProfileView.differenceBands(
                profile(segment(-10, 0, -3, 0), segment(2, 0, 10, 0)),
                profile(segment(-10, 3, 10, 3)));

        assertEquals(2, bands.size());
        assertBand(bands.get(0), -10, -3, 0, 0, 3, 3, true);
        assertBand(bands.get(1), 2, 10, 0, 0, 3, 3, true);
    }

    @Test public void neverFillsAcrossTopoGap() {
        List<SectionProfileView.DifferenceBand> bands = SectionProfileView.differenceBands(
                profile(segment(-10, 5, 10, 5)),
                profile(segment(-8, 2, -2, 2), segment(1, 2, 7, 2)));

        assertEquals(2, bands.size());
        assertBand(bands.get(0), -8, -2, 5, 5, 2, 2, false);
        assertBand(bands.get(1), 1, 7, 5, 5, 2, 2, false);
    }

    @Test public void disjointTouchingAndIsolatedPointsProduceNoFilledArea() {
        List<List<SectionGeometry.Point>> design = profile(segment(-8, 0, -3, 0));
        assertTrue(SectionProfileView.differenceBands(design,
                profile(segment(1, 4, 5, 4))).isEmpty());
        assertTrue(SectionProfileView.differenceBands(design,
                profile(segment(-3, 4, 5, 4))).isEmpty());
        assertTrue(SectionProfileView.differenceBands(profile(segment(0, 1)),
                profile(segment(-1, 4, 1, 4))).isEmpty());
    }

    @Test public void retainsUnequalSourceBreakpointsAndExactInterpolatedElevations() {
        List<SectionProfileView.DifferenceBand> bands = SectionProfileView.differenceBands(
                profile(segment(0, 0, 10, 10)),
                profile(segment(2, 10, 5, 14, 8, 10)));

        assertEquals(2, bands.size());
        assertBand(bands.get(0), 2, 5, 2, 5, 10, 14, true);
        assertBand(bands.get(1), 5, 8, 5, 8, 14, 10, true);
    }

    @Test public void equalProfilesHaveNoFillAndVertexCrossingHasNoArtificialBand() {
        List<List<SectionGeometry.Point>> design = profile(segment(-2, 2, 0, 0, 2, 2));
        assertTrue(SectionProfileView.differenceBands(design, design).isEmpty());

        List<SectionProfileView.DifferenceBand> bands = SectionProfileView.differenceBands(
                profile(segment(-2, 0, 0, 0, 2, 0)),
                profile(segment(-2, -2, 0, 0, 2, 2)));
        assertEquals(2, bands.size());
        assertBand(bands.get(0), -2, 0, 0, 0, -2, 0, false);
        assertBand(bands.get(1), 0, 2, 0, 0, 0, 2, true);
    }

    @Test public void interpolatesCenterAndEndpointsWithoutExtrapolatingAcrossGaps() {
        List<List<SectionGeometry.Point>> data = profile(
                segment(-10, 100, -2, 108), segment(2, 116, 10, 120));

        assertEquals(100, SectionProfileView.elevationAt(data, -10), EPSILON);
        assertEquals(108, SectionProfileView.elevationAt(data, -2), EPSILON);
        assertEquals(104, SectionProfileView.elevationAt(data, -6), EPSILON);
        assertEquals(118, SectionProfileView.elevationAt(data, 6), EPSILON);
        assertEquals(120, SectionProfileView.elevationAt(data, 10), EPSILON);
        assertTrue(Double.isNaN(SectionProfileView.elevationAt(data, 0)));
        assertTrue(Double.isNaN(SectionProfileView.elevationAt(data, -11)));
        assertTrue(Double.isNaN(SectionProfileView.elevationAt(data, 11)));
        assertEquals(112, SectionProfileView.elevationAt(profile(segment(-2, 108, 2, 116)), 0), EPSILON);
    }

    @Test public void isolatedPointCanBeMarkedOnlyAtItsExactStation() {
        List<List<SectionGeometry.Point>> data = profile(segment(3, 42));
        assertEquals(42, SectionProfileView.elevationAt(data, 3), EPSILON);
        assertTrue(Double.isNaN(SectionProfileView.elevationAt(data, 2.99)));
        assertTrue(Double.isNaN(SectionProfileView.elevationAt(data, 3.01)));
    }

    private static void assertBand(SectionProfileView.DifferenceBand band, double start, double end,
                                   double designStart, double designEnd, double topoStart, double topoEnd,
                                   boolean above) {
        assertEquals(start, band.start, EPSILON);
        assertEquals(end, band.end, EPSILON);
        assertEquals(designStart, band.designStart, EPSILON);
        assertEquals(designEnd, band.designEnd, EPSILON);
        assertEquals(topoStart, band.topoStart, EPSILON);
        assertEquals(topoEnd, band.topoEnd, EPSILON);
        assertEquals(above, band.above);
    }

    private static List<SectionGeometry.Point> segment(double... coordinates) {
        List<SectionGeometry.Point> points = new ArrayList<>();
        for (int i = 0; i < coordinates.length; i += 2)
            points.add(new SectionGeometry.Point(coordinates[i], coordinates[i + 1]));
        return points;
    }

    @SafeVarargs private static List<List<SectionGeometry.Point>> profile(List<SectionGeometry.Point>... segments) {
        return Arrays.asList(segments);
    }
}
