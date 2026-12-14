package com.rg8.mobile;

import android.content.Context;
import android.net.Uri;
import android.util.AtomicFile;
import java.io.*;
import java.security.MessageDigest;

/** Optional user-supplied broadcast NAV input. Stored locally; freshness is checked per epoch. */
final class GnssNavigationStore {
    static final long MAX_BYTES=16L*1024*1024;
    private static final Object LOCK=new Object();
    private final File folder;
    private File loadedFile;
    private String loadedDigest="";
    GnssNavigationStore(Context context){
        folder=new File(context.getFilesDir(),"gnss-navigation");
        // The production engine creates one store before importing or loading NAV.
        // A killed process cannot run finally: retire its private numeric temp files,
        // never AtomicFile data/backups, unrelated names, or matching directories.
        synchronized(LOCK){
            File[] old=folder.listFiles((dir,name)->name.matches("(?:nav-[0-9]+\\.tmp|loaded-[0-9]+\\.nav)"));
            if(old!=null)for(File file:old)if(file.isFile())file.delete();
        }
    }
    private AtomicFile atomic(){return new AtomicFile(new File(folder,"broadcast.nav"));}
    int loadInto(NativeRtkLib engine) {
        synchronized(LOCK){
            File snapshot=null;
            try(InputStream in=atomic().openRead()) {
                snapshot=File.createTempFile("loaded-", ".nav",folder);
                try(OutputStream out=new FileOutputStream(snapshot)){copyBounded(in,out);}
                String digest=sha256(snapshot);
                int count=engine.importNavigation(snapshot.getAbsolutePath());
                if(count>0){File previous=loadedFile;loadedFile=snapshot;loadedDigest=digest;snapshot=null;if(previous!=null)previous.delete();}
                return count;
            }catch(FileNotFoundException unavailable){return 0;}
            catch(IOException failure){return -1;}
            finally{if(snapshot!=null)snapshot.delete();}
        }
    }
    File loadedFile(){synchronized(LOCK){return loadedFile;}}
    String loadedDigest(){synchronized(LOCK){return loadedDigest;}}
    File cachedFile(){synchronized(LOCK){try(InputStream ignored=atomic().openRead()){return atomic().getBaseFile();}catch(IOException unavailable){return null;}}}
    private static String sha256(File file)throws IOException {
        try{
            MessageDigest digest=MessageDigest.getInstance("SHA-256");
            try(InputStream in=new FileInputStream(file)){byte[] b=new byte[16384];int n;while((n=in.read(b))!=-1)digest.update(b,0,n);}
            StringBuilder hex=new StringBuilder();for(byte value:digest.digest())hex.append(String.format(java.util.Locale.US,"%02x",value&255));return hex.toString();
        }catch(java.security.NoSuchAlgorithmException impossible){throw new IOException(impossible);}
    }
    static long copyBounded(InputStream in,OutputStream out)throws IOException {
        byte[] b=new byte[16384];long total=0;int n;
        while((n=in.read(b))!=-1){total+=n;if(total>MAX_BYTES)throw new IOException("Berkas navigasi melebihi 16 MB.");out.write(b,0,n);}
        if(total==0)throw new IOException("Berkas navigasi kosong.");return total;
    }
    int install(Context context,Uri uri)throws IOException {
        if(!NativeRtkLib.available())throw new IOException("RTKLIB belum tersedia pada perangkat.");
        if(!folder.isDirectory()&&!folder.mkdirs())throw new IOException("Penyimpanan navigasi belum tersedia.");
        File staged=File.createTempFile("nav-", ".tmp",folder);
        try {
            try(InputStream in=context.getContentResolver().openInputStream(uri);OutputStream out=new FileOutputStream(staged)){
                if(in==null)throw new IOException("Berkas belum dapat dibaca.");copyBounded(in,out);
            }
            final int accepted;
            try(NativeRtkLib validator=new NativeRtkLib()){
                accepted=validator.importNavigation(staged.getAbsolutePath());
                if(accepted<=0)throw new IOException("Pilih RINEX NAV 2/3 yang memuat ephemeris GPS atau Galileo lengkap. Berkas observasi bukan data navigasi.");
            }
            synchronized(LOCK){
                AtomicFile storage=atomic();FileOutputStream transaction=null;
                try{
                    transaction=storage.startWrite();
                    try(InputStream in=new FileInputStream(staged)){copyBounded(in,transaction);}
                    storage.finishWrite(transaction);transaction=null;
                }catch(IOException failure){if(transaction!=null)storage.failWrite(transaction);throw failure;}
            }
            return accepted;
        }finally{if(staged.exists())staged.delete();}
    }
}
