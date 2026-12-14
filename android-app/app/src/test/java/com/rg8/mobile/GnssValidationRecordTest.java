package com.rg8.mobile;

import org.junit.Test;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import static org.junit.Assert.*;

public final class GnssValidationRecordTest {
    private static GnssValidationRecord point(double z, double h, double n, String datum,
                                              double horizontal, double vertical, String source, String status) {
        return new GnssValidationRecord(32750, 500123.125, 9200123.375, z, h, n, datum, source,
                1700000000123L, 1234567890L, 1700000001123L, horizontal, vertical, 8, status);
    }
    private static GnssValidationRecord point() {
        return point(61.25, 84.75, 23.5, "EGM96", 3.1, 5.2, "RTKLIB_SPP", "Solusi mandiri");
    }

    @Test public void keepsDisplayedPointAndDiagnosticHeightsDistinct() {
        GnssValidationRecord record = point();
        assertEquals(61.25, record.displayedZ, 0); assertEquals(84.75, record.ellipsoidZ, 0);
        assertTrue(record.coordinateCsv().contains("500123.125,9200123.375,61.25,\"EGM96\""));
        assertTrue(record.metadataText().contains("Offset antena/HP terhadap tanah belum dikoreksi"));
        assertTrue(record.metadataText().contains("bukan RTK fixed"));
        assertEquals("RTKLIB_FORMAL_HORIZONTAL_DRMS_VERTICAL_1SIGMA", record.accuracyKind);
        assertTrue(record.metadataText().contains("2023-11-14T22:13:20.123Z"));
    }

    @Test public void rejectsUnusableOrInconsistentVerticalData() {
        assertThrows(IllegalArgumentException.class, () -> point(Double.NaN, 84.75, 23.5, "EGM96", 3, 4, "GNSS", "OK"));
        assertThrows(IllegalArgumentException.class, () -> point(61.25, Double.POSITIVE_INFINITY, 23.5, "EGM96", 3, 4, "GNSS", "OK"));
        assertThrows(IllegalArgumentException.class, () -> point(61.25, 84.75, Double.NaN, "EGM96", 3, 4, "GNSS", "OK"));
        assertThrows(IllegalArgumentException.class, () -> point(61.25, 84.75, 20, "EGM96", 3, 4, "GNSS", "OK"));
        assertThrows(IllegalArgumentException.class, () -> point(61.25, 84.75, 23.5, "PROJECT_RL", 3, 4, "GNSS", "OK"));
        assertThrows(IllegalArgumentException.class, () -> point(61.25, 61.25, 0, "WGS84_ELLIPSOID", 3, 4, "GNSS", "OK"));
    }

    @Test public void supportsExplicitEllipsoidWithoutInventingGeoidOrAccuracy() {
        GnssValidationRecord record = point(84.75, 84.75, Double.NaN, "WGS84_ELLIPSOID",
                Double.NaN, Double.NaN, "ANDROID_GNSS", "Data navigasi belum tersedia");
        assertTrue(record.coordinateCsv().contains(",84.75,,,,\"ANDROID_ESTIMATE_68_PERCENT\",8,"));
        assertTrue(record.metadataText().contains("koreksi geoid tidak diterapkan"));
        assertTrue(record.metadataText().contains("Ketidakpastian vertikal dari sumber (m): Tidak tersedia"));
    }

    @Test public void rejectsNonUtmAndInvalidFixMetadata() {
        assertThrows(IllegalArgumentException.class, () -> new GnssValidationRecord(4326,
                1, 2, 3, 3, Double.NaN, "WGS84_ELLIPSOID", "GNSS", 1, 1, 2, 1, 1, 8, "OK"));
        assertThrows(IllegalArgumentException.class, () -> new GnssValidationRecord(32750,
                1, 2, 3, 3, Double.NaN, "WGS84_ELLIPSOID", "GNSS", 0, 1, 2, 1, 1, 8, "OK"));
        assertThrows(IllegalArgumentException.class, () -> point(61.25, 84.75, 23.5, "EGM96", -1, 4, "GNSS", "OK"));
        assertThrows(IllegalArgumentException.class, () -> point(61.25, 84.75, 23.5, "EGM96", 3, Double.POSITIVE_INFINITY, "GNSS", "OK"));
        assertThrows(IllegalArgumentException.class, () -> point(61.25, 84.75, 23.5, "EGM96", 3, 4, "GNSS\nspoofed", "OK"));
    }

    @Test public void isLocaleIndependentAndEscapesCsvText() {
        Locale original = Locale.getDefault();
        try {
            Locale.setDefault(Locale.GERMANY);
            GnssValidationRecord record = point(61.25, 84.75, 23.5, "EGM96", 3.1, 5.2,
                    "RTKLIB_SPP", "Satelit, \"terbatas\"");
            assertTrue(record.coordinateCsv().contains("500123.125,9200123.375,61.25"));
            assertTrue(record.coordinateCsv().contains("\"Satelit, \"\"terbatas\"\"\""));
        } finally { Locale.setDefault(original); }
    }

