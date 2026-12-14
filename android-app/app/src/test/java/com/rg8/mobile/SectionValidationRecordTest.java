package com.rg8.mobile;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.lang.reflect.Constructor;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.junit.Test;

public final class SectionValidationRecordTest {
    private static final long FIX_TIME = 1_700_000_000_123L;

    @Test public void capturesNormalizedLineEndpointsAndModelCenterElevations() throws Exception {
        GeometryEngine.SectionPair pair = pair(
                profile(1000, 2000, 3, 4, 75, points(-75, 35, 75, 65)),
                profile(1000, 2000, 3, 4, 75, points(-75, 35, 0, 53, 75, 71)));
        SectionValidationRecord record = capture(pair);
        assertEquals(0.6, record.directionX, 1e-15);
        assertEquals(0.8, record.directionY, 1e-15);
        assertEquals(955, record.startX, 1e-12);
        assertEquals(1940, record.startY, 1e-12);
        assertEquals(1045, record.endX, 1e-12);
        assertEquals(2060, record.endY, 1e-12);
        assertEquals(150, Math.hypot(record.endX-record.startX, record.endY-record.startY), 1e-12);
        assertEquals(record.centerX, (record.startX+record.endX)/2, 0.0);
        assertEquals(record.centerY, (record.startY+record.endY)/2, 0.0);
        assertEquals(36.86989764584402, record.azimuthDegrees, 1e-12);
        assertEquals(0, record.chainageFromStart(-75), 0.0);
        assertEquals(75, record.chainageFromStart(0), 0.0);
        assertEquals(150, record.chainageFromStart(75), 0.0);
        assertEquals(50, record.centerDesignZ, 1e-12);
        assertEquals(53, record.centerTopoZ, 1e-12);
        assertEquals(3, record.centerDz, 1e-12);
        assertTrue(record.hasCenterElevations());
        assertEquals(FIX_TIME, record.gpsTimeMillis);
        assertEquals(3.25, record.gpsAccuracyMeters, 0.0);
        assertTrue(record.validationText().contains("A′"));
        assertTrue(record.validationText().contains("E 1000.000000 m"));
        assertTrue(record.metadataText().contains("2023-11-14T22:13:20.123Z"));
        assertTrue(record.metadataText().contains("bukan elevasi GPS"));
        Map<String,String> line = csvRows(record.sectionLineCsv()).get(0);
        assertEquals("32750", line.get("epsg"));
        assertEquals(955, Double.parseDouble(line.get("start_e_m")), 0.0);
        assertEquals(53, Double.parseDouble(line.get("center_topo_z_m")), 0.0);
    }

    @Test public void reversingOrientationSwapsEndpointsAndPreservesPhysicalElevation() throws Exception {
        SectionValidationRecord forward = capture(pair(
                profile(100, 200, 1, 0, 10, points(-10, 90, 10, 110)),
                profile(100, 200, 1, 0, 10, points(-10, 93, 10, 113))));
        SectionValidationRecord reverse = capture(pair(
                profile(100, 200, -1, 0, 10, points(-10, 110, 10, 90)),
                profile(100, 200, -1, 0, 10, points(-10, 113, 10, 93))));
        assertEquals(forward.startX, reverse.endX, 0.0);
        assertEquals(forward.endX, reverse.startX, 0.0);
        assertEquals(90, forward.azimuthDegrees, 0.0);
        assertEquals(270, reverse.azimuthDegrees, 0.0);
        assertEquals(forward.centerDesignZ, reverse.centerDesignZ, 0.0);
        Map<String,String> atForwardEnd = stationRow(forward.comparisonStationsCsv(), 10);
        Map<String,String> atReverseStart = stationRow(reverse.comparisonStationsCsv(), -10);
        assertEquals(atForwardEnd.get("easting_m"), atReverseStart.get("easting_m"));
        assertEquals(atForwardEnd.get("design_z_m"), atReverseStart.get("design_z_m"));
        assertEquals(atForwardEnd.get("topo_z_m"), atReverseStart.get("topo_z_m"));
    }

    @Test public void retainsBreakpointsAndEvaluatesEachOriginalPieceExactly() throws Exception {
        SectionValidationRecord record = capture(pair(
                profile(231000, 9873000, 1, 0, 10, points(-10, 0, 0, 10, 10, 10)),
                profile(231000, 9873000, 1, 0, 10, points(-10, 4, 5, 34, 10, 34))));
        List<Map<String,String>> rows = csvRows(record.comparisonStationsCsv());
        assertEquals(4, rows.size());
        assertEquals(6, csvRows(record.profileVerticesCsv()).size());
        Map<String,String> center = stationRow(record.comparisonStationsCsv(), 0);
        assertEquals("1", center.get("is_center"));
        assertEquals("10.0", center.get("design_z_m"));
        assertEquals("24.0", center.get("topo_z_m"));
        assertEquals("14.0", center.get("dz_topo_minus_design_m"));
        Map<String,String> topoKink = stationRow(record.comparisonStationsCsv(), 5);
        assertEquals("10.0", topoKink.get("design_z_m"));
        assertEquals("34.0", topoKink.get("topo_z_m"));
        assertEquals("231005.0", topoKink.get("easting_m"));
        assertEquals("9873000.0", topoKink.get("northing_m"));
        assertEquals("15.0", topoKink.get("chainage_from_start_m"));
    }

