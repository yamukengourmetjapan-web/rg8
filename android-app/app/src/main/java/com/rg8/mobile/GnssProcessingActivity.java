package com.rg8.mobile;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.widget.*;
import org.json.JSONObject;
import java.io.*;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Optional GNSS processing details; map and section retain their existing layout. */
public final class GnssProcessingActivity extends Activity {
    private static final int PICK_NAV=5101,SAVE_LOG=5102,PERMISSION=5103;
    private static final int BG=0xff080d14,CARD=0xff14202d,TEXT=0xffedf5f8,MUTED=0xff92a5b5,CYAN=0xff48e7df;
    private static final String DIAGNOSTIC_NOTE="Rekaman mencakup pengamatan satelit dan koordinat untuk memeriksa hasil bersama tim survey.";
    private static final ExecutorService WRITER=Executors.newSingleThreadExecutor();
    private final Handler main=new Handler(Looper.getMainLooper());
    private GnssPositionEngine engine;
    private TextView status,counts,navigation,note;
    private Button importButton,exportButton;
    private String stagedExport;
    private String lastLogError="";
    private boolean resumed,exporting;
    private final GnssPositionEngine.Listener listener=(location,state)->refresh();
    private final Runnable tick=new Runnable(){public void run(){if(resumed){refresh();main.postDelayed(this,1000);}}};

