package com.rg8.mobile;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.location.Location;
import android.location.LocationManager;
import android.os.Bundle;
import android.os.SystemClock;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.junit.Assert.*;

/** JNI, Android Location/Bundle and export smoke checks; never requests or changes a GPS fix. */
@RunWith(AndroidJUnit4.class)
public final class GnssIntegrationDeviceTest {
    @Test public void packagedNativeEngineLoadsAndEmptyNavigationCannotSolve() {
        assertTrue("Native RTKLIB must be packaged for the running ABI", NativeRtkLib.available());
        try (NativeRtkLib nativeEngine = new NativeRtkLib()) {
            assertEquals(0, nativeEngine.ephemerisCount());
            assertNull("No fabricated solution without observations/navigation", nativeEngine.solve(
                    2400, 123456, new double[0], -1.15, 116.58, 80));
        }
    }

    @Test public void geoidMatchesPinnedGridAndRejectsInvalidCoordinates() {
        assertTrue(NativeRtkLib.available());
        // Independently parsed embedded EGM96 grid values, not surveyed site heights.
        assertEquals(17.16200065612793, NativeRtkLib.geoidSeparation(0, 0), 1e-5);
        assertEquals(-59.301998138427734, NativeRtkLib.geoidSeparation(45, 90), 1e-5);
        double separation = NativeRtkLib.geoidSeparation(-1.15, 116.58);
        assertEquals(53.56312517547607, separation, 1e-5);
        assertTrue(Double.isNaN(NativeRtkLib.geoidSeparation(Double.NaN, 116.58)));
        assertTrue(Double.isNaN(NativeRtkLib.geoidSeparation(91, 116.58)));
        assertTrue(Double.isNaN(NativeRtkLib.geoidSeparation(0, 181)));
    }

    @Test public void sourceHeightAndEpochAreOneImmutableSnapshot() {
        Location raw = sample();
        Location selected = GnssPosition.decorate(raw, GnssPosition.SOURCE_RTKLIB, "RTKLIB SPP · GPS L1", 7);
        GnssPosition snapshot = GnssPosition.from(selected);
        assertEquals("RTKLIB_SPP", snapshot.source);
        assertEquals("RTKLIB_FORMAL_HORIZONTAL_DRMS_VERTICAL_1SIGMA", snapshot.accuracyKind);
        assertEquals("EGM96", snapshot.datum);
        assertEquals(84.75, snapshot.ellipsoidZ, 0);
        assertEquals(snapshot.ellipsoidZ - snapshot.geoidN, snapshot.displayedZ, 1e-12);
        assertEquals(raw.getTime(), snapshot.fixTimeMillis);
        assertEquals(raw.getElapsedRealtimeNanos(), snapshot.elapsedRealtimeNanos);
        assertEquals(7, snapshot.satellites);
        double originalZ = snapshot.displayedZ;
        raw.setAltitude(500);
        selected.setAltitude(900);
        Bundle changed = selected.getExtras();
        assertNotNull(changed);
        changed.putDouble("rg8.gnss.geoidN", 10);
        changed.putString("rg8.gnss.source", "ANDROID_GNSS");
        selected.setExtras(changed);
        assertEquals(originalZ, snapshot.displayedZ, 0);
        assertEquals(84.75, snapshot.ellipsoidZ, 0);
        assertEquals("RTKLIB_SPP", snapshot.source);
    }

    @Test public void missingAltitudeRemainsUnavailableAndFallbackIsLabelled() {
        Location fix = sample(); fix.removeAltitude(); fix.removeVerticalAccuracy();
        GnssPosition snapshot = GnssPosition.from(GnssPosition.decorate(fix,
                GnssPosition.SOURCE_ANDROID, "GNSS Android · RTKLIB menunggu data satelit", 0));
        assertEquals("ANDROID_GNSS", snapshot.source);
        assertEquals("ANDROID_ESTIMATE_68_PERCENT", snapshot.accuracyKind);
        assertEquals("UNAVAILABLE", snapshot.datum);
        assertTrue(Double.isNaN(snapshot.displayedZ));
        assertTrue(Double.isNaN(snapshot.ellipsoidZ));
        assertTrue(Double.isNaN(snapshot.geoidN));
        assertTrue(Double.isNaN(snapshot.verticalAccuracyMeters));
    }