    @Test public void leavesMissingCenterAndInteriorGapValuesEmpty() throws Exception {
        SectionValidationRecord record = capture(pair(
                profile(1000, 2000, 1, 0, 10,
                        points(-10, 20, -4, 26), points(4, 34, 10, 40)),
                profile(1000, 2000, 1, 0, 10, points(-10, 50, 2, 62, 10, 70))));
        assertFalse(record.hasCenterElevations());
        assertTrue(Double.isNaN(record.centerDesignZ));
        assertEquals(60, record.centerTopoZ, 0.0);
        assertTrue(Double.isNaN(record.centerDz));
        for (double station : new double[]{0, 2}) {
            Map<String,String> row = stationRow(record.comparisonStationsCsv(), station);
            assertEquals("", row.get("design_z_m"));
            assertEquals("", row.get("dz_topo_minus_design_m"));
            assertEquals("", row.get("design_segment_id"));
            assertEquals("DATA_UNAVAILABLE", row.get("availability"));
            assertFalse(row.get("topo_z_m").isEmpty());
        }
        assertEquals("1", stationRow(record.comparisonStationsCsv(), -4).get("design_segment_id"));
        assertEquals("2", stationRow(record.comparisonStationsCsv(), 4).get("design_segment_id"));
        assertTrue(record.validationText().contains("Z desain pada pusat: Data tidak tersedia"));
        assertFalse(record.comparisonStationsCsv().contains("NaN"));
    }

    @Test public void deeplyCopiesProfilesAndExposesOnlyUnmodifiableLists() throws Exception {
        SectionGeometry.Profile design = profile(1, 2, 1, 0, 10, points(-10, 5, 10, 15));
        SectionGeometry.Profile topo = profile(1, 2, 1, 0, 10, points(-10, 7, 10, 17));
        SectionValidationRecord record = capture(pair(design, topo));
        String before = record.profileVerticesCsv();
        design.segments.get(0).clear();
        topo.segments.get(0).set(0, new SectionGeometry.Point(-10, -999));
        assertEquals(before, record.profileVerticesCsv());
        assertEquals(10, record.centerDesignZ, 0.0);
        assertEquals(12, record.centerTopoZ, 0.0);
        assertThrows(UnsupportedOperationException.class, () -> record.designSegments().clear());
        assertThrows(UnsupportedOperationException.class, () -> record.topoSegments().get(0).clear());
    }

    @Test public void rejectsMismatchedProfileGeometryAndMalformedStations() throws Exception {
        SectionGeometry.Profile design = profile(1, 2, 1, 0, 10, points(-10, 5, 10, 15));
        assertThrows(IllegalArgumentException.class, () -> capture(pair(design,
                profile(2, 2, 1, 0, 10, points(-10, 5, 10, 15)))));
        assertThrows(IllegalArgumentException.class, () -> capture(pair(design,
                profile(1, 2, -1, 0, 10, points(-10, 5, 10, 15)))));
        assertThrows(IllegalArgumentException.class, () -> capture(pair(design,
                profile(1, 2, 1, 0, 11, points(-10, 5, 10, 15)))));
        assertThrows(IllegalArgumentException.class, () -> capture(pair(design,
                profile(1, 2, 1, 0, 10, points(-10, 5, -10, 15)))));
        assertThrows(IllegalArgumentException.class, () -> capture(pair(design,
                profile(1, 2, 1, 0, 10, points(-10, 5, 0, 10), points(-1, 9, 10, 15)))));
    }

