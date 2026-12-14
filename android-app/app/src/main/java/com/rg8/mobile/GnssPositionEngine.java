package com.rg8.mobile;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.location.GnssClock;
import android.location.GnssMeasurement;
import android.location.GnssMeasurementRequest;
import android.location.GnssMeasurementsEvent;
import android.location.GnssNavigationMessage;
import android.location.GnssStatus;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.File;
import android.net.Uri;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.LinkedHashSet;
import java.util.Set;

/** Shared foreground GNSS pipeline. Selected XYZ retains one source and explicit epoch/window provenance.
 * GPS L1 navigation comes from the receiver or a local NAV file; Galileo E1 uses imported I/NAV.
 * Unavailable raw/navigation data leaves an explicitly labelled Android GNSS fallback.
 */
public final class GnssPositionEngine {
    public interface Listener { void onPositionChanged(Location selected, String status); }
    public interface ExportCallback { void complete(File file, String error); }
    public interface NavigationCallback { void complete(int records, String error); }
    private static volatile GnssPositionEngine instance;
    private final Context context;
    private final LocationManager locations;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Handler worker;
    private final GnssDiagnosticLog diagnosticLog;
    private final GnssNavigationStore navigationStore;
    private final GnssStationaryProcessor stationary;
    private volatile String diagnosticState = "{}";
    private volatile int clientCount;
    private final ExecutorService importIo = Executors.newSingleThreadExecutor();
    private final AtomicBoolean importingNavigation = new AtomicBoolean();
    private final Set<Listener> clients = new LinkedHashSet<>(); // Main thread only.
    private volatile Location androidFix, nativeFix;
    private volatile String nativeReason = "menunggu data satelit", emptyStatus = "Mencari GNSS…";
    private volatile boolean running;
    private volatile long generation;
    private NativeRtkLib nativeEngine; // Worker thread only, navigation may survive a foreground handoff.
    private LocationListener locationCallback;
    private GnssMeasurementsEvent.Callback measurementCallback;
    private GnssNavigationMessage.Callback navigationCallback;
    private GnssStatus.Callback satelliteCallback;
    private boolean statusRegistered;
    private boolean measurementsRegistered, navigationRegistered;
    private boolean fullTrackingRequested;
    private boolean navigationUnsupported;
    private int lastClockDiscontinuity = Integer.MIN_VALUE;
    private long lastRawEpochNanos;
    private long lastSolverEpochNanos;
    private long startedNanos, lastRawCallbackNanos, lastStatusLogMillis;
    private int rawEpochs, rawInputs, validInputs, navCallbacks, navAccepted, navRejected;
    private int validGpsInputs, validGalileoInputs;
    private int visibleSatellites, receiverUsedSatellites;
    private String epochRejections = "", lastGate = "IDLE", navFileState = "";
    private JSONObject capabilities = new JSONObject();
    private long lastPublishedEpoch = Long.MIN_VALUE;
    private String lastPublishedStatus = "", lastPublishedSource = "";
    private String lastPublishedSelectionReason = "";
    private final Runnable stopIfUnused = this::scheduleStopIfUnused;
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (!running) return;
            if (!permissionGranted() || !providerEnabled()) {
                androidFix = null;
                nativeFix = null;
                stationary.reset();
                emptyStatus = permissionGranted() ? "Lokasi HP nonaktif" : "Izin lokasi presisi diperlukan";
            }
            else if (nativeEngine != null && SystemClock.elapsedRealtimeNanos() - Math.max(startedNanos,lastRawCallbackNanos) > 15_000_000_000L) {
                nativeReason = "pengamatan mentah belum diterima"; lastGate = "RAW_CALLBACK_MISSING";
            }
            stationary.tick(SystemClock.elapsedRealtimeNanos());
            refreshDiagnostics();
            publish();
            worker.postDelayed(this, 1000L);
        }
    };

    public static GnssPositionEngine get(Context context) {
        if (instance == null) synchronized (GnssPositionEngine.class) {
            if (instance == null) instance = new GnssPositionEngine(context.getApplicationContext());
        }
        return instance;
    }

    private GnssPositionEngine(Context context) {
        this.context = context;
        diagnosticLog = new GnssDiagnosticLog(context);
        navigationStore = new GnssNavigationStore(context);
        locations = (LocationManager) context.getSystemService(Context.LOCATION_SERVICE);
        HandlerThread thread = new HandlerThread("RG8-GNSS");
        thread.start();
        worker = new Handler(thread.getLooper());
        stationary=new GnssStationaryProcessor(context,worker,diagnosticLog,()->{refreshDiagnostics();publish();});
    }

    /** Register from any thread; callbacks are delivered on the Android main thread. */
    public void acquire(Listener listener) {
        if (listener == null) return;
        runMain(() -> {
            main.removeCallbacks(stopIfUnused);
            clients.add(listener);
            clientCount = clients.size();
            SelectedPosition initial=selectedCurrent();
            listener.onPositionChanged(initial.location, initial.status);
            worker.post(this::start);
        });
    }

    public void release(Listener listener) {
        runMain(() -> {
            clients.remove(listener);
            clientCount = clients.size();
            if (clients.isEmpty()) {
                main.removeCallbacks(stopIfUnused);
                // Preserve observations through map -> section Activity handoff, without background tracking.
                main.postDelayed(stopIfUnused, 1000L);
            }
        });
    }

    /** Defensive copy, with original timestamp. Calling this never makes a stale fix fresh. */
    public Location currentLocation() {
        return selectedCurrent().location;
    }

    public String status() {
        return selectedCurrent().status;
    }

    /** One read of each immutable candidate binds XYZ, status and decision to the same snapshot. */
    private SelectedPosition selectedCurrent() {
        if(!permissionGranted())return new SelectedPosition(null,"Izin lokasi presisi diperlukan","PERMISSION_MISSING",null,null);
        if(!providerEnabled())return new SelectedPosition(null,"Lokasi HP nonaktif","PROVIDER_DISABLED",null,null);
        long now=SystemClock.elapsedRealtimeNanos();
        Location android=androidFix,nativeResult=nativeFix;
        SelectedPosition raw=selectPosition(now,android,nativeResult,nativeReason,emptyStatus);
        Location processed=stationary.forSelection(raw.location,now);
        if(processed==raw.location)return raw;
        String text=raw.status+" · Rata-rata diam";
        return new SelectedPosition(GnssPosition.withStatus(processed,text),text,raw.reason,android,nativeResult);
    }
    static SelectedPosition selectPosition(long now,Location android,Location nativeResult,String nativeReason,String emptyStatus) {
        GnssSourcePolicy.Decision choice=GnssSourcePolicy.select(now,timeOf(android),
                android!=null&&android.hasAltitude()&&Double.isFinite(android.getAltitude()),
                horizontalOf(android),verticalOf(android),timeOf(nativeResult),horizontalOf(nativeResult),verticalOf(nativeResult));
        Location chosen=null;String text=emptyStatus;
        if(choice.source==GnssSourcePolicy.RTKLIB){chosen=new Location(nativeResult);text=GnssPosition.from(chosen).status;}
        else if(choice.source==GnssSourcePolicy.ANDROID){
            String reason=nativeReason;
            switch(choice.reason){
                case NATIVE_REPORTED_UNCERTAINTY_WORSE:reason="estimasi H/V lebih besar";break;
                case REPORTED_UNCERTAINTY_TIED:reason="estimasi H/V setara";break;
                case ANDROID_QUALITY_UNAVAILABLE:reason="perbandingan estimasi belum tersedia";break;
                case NATIVE_QUALITY_UNAVAILABLE:reason="estimasi H/V belum valid";break;
                case ANDROID_NEWER_EPOCH:reason="waktu solusi lebih lama";break;
                default:break;
            }
            text="GNSS Android · RTKLIB "+reason;
            chosen=GnssPosition.withStatus(android,text);
        }
        return new SelectedPosition(chosen,text,choice.reason.name(),android,nativeResult);
    }
    static final class SelectedPosition {
        final Location location;
        final String status,reason;
        final long androidEpochNanos,nativeEpochNanos;
        final double androidH,androidV,nativeH,nativeV;
        SelectedPosition(Location chosen,String status,String reason,Location android,Location nativeResult){
            location=chosen==null?null:new Location(chosen);this.status=status;this.reason=reason;
            androidEpochNanos=timeOf(android);nativeEpochNanos=timeOf(nativeResult);
            androidH=horizontalOf(android);androidV=verticalOf(android);nativeH=horizontalOf(nativeResult);nativeV=verticalOf(nativeResult);
        }
    }
    private static double horizontalOf(Location value){return value!=null&&value.hasAccuracy()?value.getAccuracy():Double.NaN;}
    private static double verticalOf(Location value){return value!=null&&value.hasVerticalAccuracy()?value.getVerticalAccuracyMeters():Double.NaN;}
    private static JSONObject selectionDetails(SelectedPosition choice) {
        JSONObject j=new JSONObject();
        GnssDiagnosticLog.put(j,"policy","REPORTED_UNCERTAINTY_GUARD_V1");
        GnssDiagnosticLog.put(j,"reason",choice.reason);
        GnssDiagnosticLog.put(j,"source",choice.location==null?"NONE":GnssPosition.from(choice.location).source);
        GnssDiagnosticLog.put(j,"selectedEpochNanos",timeOf(choice.location));
        GnssDiagnosticLog.put(j,"androidEpochNanos",choice.androidEpochNanos);GnssDiagnosticLog.put(j,"nativeEpochNanos",choice.nativeEpochNanos);
        GnssDiagnosticLog.put(j,"androidH",choice.androidH);GnssDiagnosticLog.put(j,"androidV",choice.androidV);
        GnssDiagnosticLog.put(j,"nativeH",choice.nativeH);GnssDiagnosticLog.put(j,"nativeV",choice.nativeV);
        GnssPosition position=GnssPosition.from(choice.location);
        GnssDiagnosticLog.put(j,"stationaryAveraged",position.stationaryAveraged);
        GnssDiagnosticLog.put(j,"stationarySamples",position.stationarySamples);
        GnssDiagnosticLog.put(j,"windowStartNanos",position.stationaryStartNanos);
        GnssDiagnosticLog.put(j,"windowEndNanos",position.stationaryEndNanos);
        GnssDiagnosticLog.put(j,"selectedH",position.horizontalAccuracyMeters);
        GnssDiagnosticLog.put(j,"selectedV",position.verticalAccuracyMeters);
        return j;
    }

    /** Immutable evidence snapshot; never invents observations or a device position. */
    public JSONObject diagnosticSnapshot() {
        try { return new JSONObject(diagnosticState); } catch(Exception invalid) { return new JSONObject(); }
    }
    public boolean importingNavigation() { return importingNavigation.get(); }
    public void importNavigation(Uri uri, NavigationCallback callback) {
        if(uri==null||!importingNavigation.compareAndSet(false,true)){
            if(callback!=null)main.post(()->callback.complete(0,"Impor navigasi masih berlangsung."));return;
        }
        importIo.execute(()->{
            try{
                navigationStore.install(context,uri);
                reloadNavigation((count,error)->{importingNavigation.set(false);if(callback!=null)callback.complete(count,error);});
            }catch(Exception|LinkageError failure){
                importingNavigation.set(false);
                String message=failure instanceof java.io.IOException?failure.getMessage():"Berkas navigasi belum dapat diproses.";
                if(callback!=null)main.post(()->callback.complete(0,message));
            }
        });
    }
    public void reloadNavigation(NavigationCallback callback) {
        worker.post(() -> {
            int records = 0; String error = null;
            try {
                ensureNative();
                if(nativeEngine==null)throw new IllegalStateException("RTKLIB belum tersedia pada perangkat.");
                records=navigationStore.loadInto(nativeEngine);
                if(records<=0)error="Data navigasi belum dapat dimuat.";
                navFileState=records>0?records+" rekaman GPS/Galileo; umur diperiksa saat pengamatan":"Berkas belum valid";
                diagnosticLog.simple("navigation_file",navFileState);
                nativeFix=null; nativeReason="memeriksa pengamatan dan navigasi";
                stationary.reset();
            }catch(RuntimeException|LinkageError failure){error="Data navigasi belum dapat diproses.";}
            refreshDiagnostics();publish(); final int count=records;final String message=error;
            if(callback!=null)main.post(()->callback.complete(count,message));
        });
    }
    public void exportDiagnostics(ExportCallback callback) {
        worker.post(() -> {
            File file=null;String error=null;
            try{refreshDiagnostics();file=diagnosticLog.snapshot(context,diagnosticSnapshot(),navigationStore.loadedFile());}
            catch(Exception failure){error="Rekaman diagnosis belum dapat disiapkan.";}
            final File result=file;final String message=error;
            main.post(()->callback.complete(result,message));
        });
    }

    private void ensureNative() {
        if(nativeEngine!=null&&!nativeEngine.isOpen()){nativeEngine.close();nativeEngine=null;}
        if(nativeEngine==null&&NativeRtkLib.available())nativeEngine=new NativeRtkLib();
    }

    private void start() {
        if (running) { publish(); return; }
        if (!permissionGranted() || locations == null) {
            emptyStatus = "Izin lokasi presisi diperlukan";
            publish();
            return;
        }
        running = true;
        stationary.start();
        startedNanos=SystemClock.elapsedRealtimeNanos();lastRawCallbackNanos=0;
        rawEpochs=rawInputs=validInputs=validGpsInputs=validGalileoInputs=navCallbacks=navAccepted=navRejected=0;
        visibleSatellites=receiverUsedSatellites=0;epochRejections="";lastGate="WAITING_RAW";
        final long token = ++generation;
        lastClockDiscontinuity = Integer.MIN_VALUE;
        lastRawEpochNanos = 0;
        navigationUnsupported = false;
        if (nativeEngine == null && NativeRtkLib.available()) {
            try { ensureNative(); }
            catch (RuntimeException | LinkageError unavailable) { nativeEngine = null; }
        }
        if (nativeEngine != null && !nativeEngine.isOpen()) { nativeEngine.close(); nativeEngine = null; }
        nativeReason = nativeEngine == null ? "tidak tersedia pada perangkat" : "menunggu data satelit";
        capabilities=new JSONObject();
        GnssDiagnosticLog.put(capabilities,"nativeLoaded",nativeEngine!=null);
        if(Build.VERSION.SDK_INT>=31)try{
            GnssDiagnosticLog.put(capabilities,"rawReported",locations.getGnssCapabilities().hasMeasurements());
            GnssDiagnosticLog.put(capabilities,"navigationReported",locations.getGnssCapabilities().hasNavigationMessages());
        }catch(RuntimeException unavailable){GnssDiagnosticLog.put(capabilities,"capabilityReadFailed",true);}
        // Capability flags are diagnostic evidence, not a substitute for actual callbacks.
        diagnosticLog.start(capabilities);
        if(nativeEngine!=null){
            int cached=navigationStore.loadInto(nativeEngine);
            navFileState=cached>0?cached+" rekaman GPS/Galileo; umur diperiksa saat pengamatan":cached<0?"Berkas navigasi belum valid":"Tanpa berkas navigasi tambahan";
            diagnosticLog.simple("navigation_file",navFileState);
        }
        emptyStatus = providerEnabled() ? "Mencari GNSS…" : "Lokasi HP nonaktif";
        locationCallback = new LocationListener() {
            @Override public void onLocationChanged(Location fix) {
                if (!active(token)) return;
                acceptAndroid(fix);
            }
            @Override public void onProviderEnabled(String provider) {
                if (active(token)) { emptyStatus = "Mencari GNSS…"; publish(); }
            }
            @Override public void onProviderDisabled(String provider) {
                if (!active(token)) return;
                androidFix = null; nativeFix = null;
                stationary.reset();
                emptyStatus = "Lokasi HP nonaktif";
                publish();
            }
            @Override public void onStatusChanged(String provider, int status, Bundle extras) { }
        };
        measurementCallback = new GnssMeasurementsEvent.Callback() {
            @Override public void onGnssMeasurementsReceived(GnssMeasurementsEvent event) {
                if (active(token)) acceptMeasurements(event);
            }
            @Override public void onStatusChanged(int status) {
                if (!active(token)) return;
                if (status == STATUS_NOT_SUPPORTED) nativeReason = "data mentah tidak didukung";
                else if (status == STATUS_LOCATION_DISABLED) {
                    nativeFix = null; nativeReason = "menunggu lokasi aktif";
                    stationary.reset();
                }
                diagnosticLog.simple("raw_callback_status",Integer.toString(status));
                publish();
            }
        };
        navigationCallback = new GnssNavigationMessage.Callback() {
            @Override public void onGnssNavigationMessageReceived(GnssNavigationMessage event) {
                if (!active(token) || nativeEngine == null) return;
                navCallbacks++;boolean accepted=false;String reason="";
                try {
                    if(event.getType()!=GnssNavigationMessage.TYPE_GPS_L1CA)reason="UNSUPPORTED_NAVIGATION_TYPE";
                    else if(event.getStatus()!=GnssNavigationMessage.STATUS_PARITY_PASSED&&event.getStatus()!=GnssNavigationMessage.STATUS_PARITY_REBUILT)reason="PARITY_NOT_VERIFIED";
                    else {accepted=nativeEngine.addGpsNavigation(event.getSvid(),event.getSubmessageId(),event.getData());reason=accepted?"FRAME_ACCEPTED":"FRAME_REJECTED";}
                } catch (RuntimeException | LinkageError invalid) {
                    reason="NATIVE_NAVIGATION_ERROR";
                    nativeReason = "data navigasi belum dapat dipakai";
                }
                if(accepted)navAccepted++;else navRejected++;
                diagnosticLog.navigation(event,accepted,reason);refreshDiagnostics();
            }
            @Override public void onStatusChanged(int status) {
                if (!active(token)) return;
                if (status == STATUS_NOT_SUPPORTED) {
                    navigationUnsupported = true;
                    nativeReason = "pesan navigasi tidak didukung HP";
                }
                diagnosticLog.simple("navigation_callback_status",Integer.toString(status));
                publish();
            }
        };
        satelliteCallback=new GnssStatus.Callback(){
            @Override public void onSatelliteStatusChanged(GnssStatus status){
                if(!active(token))return;
                visibleSatellites=status.getSatelliteCount();receiverUsedSatellites=0;
                JSONArray satellites=new JSONArray();
                for(int i=0;i<status.getSatelliteCount();i++){
                    if(status.usedInFix(i))receiverUsedSatellites++;
                    JSONObject item=new JSONObject();GnssDiagnosticLog.put(item,"svid",status.getSvid(i));
                    GnssDiagnosticLog.put(item,"constellation",status.getConstellationType(i));
                    GnssDiagnosticLog.put(item,"cn0DbHz",status.getCn0DbHz(i));
                    GnssDiagnosticLog.put(item,"elevationDegrees",status.getElevationDegrees(i));
                    GnssDiagnosticLog.put(item,"azimuthDegrees",status.getAzimuthDegrees(i));
                    GnssDiagnosticLog.put(item,"receiverHasEphemeris",status.hasEphemerisData(i));
                    GnssDiagnosticLog.put(item,"receiverUsedInFix",status.usedInFix(i));satellites.put(item);
                }
                if(SystemClock.elapsedRealtime()-lastStatusLogMillis>=5000){
                    JSONObject j=new JSONObject();GnssDiagnosticLog.put(j,"satellites",satellites);diagnosticLog.event("receiver_status",j);lastStatusLogMillis=SystemClock.elapsedRealtime();
                }
                refreshDiagnostics();
            }
        };
        try {
            locations.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, locationCallback, worker.getLooper());
            Location cached = locations.getLastKnownLocation(LocationManager.GPS_PROVIDER);
            if (cached != null) acceptAndroid(cached);
            try{statusRegistered=locations.registerGnssStatusCallback(satelliteCallback,worker);}
            catch(RuntimeException unavailable){statusRegistered=false;}
            if (nativeEngine != null) {
                try { measurementsRegistered = registerMeasurements(); }
                catch (SecurityException revoked) { throw revoked; }
                catch (RuntimeException unsupported) { measurementsRegistered = false; }
                try { navigationRegistered = locations.registerGnssNavigationMessageCallback(navigationCallback, worker); }
                catch (SecurityException revoked) { throw revoked; }
                catch (RuntimeException unsupported) { navigationRegistered = false; }
                if (!measurementsRegistered) nativeReason = "data mentah belum tersedia";
                else if (!navigationRegistered) nativeReason = "pesan navigasi belum tersedia";
            }
            GnssDiagnosticLog.put(capabilities,"measurementsRegistered",measurementsRegistered);
            GnssDiagnosticLog.put(capabilities,"navigationRegistered",navigationRegistered);
            GnssDiagnosticLog.put(capabilities,"fullTrackingRequested",fullTrackingRequested);
            diagnosticLog.event("registration",capabilities);
        } catch (SecurityException revoked) {
            androidFix = null; nativeFix = null;
            emptyStatus = "Izin lokasi presisi diperlukan";
            stop();
        } catch (RuntimeException failure) {
            androidFix = null; nativeFix = null;
            emptyStatus = "Akses GNSS belum tersedia";
            stop();
        }
        worker.removeCallbacks(tick);
        if (running) worker.post(tick);
        publish();
    }

    private void stop() {
        if (!running) return;
        running = false;
        stationary.stop();
        ++generation;
        worker.removeCallbacks(tick);
        if (locations != null) {
            try { if (locationCallback != null) locations.removeUpdates(locationCallback); }
            catch (RuntimeException ignored) { }
            try { if (measurementsRegistered) locations.unregisterGnssMeasurementsCallback(measurementCallback); }
            catch (RuntimeException ignored) { }
            try { if (navigationRegistered) locations.unregisterGnssNavigationMessageCallback(navigationCallback); }
            catch (RuntimeException ignored) { }
            try { if(statusRegistered)locations.unregisterGnssStatusCallback(satelliteCallback); }
            catch(RuntimeException ignored){ }
        }
        statusRegistered=false;satelliteCallback=null;
        measurementsRegistered = navigationRegistered = false;
        locationCallback = null; measurementCallback = null; navigationCallback = null;
        diagnosticLog.simple("session_stop","No active foreground client");diagnosticLog.close();refreshDiagnostics();
        // Immutable snapshots retain their real timestamps for a short Activity transition only.
        // currentLocation() continues to enforce source-specific age limits while stopped.
    }

    private boolean registerMeasurements() {
        fullTrackingRequested=false;
        if(context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)!=PackageManager.PERMISSION_GRANTED)
            return false;
        if (Build.VERSION.SDK_INT >= 31) {
            try {
                GnssMeasurementRequest.Builder request = new GnssMeasurementRequest.Builder().setFullTracking(true);
                if (Build.VERSION.SDK_INT >= 33) request.setIntervalMillis(1000);
                if (locations.registerGnssMeasurementsCallback(request.build(), worker::post, measurementCallback)) {fullTrackingRequested=true;return true;}
            } catch (SecurityException revoked) { throw revoked; }
            catch (RuntimeException unsupportedRequest) { /* Older vendor GNSS may only support the basic request. */ }
        }
        return locations.registerGnssMeasurementsCallback(measurementCallback, worker);
    }

    private void acceptAndroid(Location fix) {
        long now = SystemClock.elapsedRealtimeNanos();
        if (fix == null || !LocationManager.GPS_PROVIDER.equals(fix.getProvider())
                || !validLatLon(fix.getLatitude(), fix.getLongitude())
                || !GnssEpochBuilder.fresh(fix.getElapsedRealtimeNanos(), now, GnssEpochBuilder.ANDROID_MAX_AGE_NANOS)
                || fix.getTime() <= 0 || timeOf(androidFix) > fix.getElapsedRealtimeNanos()) return;
        int satellites = fix.getExtras() == null ? 0 : fix.getExtras().getInt("satellites", 0);
        androidFix = GnssPosition.decorate(fix, GnssPosition.SOURCE_ANDROID,
                "GNSS Android · RTKLIB " + nativeReason, satellites);
        diagnosticLog.fix("android",androidFix);
        stationary.android(androidFix);
        publish();
    }

    private void acceptMeasurements(GnssMeasurementsEvent event) {
        if (nativeEngine == null || !permissionGranted() || !providerEnabled()) return;
        lastRawCallbackNanos=SystemClock.elapsedRealtimeNanos();rawEpochs++;diagnosticLog.raw(event);
        rawInputs=event.getMeasurements().size();validInputs=validGpsInputs=validGalileoInputs=0;epochRejections="";
        GnssClock clock = event.getClock();
        if (!clock.hasFullBiasNanos()) { nativeReason = "menunggu waktu satelit";lastGate="CLOCK_BIAS_MISSING";diagnosticLog.simple("epoch_rejected",lastGate);refreshDiagnostics();publish(); return; }
        long nowNanos = SystemClock.elapsedRealtimeNanos();
        boolean clockElapsedAvailable = Build.VERSION.SDK_INT >= 29 && clock.hasElapsedRealtimeNanos();
        long epochNanos = clockElapsedAvailable ? clock.getElapsedRealtimeNanos() : nowNanos;
        if (!GnssEpochBuilder.fresh(epochNanos, nowNanos, GnssEpochBuilder.RTKLIB_MAX_AGE_NANOS)) {nativeReason="waktu pengamatan sudah kedaluwarsa";lastGate="RAW_EPOCH_STALE";diagnosticLog.simple("epoch_rejected",lastGate);refreshDiagnostics();publish();return;}
        int discontinuity = clock.getHardwareClockDiscontinuityCount();
        if (GnssEpochBuilder.resetForClockDiscontinuity(lastClockDiscontinuity,discontinuity)) {
            nativeFix = null;
            stationary.reset();
            lastRawEpochNanos = 0;
            diagnosticLog.simple("clock_reset",lastClockDiscontinuity+" -> "+discontinuity);
        }
        lastClockDiscontinuity = discontinuity;
        if (epochNanos <= lastRawEpochNanos) {lastGate="DUPLICATE_OR_OUT_OF_ORDER";diagnosticLog.simple("epoch_rejected",lastGate);refreshDiagnostics();return;}
        lastRawEpochNanos = epochNanos;
        GnssEpochBuilder epoch = GnssEpochBuilder.begin(clock.getTimeNanos(), clock.getFullBiasNanos(),
                clock.hasBiasNanos() ? clock.getBiasNanos() : 0.0);
        if (epoch == null) { nativeReason = "waktu pengamatan tidak valid";lastGate="CLOCK_INVALID";diagnosticLog.simple("epoch_rejected",GnssEpochBuilder.clockRejection(clock.getTimeNanos(),clock.getFullBiasNanos(),clock.hasBiasNanos()?clock.getBiasNanos():0.0).name());refreshDiagnostics();publish(); return; }
        for (GnssMeasurement measurement : event.getMeasurements()) {
            int constellation=measurement.getConstellationType();
            if(constellation!=GnssStatus.CONSTELLATION_GPS&&constellation!=GnssStatus.CONSTELLATION_GALILEO){epoch.recordRejected(GnssEpochBuilder.Rejection.UNSUPPORTED_CONSTELLATION);continue;}
            if(!measurement.hasCarrierFrequencyHz()){epoch.recordRejected(GnssEpochBuilder.Rejection.MISSING_CARRIER_FREQUENCY);continue;}
            String signalCode=Build.VERSION.SDK_INT>=29?measurement.getCodeType():"UNKNOWN";
            if(constellation==GnssStatus.CONSTELLATION_GALILEO){
                epoch.addGalileoE1(measurement.getSvid(),measurement.getState(),signalCode,
                        measurement.getReceivedSvTimeNanos(),measurement.getReceivedSvTimeUncertaintyNanos(),
                        measurement.getTimeOffsetNanos(),measurement.getCarrierFrequencyHz(),measurement.getCn0DbHz(),
                        measurement.getPseudorangeRateMetersPerSecond(),measurement.getPseudorangeRateUncertaintyMetersPerSecond(),
                        measurement.getAccumulatedDeltaRangeMeters(),measurement.getAccumulatedDeltaRangeState());
                continue;
            }
            // Code C is GPS L1 C/A. Unknown code on older APIs is accepted only with L1 frequency.
            if (!"C".equals(signalCode)&&!"UNKNOWN".equals(signalCode)) {epoch.recordRejected(GnssEpochBuilder.Rejection.UNSUPPORTED_SIGNAL_CODE);continue;}
            epoch.addGpsL1(measurement.getSvid(), measurement.getState(), measurement.getReceivedSvTimeNanos(),
                    measurement.getReceivedSvTimeUncertaintyNanos(), measurement.getTimeOffsetNanos(),
                    measurement.getCarrierFrequencyHz(), measurement.getCn0DbHz(),
                    measurement.getPseudorangeRateMetersPerSecond(), measurement.getPseudorangeRateUncertaintyMetersPerSecond(),
                    measurement.getAccumulatedDeltaRangeMeters(), measurement.getAccumulatedDeltaRangeState());
        }
        rawInputs=epoch.inputCount();validInputs=epoch.count();validGpsInputs=epoch.gpsCount();validGalileoInputs=epoch.galileoCount();epochRejections=epoch.diagnosticSummary();
        JSONObject epochRecord=new JSONObject();GnssDiagnosticLog.put(epochRecord,"gpsWeek",epoch.gpsWeek);GnssDiagnosticLog.put(epochRecord,"towSeconds",epoch.towSeconds);
        GnssDiagnosticLog.put(epochRecord,"epochElapsedNanos",epochNanos);GnssDiagnosticLog.put(epochRecord,"clockElapsedAvailable",clockElapsedAvailable);
        GnssDiagnosticLog.put(epochRecord,"counts",epochRejections);JSONArray acceptedRows=new JSONArray();
        for(double value:epoch.mixedMeasurements())acceptedRows.put(Double.isFinite(value)?value:JSONObject.NULL);
        GnssDiagnosticLog.put(epochRecord,"observationSchema",2);GnssDiagnosticLog.put(epochRecord,"rows8",acceptedRows);
        GnssDiagnosticLog.put(epochRecord,"validGps",validGpsInputs);GnssDiagnosticLog.put(epochRecord,"validGalileo",validGalileoInputs);
        diagnosticLog.event("epoch",epochRecord);
        if (epoch.count() < epoch.minimumObservationCount()) {
            nativeReason = "pengamatan GPS/Galileo "+epoch.count()+"/"+epoch.minimumObservationCount();lastGate="INSUFFICIENT_OBSERVATIONS";refreshDiagnostics();
            publish(); return;
        }
        Location seed = androidFix;
        boolean seedFresh = seed != null && GnssEpochBuilder.fresh(seed.getElapsedRealtimeNanos(), nowNanos,
                GnssEpochBuilder.ANDROID_MAX_AGE_NANOS);
        try {
            lastSolverEpochNanos=epochNanos;
            double[] result = nativeEngine.solveMixed(epoch.gpsWeek, epoch.towSeconds, epoch.mixedMeasurements(),
                    seedFresh ? seed.getLatitude() : Double.NaN, seedFresh ? seed.getLongitude() : Double.NaN,
                    seedFresh && seed.hasAltitude() ? seed.getAltitude() : Double.NaN);
            if (!validNative(result)) {
                NativeRtkLib.Diagnostics d=nativeEngine.diagnostics();lastGate=d.status;
                nativeReason=reasonFor(d);refreshDiagnostics();diagnosticLog.event("solver",diagnosticSnapshot());
                publish(); return;
            }
            if (!GnssEpochBuilder.fresh(epochNanos, SystemClock.elapsedRealtimeNanos(), GnssEpochBuilder.RTKLIB_MAX_AGE_NANOS)) {nativeReason="hasil perhitungan sudah kedaluwarsa";lastGate="COMPUTED_FIX_STALE";diagnosticLog.simple("solver_rejected",lastGate);refreshDiagnostics();publish();return;}
            Location solution = new Location(LocationManager.GPS_PROVIDER);
            solution.setLatitude(result[0]); solution.setLongitude(result[1]); solution.setAltitude(result[2]);
            if (result[3] > 0) solution.setAccuracy((float) result[3]);
            if (result[4] > 0) solution.setVerticalAccuracyMeters((float) result[4]);
            solution.setElapsedRealtimeNanos(epochNanos);
            long wallTime = System.currentTimeMillis() - (SystemClock.elapsedRealtimeNanos() - epochNanos) / 1_000_000L;
            String utcSource = "SYSTEM_CLOCK_ESTIMATE";
            if (clock.hasLeapSecond() && clock.getLeapSecond() >= 0 && clock.getLeapSecond() <= 100) {
                wallTime = 315964800000L + (long) epoch.gpsWeek * 604800000L
                        + Math.round(epoch.towSeconds * 1000.0) - (long) clock.getLeapSecond() * 1000L;
                utcSource = "GNSS_CLOCK_WITH_LEAP_SECONDS";
            }
            solution.setTime(wallTime);
            NativeRtkLib.Diagnostics solved=nativeEngine.diagnostics();
            String systems=solved.usedGps>0&&solved.usedGalileo>0?"GPS + Galileo":solved.usedGalileo>0?"Galileo E1":"GPS L1";
            nativeFix = GnssPosition.decorate(solution, GnssPosition.SOURCE_RTKLIB, "RTKLIB SPP · "+systems, (int) result[5],
                    clockElapsedAvailable ? "GNSS_CLOCK_ELAPSED_REALTIME" : "CALLBACK_RECEIPT_ESTIMATE", utcSource);
            nativeReason = "menunggu pembaruan solusi";
            lastGate="SOLVED";diagnosticLog.fix("native",nativeFix);stationary.nativeResult(nativeFix);refreshDiagnostics();diagnosticLog.event("solver",diagnosticSnapshot());
            emptyStatus = "Menunggu posisi GNSS terkini";
            publish();
        } catch (RuntimeException | LinkageError failure) {
            nativeFix = null;
            nativeReason = "pengolahan belum tersedia";
            lastGate="NATIVE_EXCEPTION";diagnosticLog.simple("solver_rejected",failure.getClass().getSimpleName());refreshDiagnostics();
            publish();
        }
    }

    private String reasonFor(NativeRtkLib.Diagnostics d) {
        switch(d.status){
            case "EPHEMERIS_MISSING":
                if(navigationUnsupported&&d.importedRecords==0)return "pesan navigasi tidak didukung HP";
                return "ephemeris cocok "+d.matchedEphemerides+"/"+Math.max(5,d.requiredObservations);
            case "EPHEMERIS_STALE":return "ephemeris kedaluwarsa untuk pengamatan";
            case "EPHEMERIS_UNHEALTHY":return "kesehatan satelit belum memenuhi syarat";
            case "INSUFFICIENT_OBSERVATIONS":return "pengamatan valid "+d.validObservations+"/"+Math.max(5,d.requiredObservations);
            case "INVALID_INPUT":return "waktu atau pengamatan tidak valid";
            case "SOLVER_REJECTED":return "solusi belum lolos pemeriksaan";
            case "INVALID_RESULT":return "hasil belum memenuhi pemeriksaan";
            default:return "menunggu data pengamatan yang sesuai";
        }
    }
    private void refreshDiagnostics() {
        JSONObject j=new JSONObject();
        GnssDiagnosticLog.put(j,"running",running);GnssDiagnosticLog.put(j,"state",lastGate);
        GnssDiagnosticLog.put(j,"reason",nativeReason);GnssDiagnosticLog.put(j,"capabilities",capabilities);
        GnssDiagnosticLog.put(j,"rawEpochs",rawEpochs);GnssDiagnosticLog.put(j,"rawInputs",rawInputs);GnssDiagnosticLog.put(j,"validInputs",validInputs);
        GnssDiagnosticLog.put(j,"validGpsL1",validGpsInputs);GnssDiagnosticLog.put(j,"validGalileoE1",validGalileoInputs);
        GnssDiagnosticLog.put(j,"rejections",epochRejections);GnssDiagnosticLog.put(j,"navCallbacks",navCallbacks);GnssDiagnosticLog.put(j,"navFramesAccepted",navAccepted);GnssDiagnosticLog.put(j,"navFramesRejected",navRejected);
        GnssDiagnosticLog.put(j,"visibleSatellites",visibleSatellites);GnssDiagnosticLog.put(j,"receiverUsedSatellites",receiverUsedSatellites);
        GnssDiagnosticLog.put(j,"navigationFile",navFileState);GnssDiagnosticLog.put(j,"logError",diagnosticLog.error());
        GnssDiagnosticLog.put(j,"navigationSha256",navigationStore.loadedDigest());
        GnssDiagnosticLog.put(j,"lastSolverEpochNanos",lastSolverEpochNanos);
        GnssDiagnosticLog.put(j,"stationary",stationary.diagnostics(SystemClock.elapsedRealtimeNanos()));
        GnssDiagnosticLog.put(j,"rawAgeSeconds",lastRawCallbackNanos==0?null:(SystemClock.elapsedRealtimeNanos()-lastRawCallbackNanos)*1e-9);
        if(nativeEngine!=null)try{
            NativeRtkLib.Diagnostics d=nativeEngine.diagnostics();JSONObject n=new JSONObject();
            GnssDiagnosticLog.put(n,"status",d.status);GnssDiagnosticLog.put(n,"message",d.message);GnssDiagnosticLog.put(n,"navigationSource",d.navigationSource);
            GnssDiagnosticLog.put(n,"matchedEphemerides",d.matchedEphemerides);GnssDiagnosticLog.put(n,"usedSatellites",d.usedSatellites);
            GnssDiagnosticLog.put(n,"validGps",d.validGps);GnssDiagnosticLog.put(n,"validGalileo",d.validGalileo);
            GnssDiagnosticLog.put(n,"matchedGps",d.matchedGps);GnssDiagnosticLog.put(n,"matchedGalileo",d.matchedGalileo);
            GnssDiagnosticLog.put(n,"usedGps",d.usedGps);GnssDiagnosticLog.put(n,"usedGalileo",d.usedGalileo);
            GnssDiagnosticLog.put(n,"requiredObservations",d.requiredObservations);
            GnssDiagnosticLog.put(n,"importedGpsRecords",d.importedGpsRecords);GnssDiagnosticLog.put(n,"importedGalileoRecords",d.importedGalileoRecords);
            GnssDiagnosticLog.put(n,"inputRows",d.inputRows);GnssDiagnosticLog.put(n,"validObservations",d.validObservations);
            GnssDiagnosticLog.put(n,"missingEphemerides",d.missingEphemerides);GnssDiagnosticLog.put(n,"staleEphemerides",d.staleEphemerides);GnssDiagnosticLog.put(n,"unhealthyEphemerides",d.unhealthyEphemerides);
            GnssDiagnosticLog.put(n,"navEphemeridesDecoded",d.navEphemeridesDecoded);GnssDiagnosticLog.put(n,"importedRecords",d.importedRecords);GnssDiagnosticLog.put(j,"native",n);
        }catch(RuntimeException|LinkageError unavailable){GnssDiagnosticLog.put(j,"nativeUnavailable",true);}
        SelectedPosition choice=selectedCurrent();Location selected=choice.location;
        GnssDiagnosticLog.put(j,"selectedSource",selected==null?"NONE":GnssPosition.from(selected).source);
        GnssDiagnosticLog.put(j,"selection",selectionDetails(choice));
        GnssDiagnosticLog.put(j,"androidEpochNanos",timeOf(androidFix));GnssDiagnosticLog.put(j,"nativeEpochNanos",timeOf(nativeFix));
        diagnosticState=j.toString();
    }

    private void publish() {
        SelectedPosition choice=selectedCurrent();
        Location selected = choice.location;
        String state = choice.status;
        String source = selected == null ? "" : GnssPosition.from(selected).source;
        long epoch = timeOf(selected);
        if (epoch == lastPublishedEpoch && state.equals(lastPublishedStatus) && source.equals(lastPublishedSource)
                && choice.reason.equals(lastPublishedSelectionReason)) return;
        lastPublishedEpoch = epoch; lastPublishedStatus = state; lastPublishedSource = source;
        lastPublishedSelectionReason=choice.reason;
        if(running)diagnosticLog.event("selection",selectionDetails(choice));
        long token = generation;
        main.post(() -> {
            if (token != generation) return;
            for (Listener listener : new LinkedHashSet<>(clients))
                listener.onPositionChanged(selected == null ? null : new Location(selected), state);
        });
    }

    private boolean active(long token) { return running && token == generation; }
    private boolean permissionGranted() {
        return context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }
    private boolean providerEnabled() {
        try { return locations != null && locations.isProviderEnabled(LocationManager.GPS_PROVIDER); }
        catch (RuntimeException unavailable) { return false; }
    }
    private static long timeOf(Location fix) { return fix == null ? 0 : fix.getElapsedRealtimeNanos(); }
    private static boolean validLatLon(double lat, double lon) {
        return Double.isFinite(lat) && Math.abs(lat) <= 90 && Double.isFinite(lon) && Math.abs(lon) <= 180;
    }
    private static boolean validNative(double[] result) {
        return result != null && result.length >= 6 && validLatLon(result[0], result[1])
                && Double.isFinite(result[2]) && result[2] > -15000 && result[2] < 100000
                && Double.isFinite(result[3]) && result[3] >= 0 && result[3] < 100000
                && Double.isFinite(result[4]) && result[4] >= 0 && result[4] < 100000
                && Double.isFinite(result[5]) && result[5] >= 5 && result[5] <= 68;
    }
    private void runMain(Runnable task) {
        if (Looper.myLooper() == Looper.getMainLooper()) task.run(); else main.post(task);
    }
    private void scheduleStopIfUnused() { if (clients.isEmpty()) worker.post(()->{if(clientCount==0)stop();}); }
}