    @Test public void stagedZipPreservesTheExactSavedPointForSurveyComparison() throws Exception {
        Context base = InstrumentationRegistry.getInstrumentation().getTargetContext();
        File isolated = new File(base.getCacheDir(), "gnss-export-test-" + UUID.randomUUID());
        assertTrue(isolated.mkdirs());
        Context context = new ContextWrapper(base) {
            @Override public Context getApplicationContext() { return this; }
            @Override public File getFilesDir() { return isolated; }
        };
        Location selected = GnssPosition.decorate(sample(), GnssPosition.SOURCE_RTKLIB, "RTKLIB SPP · GPS L1", 7);
        GnssPosition fix = GnssPosition.from(selected);
        GnssValidationRecord record = new GnssValidationRecord(32750, 500123.125, 9200123.375,
                fix.displayedZ, fix.ellipsoidZ, fix.geoidN, fix.datum, fix.source,
                fix.fixTimeMillis, fix.elapsedRealtimeNanos, System.currentTimeMillis(),
                fix.horizontalAccuracyMeters, fix.verticalAccuracyMeters, fix.satellites, fix.status,
                fix.timestampProvenance, fix.utcTimeProvenance);
        Intent intent = GnssValidationExportActivity.createIntent(context, record);
        assertNotNull(intent.getComponent());
        assertEquals(GnssValidationExportActivity.class.getName(), intent.getComponent().getClassName());
        String name = intent.getStringExtra("gnssRecordFile"); assertNotNull(name);
        File staged = new File(new File(context.getFilesDir(), "gnss-records"), name);
        try {
            assertTrue(staged.isFile());
            selected.setAltitude(999); selected.setLatitude(0); selected.setLongitude(0);
            // The explicit Activity intent survives ordinary Bundle restoration without live location.
            Bundle restored = new Bundle(intent.getExtras());
            assertEquals(name, restored.getString("gnssRecordFile"));
            Map<String,String> entries = entries(staged);
            assertEquals(2, entries.size());
            assertEquals(record.coordinateCsv(), entries.get("positions.csv"));
            assertEquals(record.metadataText(), entries.get("metadata.txt"));
            assertTrue(entries.get("positions.csv").contains("500123.125,9200123.375"));
            assertEquals(name, GnssValidationExportActivity.createIntent(context, record).getStringExtra("gnssRecordFile"));
        } finally {
            assertTrue("Remove this test's own staged record", !staged.exists() || staged.delete());
            assertTrue("Remove only the isolated test export folder", staged.getParentFile().delete());
            assertTrue("Remove only this test's unique cache folder", isolated.delete());
        }
    }

    private static Location sample() {
        Location fix = new Location(LocationManager.GPS_PROVIDER);
        fix.setLatitude(-1.15); fix.setLongitude(116.58); fix.setAltitude(84.75);
        fix.setAccuracy(3.25f); fix.setVerticalAccuracyMeters(5.5f);
        fix.setTime(1700000000123L); fix.setElapsedRealtimeNanos(SystemClock.elapsedRealtimeNanos());
        return fix;
    }

    private static Map<String,String> entries(File file) throws Exception {
        Map<String,String> result = new LinkedHashMap<>();
        try (ZipInputStream zip = new ZipInputStream(new FileInputStream(file), StandardCharsets.UTF_8)) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                ByteArrayOutputStream text = new ByteArrayOutputStream(); byte[] buffer = new byte[1024]; int count;
                while ((count = zip.read(buffer)) != -1) text.write(buffer, 0, count);
                result.put(entry.getName(), text.toString(StandardCharsets.UTF_8.name()));
            }
        }
        return result;
    }
}
