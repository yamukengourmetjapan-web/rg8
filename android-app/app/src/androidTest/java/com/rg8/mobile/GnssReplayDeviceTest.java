package com.rg8.mobile;

import android.content.Context;
import android.util.Log;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.Assert.*;

/** Runs real archived C1 observations through the packaged Android JNI library.
 * Uses an isolated native handle and historical observation time. It never sets a
 * mock location, changes GPS settings, or sends archival positions to the live map.
 * The receiver was a Trimble5700, not a smartphone: this proves computation and
 * integration, not smartphone accuracy or centimetre performance.
 */
@RunWith(AndroidJUnit4.class)
public final class GnssReplayDeviceTest {
    @Test public void javaEpochConversionFeedsActualNativeSolver() throws Exception {
        JSONObject fixture = fixture();
        // The archive contains measured code ranges, not Android raw clock data.
        // Construct equivalent integer transmit times solely to exercise the Java
        // adapter, retaining the archive's real epoch and measured C1 values.
        long receiverTowNanos = Math.round(fixture.getDouble("towSeconds") * 1e9);
        long gpsNanos = fixture.getInt("gpsWeek") * GnssEpochBuilder.WEEK_NANOS + receiverTowNanos;
        long hardwareTimeNanos = 5_000_000_000_000L;
        GnssEpochBuilder epoch = GnssEpochBuilder.begin(hardwareTimeNanos, hardwareTimeNanos - gpsNanos, 0.0);
        assertNotNull(epoch);
        double[] original = rows(fixture);
        for (int i = 0; i < original.length; i += 5) {
            long travelNanos = Math.round(original[i + 1] / GnssEpochBuilder.LIGHT_SPEED * 1e9);
            long transmitNanos = Math.floorMod(receiverTowNanos - travelNanos, GnssEpochBuilder.WEEK_NANOS);
            assertTrue(epoch.addGpsL1((int) original[i], 1 | 8, transmitNanos, 1,
                    0, GnssEpochBuilder.GPS_L1_HZ, original[i + 3],
                    Double.NaN, Double.NaN, Double.NaN, 0));
        }
        assertEquals(8, epoch.count());
        assertEquals(0, epoch.rejectedCount());
        assertEquals(fixture.getInt("gpsWeek"), epoch.gpsWeek);
        assertEquals(fixture.getDouble("towSeconds"), epoch.towSeconds, 1e-8);
        double[] converted = epoch.measurements();
        for (int i = 0; i < original.length; i += 5)
            assertEquals("Integer-nanosecond conversion must preserve measured range within half a light-nanosecond",
                    original[i + 1], converted[i + 1], 0.151);
        File navigation = materializeNavigation();
        try (NativeRtkLib engine = new NativeRtkLib()) {
            assertTrue(engine.importNavigation(navigation.getAbsolutePath()) > 0);
            double[] result = engine.solve(epoch.gpsWeek, epoch.towSeconds, converted,
                    Double.NaN, Double.NaN, Double.NaN);
            assertNotNull("The production Java epoch builder and packaged JNI solver must work together: "
                    + engine.diagnostics().message, result);
            assertEquals("SOLVED", engine.diagnostics().status);
            assertTrue(distanceToHeader(result, fixture.getJSONArray("approx_ecef_m")) < 30.0);
            logArchivalResult("JAVA_EPOCH_TO_JNI", result, fixture);
        } finally { removeOwnFixture(navigation); }
    }

