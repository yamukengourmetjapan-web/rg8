package com.rg8.mobile;

import android.content.Context;
import android.content.ContextWrapper;
import android.location.Location;
import android.location.LocationManager;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.Assert.*;

/** In-process synthetic samples only: no mock provider, GPS setting, or app project access. */
@RunWith(AndroidJUnit4.class)
public final class GnssStationaryDeviceTest {
    private static final long START = 1_000_000_000_000L;
    private static final long STEP = 100_000_000L;

    @Test public void wholeXyzAndWindowMetadataPreserveTimeSourceAndConservativeUncertainty() throws Exception {
        try (Harness h = new Harness(true)) {
            h.feed(0, 500, true);
            Location raw = h.lastAndroid;
            Location result = h.processor.forSelection(raw, h.now);
            GnssPosition value = GnssPosition.from(result);
            assertTrue(value.stationaryAveraged);
            assertEquals(GnssPosition.SOURCE_ANDROID, value.source);
            assertEquals(raw.getElapsedRealtimeNanos(), result.getElapsedRealtimeNanos());
            assertEquals(raw.getTime(), result.getTime());
            assertEquals(value.stationaryEndNanos, result.getElapsedRealtimeNanos());
            assertTrue(value.stationaryEndNanos - value.stationaryStartNanos >= 30_000_000_000L);
            assertTrue(value.stationarySamples >= 20);
            assertEquals(100.0, result.getAltitude(), 0.05);
            assertEquals(-1.0, result.getLatitude(), 1e-7);
            assertEquals(117.0, result.getLongitude(), 1e-7);
            assertTrue(result.getAccuracy() >= raw.getAccuracy());
            assertTrue(result.getVerticalAccuracyMeters() >= raw.getVerticalAccuracyMeters());
            assertEquals(GnssQuality.percent(true,raw.getAccuracy(),raw.getVerticalAccuracyMeters()),
                    GnssQuality.percent(true,result.getAccuracy(),result.getVerticalAccuracyMeters()));
            assertFalse(GnssPosition.from(raw).stationaryAveraged);
            assertEquals(100.2, raw.getAltitude(), 1e-9);
            assertTrue(value.timestampProvenance.startsWith("STATIONARY_WINDOW_END_"));
            if (Build.VERSION.SDK_INT >= 34) assertFalse(result.hasMslAltitude());
            assertTrue("Production RTKLIB library must load", NativeRtkLib.available());
            assertEquals(result.getAltitude() - NativeRtkLib.geoidSeparation(result.getLatitude(),result.getLongitude()),
                    value.displayedZ, 1e-9);
        }
    }

    @Test public void sourceSelectionRemainsRawAndEachAverageKeepsItsOwnWholePosition() throws Exception {
        try (Harness h = new Harness(true)) {
            h.feed(0, 500, true);
            GnssPositionEngine.SelectedPosition rawChoice=GnssPositionEngine.selectPosition(h.now,h.lastAndroid,h.lastNative,"ready","none");
            assertEquals("NATIVE_REPORTED_UNCERTAINTY_WORSE",rawChoice.reason);
            Location displayed=h.processor.forSelection(rawChoice.location,h.now);
            assertEquals(GnssPosition.SOURCE_ANDROID,GnssPosition.from(displayed).source);
            assertEquals(100.0,displayed.getAltitude(),0.05);
            Location nativeAverage=h.processor.forSelection(h.lastNative,h.now);
            assertTrue(GnssPosition.from(nativeAverage).stationaryAveraged);
            assertEquals(GnssPosition.SOURCE_RTKLIB,GnssPosition.from(nativeAverage).source);
            assertEquals(200.0,nativeAverage.getAltitude(),0.05);
            assertEquals(-1.001,nativeAverage.getLatitude(),1e-7);
        }
    }

