package com.rg8.mobile;

import android.content.Context;
import android.content.ContextWrapper;
import android.location.Location;
import android.location.LocationManager;
import android.net.Uri;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import static org.junit.Assert.*;

/** Uses isolated app-private test folders; does not acquire GPS or alter user navigation data. */
@RunWith(AndroidJUnit4.class)
public final class GnssDiagnosticDeviceTest {
    private File testRoot;
    private Context context;
    private GnssDiagnosticLog log;

    @Before public void isolateStorage() throws Exception {
        Context base=InstrumentationRegistry.getInstrumentation().getTargetContext();
        testRoot=new File(base.getCacheDir(),"gnss-diagnostic-test-"+UUID.randomUUID());
        final File files=new File(testRoot,"files"),cache=new File(testRoot,"cache");
        assertTrue(files.mkdirs());assertTrue(cache.mkdirs());
        context=new ContextWrapper(base){
            @Override public File getFilesDir(){return files;}
            @Override public File getCacheDir(){return cache;}
        };
        log=new GnssDiagnosticLog(context);
    }
    @After public void removeOnlyTestFiles() throws Exception {
        if(log!=null)log.close();
        if(testRoot!=null)remove(testRoot,testRoot.getCanonicalPath());
    }

    @Test public void snapshotFlushesLatestIndependentSolutionsAndPreservesEpochs() throws Exception {
        Location android=fix(-1.15,116.58,84.75,100000000123L,1700000000123L);
        Location nativeFix=fix(-1.1501,116.5801,86.25,100000000223L,1700000000223L);
        log.fix("android",GnssPosition.decorate(android,GnssPosition.SOURCE_ANDROID,"Android",6));
        log.fix("native",GnssPosition.decorate(nativeFix,GnssPosition.SOURCE_RTKLIB,"SPP",7));
        android.setLatitude(0);nativeFix.setAltitude(999);
        JSONObject state=new JSONObject().put("marker","snapshot-one");
        File navigation=new File(context.getFilesDir(),"input.nav");
        byte[] navBytes="NAV input preserved exactly\r\n".getBytes(StandardCharsets.UTF_8);
        try(OutputStream out=new FileOutputStream(navigation)){out.write(navBytes);}
        Map<String,byte[]> zip=entries(log.snapshot(context,state,navigation));
        state.put("marker","changed-after-export");
        assertEquals("snapshot-one",new JSONObject(text(zip.get("status.json"))).getString("marker"));
        assertArrayEquals(navBytes,zip.get("navigation.nav"));
        String[] lines=text(zip.get("events-0.jsonl")).trim().split("\n");
        assertEquals(2,lines.length);
        JSONObject a=new JSONObject(lines[0]),n=new JSONObject(lines[1]);
        assertEquals("android",a.getString("type"));assertEquals("native",n.getString("type"));
        assertEquals(1,a.getInt("schema"));assertTrue(a.getLong("elapsedRealtimeNanos")>0);
        assertEquals(-1.15,a.getJSONObject("data").getDouble("latitude"),0);
        assertEquals(86.25,n.getJSONObject("data").getDouble("ellipsoidMeters"),0);
        assertEquals(100000000123L,a.getJSONObject("data").getLong("fixElapsedNanos"));
        assertEquals(1700000000223L,n.getJSONObject("data").getLong("fixUtcMillis"));
        assertEquals("ANDROID_GNSS",a.getJSONObject("data").getString("source"));
        assertEquals("RTKLIB_SPP",n.getJSONObject("data").getString("source"));
        assertEquals("",log.error());
    }