    @Test public void realBroadcastNavigationAndObservationsProduceNativePosition() throws Exception {
        JSONObject fixture = fixture();
        double[] rows = rows(fixture);
        File navigation = materializeNavigation();
        try (NativeRtkLib engine = new NativeRtkLib()) {
            assertTrue("The packaged native ABI must load", engine.isOpen());
            assertNull("No position may be fabricated from code observations without navigation",
                    solve(engine, fixture, rows, 0));
            assertEquals("EPHEMERIS_MISSING", engine.diagnostics().status);
            assertEquals(0, engine.diagnostics().matchedEphemerides);

            assertTrue("Real RINEX2 NAV records must be imported", engine.importNavigation(navigation.getAbsolutePath()) > 0);
            assertTrue(engine.diagnostics().importedRecords > 0);
            double[] result = solve(engine, fixture, rows, 0);
            assertNotNull("Valid archival code+ephemeris must yield an actual RTKLIB SPP solution: "
                    + engine.diagnostics().message, result);
            assertEquals(6, result.length);
            NativeRtkLib.Diagnostics diagnostic = engine.diagnostics();
            assertEquals("SOLVED", diagnostic.status);
            assertEquals(8, diagnostic.inputRows);
            assertEquals(8, diagnostic.validObservations);
            assertTrue(diagnostic.matchedEphemerides >= 5);
            assertEquals((int) result[5], diagnostic.usedSatellites);
            assertTrue(result[5] >= 5 && result[5] <= 8);
            assertTrue(Double.isFinite(result[3]) && result[3] > 0);
            assertTrue(Double.isFinite(result[4]) && result[4] > 0);
            assertTrue("Regression reference is only an approximate archival RINEX header",
                    distanceToHeader(result, fixture.getJSONArray("approx_ecef_m")) < 30.0);
            logArchivalResult("REAL_C1_TO_JNI", result, fixture);

            // Repeated computation is deterministic; the previous position is not
            // substituted when the next independent solver invocation is valid.
            double[] repeated = solve(engine, fixture, rows, 0);
            assertArrayEquals(result, repeated, 1e-7);
        } finally { removeOwnFixture(navigation); }
    }

    @Test public void importedFullWeekIsNotAliasedToAnotherGpsEra() throws Exception {
        JSONObject fixture = fixture();
        File navigation = materializeNavigation();
        try (NativeRtkLib engine = new NativeRtkLib()) {
            assertTrue(engine.importNavigation(navigation.getAbsolutePath()) > 0);
            assertNotNull(solve(engine, fixture, rows(fixture), 0));
            assertNull("One-week-old navigation must not be used for a new observation epoch",
                    solve(engine, fixture, rows(fixture), 1));
            assertEquals("EPHEMERIS_STALE", engine.diagnostics().status);
            assertEquals(0, engine.diagnostics().matchedEphemerides);
            assertTrue(engine.diagnostics().staleEphemerides >= 5);
            assertNull("RINEX carries a full GPS week: 1024-week rollover repair is illegal for this file",
                    solve(engine, fixture, rows(fixture), 1024));
            assertEquals("EPHEMERIS_STALE", engine.diagnostics().status);
            assertNotNull("A rejected epoch must not corrupt valid imported ephemerides",
                    solve(engine, fixture, rows(fixture), 0));
        } finally { removeOwnFixture(navigation); }
    }

    @Test public void invalidImportPreservesWorkingNavigationAndDuplicateSatellitesCannotSolve() throws Exception {
        JSONObject fixture = fixture();
        File navigation = materializeNavigation();
        File invalid = File.createTempFile("rg8-archival-invalid-", ".nav", target().getCacheDir());
        try (FileOutputStream stream = new FileOutputStream(invalid)) {
            stream.write("Not a RINEX navigation file\n".getBytes(StandardCharsets.US_ASCII));
        }
        try (NativeRtkLib engine = new NativeRtkLib()) {
            assertTrue(engine.importNavigation(navigation.getAbsolutePath()) > 0);
            double[] before = solve(engine, fixture, rows(fixture), 0);
            assertNotNull(before);
            assertTrue("Malformed imports must fail", engine.importNavigation(invalid.getAbsolutePath()) < 0);
            assertArrayEquals("An invalid replacement must not destroy accepted navigation",
                    before, solve(engine, fixture, rows(fixture), 0), 1e-7);
            double[] original = rows(fixture), repeatedSatellite = new double[original.length];
            for (int i = 0; i < repeatedSatellite.length; i += 5)
                System.arraycopy(original, 0, repeatedSatellite, i, 5);
            assertNull("Repeated rows of one satellite are not independent observations",
                    solve(engine, fixture, repeatedSatellite, 0));
            assertEquals("INSUFFICIENT_OBSERVATIONS", engine.diagnostics().status);
            assertTrue(engine.diagnostics().validObservations < 5);
        } finally { removeOwnFixture(navigation); removeOwnFixture(invalid); }
    }

