package com.rg8.mobile;

import android.content.Context;
import android.location.Location;
import android.location.LocationManager;
import android.os.Bundle;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.json.JSONObject;
import java.io.File;
import static org.junit.Assert.*;
import static org.junit.Assume.*;

/** Read-only diagnostic of the user's already active map. No GPS or dataset mutation. */
@RunWith(AndroidJUnit4.class)
public final class ActiveMapDiagnosticTest {
    @Test public void activeMapRendersAndProjectsWithoutChangingProject() throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        com.tom_roush.pdfbox.android.PDFBoxResourceLoader.init(context);
        ProjectStore store = new ProjectStore(context);
        JSONObject record = store.input("ortho");
        assumeNotNull(record);
        String before = store.snapshot().toString();
        File file = new File(store.datasetDirectory("ortho"), record.getString("fileName"));
        long bytes = file.length();
        OrthoRaster.Result raster = OrthoRaster.decode(file);
        try {
            OrthoReference reference = OrthoReference.read(file, raster.sourceWidth, raster.sourceHeight);
            assertTrue(raster.bitmap.getWidth() > 0);
            assertTrue(reference.epsg > 0);
            Bundle result = new Bundle();
            result.putString("map_crs", reference.description());
            result.putString("preview", raster.bitmap.getWidth() + "x" + raster.bitmap.getHeight());
            LocationManager manager = (LocationManager) context.getSystemService(Context.LOCATION_SERVICE);
            try {
                Location gps = manager.getLastKnownLocation(LocationManager.GPS_PROVIDER);
                if (gps != null) {
                    double[] pixel = reference.gpsToPixel(gps.getLatitude(), gps.getLongitude());
                    assertTrue(Double.isFinite(pixel[0]) && Double.isFinite(pixel[1]));
                    result.putString("gps_inside_map", String.valueOf(reference.containsGps(gps.getLatitude(), gps.getLongitude())));
                    result.putString("gps_age_seconds", String.valueOf(Math.max(0L,
                            (android.os.SystemClock.elapsedRealtimeNanos()-gps.getElapsedRealtimeNanos())/1_000_000_000L)));
                } else result.putString("gps", "No cached fix");
            } catch (SecurityException missingPermission) {
                result.putString("gps", "Location permission absent");
            }
            InstrumentationRegistry.getInstrumentation().sendStatus(2, result);
        } finally { raster.bitmap.recycle(); }
        assertEquals(bytes, file.length());
        assertEquals(before, new ProjectStore(context).snapshot().toString());
    }
}
