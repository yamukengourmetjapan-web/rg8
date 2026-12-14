package com.rg8.mobile;

import android.location.Location;
import android.os.Build;
import android.os.Bundle;
import java.util.Locale;

/** Immutable metadata for the same selected fix used by the map. Model elevations remain separate. */
public final class GnssPosition {
    private static final String PREFIX = "rg8.gnss.";
    public static final String SOURCE_ANDROID = "ANDROID_GNSS", SOURCE_RTKLIB = "RTKLIB_SPP";
    public static final String DATUM_EGM96 = "EGM96", DATUM_ELLIPSOID = "WGS84_ELLIPSOID";
    public final String source, datum, status, accuracyKind, timestampProvenance, utcTimeProvenance;
    public final double displayedZ, ellipsoidZ, geoidN, horizontalAccuracyMeters, verticalAccuracyMeters;
    public final int satellites;
    public final long fixTimeMillis, elapsedRealtimeNanos;
    public final boolean stationaryAveraged;
    public final int stationarySamples;
    public final long stationaryStartNanos, stationaryEndNanos;

    private GnssPosition(Location fix) {
        Bundle extras = fix == null ? null : fix.getExtras();
        source = string(extras, "source", SOURCE_ANDROID);
        status = string(extras, "status", "GNSS Android");
        accuracyKind = string(extras, "accuracyKind", "ANDROID_ESTIMATE_68_PERCENT");
        timestampProvenance = string(extras, "timestampProvenance", "ANDROID_LOCATION_ELAPSED_REALTIME");
        utcTimeProvenance = string(extras, "utcTimeProvenance", "ANDROID_LOCATION");
        stationaryAveraged=extras!=null&&extras.getBoolean(PREFIX+"stationaryAveraged",false);
        stationarySamples=extras==null?0:extras.getInt(PREFIX+"stationarySamples",0);
        stationaryStartNanos=extras==null?0:extras.getLong(PREFIX+"stationaryStartNanos",0);
        stationaryEndNanos=extras==null?0:extras.getLong(PREFIX+"stationaryEndNanos",0);
        ellipsoidZ = fix != null && fix.hasAltitude() && Double.isFinite(fix.getAltitude())
                ? fix.getAltitude() : Double.NaN;
        geoidN = extras == null ? Double.NaN : extras.getDouble(PREFIX + "geoidN", Double.NaN);
        if (Double.isFinite(ellipsoidZ) && Double.isFinite(geoidN)) {
            displayedZ = ellipsoidZ - geoidN;
            datum = DATUM_EGM96;
        } else {
            displayedZ = ellipsoidZ;
            datum = Double.isFinite(ellipsoidZ) ? DATUM_ELLIPSOID : "UNAVAILABLE";
        }
        horizontalAccuracyMeters = fix != null && fix.hasAccuracy() && Float.isFinite(fix.getAccuracy()) && fix.getAccuracy() >= 0
                ? fix.getAccuracy() : Double.NaN;
        verticalAccuracyMeters = fix != null && fix.hasVerticalAccuracy() && Float.isFinite(fix.getVerticalAccuracyMeters())
                && fix.getVerticalAccuracyMeters() >= 0 ? fix.getVerticalAccuracyMeters() : Double.NaN;
        satellites = extras == null ? 0 : extras.getInt(PREFIX + "satellites", 0);
        fixTimeMillis = fix == null ? 0 : fix.getTime();
        elapsedRealtimeNanos = fix == null ? 0 : fix.getElapsedRealtimeNanos();
    }

    public static GnssPosition from(Location fix) { return new GnssPosition(fix == null ? null : new Location(fix)); }

    static Location decorate(Location sourceFix, String source, String status, int satellites) {
        return decorate(sourceFix, source, status, satellites, "ANDROID_LOCATION_ELAPSED_REALTIME", "ANDROID_LOCATION");
    }

    static Location decorate(Location sourceFix, String source, String status, int satellites,
                             String timestampProvenance, String utcTimeProvenance) {
        Location fix = new Location(sourceFix);
        if (fix.hasAltitude() && !Double.isFinite(fix.getAltitude())) fix.removeAltitude();
        if (fix.hasAccuracy() && (!Float.isFinite(fix.getAccuracy()) || fix.getAccuracy() < 0)) fix.removeAccuracy();
        // Older Location APIs cannot clear the presence bit; from() still sanitizes the value.
        if (Build.VERSION.SDK_INT >= 33 && fix.hasVerticalAccuracy()
                && (!Float.isFinite(fix.getVerticalAccuracyMeters()) || fix.getVerticalAccuracyMeters() < 0))
            fix.removeVerticalAccuracy();
        Bundle extras = fix.getExtras() == null ? new Bundle() : new Bundle(fix.getExtras());
        extras.putString(PREFIX + "source", source);
        extras.putString(PREFIX + "status", status);
        extras.putString(PREFIX + "accuracyKind", SOURCE_RTKLIB.equals(source)
                ? "RTKLIB_FORMAL_HORIZONTAL_DRMS_VERTICAL_1SIGMA" : "ANDROID_ESTIMATE_68_PERCENT");
        extras.putString(PREFIX + "timestampProvenance", timestampProvenance);
        extras.putString(PREFIX + "utcTimeProvenance", utcTimeProvenance);
        extras.putInt(PREFIX + "satellites", Math.max(0, satellites));
        double geoid = Double.NaN;
        if (fix.hasAltitude() && Double.isFinite(fix.getAltitude()) && NativeRtkLib.available()) {
            try { geoid = NativeRtkLib.geoidSeparation(fix.getLatitude(), fix.getLongitude()); }
            catch (RuntimeException | LinkageError unavailable) { geoid = Double.NaN; }
        }
        extras.putDouble(PREFIX + "geoidN", geoid);
        fix.setExtras(extras);
        return fix;
    }