    private static double[] solve(NativeRtkLib engine, JSONObject fixture, double[] rows, int weekOffset) throws Exception {
        return engine.solve(fixture.getInt("gpsWeek") + weekOffset, fixture.getDouble("towSeconds"),
                rows, Double.NaN, Double.NaN, Double.NaN);
    }

    private static JSONObject fixture() throws Exception {
        return new JSONObject(new String(asset("observations.json"), StandardCharsets.UTF_8));
    }

    private static double[] rows(JSONObject fixture) throws Exception {
        JSONArray rows = fixture.getJSONArray("rows");
        double[] flattened = new double[rows.length() * 5];
        for (int i = 0; i < rows.length(); i++) {
            JSONArray row = rows.getJSONArray(i);
            for (int j = 0; j < 5; j++)
                flattened[i * 5 + j] = row.isNull(j) ? Double.NaN : row.getDouble(j);
        }
        return flattened;
    }

    private static File materializeNavigation() throws Exception {
        File result = File.createTempFile("rg8-archival-navigation-", ".nav", target().getCacheDir());
        try (FileOutputStream stream = new FileOutputStream(result)) {
            stream.write(asset("07590920.05n"));
        }
        return result;
    }

    private static Context target() {
        return InstrumentationRegistry.getInstrumentation().getTargetContext();
    }

    private static byte[] asset(String name) throws Exception {
        try (InputStream input = InstrumentationRegistry.getInstrumentation().getContext()
                .getAssets().open("gnss-replay/" + name);
             ByteArrayOutputStream result = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096]; int count;
            while ((count = input.read(buffer)) >= 0) result.write(buffer, 0, count);
            return result.toByteArray();
        }
    }

    private static double distanceToHeader(double[] llh, JSONArray header) throws Exception {
        double latitude = Math.toRadians(llh[0]), longitude = Math.toRadians(llh[1]);
        double e2 = 6.6943799901413165e-3;
        double n = 6378137.0 / Math.sqrt(1.0 - e2 * Math.sin(latitude) * Math.sin(latitude));
        double x = (n + llh[2]) * Math.cos(latitude) * Math.cos(longitude);
        double y = (n + llh[2]) * Math.cos(latitude) * Math.sin(longitude);
        double z = (n * (1.0 - e2) + llh[2]) * Math.sin(latitude);
        return Math.sqrt(Math.pow(x - header.getDouble(0), 2)
                + Math.pow(y - header.getDouble(1), 2) + Math.pow(z - header.getDouble(2), 2));
    }

    private static void logArchivalResult(String path, double[] solution, JSONObject fixture) throws Exception {
        JSONObject result = new JSONObject();
        result.put("scope", "ARCHIVAL_TEST_ONLY_NOT_LIVE_GPS_OR_PHONE_ACCURACY");
        result.put("path", path);
        result.put("gpsWeek", fixture.getInt("gpsWeek"));
        result.put("towSeconds", fixture.getDouble("towSeconds"));
        result.put("latitude", solution[0]); result.put("longitude", solution[1]);
        result.put("ellipsoidMeters", solution[2]);
        result.put("horizontalFormalSigmaMeters", solution[3]);
        result.put("verticalFormalSigmaMeters", solution[4]);
        result.put("satellites", (int) solution[5]);
        result.put("distanceToApproximateHeaderMeters", distanceToHeader(solution, fixture.getJSONArray("approx_ecef_m")));
        Log.i("RG8ReplayTest", result.toString());
    }

    private static void removeOwnFixture(File file) {
        assertTrue("Remove this test's own temporary archival input", !file.exists() || file.delete());
    }
}