    @Test public void nonfiniteAndMissingFieldsAreExplicitJsonNullRatherThanZero() throws Exception {
        JSONObject payload=new JSONObject();
        GnssDiagnosticLog.put(payload,"missing",null);
        GnssDiagnosticLog.put(payload,"nan",Double.NaN);
        GnssDiagnosticLog.put(payload,"infinity",Float.POSITIVE_INFINITY);
        GnssDiagnosticLog.put(payload,"zero",0.0);
        GnssDiagnosticLog.put(payload,"clockNanos",1469664000123456789L);
        log.event("raw_test",payload);
        JSONObject data=new JSONObject(text(entries(log.snapshot(context,new JSONObject(),null))
                .get("events-0.jsonl")).trim()).getJSONObject("data");
        assertTrue(data.has("missing"));assertTrue(data.isNull("missing"));
        assertTrue(data.isNull("nan"));assertTrue(data.isNull("infinity"));
        assertEquals(0,data.getDouble("zero"),0);
        assertEquals(1469664000123456789L,data.getLong("clockNanos"));
    }

    @Test public void rotationKeepsFourPartsWithCompleteOrderedJsonRecords() throws Exception {
        char[] chars=new char[1100000];Arrays.fill(chars,'x');String blob=new String(chars);
        for(int i=0;i<20;i++)log.event("rotation_test",new JSONObject().put("index",i).put("blob",blob));
        Map<String,byte[]> zip=entries(log.snapshot(context,new JSONObject(),null));
        int parts=0,previous=-1,first=-1,records=0;
        for(Map.Entry<String,byte[]> entry:zip.entrySet()){
            if(!entry.getKey().startsWith("events-"))continue;
            parts++;
            assertTrue(entry.getValue().length<5L*1024*1024);
            for(String line:text(entry.getValue()).trim().split("\n")){
                JSONObject record=new JSONObject(line);
                assertEquals("rotation_test",record.getString("type"));
                int index=record.getJSONObject("data").getInt("index");
                if(first<0)first=index;
                if(previous>=0)assertEquals(previous+1,index);
                previous=index;records++;
            }
        }
        assertEquals(4,parts);assertTrue(first>0);assertEquals(19,previous);
        assertTrue(records>0&&records<20);assertEquals("",log.error());
    }

    @Test public void storageFailureIsVisibleToTheEngine() throws Exception {
        File obstructingFile=new File(context.getFilesDir(),"gnss-diagnostics");
        assertTrue(obstructingFile.createNewFile());
        log.simple("failure_test","must fail storage");
        assertFalse(log.error().isEmpty());
    }

    @Test public void rejectedNavigationImportPreservesPreviousValidCache() throws Exception {
        assertTrue(NativeRtkLib.available());
        File valid=new File(context.getCacheDir(),"fixture.nav");
        Context instrumentation=InstrumentationRegistry.getInstrumentation().getContext();
        try(InputStream in=instrumentation.getAssets().open("gnss-replay/07590920.05n");
            OutputStream out=new FileOutputStream(valid)){GnssNavigationStore.copyBounded(in,out);}
        GnssNavigationStore store=new GnssNavigationStore(context);
        assertNull(store.cachedFile());
        int accepted=store.install(context,Uri.fromFile(valid));assertTrue(accepted>0);
        byte[] original=read(store.cachedFile());
        File invalid=new File(context.getCacheDir(),"invalid.nav");
        try(OutputStream out=new FileOutputStream(invalid)){out.write("not a RINEX NAV file".getBytes(StandardCharsets.US_ASCII));}
        try{store.install(context,Uri.fromFile(invalid));fail("Malformed input must not replace valid cache");}
        catch(IOException expected){assertFalse(expected.getMessage().isEmpty());}
        assertArrayEquals(original,read(store.cachedFile()));
        try(NativeRtkLib engine=new NativeRtkLib()){assertEquals(accepted,store.loadInto(engine));}
        File[] leftovers=new File(context.getFilesDir(),"gnss-navigation").listFiles((dir,name)->name.startsWith("nav-"));
        assertNotNull(leftovers);assertEquals(0,leftovers.length);
    }