    @Override public void onCreate(Bundle state){
        super.onCreate(state);engine=GnssPositionEngine.get(this);
        if(state!=null)stagedExport=state.getString("stagedExport");
        getWindow().setStatusBarColor(BG);getWindow().setNavigationBarColor(BG);
        ScrollView scroll=new ScrollView(this);scroll.setBackgroundColor(BG);
        LinearLayout page=column();page.setPadding(dp(18),dp(12),dp(18),dp(24));scroll.addView(page);
        page.addView(button("‹  Kembali",v->finish()));
        page.addView(label("Pemrosesan GNSS",25,TEXT,true),space(16));
        page.addView(label("Posisi diproses langsung di perangkat.",13,MUTED,false),space(6));
        LinearLayout panel=card();
        status=label("Menunggu lokasi",17,CYAN,true);panel.addView(status);
        counts=label("",13,TEXT,false);panel.addView(counts,space(12));
        page.addView(panel,space(18));
        LinearLayout nav=card();nav.addView(label("Data navigasi offline",17,TEXT,true));
        navigation=label("",12,MUTED,false);nav.addView(navigation,space(8));
        nav.addView(label("Untuk GPS + Galileo, pilih berkas RINEX NAV 3 berisi orbit GPS dan Galileo I/NAV pada waktu pengamatan. RINEX NAV 2 tetap dapat dipakai untuk GPS. Masa berlaku diperiksa saat menghitung.",12,MUTED,false),space(10));
        importButton=button("Impor navigasi",v->chooseNavigation());nav.addView(importButton,space(12));
        page.addView(nav,space(14));
        exportButton=button("Simpan diagnosis GNSS",v->export());page.addView(exportButton,space(16));
        note=label(DIAGNOSTIC_NOTE,12,MUTED,false);page.addView(note,space(8));
        setContentView(scroll);
        if(checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)!=PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION,Manifest.permission.ACCESS_COARSE_LOCATION},PERMISSION);
    }
    @Override protected void onResume(){super.onResume();resumed=true;engine.acquire(listener);main.post(tick);}
    @Override protected void onPause(){resumed=false;main.removeCallbacks(tick);engine.release(listener);super.onPause();}
    @Override protected void onSaveInstanceState(Bundle b){b.putString("stagedExport",stagedExport);super.onSaveInstanceState(b);}
    @Override public void onRequestPermissionsResult(int r,String[] p,int[] g){super.onRequestPermissionsResult(r,p,g);if(r==PERMISSION&&resumed)engine.acquire(listener);}
    private void refresh(){
        if(status==null||isFinishing()||isDestroyed())return;
        JSONObject d=engine.diagnosticSnapshot(),n=d.optJSONObject("native");
        status.setText(engine.status());
        String text="Pengamatan valid: GPS "+d.optInt("validGpsL1")+" · Galileo "+d.optInt("validGalileoE1")
            +"\nTotal pengamatan diterima: "+d.optInt("rawInputs")
            +"\nPesan navigasi diterima: "+d.optInt("navCallbacks")
            +"\nFrame navigasi valid: "+d.optInt("navFramesAccepted")
            +"\nEphemeris cocok pada perhitungan terakhir: "+(n==null?0:n.optInt("matchedEphemerides"))
            +"\nSatelit RTKLIB: GPS "+(n==null?0:n.optInt("usedGps"))+" · Galileo "+(n==null?0:n.optInt("usedGalileo"));
        counts.setText(text);
        navigation.setText(d.optString("navigationFile","Tanpa berkas navigasi tambahan"));
        importButton.setEnabled(!engine.importingNavigation());
        importButton.setText(engine.importingNavigation()?"Memproses navigasi…":"Impor navigasi");
        String logError=d.optString("logError");
        if(!logError.isEmpty())note.setText(logError);
        else if(!lastLogError.isEmpty()&&note.getText().toString().equals(lastLogError))note.setText(DIAGNOSTIC_NOTE);
        lastLogError=logError;
    }
    private void chooseNavigation(){
        if(engine.importingNavigation())return;
        Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
        try{startActivityForResult(i,PICK_NAV);}catch(android.content.ActivityNotFoundException absent){toast("Pemilih berkas belum tersedia.");}
    }
    private void export(){
        if(exporting)return;exporting=true;exportButton.setEnabled(false);note.setText("Menyiapkan rekaman diagnosis…");
        engine.exportDiagnostics((file,error)->{
            exporting=false;
            if(isFinishing()||isDestroyed()){if(file!=null)file.delete();return;}
            exportButton.setEnabled(true);
            if(error!=null||file==null){note.setText(error==null?"Rekaman belum tersedia.":error);return;}
            stagedExport=file.getName();
            String name="RG8_Diagnosis_GNSS_"+new SimpleDateFormat("yyyyMMdd_HHmmss",Locale.US).format(new Date())+".zip";
            Intent i=new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/zip").putExtra(Intent.EXTRA_TITLE,name);
            try{startActivityForResult(i,SAVE_LOG);}catch(android.content.ActivityNotFoundException absent){file.delete();stagedExport=null;toast("Pemilih penyimpanan belum tersedia.");}
        });
    }
    @Override protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);
        if(request==PICK_NAV&&result==RESULT_OK&&data!=null&&data.getData()!=null){
            note.setText("Memeriksa data navigasi…");
            engine.importNavigation(data.getData(),(records,error)->{
                if(isFinishing()||isDestroyed())return;
                note.setText(error==null?"Navigasi tersimpan. RTKLIB memeriksa kecocokan waktu dan satelit pada pengamatan berikutnya.":error);refresh();
            });refresh();
        }
        if(request==SAVE_LOG){
            final String name=stagedExport;stagedExport=null;
            if(name==null||!name.matches("RG8_GNSS_diagnosis_[A-Za-z0-9_-]+\\.zip"))return;
            final File source=new File(getCacheDir(),name);
            if(result!=RESULT_OK||data==null||data.getData()==null){source.delete();return;}
            final Uri destination=data.getData();final android.content.Context app=getApplicationContext();
            WRITER.execute(()->{
                String message="Diagnosis GNSS berhasil disimpan.";
                try(InputStream in=new FileInputStream(source);OutputStream out=app.getContentResolver().openOutputStream(destination,"wt")){
                    if(out==null)throw new IOException("output");byte[] b=new byte[16384];int n;while((n=in.read(b))!=-1)out.write(b,0,n);out.flush();
                }catch(Exception failure){message="Diagnosis belum berhasil disimpan.";}
                finally{source.delete();}
                final String shown=message;main.post(()->Toast.makeText(app,shown,Toast.LENGTH_LONG).show());
            });
        }
    }
    private void toast(String text){Toast.makeText(this,text,Toast.LENGTH_LONG).show();}
    private int dp(int n){return Math.round(n*getResources().getDisplayMetrics().density);}
    private LinearLayout column(){LinearLayout x=new LinearLayout(this);x.setOrientation(LinearLayout.VERTICAL);return x;}
    private LinearLayout card(){LinearLayout x=column();x.setPadding(dp(16),dp(16),dp(16),dp(16));GradientDrawable s=new GradientDrawable();s.setColor(CARD);s.setCornerRadius(dp(16));s.setStroke(dp(1),0xff29394a);x.setBackground(s);return x;}
    private TextView label(String t,int size,int color,boolean bold){TextView v=new TextView(this);v.setText(t);v.setTextColor(color);v.setTextSize(size);v.setLineSpacing(dp(3),1f);if(bold)v.setTypeface(null,Typeface.BOLD);return v;}
    private Button button(String title,android.view.View.OnClickListener action){Button b=new Button(this);b.setText(title);b.setAllCaps(false);FieldUiStyle.button(this,b,true);b.setOnClickListener(action);return b;}
    private LinearLayout.LayoutParams space(int top){LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,-2);p.topMargin=dp(top);return p;}
}