    @Test public void staleMotionReadAndWrongEpochCannotExposeAnOldAverage() throws Exception {
        try (Harness h = new Harness(true)) {
            h.feed(0,500,false);
            assertTrue(GnssPosition.from(h.processor.forSelection(h.lastAndroid,h.now)).stationaryAveraged);
            assertSame(h.lastAndroid,h.processor.forSelection(h.lastAndroid,h.now+800_000_000L));
            Location differentEpoch=new Location(h.lastAndroid);
            differentEpoch.setElapsedRealtimeNanos(differentEpoch.getElapsedRealtimeNanos()+1);
            assertSame(differentEpoch,h.processor.forSelection(differentEpoch,h.now));
            // A read cannot refresh the observation timestamp or extend evidence freshness.
            assertSame(h.lastAndroid,h.processor.forSelection(h.lastAndroid,h.now+10_000_000_000L));
        }
    }

    @Test public void detectedMovementImmediatelyRestoresRawAndRestartsAccumulation() throws Exception {
        try (Harness h = new Harness(true)) {
            h.feed(0,500,false);
            assertTrue(GnssPosition.from(h.processor.forSelection(h.lastAndroid,h.now)).stationaryAveraged);
            h.now+=STEP;
            h.sensors.input.accept(h.now,1.0,0,9.80665);
            assertSame(h.lastAndroid,h.processor.forSelection(h.lastAndroid,h.now));
            h.feed(502,600,false);
            assertSame(h.lastAndroid,h.processor.forSelection(h.lastAndroid,h.now));
        }
    }

    @Test public void queuedCallbacksFromAnEarlierSessionCannotPopulateTheNewSession() throws Exception {
        try (Harness h = new Harness(true)) {
            h.feed(0,500,false);
            GnssStationaryProcessor.AccelerationInput old=h.sensors.input;
            h.processor.stop();h.processor.start();
            for(int i=501;i<=1100;i++){
                h.now=START+i*STEP;
                old.accept(h.now,0,0,9.80665);
                if(i%10==0){h.lastAndroid=fix(h.now,false,i/10);h.processor.android(h.lastAndroid);}
            }
            assertFalse(h.processor.diagnostics(h.now).getBoolean("motionQualified"));
            assertSame(h.lastAndroid,h.processor.forSelection(h.lastAndroid,h.now));
            assertEquals("SENSOR_UNAVAILABLE",h.processor.diagnostics(h.now).getString("motionReason"));
        }
    }

    @Test public void sensorUnavailableAndMissingSpeedRetainRawPositions() throws Exception {
        try(Harness unavailable=new Harness(false)){
            unavailable.feed(0,500,false);
            assertSame(unavailable.lastAndroid,unavailable.processor.forSelection(unavailable.lastAndroid,unavailable.now));
            assertFalse(unavailable.processor.diagnostics(unavailable.now).getBoolean("accelerometerRegistered"));
        }
        try(Harness h=new Harness(true)){
            for(int i=0;i<=500;i++){
                h.now=START+i*STEP;h.sensors.input.accept(h.now,0,0,9.80665);
                if(i%10==0){h.lastAndroid=fix(h.now,false,i/10);h.lastAndroid.removeSpeed();h.processor.android(h.lastAndroid);}
            }
            assertSame(h.lastAndroid,h.processor.forSelection(h.lastAndroid,h.now));
            assertFalse(h.processor.diagnostics(h.now).getBoolean("motionQualified"));
        }
    }

    @Test public void rawAndProcessedDiagnosticRecordsAreDistinctAndRetainHeightProvenance() throws Exception {
        try(Harness h=new Harness(true)){
            h.feed(0,500,false);h.log.flush();
            File events=new File(h.directory,"gnss-diagnostics/events-0.jsonl");
            int raw=0,averaged=0;
            for(String line:Files.readAllLines(events.toPath(),StandardCharsets.UTF_8)){
                JSONObject row=new JSONObject(line),data=row.getJSONObject("data");
                if("android".equals(row.getString("type"))){
                    raw++;assertFalse(data.getBoolean("stationaryAveraged"));
                    assertEquals(0,data.getInt("stationarySamples"));
                    assertTrue(data.has("speedMetersPerSecond"));assertTrue(data.has("geoidN"));
                }else if("stationary_solution".equals(row.getString("type"))){
                    averaged++;assertTrue(data.getBoolean("stationaryAveraged"));
                    assertEquals(data.getLong("fixElapsedNanos"),data.getLong("stationaryEndNanos"));
                    assertTrue(data.getLong("stationaryStartNanos")<data.getLong("stationaryEndNanos"));
                }
            }
            assertEquals(51,raw);assertTrue(averaged>0);
        }
    }