    @Test public void exportKeepsLoadedNavigationAndDigestUntilExplicitReload() throws Exception {
        Context instrumentation=InstrumentationRegistry.getInstrumentation().getContext();
        byte[] original;
        try(InputStream in=instrumentation.getAssets().open("gnss-replay/07590920.05n")){original=bytes(in);}
        File first=new File(context.getCacheDir(),"first.nav");
        try(OutputStream out=new FileOutputStream(first)){out.write(original);}
        GnssNavigationStore store=new GnssNavigationStore(context);
        int records=store.install(context,Uri.fromFile(first));assertTrue(records>0);
        try(NativeRtkLib engine=new NativeRtkLib()){
            assertEquals(records,store.loadInto(engine));
            File loadedBefore=store.loadedFile();String digestBefore=store.loadedDigest();
            assertNotNull(loadedBefore);assertArrayEquals(original,read(loadedBefore));
            assertEquals(digest(original),digestBefore);
            assertNotEquals(store.cachedFile().getCanonicalPath(),loadedBefore.getCanonicalPath());

            // An additional valid COMMENT changes the file digest without inventing
            // different satellite data. Installation and native reload are separate
            // operations, as they are on the app IO and GNSS worker threads.
            String text=new String(original,StandardCharsets.US_ASCII);
            int marker=text.indexOf("END OF HEADER");assertTrue(marker>=60);
            int lineStart=text.lastIndexOf('\n',marker)+1;
            String comment=String.format(Locale.US,"%-60s%-20s\n","RG8 isolated navigation replacement test","COMMENT");
            byte[] replacement=(text.substring(0,lineStart)+comment+text.substring(lineStart)).getBytes(StandardCharsets.US_ASCII);
            File second=new File(context.getCacheDir(),"second.nav");
            try(OutputStream out=new FileOutputStream(second)){out.write(replacement);}
            assertEquals(records,store.install(context,Uri.fromFile(second)));
            assertArrayEquals(replacement,read(store.cachedFile()));
            assertArrayEquals("A cache replacement must not rewrite the running engine's input",original,read(store.loadedFile()));
            assertEquals(digestBefore,store.loadedDigest());
            Map<String,byte[]> beforeReload=entries(log.snapshot(context,
                    new JSONObject().put("navigationSha256",store.loadedDigest()),store.loadedFile()));
            assertArrayEquals(original,beforeReload.get("navigation.nav"));
            assertEquals(digestBefore,new JSONObject(text(beforeReload.get("status.json"))).getString("navigationSha256"));

            assertEquals(records,store.loadInto(engine));
            assertFalse("Only the previous session copy is retired after successful reload",loadedBefore.exists());
            assertEquals(digest(replacement),store.loadedDigest());
            assertNotEquals(digestBefore,store.loadedDigest());
            Map<String,byte[]> afterReload=entries(log.snapshot(context,
                    new JSONObject().put("navigationSha256",store.loadedDigest()),store.loadedFile()));
            assertArrayEquals(replacement,afterReload.get("navigation.nav"));
            assertEquals(digest(replacement),new JSONObject(text(afterReload.get("status.json"))).getString("navigationSha256"));
        }
    }

