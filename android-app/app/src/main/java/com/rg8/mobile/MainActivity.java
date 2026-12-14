package com.rg8.mobile;

import android.Manifest;
import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.location.Location;
import android.location.LocationManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.widget.*;
import org.json.JSONObject;
import java.io.File;
import java.io.IOException;
import java.util.Locale;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/** Field workspace: the map, compact GPS information, and section navigation. */
public final class MainActivity extends Activity {
    private static final int LOC = 4102;
    private static final int BG=0xff080d14, CYAN=0xff48e7df, TEXT=0xffedf5f8, MUTED=0xff92a5b5, AMBER=0xffffb45e;
    private static final String DATA_CHANGED="com.rg8.mobile.DATA_CHANGED";
    private ProjectStore store;
    private OrthoMapView map, detailMap;
    private OrthoReference reference;
    private TextView gpsChip, mapMessage, sourceLabel, sectionNote;
    private TextView detailTitle, overlayNote, resultTitle, resultValue, resultDescription, resultElevations;
    private LinearLayout resultCard;
    private String sectionLabel;
    private boolean detailFollow=true;
    private final ExecutorService analysisWorker=Executors.newFixedThreadPool(2);
    private Future<?> overlayTask, focusTask, lineTask;
    private volatile long overlayRequest, focusRequest, lineRequest;
    private String overlayKey="", focusKey="", lineKey="";
    private double globalCellMeters=Double.NaN,focusCellMeters=Double.NaN;
    private Button sectionButton;
    private LocationManager locations;
    private GnssPositionEngine positionEngine;
    private GnssPositionEngine.Listener positionListener;
    private TextView coordinateX, coordinateY, coordinateZ, coordinateStatus;
    private Button savePosition;
    private Location gps;
    private boolean receiverRegistered, resumed;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final ExecutorService mapWorker=Executors.newSingleThreadExecutor();
    private Future<?> mapTask;
    private long mapRequest;
    private String mapKey=null, restoredKey;
    private Bundle restoredViewport;
    private Bundle restoredDetailViewport;
    private boolean restoredDetailFollow=true;
    private final Runnable ticker=new Runnable() {
        @Override public void run() {
            updateGps();
            if(resumed) main.postDelayed(this,1000L);
        }
    };
    private final BroadcastReceiver dataReceiver=new BroadcastReceiver() {
        @Override public void onReceive(Context context,Intent intent) {
            if(SectionLabelStore.CHANGED_ACTION.equals(intent.getAction())) {
                refreshSectionLabel();lineKey="";updateSectionAccess();
            } else reloadProject();
        }
    };

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        // Keep the field coordinate readout active while the phone is set down for observation.
        getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        // Do not construct the map, decode an ortho, or request GPS for an incomplete project.
        if(!readReadyProject())return;
        com.tom_roush.pdfbox.android.PDFBoxResourceLoader.init(getApplicationContext());
        locations=(LocationManager)getSystemService(LOCATION_SERVICE);
        if(state!=null){
            restoredKey=state.getString("mapKey");restoredViewport=state.getBundle("viewport");
            restoredDetailViewport=state.getBundle("detailViewport");
            restoredDetailFollow=state.getBoolean("detailFollow",true);
        }
        build();
        loadMap();
        if(!hasLocationPermission()) requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION},LOC);
    }

    private void build() {
        LinearLayout page=column();
        page.setBackgroundColor(BG);
        LinearLayout header=row();
        header.setPadding(dp(10),dp(2),dp(10),dp(2));
        ImageView logo=new ImageView(this);
        Bitmap mark=logoBitmap();
        if(mark!=null)logo.setImageBitmap(mark);
        logo.setScaleType(ImageView.ScaleType.FIT_CENTER);
        header.addView(logo,new LinearLayout.LayoutParams(dp(24),dp(24)));
        LinearLayout heading=column();heading.setPadding(dp(8),0,0,0);
        TextView title=text("Peta Desain",14,TEXT,true);
        heading.addView(title);
        sourceLabel=text("RG8 · ROCK GEOMETRY EIGHT",9,MUTED,false);
        sourceLabel.setSingleLine(true);sourceLabel.setEllipsize(android.text.TextUtils.TruncateAt.END);
        heading.addView(sourceLabel);
        header.addView(heading,new LinearLayout.LayoutParams(0,-2,1));
        page.addView(header);
        buildCoordinateCard(page);

        ScrollView fieldScroll=new ScrollView(this);fieldScroll.setFillViewport(true);
        LinearLayout fieldContent=column();fieldScroll.addView(fieldContent);
        page.addView(fieldScroll,new LinearLayout.LayoutParams(-1,0,1));
        LinearLayout workspaces=column();
        workspaces.setPadding(dp(8),0,dp(8),0);
        FrameLayout workspace=new FrameLayout(this);
        map=new OrthoMapView(this);
        map.setMinimumHeight(0);
        map.setShowStatusMessage(false);
        workspace.addView(map,new FrameLayout.LayoutParams(-1,-1));
        gpsChip=text("Mencari GPS…",10,AMBER,true);
        gpsChip.setPadding(dp(7),dp(4),dp(7),dp(4));
        gpsChip.setBackground(shape(0xee14202d,8,0xff29394a));
        FrameLayout.LayoutParams gpsParams=new FrameLayout.LayoutParams(-2,-2,Gravity.TOP|Gravity.START);
        gpsParams.setMargins(dp(8),dp(8),dp(8),0);
        workspace.addView(gpsChip,gpsParams);
        View mapControls=addZoomControls(workspace,map);
        alignMapFurniture(map,gpsChip,mapControls);
        mapMessage=text("",10,TEXT,false);
        mapMessage.setPadding(dp(8),dp(4),dp(8),dp(4));
        mapMessage.setBackground(shape(0xee14202d,12,0xff29394a));
        FrameLayout.LayoutParams messageParams=new FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM);
        messageParams.setMargins(dp(8),0,dp(60),dp(48));
        workspace.addView(mapMessage,messageParams);
        decorateMap(workspace);
        workspaces.addView(workspace,new LinearLayout.LayoutParams(-1,0,1));

        FrameLayout detailWorkspace=new FrameLayout(this);
        detailMap=new OrthoMapView(this);
        detailMap.setMinimumHeight(0);
        detailMap.setShowStatusMessage(false);
        detailMap.setOnTouchListener((v,event)->{
            if(event.getActionMasked()==android.view.MotionEvent.ACTION_DOWN)detailFollow=false;
            return false;
        });
        detailWorkspace.addView(detailMap,new FrameLayout.LayoutParams(-1,-1));
        detailTitle=text("AREA SECTION",10,CYAN,true);
        detailTitle.setPadding(dp(7),dp(4),dp(7),dp(4));
        detailTitle.setBackground(shape(0xee14202d,8,0xff29394a));
        FrameLayout.LayoutParams detailTitleParams=new FrameLayout.LayoutParams(-2,-2,Gravity.TOP|Gravity.START);
        detailTitleParams.setMargins(dp(8),dp(8),dp(55),0);
        detailWorkspace.addView(detailTitle,detailTitleParams);
        View detailControls=addZoomControls(detailWorkspace,detailMap);
        alignMapFurniture(detailMap,detailTitle,detailControls);
        decorateMap(detailWorkspace);
        LinearLayout.LayoutParams detailParams=new LinearLayout.LayoutParams(-1,0,1f);
        detailParams.topMargin=dp(4);
        workspaces.addView(detailWorkspace,detailParams);
        // Allocate all remaining viewport space to the maps after the other content is measured.
        // Short screens can still scroll without squeezing map controls together.
        fieldContent.addView(workspaces,new LinearLayout.LayoutParams(-1,dp(320)));

        overlayNote=text("Warna menunjukkan selisih elevasi model.",9,MUTED,false);
        overlayNote.setPadding(dp(12),dp(2),dp(12),dp(2));
        fieldContent.addView(overlayNote);
        buildResultCard(fieldContent);

        LinearLayout controls=row();controls.setPadding(dp(10),0,dp(10),0);
        controls.addView(action("Seluruh Peta",v->{detailFollow=false;map.fitToMap();detailMap.fitToMap();}),weighted(0));
        controls.addView(action("Lokasiku",v->{
            detailFollow=true;
            boolean centered=map.centerOnGps();detailMap.centerOnGps();
            lineKey="";updateSectionAccess();
            if(!centered)toast("Lokasi belum tersedia di dalam cakupan peta.");
        }),weighted(7));
        sectionButton=action("View Section",v->openSection());
        sectionButton.setEnabled(false);
        sectionButton.setAlpha(.4f);
        controls.addView(sectionButton,weighted(7));
        page.addView(controls);
        sectionNote=text("Penampang belum tersedia. Peta sedang disiapkan.",9,MUTED,false);
        sectionNote.setPadding(dp(12),0,dp(12),0);
        page.addView(sectionNote);
        LinearLayout navigation=row();navigation.setPadding(dp(10),0,dp(10),0);
        navigation.setBackgroundColor(0xff101823);
        Button data=nav("Data Proyek",false,v->openData());
        Button design=nav("Peta Desain",true,v->{});
        navigation.addView(data,weighted(0));navigation.addView(design,weighted(8));
        page.addView(navigation);
        View.OnLayoutChangeListener fitMaps=(v,l,t,r,b,oldL,oldT,oldR,oldB)->
                fitMapsToViewport(fieldScroll,fieldContent,workspaces);
        fieldScroll.addOnLayoutChangeListener(fitMaps);
        fieldContent.addOnLayoutChangeListener(fitMaps);
        overlayNote.addOnLayoutChangeListener(fitMaps);
        resultCard.addOnLayoutChangeListener(fitMaps);
        setContentView(page);
        refreshSectionLabel();
    }

    private void fitMapsToViewport(ScrollView viewport,LinearLayout content,LinearLayout workspaces) {
        int available=viewport.getHeight()-viewport.getPaddingTop()-viewport.getPaddingBottom();
        if(available<=0)return;
        int other=content.getPaddingTop()+content.getPaddingBottom();
        for(int i=0;i<content.getChildCount();i++) {
            View child=content.getChildAt(i);
            if(child==workspaces||child.getVisibility()==View.GONE)continue;
            other+=child.getMeasuredHeight();
            if(child.getLayoutParams() instanceof android.view.ViewGroup.MarginLayoutParams) {
                android.view.ViewGroup.MarginLayoutParams margins=(android.view.ViewGroup.MarginLayoutParams)child.getLayoutParams();
                other+=margins.topMargin+margins.bottomMargin;
            }
        }
        int height=Math.max(dp(320),available-other);
        LinearLayout.LayoutParams params=(LinearLayout.LayoutParams)workspaces.getLayoutParams();
        if(params.height!=height){params.height=height;workspaces.setLayoutParams(params);}
    }

    private void decorateMap(FrameLayout panel) {
        panel.setBackground(shape(0xff0a121c,14,0xff2d4354));
        panel.setClipToOutline(true);
    }

    /** One measured XYZ, separate from the unchanged TIN comparison card and section. */
    private void buildCoordinateCard(LinearLayout page) {
        LinearLayout card=row();card.setPadding(dp(8),dp(3),dp(8),dp(3));
        card.setBackground(shape(0xff101e2b,13,0xff2b4d5b));
        LinearLayout readings=column();
        LinearLayout coordinates=row();
        coordinateX=coordinateColumn(coordinates,"X · E",1.1f);
        coordinateY=coordinateColumn(coordinates,"Y · N",1.35f);
        coordinateZ=coordinateColumn(coordinates,"Z · m",1f);
        readings.addView(coordinates);
        coordinateStatus=text("Menunggu posisi GNSS…",10,MUTED,false);
        savePosition=action("Simpan\n—",v->saveMeasuredPosition());
        savePosition.setTextSize(10);savePosition.setMaxLines(2);
        savePosition.setContentDescription("Simpan titik koordinat. Skor mutu estimasi belum tersedia.");
        savePosition.setEnabled(false);savePosition.setAlpha(.4f);
        LinearLayout.LayoutParams buttonParams=new LinearLayout.LayoutParams(dp(56),dp(48));
        buttonParams.leftMargin=dp(4);
        android.content.res.Configuration configuration=getResources().getConfiguration();
        if(configuration.fontScale>1.15f) {
            // Preserve both button lines when the operator enlarges system text.
            buttonParams.width=dp((int)Math.ceil(56*configuration.fontScale));
            buttonParams.height=dp((int)Math.ceil(48*configuration.fontScale));
        }
        if(configuration.screenWidthDp<360||configuration.fontScale>1.15f) {
            // Larger system text keeps the full width for complete coordinate values.
            card.setOrientation(LinearLayout.VERTICAL);
            card.addView(readings,new LinearLayout.LayoutParams(-1,-2));
            LinearLayout footer=row();
            footer.addView(coordinateStatus,new LinearLayout.LayoutParams(0,-2,1));
            footer.addView(savePosition,buttonParams);card.addView(footer);
        } else {
            readings.addView(coordinateStatus);
            card.addView(readings,new LinearLayout.LayoutParams(0,-2,1));
            card.addView(savePosition,buttonParams);
        }
        LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(-1,-2);
        params.setMargins(dp(8),0,dp(8),dp(3));page.addView(card,params);
    }

    private TextView coordinateColumn(LinearLayout row,String caption,float weight) {
        LinearLayout group=column();group.setPadding(0,0,dp(5),0);
        group.addView(text(caption,8,MUTED,true));
        TextView value=text("—",12,CYAN,true);value.setSingleLine(true);
        value.setAutoSizeTextTypeUniformWithConfiguration(10,12,1,android.util.TypedValue.COMPLEX_UNIT_SP);
        value.setTextIsSelectable(true);
        group.addView(value);row.addView(group,new LinearLayout.LayoutParams(0,-2,weight));
        return value;
    }

    private boolean usableMeasuredFix() {
        long now=android.os.SystemClock.elapsedRealtimeNanos();
        long stamp=gps==null?0:gps.getElapsedRealtimeNanos();
        long limit=gps!=null&&GnssPosition.SOURCE_RTKLIB.equals(GnssPosition.from(gps).source)
                ?GnssEpochBuilder.RTKLIB_MAX_AGE_NANOS:GnssEpochBuilder.ANDROID_MAX_AGE_NANOS;
        return gps!=null&&GnssEpochBuilder.fresh(stamp,now,limit)
                &&hasFinePermission()&&locationEnabled()
                &&store!=null&&store.triangleCrsEpsg()>0;
    }

    private void updateMeasuredCoordinates() {
        if(coordinateX==null)return;
        boolean available=usableMeasuredFix();
        if(!available) {
            coordinateX.setText("—");coordinateY.setText("—");coordinateZ.setText("—");
            coordinateStatus.setText(!hasFinePermission()?"Diperlukan izin lokasi presisi."
                    :!locationEnabled()?"Lokasi HP nonaktif."
                    :store==null||store.triangleCrsEpsg()==0?"Acuan koordinat proyek belum terverifikasi."
                    :"Menunggu posisi GNSS terkini…");
        } else {
            try {
                double[] xy=GeoTiffMetadata.projectWgs84(store.triangleCrsEpsg(),gps.getLatitude(),gps.getLongitude());
                GnssPosition fix=GnssPosition.from(gps);
                coordinateX.setText(String.format(Locale.ROOT,"%.3f",xy[0]));
                coordinateY.setText(String.format(Locale.ROOT,"%.3f",xy[1]));
                coordinateZ.setText(Double.isFinite(fix.displayedZ)?String.format(Locale.ROOT,"%.3f",fix.displayedZ):"—");
                String datum="EGM96".equals(fix.datum)?"Z estimasi EGM96"
                        :"WGS84_ELLIPSOID".equals(fix.datum)?"Z elipsoid WGS 84":"Z belum tersedia";
                coordinateStatus.setText(fix.sourceLabel()+" · "+datum+" · meter\n"
                        +(fix.stationaryAveraged?"Rata-rata diam · "+fix.stationarySamples+" sampel"
                        :"RTKLIB_SPP".equals(fix.source)?"RL proyek belum dicocokkan."
                        :fix.status));
                available=Double.isFinite(fix.displayedZ);
            } catch(RuntimeException invalid) {
                coordinateX.setText("—");coordinateY.setText("—");coordinateZ.setText("—");
                coordinateStatus.setText("Koordinat belum dapat dihitung.");available=false;
            }
        }
        GnssPosition qualityFix=GnssPosition.from(gps);
        String qualityBadge=GnssQuality.badge(available,qualityFix.horizontalAccuracyMeters,qualityFix.verticalAccuracyMeters);
        savePosition.setText("Simpan\n"+qualityBadge);
        savePosition.setContentDescription("Simpan titik koordinat. Estimasi kualitas GPS "+qualityBadge+".");
        savePosition.setEnabled(available);savePosition.setAlpha(available?1f:.4f);
    }

    private void saveMeasuredPosition() {
        if(!usableMeasuredFix()){updateGps();toast("Tunggu posisi GNSS terkini.");return;}
        try {
            Location frozen=new Location(gps);
            GnssPosition fix=GnssPosition.from(frozen);
            int epsg=store.triangleCrsEpsg();
            double[] xy=GeoTiffMetadata.projectWgs84(epsg,frozen.getLatitude(),frozen.getLongitude());
            GnssValidationRecord record=new GnssValidationRecord(epsg,xy[0],xy[1],fix.displayedZ,
                    fix.ellipsoidZ,fix.geoidN,fix.datum,fix.source,fix.fixTimeMillis,fix.elapsedRealtimeNanos,
                    System.currentTimeMillis(),fix.horizontalAccuracyMeters,fix.verticalAccuracyMeters,
                    fix.satellites,fix.status,fix.timestampProvenance,fix.utcTimeProvenance,
                    fix.accuracyKind,fix.stationaryAveraged,fix.stationarySamples,
                    fix.stationaryStartNanos,fix.stationaryEndNanos);
            startActivity(GnssValidationExportActivity.createIntent(this,record));
        } catch(IOException|RuntimeException unavailable) {
            toast("Titik belum dapat disimpan: "+unavailable.getMessage());
        }
    }

    private View addZoomControls(FrameLayout panel,OrthoMapView target) {
        LinearLayout buttons=column();
        Button plus=action("+",v->{if(target==detailMap)detailFollow=false;target.zoomIn();});
        Button minus=action("−",v->{if(target==detailMap)detailFollow=false;target.zoomOut();});
        plus.setTextSize(16);minus.setTextSize(16);
        for(Button button:new Button[]{plus,minus}) {
            // The small visible button keeps a 48 dp touch target for field use.
            FieldUiStyle.button(this,button,true);
            // Adjacent targets stay 48 dp tall while their 32 dp surfaces form a tight stack.
            button.setBackground(new android.graphics.drawable.InsetDrawable(button.getBackground(),dp(8),
                    button==plus?dp(16):0,dp(8),button==plus?0:dp(16)));
            button.setPadding(0,button==plus?dp(16):0,0,button==plus?0:dp(16));
            button.setIncludeFontPadding(false);button.setElevation(0);
        }
        plus.setContentDescription("Perbesar peta");minus.setContentDescription("Perkecil peta");
        buttons.addView(plus,new LinearLayout.LayoutParams(dp(48),dp(48)));
        LinearLayout.LayoutParams lower=new LinearLayout.LayoutParams(dp(48),dp(48));
        lower.topMargin=dp(4);
        buttons.addView(minus,lower);
        FrameLayout.LayoutParams params=new FrameLayout.LayoutParams(-2,-2,Gravity.TOP|Gravity.END);
        params.setMargins(0,dp(42),dp(2),0);
        panel.addView(buttons,params);
        return buttons;
    }

    private void alignMapFurniture(OrthoMapView target,TextView label,View controls) {
        target.setHudLayoutListener(frame->{
            if(frame.isEmpty()||frame.width()<dp(80)||frame.height()<dp(24)){
                label.setVisibility(View.GONE);controls.setVisibility(View.GONE);return;
            }
            label.setVisibility(View.VISIBLE);
            int left=Math.round(frame.left),top=Math.round(frame.top);
            FrameLayout.LayoutParams title=(FrameLayout.LayoutParams)label.getLayoutParams();
            title.gravity=Gravity.TOP|Gravity.LEFT;title.leftMargin=left;title.topMargin=top;
            title.rightMargin=dp(56);label.setLayoutParams(title);
            label.setMaxWidth(Math.max(dp(40),Math.round(frame.width())-dp(48)));
            FrameLayout.LayoutParams buttons=(FrameLayout.LayoutParams)controls.getLayoutParams();
            buttons.gravity=Gravity.TOP|Gravity.LEFT;
            buttons.leftMargin=Math.round(frame.right)-dp(40);buttons.topMargin=top+dp(20);
            buttons.rightMargin=0;controls.setLayoutParams(buttons);
            controls.setVisibility(frame.width()>=dp(80)&&frame.height()>=dp(120)?View.VISIBLE:View.GONE);
        });
    }

    private void buildResultCard(LinearLayout page) {
        resultCard=column();resultCard.setPadding(dp(9),dp(4),dp(9),dp(4));
        resultCard.setBackground(shape(0xff14202d,13,0xff2d4354));
        TextView caption=text("HASIL PADA POSISI GPS",8,MUTED,true);caption.setLetterSpacing(.12f);
        resultCard.addView(caption);
        LinearLayout headline=row();
        resultTitle=text("Menunggu posisi",12,TEXT,true);
        resultValue=text("—",18,TEXT,true);
        headline.addView(resultTitle,new LinearLayout.LayoutParams(0,-2,1));headline.addView(resultValue);
        resultCard.addView(headline);
        resultDescription=text("Posisi harus berada pada kedua model triangle.",10,MUTED,false);
        resultCard.addView(resultDescription);
        resultElevations=text("Desain —    Topo —",11,TEXT,true);
        resultElevations.setVisibility(View.GONE);
        LinearLayout.LayoutParams elevations=new LinearLayout.LayoutParams(-1,-2);elevations.topMargin=dp(2);
        resultCard.addView(resultElevations,elevations);
        LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(-1,-2);
        params.setMargins(dp(10),0,dp(10),0);page.addView(resultCard,params);
    }

    private void refreshSectionLabel() {
        try {sectionLabel=SectionLabelStore.current(this).label;}
        catch(IOException unreadable){sectionLabel=null;}
        if(detailTitle!=null)detailTitle.setText(sectionLabel==null?"AREA SECTION":"SECTION "+sectionLabel+"–"+sectionLabel+"′");
    }

    private void openSection() {
        if(!readReadyProject())return;
        SectionAccessPolicy.Result access=updateSectionAccess();
        if(!access.allowed())return;
        startActivity(new Intent(this,SectionActivity.class));
    }

    private void reloadProject() {
        if(isDestroyed()||isFinishing())return;
        if(readReadyProject()&&map!=null)loadMap();
    }

    private boolean readReadyProject() {
        try {
            store=new ProjectStore(this);
            if(store.readiness().isReady())return true;
        } catch(IOException failure) {
            store=null;
        }
        openData();
        return false;
    }

    private void openData() {
        resumed=false;
        main.removeCallbacks(ticker);
        stopGps();
        mapRequest++;
        if(mapTask!=null)mapTask.cancel(true);
        if(map!=null)map.clearRaster();
        clearAnalysis();
        if(detailMap!=null)detailMap.clearRaster();
        SectionLocationGate.clear();
        startActivity(new Intent(this,DataActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP|Intent.FLAG_ACTIVITY_SINGLE_TOP));
        finish();
    }

    private void loadMap() {
        TriangleModelSession.ensureLoaded(store);
        JSONObject item=store.input("ortho");
        String key=item==null?"":item.optString("sha256")+"|"+item.optString("fileName")+"|"+item.optString("relativePath");
        sourceLabel.setText(item==null?"RG8 · ROCK GEOMETRY EIGHT":item.optString("sourceName","Ortho"));
        if(key.equals(mapKey)){updateMapLocation();updateSectionAccess();return;}
        mapKey=key;
        long request=++mapRequest;
        if(mapTask!=null)mapTask.cancel(true);
        reference=null;map.clearRaster();detailMap.clearRaster();clearAnalysis();detailFollow=true;
        updateSectionAccess();
        if(item==null){
            map.setEmptyMessage("PETA BELUM DIMUAT");detailMap.setEmptyMessage("PETA BELUM DIMUAT");
            message("Tambahkan ortho melalui Data Proyek.");return;
        }
        map.setEmptyMessage("MEMBUKA PETA…");detailMap.setEmptyMessage("MEMBUKA PETA…");message("Membaca peta dan koordinat…");
        File file=new File(store.datasetDirectory("ortho"),item.optString("fileName",""));
        mapTask=mapWorker.submit(()->{
            try {
                OrthoRaster.Result raster=OrthoRaster.decode(file);
                OrthoReference geo;
                try{geo=OrthoReference.read(file,raster.sourceWidth,raster.sourceHeight);}
                catch(Exception invalid){raster.bitmap.recycle();throw invalid;}
                main.post(()->{
                    if(request!=mapRequest||isDestroyed()||isFinishing()){raster.bitmap.recycle();return;}
                    reference=geo;map.setRaster(raster.bitmap,geo.width,geo.height);
                    detailMap.setRaster(raster.bitmap,geo.width,geo.height);
                    map.setGeoReference(geo);detailMap.setGeoReference(geo);
                    SectionLocationGate.publish(store,geo);
                    if(key.equals(restoredKey)){
                        if(restoredViewport!=null)map.restoreViewport(restoredViewport);
                        if(restoredDetailViewport!=null)detailMap.restoreViewport(restoredDetailViewport);
                        detailFollow=restoredDetailFollow;
                    }
                    restoredViewport=null;restoredDetailViewport=null;restoredKey=null;
                    updateMapLocation();
                    updateSectionAccess();
                });
            } catch(CancellationException cancelled) {
            } catch(Exception failure) {
                main.post(()->{
                    if(request!=mapRequest||isDestroyed()||isFinishing())return;
                    map.setEmptyMessage("PETA BELUM SIAP");
                    detailMap.setEmptyMessage("PETA BELUM SIAP");
                    message(failure.getMessage()==null?"Peta gagal dibuka.":failure.getMessage());
                    updateSectionAccess();
                });
            }
        });
    }

    private void startGps() {
        if(locations==null||!hasLocationPermission()){updateGps();return;}
        positionEngine=GnssPositionEngine.get(this);
        if(positionListener==null)positionListener=(selected,status)->{
            gps=selected==null?null:new Location(selected);
            updateGps();
        };
        positionEngine.acquire(positionListener);
        gps=positionEngine.currentLocation();
        main.removeCallbacks(ticker);main.post(ticker);
    }

    private void updateGps() {
        if(gpsChip==null)return;
        if(positionEngine!=null)gps=positionEngine.currentLocation();
        boolean enabled=locationEnabled();
        boolean fresh=gps!=null&&gpsAge()<=30&&enabled;
        String label;
        if(!hasLocationPermission())label="Izinkan lokasi untuk GPS";
        else if(!enabled)label="Lokasi HP nonaktif";
        else if(gps==null)label="Mencari GPS…";
        else {
            label=fresh?(hasFinePermission()?"GPS":"Lokasi perkiraan"):"Posisi lama";
            if(gps.hasAccuracy())label+=String.format(Locale.ROOT," · ±%.1f m",gps.getAccuracy());
            if(!fresh)label+=" · "+ageLabel(gpsAge());
        }
        gpsChip.setText(label);gpsChip.setTextColor(fresh?CYAN:AMBER);
        updateMeasuredCoordinates();
        updateMapLocation();
        updateSectionAccess();
    }

    private SectionAccessPolicy.Result updateSectionAccess() {
        SectionLocationGate.Evaluation position=SectionLocationGate.evaluate(this,store,gps);
        SectionAccessPolicy.Result access=position.access;
        if(sectionButton!=null){
            sectionButton.setEnabled(access.allowed());
            sectionButton.setAlpha(access.allowed()?1f:.4f);
            sectionButton.setContentDescription(access.allowed()?"Buka tampilan penampang":access.message());
            sectionNote.setText(access.message());
            sectionNote.setVisibility(access.allowed()?View.GONE:View.VISIBLE);
        }
        if(resultTitle!=null)updateFieldAnalysis(position);
        return access;
    }

    private void updateFieldAnalysis(SectionLocationGate.Evaluation position) {
        TriangleModelSession.ProjectModels active=store==null?null:TriangleModelSession.getProject(store);
        ensureDifferenceOverlay(active);
        if(!position.access.allowed()) {
            clearFocusOverlay();
            lineRequest++;lineKey="";
            if(lineTask!=null)lineTask.cancel(true);
            detailMap.clearSectionLine();
            resultTitle.setText("HASIL BELUM TERSEDIA");resultTitle.setTextColor(MUTED);
            resultValue.setText("—");resultValue.setTextColor(MUTED);
            resultDescription.setText("Diperlukan posisi GPS terkini di kedua model.");
            resultElevations.setText("Desain —    Topo —");
            resultElevations.setVisibility(View.GONE);
            resultCard.setBackground(shape(0xff14202d,13,0xff2d4354));
            return;
        }
        FieldComparison comparison=FieldComparison.evaluate(position.design,position.topo,position.model.mode);
        resultTitle.setText(comparison.label);resultTitle.setTextColor(comparison.colorArgb);
        resultValue.setText(comparison.differenceText());resultValue.setTextColor(comparison.colorArgb);
        resultDescription.setText(position.model.mode==GeometryEngine.Mode.CUT?"PIT · Desain galian"
                :position.model.mode==GeometryEngine.Mode.FILL?"DISPOSAL · Desain timbunan"
                :"Jenis desain lama belum dikonfirmasi di Data Proyek.");
        resultElevations.setText(comparison.elevationsText());
        resultElevations.setVisibility(View.VISIBLE);
        resultCard.setBackground(shape(0xff14202d,13,comparison.colorArgb));
        ensureFocusedOverlay(position,active);
        updateSectionLine(position);
    }

    private void ensureDifferenceOverlay(TriangleModelSession.ProjectModels active) {
        if(reference==null||active==null) {
            if(!overlayKey.isEmpty()) {
                overlayRequest++;if(overlayTask!=null)overlayTask.cancel(true);
                overlayKey="";detailMap.clearDifferenceOverlay();
            }
            overlayNote.setText("Overlay menunggu model dan koordinat yang valid.");
            return;
        }
        String key=active.identity+"|"+mapKey;
        if(key.equals(overlayKey))return;
        overlayKey=key;
        clearFocusOverlay();globalCellMeters=Double.NaN;
        long request=++overlayRequest;
        if(overlayTask!=null)overlayTask.cancel(true);
        detailMap.clearDifferenceOverlay();
        overlayNote.setText("Menyiapkan warna selisih desain–topo…");
        OrthoReference geo=reference;
        overlayTask=analysisWorker.submit(()->{
            try {
                DifferenceOverlayGrid result=DifferenceOverlayGrid.render(
                        active.pit==null?null:active.pit.engine,active.disposal==null?null:active.disposal.engine,geo,active.epsg,256,
                        ()->Thread.currentThread().isInterrupted()||request!=overlayRequest);
                Bitmap overlay=Bitmap.createBitmap(result.argb,result.width,result.height,Bitmap.Config.ARGB_8888);
                main.post(()->{
                    if(request!=overlayRequest||isDestroyed()||isFinishing()){overlay.recycle();return;}
                    if(result.availableSamples==0){
                        overlay.recycle();
                        // A coarse grid may miss a thin patch found by the independent fine grid.
                        if(Double.isFinite(focusCellMeters))updateOverlayLegend();
                        else overlayNote.setText("Cakupan bersama belum terlihat pada grid seluruh peta.");
                        return;
                    }
                    detailMap.setDifferenceOverlay(overlay,result.left,result.top,result.right,result.bottom);
                    globalCellMeters=result.metersPerCell;updateOverlayLegend();
                });
            } catch(Exception|OutOfMemoryError failed) {
                main.post(()->{
                    if(request!=overlayRequest||isDestroyed()||isFinishing())return;
                    if(Double.isFinite(focusCellMeters))updateOverlayLegend();
                    else overlayNote.setText("Overlay belum tersedia; hasil titik tetap dihitung dari model.");
                });
            }
        });
    }

    private void updateOverlayLegend() {
        android.text.SpannableStringBuilder legend=new android.text.SpannableStringBuilder();
        appendLegend(legend,"● Atas desain  ",0xffffb45e);
        appendLegend(legend,"● Bawah desain  ",0xffff5c7c);
        appendLegend(legend,"● ≈ 0",CYAN);
        if(Double.isFinite(focusCellMeters))legend.append(String.format(Locale.ROOT," · detail %.1f m",focusCellMeters));
        else if(Double.isFinite(globalCellMeters))legend.append(String.format(Locale.ROOT," · grid %.1f m",globalCellMeters));
        overlayNote.setText(legend);
    }

    private void appendLegend(android.text.SpannableStringBuilder legend,String value,int color) {
        int start=legend.length();legend.append(value);
        legend.setSpan(new android.text.style.ForegroundColorSpan(color),start,legend.length(),
                android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    }

    private void ensureFocusedOverlay(SectionLocationGate.Evaluation position,TriangleModelSession.ProjectModels project) {
        if(reference==null||project==null||reference.epsg!=project.epsg)return;
        double cx=Math.floor(position.x/100.0)*100.0+50.0;
        double cy=Math.floor(position.y/100.0)*100.0+50.0;
        String key=project.identity+"|"+mapKey+"|"+cx+"|"+cy;
        if(key.equals(focusKey))return;
        focusKey=key;
        long request=++focusRequest;
        if(focusTask!=null)focusTask.cancel(true);
        detailMap.clearFocusedDifferenceOverlay();focusCellMeters=Double.NaN;
        OrthoReference geo=reference;
        focusTask=analysisWorker.submit(()->{
            try {
                DifferenceOverlayGrid grid=DifferenceOverlayGrid.renderWorldBounds(
                        project.pit==null?null:project.pit.engine,project.disposal==null?null:project.disposal.engine,geo,
                        project.epsg,256,()->Thread.currentThread().isInterrupted()||request!=focusRequest,
                        cx-200,cy-200,cx+200,cy+200);
                Bitmap image=Bitmap.createBitmap(grid.argb,grid.width,grid.height,Bitmap.Config.ARGB_8888);
                main.post(()->{
                    if(request!=focusRequest||isDestroyed()||isFinishing()){image.recycle();return;}
                    if(!Double.isFinite(grid.metersPerCell)){image.recycle();return;}
                    detailMap.setFocusedDifferenceOverlay(image,grid.left,grid.top,grid.right,grid.bottom);
                    focusCellMeters=grid.metersPerCell;updateOverlayLegend();
                });
            } catch(Exception|OutOfMemoryError failed) {
                main.post(()->{if(request==focusRequest&&!isDestroyed()&&!isFinishing())updateOverlayLegend();});
            }
        });
    }

    private void clearFocusOverlay() {
        if(focusKey.isEmpty())return;
        focusRequest++;if(focusTask!=null)focusTask.cancel(true);
        focusKey="";focusCellMeters=Double.NaN;
        if(detailMap!=null)detailMap.clearFocusedDifferenceOverlay();
        if(overlayNote!=null&&Double.isFinite(globalCellMeters))updateOverlayLegend();
    }

    private void updateSectionLine(SectionLocationGate.Evaluation position) {
        if(reference==null||sectionLabel==null||reference.epsg!=position.model.epsg){detailMap.clearSectionLine();return;}
        String key=position.model.identity+"|"+position.fixNanos+"|"+sectionLabel;
        if(key.equals(lineKey))return;
        lineKey=key;
        long request=++lineRequest;
        if(lineTask!=null)lineTask.cancel(true);
        detailMap.clearSectionLine();
        OrthoReference geo=reference;
        String label=sectionLabel;
        lineTask=analysisWorker.submit(()->{
            try {
            LineReferenceNetwork.Nearest nearest=position.model.references.closest(position.x,position.y);
            LineReferenceNetwork.Choice choice=nearest.selected();
            double[] start=null,end=null;
            if(choice!=null) {
                start=geo.worldToPixel(position.x-choice.sectionX()*75,position.y-choice.sectionY()*75);
                end=geo.worldToPixel(position.x+choice.sectionX()*75,position.y+choice.sectionY()*75);
            }
            final double[] a=start,b=end;
            main.post(()->{
                if(request!=lineRequest||isDestroyed()||isFinishing())return;
                if(a==null) {
                    detailMap.clearSectionLine();
                    detailTitle.setText("SECTION "+label+"–"+label+"′ · PILIH ARAH");
                    return;
                }
                detailTitle.setText("SECTION "+label+"–"+label+"′ · 150 m");
                detailMap.setSectionLine(a[0],a[1],b[0],b[1],label);
                if(detailFollow) {
                    double[] leftTop=geo.worldToPixel(position.x-100,position.y+100);
                    double[] rightTop=geo.worldToPixel(position.x+100,position.y+100);
                    double[] leftBottom=geo.worldToPixel(position.x-100,position.y-100);
                    double[] rightBottom=geo.worldToPixel(position.x+100,position.y-100);
                    double left=Math.min(Math.min(leftTop[0],rightTop[0]),Math.min(leftBottom[0],rightBottom[0]));
                    double top=Math.min(Math.min(leftTop[1],rightTop[1]),Math.min(leftBottom[1],rightBottom[1]));
                    double right=Math.max(Math.max(leftTop[0],rightTop[0]),Math.max(leftBottom[0],rightBottom[0]));
                    double bottom=Math.max(Math.max(leftTop[1],rightTop[1]),Math.max(leftBottom[1],rightBottom[1]));
                    detailMap.fitToBounds(left,top,right,bottom);
                }
            });
            } catch(RuntimeException invalid) {
                main.post(()->{
                    if(request!=lineRequest||isDestroyed()||isFinishing())return;
                    detailMap.clearSectionLine();detailTitle.setText("ARAH SECTION BELUM TERSEDIA");
                });
            }
        });
    }

    private void clearAnalysis() {
        clearFocusOverlay();globalCellMeters=Double.NaN;
        overlayRequest++;lineRequest++;
        if(overlayTask!=null)overlayTask.cancel(true);
        if(lineTask!=null)lineTask.cancel(true);
        overlayKey="";lineKey="";
        if(detailMap!=null){detailMap.clearDifferenceOverlay();detailMap.clearSectionLine();}
    }

    private void updateMapLocation() {
        if(reference==null)return;
        if(gps==null||!hasLocationPermission()){
            map.clearLocation();detailMap.clearLocation();
            message(!hasLocationPermission()?"Izinkan lokasi di pengaturan RG8 untuk menampilkan posisimu."
                    :locationEnabled()?"":"Aktifkan lokasi HP untuk menampilkan posisimu.");
            return;
        }
        try{
            double lat=gps.getLatitude(),lon=gps.getLongitude();
            double[] point=reference.gpsToPixel(lat,lon);
            if(!reference.containsGps(lat,lon)){
                map.clearLocation("Lokasi GPS di luar cakupan peta");
                detailMap.clearLocation("Lokasi GPS di luar cakupan peta");
                message("Lokasi GPS di luar cakupan peta.");return;
            }
            double rx=0,ry=0;
            if(gps.hasAccuracy()){
                double dy=gps.getAccuracy()/111320.0;
                double dx=dy/Math.max(.01,Math.cos(Math.toRadians(lat)));
                double[] north=reference.gpsToPixel(Math.min(89.99,lat+dy),lon);
                double[] east=reference.gpsToPixel(lat,Math.min(180,lon+dx));
                rx=Math.hypot(north[0]-point[0],east[0]-point[0]);
                ry=Math.hypot(north[1]-point[1],east[1]-point[1]);
            }
            boolean fresh=gpsAge()<=30&&locationEnabled();
            map.setLocation(point[0],point[1],rx,ry,fresh);
            detailMap.setLocation(point[0],point[1],rx,ry,fresh);
            message(fresh?"":locationEnabled()?"Posisi terakhir; menunggu GPS baru.":"Lokasi HP nonaktif; menampilkan posisi terakhir.");
        }catch(IllegalArgumentException outside){map.clearLocation();detailMap.clearLocation();message("Lokasi GPS di luar wilayah koordinat peta.");}
    }

    private void message(String text){mapMessage.setText(text);mapMessage.setVisibility(text.isEmpty()?View.GONE:View.VISIBLE);}
    private boolean hasLocationPermission(){return hasFinePermission()||checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION)==PackageManager.PERMISSION_GRANTED;}
    private boolean hasFinePermission(){return checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)==PackageManager.PERMISSION_GRANTED;}
    private String provider(){return hasFinePermission()?LocationManager.GPS_PROVIDER:LocationManager.NETWORK_PROVIDER;}
    private boolean locationEnabled(){try{return locations!=null&&hasLocationPermission()&&locations.isProviderEnabled(provider());}catch(Exception unavailable){return false;}}
    private long gpsAge(){return gps==null?Long.MAX_VALUE:Math.max(0L,(android.os.SystemClock.elapsedRealtimeNanos()-gps.getElapsedRealtimeNanos())/1_000_000_000L);}
    private String ageLabel(long seconds){return seconds<60?seconds+" dtk":seconds<3600?(seconds/60)+" mnt":(seconds/3600)+" jam";}
    private void stopGps(){if(positionEngine!=null&&positionListener!=null)positionEngine.release(positionListener);}

    @Override protected void onResume(){
        super.onResume();
        if(isFinishing()||map==null||!readReadyProject())return;
        resumed=true;
        IntentFilter filter=new IntentFilter(DATA_CHANGED);
        filter.addAction(SectionLabelStore.CHANGED_ACTION);
        if(android.os.Build.VERSION.SDK_INT>=33)registerReceiver(dataReceiver,filter,Context.RECEIVER_NOT_EXPORTED);
        else registerLegacyDataReceiver(filter);
        receiverRegistered=true;refreshSectionLabel();lineKey="";loadMap();startGps();
    }

    // Called only below API 33, where RECEIVER_NOT_EXPORTED is unavailable. This
    // receiver merely rereads private project state; it does not trust intent data.
    @android.annotation.SuppressLint("UnspecifiedRegisterReceiverFlag")
    private void registerLegacyDataReceiver(IntentFilter filter) {
        registerReceiver(dataReceiver,filter);
    }
    @Override protected void onPause(){resumed=false;main.removeCallbacks(ticker);stopGps();if(receiverRegistered){unregisterReceiver(dataReceiver);receiverRegistered=false;}super.onPause();}
    @Override protected void onDestroy(){mapRequest++;if(mapTask!=null)mapTask.cancel(true);mapWorker.shutdownNow();clearAnalysis();analysisWorker.shutdownNow();if(map!=null)map.clearRaster();if(detailMap!=null)detailMap.clearRaster();super.onDestroy();}
    @Override protected void onSaveInstanceState(Bundle state){
        super.onSaveInstanceState(state);state.putString("mapKey",mapKey);
        if(map!=null)state.putBundle("viewport",map.saveViewport());
        if(detailMap!=null)state.putBundle("detailViewport",detailMap.saveViewport());
        state.putBoolean("detailFollow",detailFollow);
    }
    @Override public void onRequestPermissionsResult(int request,String[] permissions,int[] results){super.onRequestPermissionsResult(request,permissions,results);if(request==LOC&&resumed)startGps();}

    private LinearLayout column(){LinearLayout view=new LinearLayout(this);view.setOrientation(LinearLayout.VERTICAL);return view;}
    private LinearLayout row(){LinearLayout view=new LinearLayout(this);view.setOrientation(LinearLayout.HORIZONTAL);view.setGravity(Gravity.CENTER_VERTICAL);return view;}
    private TextView text(String value,int size,int color,boolean bold){TextView view=new TextView(this);view.setText(value);view.setTextSize(size);view.setTextColor(color);view.setIncludeFontPadding(false);if(bold)view.setTypeface(Typeface.DEFAULT,Typeface.BOLD);return view;}
    private Button action(String value,View.OnClickListener listener){Button b=new Button(this);b.setText(value);b.setTextSize(10);b.setMinHeight(0);b.setMinimumHeight(0);b.setPadding(dp(4),0,dp(4),0);FieldUiStyle.button(this,b,true);compactButton(b);b.setOnClickListener(listener);return b;}
    private Button nav(String value,boolean selected,View.OnClickListener listener){Button b=action(value,listener);FieldUiStyle.button(this,b,selected);compactButton(b);return b;}
    private void compactButton(Button button){button.setBackground(new android.graphics.drawable.InsetDrawable(button.getBackground(),0,dp(2),0,dp(2)));button.setPadding(dp(4),0,dp(4),0);button.setIncludeFontPadding(false);button.setElevation(0);}
    private LinearLayout.LayoutParams weighted(int left){LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(0,dp(48),1);p.leftMargin=dp(left);return p;}
    private GradientDrawable shape(int color,int radius,int border){GradientDrawable d=new GradientDrawable();d.setColor(color);d.setCornerRadius(dp(radius));d.setStroke(dp(1),border);return d;}
    private int dp(int value){return Math.round(value*getResources().getDisplayMetrics().density);}
    private void toast(String message){Toast.makeText(this,message,Toast.LENGTH_LONG).show();}
    private Bitmap logoBitmap(){
        int id=getResources().getIdentifier("rg8_logo","drawable",getPackageName());if(id==0)return null;
        BitmapFactory.Options bounds=new BitmapFactory.Options();bounds.inJustDecodeBounds=true;BitmapFactory.decodeResource(getResources(),id,bounds);
        if(bounds.outWidth<=0||bounds.outHeight<=0)return null;
        BitmapFactory.Options options=new BitmapFactory.Options();int sample=1;
        while(bounds.outWidth/sample>256||bounds.outHeight/sample>256)sample*=2;
        options.inSampleSize=sample;return BitmapFactory.decodeResource(getResources(),id,options);
    }
}