    @Test public void realSensorRegistrationAndStopStayInsideIsolatedContext() throws Exception {
        Context context=privateContext();
        HandlerThread thread=new HandlerThread("RG8-Stationary-Test");thread.start();
        Handler worker=new Handler(thread.getLooper());
        GnssDiagnosticLog log=new GnssDiagnosticLog(context);
        AtomicReference<Throwable> failure=new AtomicReference<>();CountDownLatch done=new CountDownLatch(1);
        worker.post(()->{
            GnssStationaryProcessor processor=new GnssStationaryProcessor(context,worker,log,()->{});
            try{
                processor.start();
                JSONObject registered=processor.diagnostics(SystemClock.elapsedRealtimeNanos());
                assertFalse(registered.getBoolean("motionQualified"));
                processor.stop();
                assertFalse(processor.diagnostics(SystemClock.elapsedRealtimeNanos()).getBoolean("accelerometerRegistered"));
            }catch(Throwable error){failure.set(error);}finally{processor.stop();log.close();done.countDown();}
        });
        try{assertTrue(done.await(10,TimeUnit.SECONDS));if(failure.get()!=null)throw new AssertionError(failure.get());}
        finally{thread.quitSafely();}
    }

    private static Location fix(long time,boolean nativeSource,int second){
        Location value=new Location(LocationManager.GPS_PROVIDER);
        double jitter=second%2==0?0.2:-0.2;
        value.setLatitude((nativeSource?-1.001:-1.0)+jitter*1e-6);
        value.setLongitude(117.0+jitter*1e-6);value.setAltitude((nativeSource?200:100)+jitter);
        value.setAccuracy(nativeSource?20:10);value.setVerticalAccuracyMeters(nativeSource?25:15);
        value.setElapsedRealtimeNanos(time);value.setTime(1_700_000_000_000L+(time-START)/1_000_000L);
        value.setSpeed(0.02f);value.setSpeedAccuracyMetersPerSecond(0.1f);
        if(Build.VERSION.SDK_INT>=34){value.setMslAltitudeMeters(123);value.setMslAltitudeAccuracyMeters(1);}
        return GnssPosition.decorate(value,nativeSource?GnssPosition.SOURCE_RTKLIB:GnssPosition.SOURCE_ANDROID,
                nativeSource?"RTKLIB synthetic fixture":"Android synthetic fixture",8);
    }

    private static Context privateContext() throws Exception {
        Context base=InstrumentationRegistry.getInstrumentation().getTargetContext();
        File directory=new File(base.getCacheDir(),"stationary-test-"+System.nanoTime());
        assertTrue(directory.mkdirs());
        return new ContextWrapper(base){@Override public File getFilesDir(){return directory;}};
    }

    private static final class Feed implements GnssStationaryProcessor.SensorFeed {
        GnssStationaryProcessor.AccelerationInput input;final boolean available;
        Feed(boolean available){this.available=available;}
        public boolean start(Handler handler,GnssStationaryProcessor.AccelerationInput input){this.input=input;return available;}
        public void stop(){ }
    }

    private static final class Harness implements AutoCloseable {
        long now=START;final Feed sensors;final GnssDiagnosticLog log;final GnssStationaryProcessor processor;
        final File directory;Location lastAndroid,lastNative;
        Harness(boolean available) throws Exception {
            Context context=privateContext();directory=context.getFilesDir();log=new GnssDiagnosticLog(context);
            sensors=new Feed(available);processor=new GnssStationaryProcessor(sensors,null,log,()->{},()->now);processor.start();
        }
        void feed(int first,int last,boolean withNative){
            for(int i=first;i<=last;i++){
                now=START+i*STEP;sensors.input.accept(now,(i%2==0?0.01:-0.01),0,9.80665);
                if(i%10==0){
                    lastAndroid=fix(now,false,i/10);log.fix("android",lastAndroid);processor.android(lastAndroid);
                    if(withNative){lastNative=fix(now,true,i/10);log.fix("native",lastNative);processor.nativeResult(lastNative);}
                }
            }
        }
        public void close(){processor.stop();log.close();}
    }
}