    @Test public void validatesRealFixMetadataAndMakesUnavailableAccuracyExplicit() throws Exception {
        GeometryEngine.SectionPair pair = pair(
                profile(1, 2, 1, 0, 10, points(-10, 5, 10, 15)),
                profile(1, 2, 1, 0, 10, points(-10, 7, 10, 17)));
        assertThrows(IllegalArgumentException.class, () -> new SectionValidationRecord(
                pair, 32750, 0, 3, -1.1, 114.5, "design", "topo"));
        assertThrows(IllegalArgumentException.class, () -> new SectionValidationRecord(
                pair, 32750, FIX_TIME, Double.POSITIVE_INFINITY, -1.1, 114.5, "design", "topo"));
        assertThrows(IllegalArgumentException.class, () -> new SectionValidationRecord(
                pair, 32750, FIX_TIME, -1, -1.1, 114.5, "design", "topo"));
        assertThrows(IllegalArgumentException.class, () -> new SectionValidationRecord(
                pair, 32750, FIX_TIME, 3, Double.NaN, 114.5, "design", "topo"));
        assertThrows(IllegalArgumentException.class, () -> new SectionValidationRecord(
                pair, 32750, FIX_TIME, 3, -1.1, 181, "design", "topo"));
        SectionValidationRecord record = new SectionValidationRecord(pair, 32750, FIX_TIME,
                Double.NaN, -1.1, 114.5, "design\r\nsource.tri", "topo.tri");
        assertTrue(record.metadataText().contains("Akurasi horizontal GPS: Tidak tersedia"));
        assertTrue(record.metadataText().contains("Desain: design  source.tri\n"));
        assertFalse(record.metadataText().contains("\r"));
    }

    @Test public void csvKeepsFullCoordinatePrecisionRegardlessOfDeviceLocale() throws Exception {
        Locale original = Locale.getDefault();
        try {
            Locale.setDefault(Locale.GERMANY);
            double centerX = 231334.9747721354, centerY = 9873089.767079672;
            SectionValidationRecord record = capture(pair(
                    profile(centerX, centerY, 1, 0, 75, points(-75, 1.25, 75, 3.75)),
                    profile(centerX, centerY, 1, 0, 75, points(-75, 2.5, 75, 5.0))));
            Map<String,String> line = csvRows(record.sectionLineCsv()).get(0);
            assertEquals(centerX, Double.parseDouble(line.get("center_e_m")), 0.0);
            assertEquals(centerY, Double.parseDouble(line.get("center_n_m")), 0.0);
            assertTrue(record.validationText().contains("E 231334.974772 m"));
            assertTrue(record.validationText().contains("Z desain pada pusat: 2.500 m"));
            assertTrue(record.metadataText().contains("±3.25 m"));
        } finally {
            Locale.setDefault(original);
        }
    }

    private static SectionValidationRecord capture(GeometryEngine.SectionPair pair) {
        return new SectionValidationRecord(pair, 32750, FIX_TIME, 3.25, -1.15, 114.58,
                "design.tri", "topo.tri");
    }

    @Test public void capturedLetterIsConsistentAcrossAllExportsAndSurvivesSequenceAdvance() throws Exception {
        GeometryEngine.SectionPair pair = pair(
                profile(100, 200, 1, 0, 10, points(-10, 90, 10, 110)),
                profile(100, 200, 1, 0, 10, points(-10, 93, 10, 113)));
        for (long count : new long[]{0, 1, 25, 26}) {
            SectionLabelSequence.Token token = SectionLabelSequence.token(count);
            SectionValidationRecord record = new SectionValidationRecord(pair, 32750, FIX_TIME, 3.25,
                    -1.15, 114.58, "design.tri", "topo.tri", token);
            String before = record.validationText();
            long next = SectionLabelSequence.afterSuccessfulExport(count, token);
            assertEquals(count + 1, next);
            assertEquals(before, record.validationText());
            assertTrue(record.validationText().contains("PENAMPANG " + token.label + "–" + token.endLabel()));
            assertTrue(record.metadataText().contains("Arah station meningkat dari " + token.label + " menuju " + token.endLabel()));
            assertEquals(token.csvId(), csvRows(record.sectionLineCsv()).get(0).get("section_id"));
            for (Map<String,String> row : csvRows(record.profileVerticesCsv())) assertEquals(token.csvId(), row.get("section_id"));
            for (Map<String,String> row : csvRows(record.comparisonStationsCsv())) assertEquals(token.csvId(), row.get("section_id"));
            assertEquals(3, record.centerDz, 0.0);
        }
    }