    @Test public void startupRemovesOnlyOwnedOrphansAndPreservesPersistentNavigation() throws Exception {
        Context instrumentation=InstrumentationRegistry.getInstrumentation().getContext();
        byte[] original;
        try(InputStream in=instrumentation.getAssets().open("gnss-replay/07590920.05n")){original=bytes(in);}
        File input=new File(context.getCacheDir(),"startup-fixture.nav");
        try(OutputStream out=new FileOutputStream(input)){out.write(original);}
        GnssNavigationStore first=new GnssNavigationStore(context);
        int records=first.install(context,Uri.fromFile(input));assertTrue(records>0);
        File folder=first.cachedFile().getParentFile();

        // Model files left when process death bypasses install/load finally blocks.
        File staged=File.createTempFile("nav-",".tmp",folder);
        File loaded=File.createTempFile("loaded-",".nav",folder);
        for(File orphan:new File[]{staged,loaded})
            try(OutputStream out=new FileOutputStream(orphan)){out.write(original);}
        Map<File,byte[]> preserved=new LinkedHashMap<>();
        preserved.put(new File(folder,"broadcast.nav"),original);
        preserved.put(new File(folder,"broadcast.nav.bak"),original);
        preserved.put(new File(folder,"broadcast.nav.new"),original);
        for(String name:new String[]{"nav-manual.tmp","nav-123.txt","loaded-reference.nav","notes.txt"})
            preserved.put(new File(folder,name),("preserve "+name).getBytes(StandardCharsets.US_ASCII));
        for(Map.Entry<File,byte[]> entry:preserved.entrySet())
            try(OutputStream out=new FileOutputStream(entry.getKey())){out.write(entry.getValue());}
        File matchingDirectory=new File(folder,"nav-123456.tmp");assertTrue(matchingDirectory.mkdir());
        File nested=new File(matchingDirectory,"preserve.txt");
        try(OutputStream out=new FileOutputStream(nested)){out.write(original);}

        GnssNavigationStore restarted=new GnssNavigationStore(context);
        assertFalse("Abandoned import staging must not accumulate",staged.exists());
        assertFalse("Abandoned loaded snapshots must be retired",loaded.exists());
        for(Map.Entry<File,byte[]> entry:preserved.entrySet())
            assertArrayEquals("Startup must preserve "+entry.getKey().getName(),entry.getValue(),read(entry.getKey()));
        assertTrue("Cleanup must not recurse into matching directories",matchingDirectory.isDirectory());
        assertArrayEquals(original,read(nested));
        // AtomicFile may recover its backup during this read; startup itself left it intact.
        try(NativeRtkLib engine=new NativeRtkLib()){
            assertEquals(records,restarted.loadInto(engine));
            assertArrayEquals(original,read(restarted.loadedFile()));
            assertEquals(digest(original),restarted.loadedDigest());
        }
    }

    private static String digest(byte[] bytes)throws Exception{
        StringBuilder hex=new StringBuilder();
        for(byte value:MessageDigest.getInstance("SHA-256").digest(bytes))
            hex.append(String.format(Locale.US,"%02x",value&255));
        return hex.toString();
    }

    private static Location fix(double lat,double lon,double z,long elapsed,long utc){
        Location x=new Location(LocationManager.GPS_PROVIDER);x.setLatitude(lat);x.setLongitude(lon);
        x.setAltitude(z);x.setAccuracy(3);x.setVerticalAccuracyMeters(5);x.setTime(utc);x.setElapsedRealtimeNanos(elapsed);return x;
    }
    private static String text(byte[] bytes){assertNotNull(bytes);return new String(bytes,StandardCharsets.UTF_8);}
    private static byte[] read(File file)throws IOException{try(InputStream in=new FileInputStream(file)){return bytes(in);}}
    private static byte[] bytes(InputStream in)throws IOException{
        ByteArrayOutputStream out=new ByteArrayOutputStream();byte[] b=new byte[16384];int n;
        while((n=in.read(b))!=-1)out.write(b,0,n);return out.toByteArray();
    }
    private static Map<String,byte[]> entries(File file)throws IOException{
        Map<String,byte[]> result=new LinkedHashMap<>();
        try(ZipInputStream zip=new ZipInputStream(new FileInputStream(file))){ZipEntry e;
            while((e=zip.getNextEntry())!=null)result.put(e.getName(),bytes(zip));}
        return result;
    }
    private static void remove(File file,String boundary)throws IOException{
        String path=file.getCanonicalPath();
        if(!path.equals(boundary)&&!path.startsWith(boundary+File.separator))throw new IOException("Outside isolated test directory");
        File[] children=file.listFiles();if(children!=null)for(File child:children)remove(child,boundary);
        if(file.exists()&&!file.delete())throw new IOException("Cannot clean test file: "+file.getName());
    }
}
