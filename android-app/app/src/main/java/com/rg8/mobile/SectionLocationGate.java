package com.rg8.mobile;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.location.Location;
import android.location.LocationManager;
import android.os.SystemClock;

/** Projects current GPS into a verified grid and samples actual faces on both TINs. */
public final class SectionLocationGate {
    public static final class Evaluation {
        public final SectionAccessPolicy.Result access;
        public final TriangleModelSession.Model model;
        public final double x,y;
        public final long fixNanos;
        public final long fixTimeMillis;
        public final double accuracyMeters, latitude, longitude;
        public final GnssPosition gnss;
        public final GeometryEngine.Sample design,topo;
        Evaluation(SectionAccessPolicy.Result access,TriangleModelSession.Model model,double x,double y,long fix,
                   GeometryEngine.Sample design,GeometryEngine.Sample topo,Location gpsFix){
            this.access=access;this.model=model;this.x=x;this.y=y;this.fixNanos=fix;this.design=design;this.topo=topo;
            this.fixTimeMillis=gpsFix==null?0:gpsFix.getTime();
            this.accuracyMeters=gpsFix!=null&&gpsFix.hasAccuracy()?gpsFix.getAccuracy():Double.NaN;
            this.latitude=gpsFix==null?Double.NaN:gpsFix.getLatitude();
            this.longitude=gpsFix==null?Double.NaN:gpsFix.getLongitude();
            this.gnss=gpsFix==null?null:GnssPosition.from(gpsFix);
        }
    }
    private SectionLocationGate(){}
    public static void publish(ProjectStore store,OrthoReference reference){TriangleModelSession.ensureLoaded(store);}
    public static void clear(){TriangleModelSession.clear();}
    public static SectionAccessPolicy.Result check(Context context,ProjectStore store){return evaluate(context,store).access;}

    public static Evaluation evaluate(Context context,ProjectStore store){
        return evaluate(context,store,null,false);
    }

    /** Use exactly the GPS fix shown by the map for its point result and section line. */
    public static Evaluation evaluate(Context context,ProjectStore store,Location displayedFix){
        return evaluate(context,store,displayedFix,true);
    }

    private static Evaluation evaluate(Context context,ProjectStore store,Location displayedFix,boolean useDisplayedFix){
        boolean precise=context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)==PackageManager.PERMISSION_GRANTED;
        boolean enabled=false,hasFix=false,gpsProvider=false;
        Location fix=null;
        long fixNanos=0;
        try{
            LocationManager manager=(LocationManager)context.getSystemService(Context.LOCATION_SERVICE);
            enabled=manager!=null&&manager.isProviderEnabled(LocationManager.GPS_PROVIDER);
            fix=precise&&manager!=null?(useDisplayedFix?displayedFix:GnssPositionEngine.get(context).currentLocation()):null;
            if(fix!=null){
                double lat=fix.getLatitude(),lon=fix.getLongitude();
                hasFix=Double.isFinite(lat)&&Double.isFinite(lon)&&lat>=-90&&lat<=90&&lon>=-180&&lon<=180;
                gpsProvider=LocationManager.GPS_PROVIDER.equals(fix.getProvider());
                fixNanos=fix.getElapsedRealtimeNanos();
            }
        }catch(SecurityException changed){precise=false;}
        catch(RuntimeException unavailable){hasFix=false;}
        // Ortho coverage is deliberately not an eligibility condition for the model pair.
        SectionAccessPolicy.Result access=SectionAccessPolicy.evaluate(precise,enabled,true,hasFix,gpsProvider,
                fixNanos,SystemClock.elapsedRealtimeNanos(),true);
        if(!access.allowed())return empty(access,fixNanos);
        if(store==null||store.triangleCrsEpsg()==0)
            return empty(SectionAccessPolicy.unavailable("Acuan koordinat desain dan topografi belum terverifikasi."),fixNanos);
        TriangleModelSession.ProjectModels project=TriangleModelSession.getProject(store);
        if(project==null)return empty(SectionAccessPolicy.unavailable(TriangleModelSession.message()),fixNanos);
        try{
            double[] xy=GeoTiffMetadata.projectWgs84(project.epsg,fix.getLatitude(),fix.getLongitude());
            WorkSurfaceResolver.Result resolved=project.resolve(xy[0],xy[1]);
            TriangleModelSession.Model selected=project.forRole(resolved.selectedRole);
            if(!resolved.available())access=SectionAccessPolicy.unavailable(resolved.message);
            return new Evaluation(access,selected,xy[0],xy[1],fixNanos,resolved.design,resolved.topo,fix);
        }catch(RuntimeException invalid){
            return empty(SectionAccessPolicy.unavailable("Posisi GPS belum dapat diproyeksikan ke koordinat model."),fixNanos);
        }
    }
    private static Evaluation empty(SectionAccessPolicy.Result access,long fix){
        return new Evaluation(access,null,Double.NaN,Double.NaN,fix,null,null,null);
    }
}