    @Test public void disposalContextAndSourceRemainFrozenInEveryExportAfterAnotherCapture() throws Exception {
        GeometryEngine.SectionPair pair = pair(
                profile(100, 200, 1, 0, 10, points(-10, 90, 10, 110)),
                profile(100, 200, 1, 0, 10, points(-10, 93, 10, 113)));
        SectionValidationRecord disposal = new SectionValidationRecord(pair, 32750, FIX_TIME, 3.25,
                -1.15, 114.58, "disposal_r2.tri", "topo.tri", SectionLabelSequence.token(2),
                "disposal", GeometryEngine.Mode.FILL);
        String before = disposal.validationText();
        SectionValidationRecord pit = new SectionValidationRecord(pair, 32750, FIX_TIME + 1, 4.0,
                -1.15, 114.58, "pit_r3.tri", "topo.tri", SectionLabelSequence.token(3),
                "design", GeometryEngine.Mode.CUT);
        assertEquals(before, disposal.validationText());
        assertEquals("OVERFILL", disposal.comparison().label);
        assertEquals("UNDERCUT", pit.comparison().label);
        assertEquals("disposal_r2.tri", disposal.designSourceName);
        assertTrue(disposal.metadataText().contains("Konteks pekerjaan: FILL"));
        assertTrue(disposal.metadataText().contains("Klasifikasi pusat: OVERFILL"));
        assertTrue(disposal.validationText().contains("Disposal · Timbunan"));
        for (String csv : new String[] {disposal.sectionLineCsv(), disposal.profileVerticesCsv(), disposal.comparisonStationsCsv()}) {
            for (Map<String, String> row : csvRows(csv)) {
                assertEquals("disposal", row.get("design_role"));
                assertEquals("FILL", row.get("work_context"));
                assertEquals("C-C_prime", row.get("section_id"));
            }
        }
        assertEquals("OVERFILL", csvRows(disposal.sectionLineCsv()).get(0).get("center_classification"));
        for (Map<String,String> row : csvRows(disposal.comparisonStationsCsv()))
            assertEquals("OVERFILL", row.get("classification"));
        assertEquals(GeometryEngine.Mode.UNSET, capture(pair).workMode);
        assertEquals("Topo di atas desain", capture(pair).comparison().label);
    }

    @Test public void recordRejectsMismatchedOrUnknownDesignRoles() throws Exception {
        GeometryEngine.SectionPair pair = pair(
                profile(100, 200, 1, 0, 10, points(-10, 90, 10, 110)),
                profile(100, 200, 1, 0, 10, points(-10, 93, 10, 113)));
        assertThrows(IllegalArgumentException.class, () -> new SectionValidationRecord(pair, 32750, FIX_TIME, 3.25,
                -1.15, 114.58, "design.tri", "topo.tri", SectionLabelSequence.token(0),
                "disposal", GeometryEngine.Mode.CUT));
        assertThrows(IllegalArgumentException.class, () -> new SectionValidationRecord(pair, 32750, FIX_TIME, 3.25,
                -1.15, 114.58, "design.tri", "topo.tri", SectionLabelSequence.token(0),
                "design", GeometryEngine.Mode.FILL));
        assertThrows(IllegalArgumentException.class, () -> new SectionValidationRecord(pair, 32750, FIX_TIME, 3.25,
                -1.15, 114.58, "design.tri", "topo.tri", SectionLabelSequence.token(0),
                "guessed", GeometryEngine.Mode.UNSET));
    }

    // Construct exact profile fixtures without involving file decoding or TIN
    // intersection, which are covered by GeometryEngineTest separately.
    private static SectionGeometry.Profile profile(double x, double y, double dx, double dy,
                                                    double half, double[][]... segmentValues) throws Exception {
        List<List<SectionGeometry.Point>> segments = new ArrayList<>();
        for (double[][] values : segmentValues) {
            List<SectionGeometry.Point> segment = new ArrayList<>();
            for (double[] point : values) segment.add(new SectionGeometry.Point(point[0], point[1]));
            segments.add(segment);
        }
        Constructor<SectionGeometry.Profile> constructor = SectionGeometry.Profile.class.getDeclaredConstructor(
                double.class, double.class, double.class, double.class, double.class, List.class);
        constructor.setAccessible(true);
        return constructor.newInstance(x, y, dx, dy, half, segments);
    }

    private static GeometryEngine.SectionPair pair(SectionGeometry.Profile design,
                                                    SectionGeometry.Profile topo) throws Exception {
        Constructor<GeometryEngine.SectionPair> constructor = GeometryEngine.SectionPair.class.getDeclaredConstructor(
                SectionGeometry.Profile.class, SectionGeometry.Profile.class);
        constructor.setAccessible(true);
        return constructor.newInstance(design, topo);
    }

    private static double[][] points(double... stationAndElevation) {
        double[][] result = new double[stationAndElevation.length / 2][2];
        for (int i = 0; i < result.length; i++) {
            result[i][0] = stationAndElevation[2*i];
            result[i][1] = stationAndElevation[2*i+1];
        }
        return result;
    }

    private static List<Map<String,String>> csvRows(String csv) {
        String[] lines = csv.split("\n");
        String[] headers = lines[0].split(",", -1);
        List<Map<String,String>> result = new ArrayList<>();
        for (int line = 1; line < lines.length; line++) {
            String[] cells = lines[line].split(",", -1);
            assertEquals(headers.length, cells.length);
            Map<String,String> row = new LinkedHashMap<>();
            for (int col = 0; col < headers.length; col++) row.put(headers[col], cells[col]);
            result.add(row);
        }
        return result;
    }

    private static Map<String,String> stationRow(String csv, double station) {
        for (Map<String,String> row : csvRows(csv))
            if (Double.parseDouble(row.get("station_relative_center_m")) == station) return row;
        throw new AssertionError("Missing station " + station);
    }
}
