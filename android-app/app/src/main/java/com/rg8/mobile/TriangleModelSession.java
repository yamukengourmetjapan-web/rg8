package com.rg8.mobile;

import java.io.File;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.BooleanSupplier;

/** One asynchronous catalogue; the optional second design reuses the same topo in memory. */
public final class TriangleModelSession {
    public static final class Model {
        public final GeometryEngine engine;
        public final LineReferenceNetwork references;
        public final int epsg;
        public final String identity,designRole;
        public final GeometryEngine.Mode mode;
        Model(GeometryEngine engine,LineReferenceNetwork references,int epsg,String identity,
              String designRole,GeometryEngine.Mode mode){
            this.engine=engine;this.references=references;this.epsg=epsg;this.identity=identity;
            this.designRole=designRole;this.mode=mode;
        }
    }

    public static final class ProjectModels {
        public final Model pit,disposal;
        public final int epsg;
        public final String identity;
        ProjectModels(Model pit,Model disposal,int epsg,String identity){
            this.pit=pit;this.disposal=disposal;this.epsg=epsg;this.identity=identity;
        }
        public Model primary(){return pit!=null?pit:disposal;}
        public Model forRole(String role){
            return "design".equals(role)?pit:"disposal".equals(role)?disposal:null;
        }
        public WorkSurfaceResolver.Result resolve(double x,double y){
            return WorkSurfaceResolver.resolve(pit==null?null:pit.engine,disposal==null?null:disposal.engine,x,y);
        }
        /** Bounding box for display sampling; exact face coverage still comes from resolve(). */
        public double[] commonBounds(){
            double xmin=Double.POSITIVE_INFINITY,ymin=xmin,xmax=Double.NEGATIVE_INFINITY,ymax=xmax;
            for(Model model:new Model[]{pit,disposal}){
                if(model==null)continue;
                double[] d=model.engine.designBounds(),t=model.engine.topoBounds();
                double x0=Math.max(d[0],t[0]),y0=Math.max(d[1],t[1]);
                double x1=Math.min(d[2],t[2]),y1=Math.min(d[3],t[3]);
                if(x1<=x0||y1<=y0)continue;
                xmin=Math.min(xmin,x0);ymin=Math.min(ymin,y0);xmax=Math.max(xmax,x1);ymax=Math.max(ymax,y1);
            }
            return new double[]{xmin,ymin,xmax,ymax};
        }
    }

    private static final ExecutorService WORKER=Executors.newSingleThreadExecutor();
    private static volatile ProjectModels current;
    private static volatile String requested="",message="Model triangle belum disiapkan.";
    private static volatile long generation;
    private static Future<?> task;

    private TriangleModelSession(){}

    public static String identity(ProjectStore store){
        if(store==null||!store.readiness().isReady()||store.triangleCrsEpsg()==0)return "";
        StringBuilder key=new StringBuilder().append(store.triangleCrsEpsg());
        for(String role:new String[]{"design","disposal","topo"}){
            key.append('|').append(role).append(':').append(store.inputFingerprint(role));
            if(store.hasInput(role)){
                key.append('@').append(store.datasetDirectory(role).getAbsolutePath());
                if(!"topo".equals(role))key.append(':').append(store.designWorkMode(role));
            }
        }
        return key.toString();
    }
    public static ProjectModels getProject(ProjectStore store){
        ProjectModels value=current;
        return value!=null&&value.identity.equals(identity(store))?value:null;
    }
    /** Compatibility accessor; location-sensitive consumers must use resolve(). */
    public static Model get(ProjectStore store){
        ProjectModels value=getProject(store);return value==null?null:value.primary();
    }
    public static String message(){return message;}

    public static synchronized void ensureLoaded(ProjectStore store){
        String key=identity(store);
        if(key.isEmpty()){
            if(!requested.isEmpty())clear();
            message="Data proyek atau acuan koordinat triangle belum terverifikasi.";
            return;
        }
        if(key.equals(requested))return;
        clear();requested=key;
        final long request=generation;
        final int epsg=store.triangleCrsEpsg();
        final boolean hasPit=store.hasInput("design"),hasDisposal=store.hasInput("disposal");
        final File pitFile=hasPit?new File(store.datasetDirectory("design"),"surface.tri"):null;
        final File disposalFile=hasDisposal?new File(store.datasetDirectory("disposal"),"surface.tri"):null;
        final File topo=new File(store.datasetDirectory("topo"),"surface.tri");
        final GeometryEngine.Mode pitMode=store.designWorkMode("design");
        final GeometryEngine.Mode disposalMode=store.designWorkMode("disposal");
        message="Menyiapkan model desain dan topografi: 0%.";
        task=WORKER.submit(()->{
            try{
                BooleanSupplier cancelled=()->generation!=request||Thread.currentThread().isInterrupted();
                File first=hasPit?pitFile:disposalFile;
                GeometryEngine primary=GeometryEngine.load(first,topo,cancelled,
                        (stage,percent)->{if(generation==request)message="Menyiapkan desain dan topografi: "+percent+"%.";});
                if(cancelled.getAsBoolean())return;
                GeometryEngine secondary=null;
                if(hasPit&&hasDisposal){
                    secondary=GeometryEngine.loadWithSharedTopo(disposalFile,primary,cancelled,
                            (stage,percent)->{if(generation==request)message="Menyiapkan Desain Disposal: "+percent+"%.";});
                }
                if(cancelled.getAsBoolean())return;
                message="Menyiapkan arah penampang desain.";
                Model pit=hasPit?model(primary,epsg,key,"design",pitMode):null;
                if(cancelled.getAsBoolean())return;
                Model disposal=hasDisposal?model(hasPit?secondary:primary,epsg,key,"disposal",disposalMode):null;
                synchronized(TriangleModelSession.class){
                    if(cancelled.getAsBoolean())return;
                    current=new ProjectModels(pit,disposal,epsg,key);
                    message="Model desain dan topografi siap.";
                    task=null;
                }
            }catch(Exception|OutOfMemoryError failure){
                synchronized(TriangleModelSession.class){
                    if(generation!=request)return;
                    current=null;task=null;
                    message=failure instanceof OutOfMemoryError?"Memori perangkat tidak mencukupi untuk model ini."
                            :"Model triangle belum dapat disiapkan: "+(failure.getMessage()==null?"data tidak dapat dibaca.":failure.getMessage());
                }
            }
        });
    }

    private static Model model(GeometryEngine engine,int epsg,String key,String role,GeometryEngine.Mode mode){
        GeometryEngine.Mode trusted="design".equals(role)&&mode==GeometryEngine.Mode.CUT?mode
                :"disposal".equals(role)&&mode==GeometryEngine.Mode.FILL?mode:GeometryEngine.Mode.UNSET;
        return new Model(engine,engine.designLineReferences(),epsg,key+"|selected:"+role,role,trusted);
    }

    public static synchronized void clear(){
        generation++;
        if(task!=null)task.cancel(true);
        task=null;current=null;requested="";message="Model triangle belum disiapkan.";
    }
}
