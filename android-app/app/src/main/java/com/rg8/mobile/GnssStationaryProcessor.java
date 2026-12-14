package com.rg8.mobile;

import android.content.Context;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.location.Location;
import android.os.Handler;
import android.os.SystemClock;
import org.json.JSONObject;
import java.util.function.LongSupplier;

/** Foreground-only motion qualification and per-source, whole-XYZ aggregation.
 * Raw source selection is unchanged. A processed candidate is eligible only for
 * its exact latest raw epoch, with fresh motion evidence at the time of reading.
 */
final class GnssStationaryProcessor {
    interface AccelerationInput { void accept(long timestamp,double x,double y,double z); }
    interface SensorFeed { boolean start(Handler handler,AccelerationInput input); void stop(); }
    private final SensorFeed sensors;
    private final LongSupplier clock;
    private final Handler worker;
    private final GnssDiagnosticLog log;
    private final Runnable changed;
    private final GnssMotionGate motion = new GnssMotionGate();
    private final GnssStationaryFilter androidFilter = new GnssStationaryFilter(GnssPosition.SOURCE_ANDROID);
    private final GnssStationaryFilter nativeFilter = new GnssStationaryFilter(GnssPosition.SOURCE_RTKLIB);
    private volatile Location androidAverage, nativeAverage;
    private volatile boolean registered;
    private boolean wasQualified;
    private long generation,lastAccelerationNanos,lastSpeedNanos,qualifiedUntil;
    private String motionReason="SENSOR_UNAVAILABLE";
    private String androidState="WAITING",nativeState="WAITING";

    GnssStationaryProcessor(Context context, Handler worker, GnssDiagnosticLog log, Runnable changed) {
        this(systemSensors(context),worker,log,changed,SystemClock::elapsedRealtimeNanos);
    }
    GnssStationaryProcessor(SensorFeed sensors,Handler worker,GnssDiagnosticLog log,Runnable changed,LongSupplier clock){
        this.sensors=sensors;this.worker=worker;this.log=log;this.changed=changed;this.clock=clock;
    }
    private static SensorFeed systemSensors(Context context){
        SensorManager manager=(SensorManager)context.getSystemService(Context.SENSOR_SERVICE);
        return new SensorFeed(){
            SensorEventListener listener;
            @Override public boolean start(Handler handler,AccelerationInput input){
                if(manager==null)return false;
                Sensor sensor=manager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
                if(sensor==null)return false;
                listener=new SensorEventListener(){
                    @Override public void onSensorChanged(SensorEvent event){
                        if(event.values.length>=3)input.accept(event.timestamp,event.values[0],event.values[1],event.values[2]);
                    }
                    @Override public void onAccuracyChanged(Sensor sensor,int accuracy){ }
                };
                return manager.registerListener(listener,sensor,100_000,handler);
            }
            @Override public void stop(){if(manager!=null&&listener!=null)manager.unregisterListener(listener);listener=null;}
        };
    }

    synchronized void start() {
        stop();
        final long token=++generation;
        try{registered=sensors.start(worker,(time,x,y,z)->acceleration(token,time,x,y,z));}
        catch(RuntimeException unavailable){registered=false;}
        log.simple("stationary_sensor",registered?"ACCELEROMETER_REGISTERED_10HZ":"UNAVAILABLE_RAW_POSITION_RETAINED");
    }

    private synchronized void acceleration(long token,long time,double x,double y,double z){
        if(!registered||token!=generation)return;
        lastAccelerationNanos=time;motion.addAcceleration(time,x,y,z);checkMotion(clock.getAsLong());
    }

    synchronized void stop(){
        registered=false;++generation;
        try{sensors.stop();}catch(RuntimeException ignored){ }
        reset();
    }

    synchronized void reset(){
        motion.reset();resetFilters();wasQualified=false;qualifiedUntil=lastAccelerationNanos=lastSpeedNanos=0;
        motionReason="RESET";
    }

    private void resetFilters(){
        androidFilter.reset();nativeFilter.reset();androidAverage=null;nativeAverage=null;
        androidState=nativeState="WAITING";
    }

    synchronized void tick(long now){checkMotion(now);}

    private void checkMotion(long now){
        boolean qualified=registered&&motion.isStationary(now);
        motionReason=motion.reason(now);
        qualifiedUntil=qualified?Math.min(lastAccelerationNanos+GnssMotionGate.SENSOR_MAX_AGE_NANOS,
                lastSpeedNanos+GnssMotionGate.SPEED_MAX_AGE_NANOS):0;
        if(!qualified&&(wasQualified||androidAverage!=null||nativeAverage!=null))resetFilters();
        if(qualified!=wasQualified){
            wasQualified=qualified;
            log.simple("stationary_motion",qualified?"QUALIFIED":motionReason);
            changed.run();
        }
    }

