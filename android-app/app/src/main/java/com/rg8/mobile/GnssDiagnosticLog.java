package com.rg8.mobile;

import android.content.Context;
import android.location.GnssClock;
import android.location.GnssMeasurement;
import android.location.GnssMeasurementsEvent;
import android.location.GnssNavigationMessage;
import android.location.Location;
import android.os.Build;
import android.os.SystemClock;
import android.util.Base64;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Private, bounded replay evidence. Only the engine worker writes or snapshots this log. */
final class GnssDiagnosticLog {
    private static final long LIMIT = 4L * 1024 * 1024;
    private static final int FILES = 4;
    private final File folder;
    private BufferedWriter writer;
    private long bytes, lastFlush;
    private String error = "";

    GnssDiagnosticLog(Context context) {
        folder = new File(context.getFilesDir(), "gnss-diagnostics");
    }
    String error() { return error; }
    private File part(int n) { return new File(folder, "events-" + n + ".jsonl"); }
    void event(String type, JSONObject value) {
        try {
            if (!folder.isDirectory() && !folder.mkdirs()) throw new IOException("diagnostic directory");
            if (writer == null) {
                bytes = part(0).length();
                writer = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(part(0), true), StandardCharsets.UTF_8));
            }
            if (bytes >= LIMIT) rotate();
            JSONObject record = new JSONObject();
            put(record,"schema",1); put(record,"type",type);
            put(record,"wallTimeMillis",System.currentTimeMillis());
            put(record,"elapsedRealtimeNanos",SystemClock.elapsedRealtimeNanos());
            put(record,"data",value);
            String line = record.toString() + "\n";
            writer.write(line); bytes += line.getBytes(StandardCharsets.UTF_8).length;
            if (SystemClock.elapsedRealtime() - lastFlush >= 1000) flush();
            error = "";
        } catch (Exception failure) { error = "Rekaman diagnosis belum dapat ditulis."; close(); }
    }
    void simple(String type, String message) { JSONObject j = new JSONObject(); put(j,"message",message); event(type,j); }
    void start(JSONObject capabilities) {
        JSONObject j = new JSONObject();
        put(j,"manufacturer",Build.MANUFACTURER); put(j,"model",Build.MODEL);
        put(j,"androidApi",Build.VERSION.SDK_INT); put(j,"engine",NativeRtkLib.VERSION);
        put(j,"commit",NativeRtkLib.COMMIT); put(j,"capabilities",capabilities);
        put(j,"observationSchema",2); put(j,"supportedCodeSignals","GPS L1 C/A; Galileo E1 B/C/X");
        put(j,"pseudorangeSigmaModel","transmit-time sigma added to existing elevation/CN0, orbit and atmosphere variance");
        put(j,"stationaryPolicy","10s motion qualification; >=30s and >=20 fixes; 60s bounded per-source window; no uncertainty reduction");
        put(j,"rawDataIsNotSurveyTruth",true);
        event("session",j);
    }
    void raw(GnssMeasurementsEvent event) {
        GnssClock c = event.getClock(); JSONObject j=new JSONObject(), clock=new JSONObject();
        put(clock,"timeNanos",c.getTimeNanos());
        put(clock,"fullBiasNanos",c.hasFullBiasNanos()?c.getFullBiasNanos():null);
        put(clock,"biasNanos",c.hasBiasNanos()?c.getBiasNanos():null);
        put(clock,"biasUncertaintyNanos",c.hasBiasUncertaintyNanos()?c.getBiasUncertaintyNanos():null);
        put(clock,"timeUncertaintyNanos",c.hasTimeUncertaintyNanos()?c.getTimeUncertaintyNanos():null);
        put(clock,"driftNanosPerSecond",c.hasDriftNanosPerSecond()?c.getDriftNanosPerSecond():null);
        put(clock,"discontinuity",c.getHardwareClockDiscontinuityCount());
        put(clock,"leapSecond",c.hasLeapSecond()?c.getLeapSecond():null);
        if(Build.VERSION.SDK_INT>=29) put(clock,"elapsedRealtimeNanos",c.hasElapsedRealtimeNanos()?c.getElapsedRealtimeNanos():null);
        put(j,"clock",clock);
        if(Build.VERSION.SDK_INT>=34) put(j,"fullTracking",event.hasIsFullTracking()?event.isFullTracking():null);
        JSONArray rows=new JSONArray();
        for(GnssMeasurement m:event.getMeasurements()) {
            JSONObject r=new JSONObject();
            put(r,"svid",m.getSvid()); put(r,"constellation",m.getConstellationType());
            put(r,"frequencyHz",m.hasCarrierFrequencyHz()?m.getCarrierFrequencyHz():null);
            if(Build.VERSION.SDK_INT>=29) put(r,"codeType",m.getCodeType());
            put(r,"state",m.getState()); put(r,"receivedSvTimeNanos",m.getReceivedSvTimeNanos());
            put(r,"receivedSvTimeUncertaintyNanos",m.getReceivedSvTimeUncertaintyNanos());
            put(r,"timeOffsetNanos",m.getTimeOffsetNanos()); put(r,"cn0DbHz",m.getCn0DbHz());
            put(r,"pseudorangeRateMetersPerSecond",m.getPseudorangeRateMetersPerSecond());
            put(r,"pseudorangeRateUncertaintyMetersPerSecond",m.getPseudorangeRateUncertaintyMetersPerSecond());
            put(r,"adrMeters",m.getAccumulatedDeltaRangeMeters()); put(r,"adrState",m.getAccumulatedDeltaRangeState());
            put(r,"adrUncertaintyMeters",m.getAccumulatedDeltaRangeUncertaintyMeters());
            put(r,"multipathIndicator",m.getMultipathIndicator()); rows.put(r);
        }
        put(j,"measurements",rows); this.event("raw",j);
    }
    void navigation(GnssNavigationMessage m, boolean accepted, String reason) {
        JSONObject j=new JSONObject(); put(j,"svid",m.getSvid()); put(j,"type",m.getType());
        put(j,"submessageId",m.getSubmessageId()); put(j,"messageId",m.getMessageId());
        put(j,"status",m.getStatus()); put(j,"accepted",accepted); put(j,"reason",reason);
        byte[] data=m.getData(); put(j,"dataBase64",data==null?null:Base64.encodeToString(data,Base64.NO_WRAP));
        event("navigation",j);
    }
    void fix(String type, Location location) {
        if(location==null)return;
        JSONObject j=new JSONObject(); put(j,"latitude",location.getLatitude()); put(j,"longitude",location.getLongitude());
        put(j,"ellipsoidMeters",location.hasAltitude()?location.getAltitude():null);
        put(j,"horizontalUncertainty",location.hasAccuracy()?location.getAccuracy():null);
        put(j,"verticalUncertainty",location.hasVerticalAccuracy()?location.getVerticalAccuracyMeters():null);
        put(j,"fixElapsedNanos",location.getElapsedRealtimeNanos()); put(j,"fixUtcMillis",location.getTime());
        put(j,"speedMetersPerSecond",location.hasSpeed()?location.getSpeed():null);
        put(j,"speedUncertaintyMetersPerSecond",location.hasSpeedAccuracy()?location.getSpeedAccuracyMetersPerSecond():null);
        GnssPosition position=GnssPosition.from(location);
        put(j,"source",position.source);put(j,"displayedZ",position.displayedZ);put(j,"geoidN",position.geoidN);
        put(j,"datum",position.datum);put(j,"stationaryAveraged",position.stationaryAveraged);
        put(j,"stationarySamples",position.stationarySamples);
        put(j,"stationaryStartNanos",position.stationaryStartNanos);put(j,"stationaryEndNanos",position.stationaryEndNanos);
        event(type,j);
    }
    void flush() throws IOException { if(writer!=null)writer.flush(); lastFlush=SystemClock.elapsedRealtime(); }
    void close() { if(writer!=null)try{writer.close();}catch(IOException ignored){} writer=null; }
    private void rotate() throws IOException {
        close();
        if(part(FILES-1).exists()&&!part(FILES-1).delete())throw new IOException("diagnostic rotation");
        for(int i=FILES-2;i>=0;i--)if(part(i).exists()&&!part(i).renameTo(part(i+1)))throw new IOException("diagnostic rotation");
        writer=new BufferedWriter(new OutputStreamWriter(new FileOutputStream(part(0)),StandardCharsets.UTF_8));bytes=0;
    }
    File snapshot(Context context, JSONObject state, File navigationFile) throws IOException {
        flush(); File target=File.createTempFile("RG8_GNSS_diagnosis_", ".zip",context.getCacheDir());
        try(ZipOutputStream zip=new ZipOutputStream(new FileOutputStream(target))) {
            zip.putNextEntry(new ZipEntry("status.json"));zip.write(state.toString().getBytes(StandardCharsets.UTF_8));zip.closeEntry();
            String readme="RG8 GNSS diagnostic schema 1\nLocal observations; not survey accuracy validation.\n"
                +"raw contains the original receiver clock and all signals before filtering.\n"
                +"epoch contains GPS L1/Galileo E1 code observations after filtering and rejection counts.\n"
                +"navigation contains original Android bytes plus acceptance status.\n"
                +"android/native contain independent whole solutions at their original epochs.\n"
                +"stationary_processing records automatic motion gating and per-source window decisions.\n"
                +"stationary_solution contains processed whole XYZ; timestamp denotes the end of its explicitly recorded window.\n"
                +"Raw android/native records remain unaveraged. Source choice uses raw uncertainty; averaging never improves the score by reducing uncertainty.\n"
                +"Logs rotate: events-0 is newest; at most four approximately 4 MiB files.\n"
                +"Missing old records are not proof that a callback never occurred.\n"
                +"navigation.nav is the exact loaded broadcast file identified by navigationSha256; it may be stale.\n"
                +"Native counters describe the last calculation, identified by lastSolverEpochNanos.\n"
                +"selection records the chosen whole fix and reported H/V guard; SOLVED alone does not mean selected.\n"
                +"This guard compares estimates, not measured survey errors or calibrated confidence levels.\n"
                +"Coordinates are private location data; share only with the intended survey/diagnostic team.\n";
            zip.putNextEntry(new ZipEntry("README.txt"));zip.write(readme.getBytes(StandardCharsets.UTF_8));zip.closeEntry();
            for(int i=FILES-1;i>=0;i--)if(part(i).isFile())add(zip,part(i),part(i).getName());
            if(navigationFile!=null&&navigationFile.isFile())add(zip,navigationFile,"navigation.nav");
        } catch(IOException failure){target.delete();throw failure;}
        return target;
    }
    private static void add(ZipOutputStream zip,File source,String name)throws IOException {
        zip.putNextEntry(new ZipEntry(name));try(InputStream in=new FileInputStream(source)){
            byte[] b=new byte[16384];int n;while((n=in.read(b))!=-1)zip.write(b,0,n);
        }zip.closeEntry();
    }
    static void put(JSONObject j,String key,Object value) {
        try {
            if(value instanceof Double&&!Double.isFinite((Double)value))value=null;
            if(value instanceof Float&&!Float.isFinite((Float)value))value=null;
            j.put(key,value==null?JSONObject.NULL:value);
        } catch(Exception ignored) { }
    }
}
