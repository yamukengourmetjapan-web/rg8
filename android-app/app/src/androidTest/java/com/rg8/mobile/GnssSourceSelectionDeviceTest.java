package com.rg8.mobile;

import android.location.Location;
import android.location.LocationManager;
import android.os.Bundle;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

/** Synthetic Location objects only: no providers, mock GPS, settings or engine singleton. */
@RunWith(AndroidJUnit4.class)
public final class GnssSourceSelectionDeviceTest {
    private static final long NOW=1_000_000_000_000L;
    private static final long ANDROID_EPOCH=NOW-400_000_000L,NATIVE_EPOCH=NOW-200_000_000L;
    private static final String NATIVE_STATUS="RTKLIB SPP · GPS L1";

    @Test public void observedLargeNativeUncertaintyKeepsWholeAndroidPositionAndMatchingStatus() {
        Location android=androidFix(4.390405f,3.229605f);
        Location nativeFix=nativeFix(28.0024f,150.0258f);
        GnssPositionEngine.SelectedPosition result=select(android,nativeFix);
        assertWholeFix(android,result.location);
        assertEquals("NATIVE_REPORTED_UNCERTAINTY_WORSE",result.reason);
        assertEquals(GnssPosition.SOURCE_ANDROID,GnssPosition.from(result.location).source);
        assertEquals("GNSS Android · RTKLIB estimasi H/V lebih besar",result.status);
        assertEquals(result.status,GnssPosition.from(result.location).status);
        assertNotSame(android,result.location);
        assertEquals("Android original",GnssPosition.from(android).status);
    }

    @Test public void betterBothNativeEstimatesKeepWholeNativePositionAndOriginalEpoch() {
        Location android=androidFix(5f,7f),nativeFix=nativeFix(2f,3f);
        GnssPositionEngine.SelectedPosition result=select(android,nativeFix);
        assertWholeFix(nativeFix,result.location);
        assertEquals("NATIVE_REPORTED_UNCERTAINTY_PREFERRED",result.reason);
        assertEquals(GnssPosition.SOURCE_RTKLIB,GnssPosition.from(result.location).source);
        assertEquals(NATIVE_STATUS,result.status);
        assertEquals(result.status,GnssPosition.from(result.location).status);
        assertNotSame(nativeFix,result.location);
    }

    @Test public void candidateMutationCannotChangeSelectedCoordinatesStatusOrEvidenceScalars() {
        Location android=androidFix(5f,7f),nativeFix=nativeFix(2f,3f);
        Location expected=new Location(nativeFix);
        GnssPositionEngine.SelectedPosition result=select(android,nativeFix);
        for(Location input:new Location[]{android,nativeFix}){
            input.setLatitude(0);input.setLongitude(0);input.setAltitude(999);
            input.setElapsedRealtimeNanos(1);input.setTime(1);
            input.setAccuracy(999);input.setVerticalAccuracyMeters(999);
            input.getExtras().putString("rg8.gnss.source","changed");
            input.getExtras().putString("rg8.gnss.status","changed");
        }
        assertWholeFix(expected,result.location);
        assertEquals(GnssPosition.SOURCE_RTKLIB,GnssPosition.from(result.location).source);
        assertEquals(NATIVE_STATUS,result.status);
        assertEquals(result.status,GnssPosition.from(result.location).status);
        assertEquals(ANDROID_EPOCH,result.androidEpochNanos);
        assertEquals(NATIVE_EPOCH,result.nativeEpochNanos);
        assertEquals(5,result.androidH,0);assertEquals(7,result.androidV,0);
        assertEquals(2,result.nativeH,0);assertEquals(3,result.nativeV,0);
    }

    @Test public void missingZeroNegativeAndNonfiniteNativeUncertaintyCannotReplaceAndroid() {
        Location android=androidFix(5f,7f);
        Float[][] quality={{null,3f},{2f,null},{0f,3f},{2f,0f},{-1f,3f},{2f,-1f},
                {Float.NaN,3f},{2f,Float.NaN},{Float.POSITIVE_INFINITY,3f},{2f,Float.POSITIVE_INFINITY}};
        for(Float[] pair:quality){
            GnssPositionEngine.SelectedPosition result=select(android,nativeFix(pair[0],pair[1]));
            assertWholeFix(android,result.location);
            assertEquals("NATIVE_QUALITY_UNAVAILABLE",result.reason);
            assertEquals(GnssPosition.SOURCE_ANDROID,GnssPosition.from(result.location).source);
            assertEquals("GNSS Android · RTKLIB estimasi H/V belum valid",result.status);
            assertEquals(result.status,GnssPosition.from(result.location).status);
        }
    }