    synchronized void android(Location raw){
        long now=clock.getAsLong();lastSpeedNanos=raw.getElapsedRealtimeNanos();
        motion.addSpeed(raw.getElapsedRealtimeNanos(),raw.hasSpeed()?raw.getSpeed():Double.NaN,
                raw.hasSpeedAccuracy()?raw.getSpeedAccuracyMetersPerSecond():Double.NaN);
        checkMotion(now);
        GnssStationaryFilter.Result result=process(androidFilter,raw,now);
        androidAverage=average(raw,result);
        androidState=result.reason.toString();
        record(raw,result,androidAverage);
    }

    synchronized void nativeResult(Location raw){
        long now=clock.getAsLong();checkMotion(now);
        GnssStationaryFilter.Result result=process(nativeFilter,raw,now);
        nativeAverage=average(raw,result);nativeState=result.reason.toString();
        record(raw,result,nativeAverage);
    }

    private GnssStationaryFilter.Result process(GnssStationaryFilter filter,Location raw,long now){
        GnssStationaryFilter.Sample sample=new GnssStationaryFilter.Sample(GnssPosition.from(raw).source,
                raw.getElapsedRealtimeNanos(),raw.getLatitude(),raw.getLongitude(),
                raw.hasAltitude()?raw.getAltitude():Double.NaN,
                raw.hasAccuracy()?raw.getAccuracy():Double.NaN,
                raw.hasVerticalAccuracy()?raw.getVerticalAccuracyMeters():Double.NaN);
        return filter.add(sample,now,registered&&qualifiedUntil>=now&&qualifiedUntil>0);
    }

    private static Location average(Location raw,GnssStationaryFilter.Result result){
        return result.averaged?GnssPosition.stationaryAverage(raw,result):null;
    }

    /** Read-only, safe from a UI thread; never feeds averaged fixes back to the motion detector. */
    synchronized Location forSelection(Location raw,long now){
        if(raw==null||!registered||qualifiedUntil<=0||now>qualifiedUntil)return raw;
        Location average=GnssPosition.SOURCE_RTKLIB.equals(GnssPosition.from(raw).source)?nativeAverage:androidAverage;
        if(average==null||average.getElapsedRealtimeNanos()!=raw.getElapsedRealtimeNanos())return raw;
        // Strict processing freshness is independent of the more permissive raw GPS display limit.
        long age=now-average.getElapsedRealtimeNanos();
        return age>=0&&age<=3_000_000_000L?new Location(average):raw;
    }

    private void record(Location raw,GnssStationaryFilter.Result result,Location averaged){
        JSONObject j=new JSONObject();
        GnssDiagnosticLog.put(j,"source",GnssPosition.from(raw).source);
        GnssDiagnosticLog.put(j,"fixElapsedNanos",raw.getElapsedRealtimeNanos());
        GnssDiagnosticLog.put(j,"averaged",result.averaged);
        GnssDiagnosticLog.put(j,"reason",result.reason.toString());
        GnssDiagnosticLog.put(j,"motionReason",motionReason);
        GnssDiagnosticLog.put(j,"samples",result.count);GnssDiagnosticLog.put(j,"inliers",result.inliers);
        GnssDiagnosticLog.put(j,"spanNanos",result.spanNanos);
        GnssDiagnosticLog.put(j,"horizontalSpreadMeters",result.horizontalSpread);
        GnssDiagnosticLog.put(j,"verticalSpreadMeters",result.verticalSpread);
        log.event("stationary_processing",j);
        if(averaged!=null)log.fix("stationary_solution",averaged);
    }

    synchronized JSONObject diagnostics(long now){
        JSONObject j=new JSONObject();
        GnssDiagnosticLog.put(j,"accelerometerRegistered",registered);
        GnssDiagnosticLog.put(j,"motionQualified",registered&&qualifiedUntil>0&&now<=qualifiedUntil);
        GnssDiagnosticLog.put(j,"motionReason",qualifiedUntil>0&&now>qualifiedUntil?"EVIDENCE_STALE":motionReason);
        GnssDiagnosticLog.put(j,"speedUpperBoundMetersPerSecond",motion.speedUpperBound());
        GnssDiagnosticLog.put(j,"accelerationRmsMetersPerSecondSquared",motion.accelerationRms());
        GnssDiagnosticLog.put(j,"androidState",androidState);GnssDiagnosticLog.put(j,"nativeState",nativeState);
        GnssDiagnosticLog.put(j,"policy","PER_SOURCE_STATIONARY_MEAN_V1_RAW_SOURCE_GUARD");
        GnssDiagnosticLog.put(j,"uncertaintyReduced",false);
        return j;
    }
}