    static Location withStatus(Location sourceFix, String status) {
        Location fix = new Location(sourceFix);
        Bundle extras = fix.getExtras() == null ? new Bundle() : new Bundle(fix.getExtras());
        extras.putString(PREFIX + "status", status);
        fix.setExtras(extras);
        return fix;
    }

    static Location stationaryAverage(Location raw,GnssStationaryFilter.Result result){
        GnssPosition original=from(raw);
        Location averaged=new Location(raw);
        averaged.setLatitude(result.latitude);averaged.setLongitude(result.longitude);
        averaged.setAltitude(result.ellipsoidZ);
        averaged.setAccuracy((float)result.horizontalMeters);
        averaged.setVerticalAccuracyMeters((float)result.verticalMeters);
        if(Build.VERSION.SDK_INT>=34){averaged.removeMslAltitude();averaged.removeMslAltitudeAccuracy();}
        averaged=decorate(averaged,original.source,original.status,original.satellites,
                "STATIONARY_WINDOW_END_"+original.timestampProvenance,original.utcTimeProvenance);
        Bundle extras=new Bundle(averaged.getExtras());
        extras.putBoolean(PREFIX+"stationaryAveraged",true);
        extras.putInt(PREFIX+"stationarySamples",result.inliers);
        extras.putLong(PREFIX+"stationaryStartNanos",result.startNanos);
        extras.putLong(PREFIX+"stationaryEndNanos",result.endNanos);
        extras.putString(PREFIX+"accuracyKind","STATIONARY_SOURCE_ENVELOPE_NOT_CALIBRATED");
        averaged.setExtras(extras);
        return averaged;
    }

    public String sourceLabel() { return SOURCE_RTKLIB.equals(source) ? "RTKLIB SPP" : "GNSS Android"; }
    public String datumLabel() {
        return DATUM_EGM96.equals(datum) ? "Z estimasi EGM96"
                : DATUM_ELLIPSOID.equals(datum) ? "Z elipsoid WGS 84" : "Elevasi belum tersedia";
    }
    public String metadataText() {
        return "Sumber posisi: " + source + "\nStatus: " + status + "\nDatum Z tampil: " + datum
                + "\nZ tampil (m): " + number(displayedZ) + "\nTinggi elipsoid WGS84 (m): " + number(ellipsoidZ)
                + "\nUndulasi EGM96 (m): " + number(geoidN)
                + "\nAkurasi horizontal sumber (m): " + number(horizontalAccuracyMeters)
                + "\nKetidakpastian vertikal elipsoid sumber (m): " + number(verticalAccuracyMeters)
                + "\nJenis estimasi ketidakpastian: " + accuracyKind + "\nSatelit solusi: " + satellites
                + "\nWaktu fix UTC epoch ms: " + fixTimeMillis + "\nWaktu monotonic fix ns: " + elapsedRealtimeNanos
                + "\nSumber waktu monotonic: " + timestampProvenance + "\nSumber waktu UTC: " + utcTimeProvenance
                + (stationaryAveraged?"\nPengolahan diam: "+stationarySamples+" sampel; rentang "
                    +number((stationaryEndNanos-stationaryStartNanos)*1e-9)+" detik."
                    +"\nWaktu fix adalah akhir rentang; XYZ merupakan rata-rata satu sumber."
                    +"\nEstimasi ketidakpastian tidak dikurangi karena perataan.":"")
                + "\nEGM96 internal RTKLIB adalah grid global 1 derajat; datum proyek belum dicocokkan."
                + "\nKetidakpastian tidak mencakup galat geoid, tinggi antena/casing, atau datum proyek."
                + "\nKoreksi tinggi antena ke tanah belum diterapkan; hasil belum tervalidasi survei."
                + "\nRTKLIB SPP mendukung kode GPS L1/Galileo E1 dan ephemeris siaran; bukan solusi RTK fixed.";
    }
    private static String string(Bundle data, String key, String fallback) {
        return data == null ? fallback : data.getString(PREFIX + key, fallback);
    }
    private static String number(double value) { return Double.isFinite(value) ? String.format(Locale.ROOT, "%.6f", value) : "Tidak tersedia"; }
}