    @Test public void androidMissingAltitudeSelectsWholeNativeFixWithoutMixingCoordinates() {
        Location android=androidFix(1f,1f),nativeFix=nativeFix(2f,3f);
        android.removeAltitude();
        GnssPositionEngine.SelectedPosition result=select(android,nativeFix);
        assertWholeFix(nativeFix,result.location);
        assertEquals("ANDROID_ALTITUDE_UNAVAILABLE",result.reason);
        assertEquals(GnssPosition.SOURCE_RTKLIB,GnssPosition.from(result.location).source);
        assertEquals(result.status,GnssPosition.from(result.location).status);
        assertFalse("Selection must not fill or mutate the Android input",android.hasAltitude());
    }

    @Test public void staleNativeFixCannotBeMadeCurrentBySelection() {
        Location android=androidFix(5f,7f),nativeFix=nativeFix(1f,1f);
        long originalNativeEpoch=NOW-GnssEpochBuilder.RTKLIB_MAX_AGE_NANOS-1;
        nativeFix.setElapsedRealtimeNanos(originalNativeEpoch);
        GnssPositionEngine.SelectedPosition result=select(android,nativeFix);
        assertWholeFix(android,result.location);
        assertEquals("ANDROID_ONLY_CURRENT",result.reason);
        assertEquals(originalNativeEpoch,result.nativeEpochNanos);
        assertEquals(originalNativeEpoch,nativeFix.getElapsedRealtimeNanos());
        assertEquals(result.status,GnssPosition.from(result.location).status);
    }

    private static GnssPositionEngine.SelectedPosition select(Location android,Location nativeFix){
        return GnssPositionEngine.selectPosition(NOW,android,nativeFix,"menunggu data satelit","Mencari GNSS…");
    }
    private static Location androidFix(Float h,Float v){
        return fix(-1.1501,116.5801,84.75,ANDROID_EPOCH,1_794_793_300_400L,h,v,
                GnssPosition.SOURCE_ANDROID,"Android original");
    }
    private static Location nativeFix(Float h,Float v){
        return fix(-1.1512,116.5823,92.25,NATIVE_EPOCH,1_794_793_300_600L,h,v,
                GnssPosition.SOURCE_RTKLIB,NATIVE_STATUS);
    }
    private static Location fix(double lat,double lon,double z,long epoch,long utc,Float h,Float v,String source,String status){
        Location value=new Location(LocationManager.GPS_PROVIDER);
        value.setLatitude(lat);value.setLongitude(lon);value.setAltitude(z);
        value.setElapsedRealtimeNanos(epoch);value.setTime(utc);
        if(h!=null)value.setAccuracy(h);if(v!=null)value.setVerticalAccuracyMeters(v);
        Bundle extras=new Bundle();extras.putString("rg8.gnss.source",source);extras.putString("rg8.gnss.status",status);
        value.setExtras(extras);return value;
    }
    private static void assertWholeFix(Location expected,Location actual){
        assertNotNull(actual);
        assertEquals(expected.getProvider(),actual.getProvider());
        assertEquals(expected.getLatitude(),actual.getLatitude(),0);
        assertEquals(expected.getLongitude(),actual.getLongitude(),0);
        assertEquals(expected.hasAltitude(),actual.hasAltitude());
        if(expected.hasAltitude())assertEquals(expected.getAltitude(),actual.getAltitude(),0);
        assertEquals(expected.getElapsedRealtimeNanos(),actual.getElapsedRealtimeNanos());
        assertEquals(expected.getTime(),actual.getTime());
        assertEquals(expected.hasAccuracy(),actual.hasAccuracy());
        if(expected.hasAccuracy())assertEquals(expected.getAccuracy(),actual.getAccuracy(),0);
        assertEquals(expected.hasVerticalAccuracy(),actual.hasVerticalAccuracy());
        if(expected.hasVerticalAccuracy())assertEquals(expected.getVerticalAccuracyMeters(),actual.getVerticalAccuracyMeters(),0);
    }
}