    @Test public void zipContainsOnlyFrozenRecordAndMetadata() throws Exception {
        GnssValidationRecord record = point();
        String capturedCsv = record.coordinateCsv();
        GnssValidationRecord anotherPoint = point();
        assertNotEquals(record.id, anotherPoint.id);
        ByteArrayOutputStream output = new ByteArrayOutputStream(); record.writeZip(output);
        Map<String,String> contents = new LinkedHashMap<>();
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(output.toByteArray()), StandardCharsets.UTF_8)) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                ByteArrayOutputStream text = new ByteArrayOutputStream(); byte[] buffer = new byte[1024]; int count;
                while ((count = zip.read(buffer)) != -1) text.write(buffer, 0, count);
                contents.put(entry.getName(), text.toString(StandardCharsets.UTF_8.name()));
            }
        }
        assertEquals(2, contents.size()); assertEquals(capturedCsv, contents.get("positions.csv"));
        assertEquals(record.metadataText(), contents.get("metadata.txt"));
    }

    @Test public void outputCloseFailureIsReportedAsFailure() {
        OutputStream failing = new ByteArrayOutputStream() {
            @Override public void close() throws IOException { throw new IOException("destination unavailable"); }
        };
        assertThrows(IOException.class, () -> point().writeZip(failing));
    }

    @Test public void preservesTimestampProvenanceInsteadOfClaimingHardwareTime() {
        GnssValidationRecord record = new GnssValidationRecord(32750, 500123.125, 9200123.375,
                61.25, 84.75, 23.5, "EGM96", "RTKLIB_SPP", 1700000000123L,
                1234567890L, 1700000001123L, 3.1, 5.2, 8, "Solusi mandiri",
                "CALLBACK_RECEIPT_ESTIMATE", "SYSTEM_CLOCK_ESTIMATE");
        assertTrue(record.coordinateCsv().endsWith("\"CALLBACK_RECEIPT_ESTIMATE\",\"SYSTEM_CLOCK_ESTIMATE\",\"RAW_CURRENT_FIX\",0,0,0\n"));
        assertTrue(record.metadataText().contains("Sumber waktu monotonik: CALLBACK_RECEIPT_ESTIMATE"));
    }

    private static GnssValidationRecord stationary(String accuracyKind, boolean stationary, int samples,
                                                    long start, long end, double horizontal, double vertical) {
        return new GnssValidationRecord(32750, 500123.125, 9200123.375,
                61.25, 84.75, 23.5, "EGM96", "ANDROID_GNSS", 1700000000123L,
                100_000_000_000L, 1700000001123L, horizontal, vertical, 8, "Pengolahan diam",
                "ANDROID_LOCATION_ELAPSED_REALTIME", "ANDROID_LOCATION", accuracyKind,
                stationary, samples, start, end);
    }

    private static GnssValidationRecord stationary() {
        return stationary(GnssValidationRecord.STATIONARY_ACCURACY_KIND, true, 31,
                70_000_000_000L, 100_000_000_000L, 9.9, 12);
    }

    @Test public void stationaryRecordPreservesWindowAndDoesNotClaimSingleEpochConfidence() {
        GnssValidationRecord r = stationary();
        assertTrue(r.stationary);
        assertEquals(31, r.stationarySamples);
        assertEquals(70_000_000_000L, r.stationaryStartNanos);
        assertEquals(r.elapsedNanos, r.stationaryEndNanos);
        assertEquals(GnssValidationRecord.STATIONARY_ACCURACY_KIND, r.accuracyKind);
        assertTrue(r.metadataText().contains("bukan satu epoch"));
        assertTrue(r.metadataText().contains("bukan interval kepercayaan baru yang terkalibrasi"));
        assertFalse(r.metadataText().contains("X, Y dan Z dibekukan dari satu fix terpilih"));
        assertEquals(9.9, r.horizontalAccuracy, 0);
        assertEquals(12, r.verticalAccuracy, 0);
    }

    @Test public void rawConstructorsRetainOriginalKindsWithoutStationaryEvidence() {
        GnssValidationRecord r = point();
        assertFalse(r.stationary);
        assertEquals(0, r.stationarySamples);
        assertEquals(0, r.stationaryStartNanos);
        assertEquals(0, r.stationaryEndNanos);
        assertEquals("RTKLIB_FORMAL_HORIZONTAL_DRMS_VERTICAL_1SIGMA", r.accuracyKind);
        assertTrue(r.coordinateCsv().endsWith("\"RAW_CURRENT_FIX\",0,0,0\n"));
        assertTrue(r.metadataText().contains("X, Y dan Z dibekukan dari satu fix terpilih"));
    }

    @Test public void stationaryWindowMustBeThirtyToSixtySecondsAndEndAtLatestEpoch() {
        String kind = GnssValidationRecord.STATIONARY_ACCURACY_KIND;
        assertThrows(IllegalArgumentException.class, () -> stationary(kind, true, 31, 0, 100_000_000_000L, 9.9, 12));
        assertThrows(IllegalArgumentException.class, () -> stationary(kind, true, 20, 71_000_000_000L, 100_000_000_000L, 9.9, 12));
        assertThrows(IllegalArgumentException.class, () -> stationary(kind, true, 31, 39_000_000_000L, 100_000_000_000L, 9.9, 12));
        assertThrows(IllegalArgumentException.class, () -> stationary(kind, true, 31, 70_000_000_000L, 101_000_000_000L, 9.9, 12));
        assertThrows(IllegalArgumentException.class, () -> stationary(kind, true, 31, Long.MAX_VALUE, 100_000_000_000L, 9.9, 12));
        assertNotNull(stationary(kind, true, 61, 40_000_000_000L, 100_000_000_000L, 9.9, 12));
    }

    @Test public void stationarySampleCountMustFitIndependentTimedWindow() {
        String kind = GnssValidationRecord.STATIONARY_ACCURACY_KIND;
        for (int samples : new int[]{-1, 0, 19, 32, 62, Integer.MAX_VALUE})
            assertThrows(IllegalArgumentException.class,
                    () -> stationary(kind, true, samples, 70_000_000_000L, 100_000_000_000L, 9.9, 12));
        assertNotNull(stationary(kind, true, 20, 70_000_000_000L, 100_000_000_000L, 9.9, 12));
    }

    @Test public void stationaryRecordRequiresHonestEnvelopeKindAndFinitePositiveEstimates() {
        for (String kind : new String[]{null, "", "ANDROID_ESTIMATE_68_PERCENT",
                "RTKLIB_FORMAL_HORIZONTAL_DRMS_VERTICAL_1SIGMA", "OTHER"})
            assertThrows(IllegalArgumentException.class,
                    () -> stationary(kind, true, 31, 70_000_000_000L, 100_000_000_000L, 9.9, 12));
        for (double bad : new double[]{Double.NaN, 0, -1, Double.POSITIVE_INFINITY}) {
            assertThrows(IllegalArgumentException.class,
                    () -> stationary(GnssValidationRecord.STATIONARY_ACCURACY_KIND, true, 31,
                            70_000_000_000L, 100_000_000_000L, bad, 12));
            assertThrows(IllegalArgumentException.class,
                    () -> stationary(GnssValidationRecord.STATIONARY_ACCURACY_KIND, true, 31,
                            70_000_000_000L, 100_000_000_000L, 9.9, bad));
        }
        assertThrows(IllegalArgumentException.class, () -> stationary(GnssValidationRecord.STATIONARY_ACCURACY_KIND,
                false, 0, 0, 0, 9.9, 12));
        assertThrows(IllegalArgumentException.class, () -> stationary("ANDROID_ESTIMATE_68_PERCENT",
                false, 31, 70_000_000_000L, 100_000_000_000L, 9.9, 12));
    }

    @Test public void stationaryCsvAndZipKeepOriginalColumnsThenAppendProvenance() throws Exception {
        GnssValidationRecord r = stationary();
        String[] lines = r.coordinateCsv().split("\n");
        String[] columns = lines[0].split(","), values = lines[1].split(",");
        assertEquals(26, columns.length);
        assertEquals(columns.length, values.length);
        assertEquals("utc_timestamp_source", columns[21]);
        assertEquals("processing_mode", columns[22]);
        assertEquals("stationary_sample_count", columns[23]);
        assertEquals("stationary_start_elapsed_realtime_ns", columns[24]);
        assertEquals("stationary_end_elapsed_realtime_ns", columns[25]);
        assertEquals("\"STATIONARY_ROBUST_MEAN\"", values[22]);
        assertEquals("31", values[23]);
        assertEquals("70000000000", values[24]);
        assertEquals("100000000000", values[25]);
        assertEquals("\"" + GnssValidationRecord.STATIONARY_ACCURACY_KIND + "\"", values[15]);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        r.writeZip(bytes);
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(bytes.toByteArray()), StandardCharsets.UTF_8)) {
            assertEquals("positions.csv", zip.getNextEntry().getName());
            assertEquals(r.coordinateCsv(), new String(zip.readAllBytes(), StandardCharsets.UTF_8));
            assertEquals("metadata.txt", zip.getNextEntry().getName());
            assertEquals(r.metadataText(), new String(zip.readAllBytes(), StandardCharsets.UTF_8));
        }
    }
}
