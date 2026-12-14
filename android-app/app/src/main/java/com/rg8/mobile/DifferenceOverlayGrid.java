package com.rg8.mobile;

import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

/**
 * Bounded display-only sampling of the actual pair of TINs. Each cell samples its
 * own XY: unavailable/conflicting samples are transparent and never interpolated
 * from neighbours. This overview is not used for point values, coverage gates,
 * section geometry or volume estimates.
 */
public final class DifferenceOverlayGrid {
    public static final int ABOVE_COLOR=0x70ffb45e;
    public static final int BELOW_COLOR=0x70ff5b7b;
    public static final int EQUAL_COLOR=0x4048e7df;
    /** Numerical equality only; this is not an accepted field-work tolerance. */
    public static final double NUMERICAL_EQUALITY_METERS=1e-7;
    public interface ColorProvider { int color(double x,double y,double dz); }
    private interface Sampler { double difference(double x,double y); }
    public final int width,height;
    public final int[] argb;
    public final double left,top,right,bottom,metersPerCell;
    public final int availableSamples;

    private DifferenceOverlayGrid(int width,int height,int[] argb,double left,double top,
                                  double right,double bottom,double metersPerCell,int availableSamples) {
        this.width=width;this.height=height;this.argb=argb;
        this.left=left;this.top=top;this.right=right;this.bottom=bottom;
        this.metersPerCell=metersPerCell;this.availableSamples=availableSamples;
    }

    public static DifferenceOverlayGrid render(GeometryEngine engine,OrthoReference reference,
                                               int modelEpsg,int maxSide,BooleanSupplier cancelled) {
        return render(engine,reference,modelEpsg,maxSide,cancelled,DifferenceOverlayGrid::neutralColor);
    }

    public static DifferenceOverlayGrid render(GeometryEngine engine,OrthoReference reference,
                                               int modelEpsg,int maxSide,BooleanSupplier cancelled,
                                               ColorProvider colors) {
        return renderInternal(engine,reference,modelEpsg,maxSide,cancelled,colors,null);
    }

    /**
     * Higher-detail display for a bounded project-grid window. The output image
     * covers its raster-aligned bounding rectangle; cells outside the requested
     * world window remain transparent when the raster axes are rotated.
     */
    public static DifferenceOverlayGrid renderWorldBounds(GeometryEngine engine,OrthoReference reference,
                                                          int modelEpsg,int maxSide,BooleanSupplier cancelled,
                                                          double xmin,double ymin,double xmax,double ymax) {
        if(!Double.isFinite(xmin)||!Double.isFinite(ymin)||!Double.isFinite(xmax)||!Double.isFinite(ymax)
                ||xmax<=xmin||ymax<=ymin)
            throw new IllegalArgumentException("Batas fokus overlay tidak valid.");
        return renderInternal(engine,reference,modelEpsg,maxSide,cancelled,DifferenceOverlayGrid::neutralColor,
                new double[]{xmin,ymin,xmax,ymax});
    }

    private static DifferenceOverlayGrid renderInternal(GeometryEngine engine,OrthoReference reference,
                                                        int modelEpsg,int maxSide,BooleanSupplier cancelled,
                                                        ColorProvider colors,double[] requestedBounds) {
        if(engine==null)throw new IllegalArgumentException("Model belum tersedia.");
        return renderSamples(reference,modelEpsg,maxSide,cancelled,colors,commonBounds(engine,null),requestedBounds,
                (x,y)->{
                    GeometryEngine.Comparison value=engine.compare(x,y,GeometryEngine.Mode.UNSET);
                    return value.state==GeometryEngine.State.AVAILABLE?value.dz:Double.NaN;
                });
    }

    /** Both explicitly typed designs share the map; overlapping design coverage is left transparent. */
    public static DifferenceOverlayGrid render(GeometryEngine pit,GeometryEngine disposal,OrthoReference reference,
                                               int modelEpsg,int maxSide,BooleanSupplier cancelled) {
        return renderProject(pit,disposal,reference,modelEpsg,maxSide,cancelled,null);
    }

    public static DifferenceOverlayGrid renderWorldBounds(GeometryEngine pit,GeometryEngine disposal,
            OrthoReference reference,int modelEpsg,int maxSide,BooleanSupplier cancelled,
            double xmin,double ymin,double xmax,double ymax) {
        if(!Double.isFinite(xmin+ymin+xmax+ymax)||xmax<=xmin||ymax<=ymin)
            throw new IllegalArgumentException("Batas fokus overlay tidak valid.");
        return renderProject(pit,disposal,reference,modelEpsg,maxSide,cancelled,new double[]{xmin,ymin,xmax,ymax});
    }

    private static DifferenceOverlayGrid renderProject(GeometryEngine pit,GeometryEngine disposal,
            OrthoReference reference,int modelEpsg,int maxSide,BooleanSupplier cancelled,double[] requestedBounds) {
        if(pit==null&&disposal==null)throw new IllegalArgumentException("Desain belum tersedia.");
        return renderSamples(reference,modelEpsg,maxSide,cancelled,DifferenceOverlayGrid::neutralColor,
                commonBounds(pit,disposal),requestedBounds,(x,y)->{
                    WorkSurfaceResolver.Result value=WorkSurfaceResolver.resolve(pit,disposal,x,y);
                    return value.available()?value.topo.elevationMeters-value.design.elevationMeters:Double.NaN;
                });
    }

    private static double[] commonBounds(GeometryEngine pit,GeometryEngine disposal) {
        double left=Double.POSITIVE_INFINITY,bottom=left,right=Double.NEGATIVE_INFINITY,top=right;
        for(GeometryEngine engine:new GeometryEngine[]{pit,disposal}) {
            if(engine==null)continue;
            double[] d=engine.designBounds(),t=engine.topoBounds();
            double x0=Math.max(d[0],t[0]),y0=Math.max(d[1],t[1]);
            double x1=Math.min(d[2],t[2]),y1=Math.min(d[3],t[3]);
            if(!Double.isFinite(x0+y0+x1+y1)||x1<=x0||y1<=y0)continue;
            left=Math.min(left,x0);bottom=Math.min(bottom,y0);right=Math.max(right,x1);top=Math.max(top,y1);
        }
        return new double[]{left,bottom,right,top};
    }

    private static DifferenceOverlayGrid renderSamples(OrthoReference reference,int modelEpsg,int maxSide,
            BooleanSupplier cancelled,ColorProvider colors,double[] bounds,double[] requestedBounds,Sampler sampler) {
        checkCancelled(cancelled);
        if(reference==null||colors==null)
            throw new IllegalArgumentException("Model dan acuan overlay belum tersedia.");
        if(modelEpsg!=reference.epsg||modelEpsg==4326)
            throw new IllegalArgumentException("Overlay memerlukan CRS UTM model dan peta yang sama.");
        int limit=Math.max(16,Math.min(512,maxSide));
        double xmin=bounds[0],ymin=bounds[1],xmax=bounds[2],ymax=bounds[3];
        if(requestedBounds!=null){
            xmin=Math.max(xmin,requestedBounds[0]);ymin=Math.max(ymin,requestedBounds[1]);
            xmax=Math.min(xmax,requestedBounds[2]);ymax=Math.min(ymax,requestedBounds[3]);
        }
        if(!Double.isFinite(xmin+ymin+xmax+ymax)||xmax<=xmin||ymax<=ymin)return empty();
        double left=Double.POSITIVE_INFINITY,top=left,right=Double.NEGATIVE_INFINITY,bottom=right;
        for(double x:new double[]{xmin,xmax})for(double y:new double[]{ymin,ymax}){
            double[] p=reference.worldToPixel(x,y);
            left=Math.min(left,p[0]);top=Math.min(top,p[1]);right=Math.max(right,p[0]);bottom=Math.max(bottom,p[1]);
        }
        left=Math.max(0,left);top=Math.max(0,top);
        right=Math.min(reference.width,right);bottom=Math.min(reference.height,bottom);
        if(right<=left||bottom<=top)return empty();
        double longest=Math.max(right-left,bottom-top);
        int w=Math.max(1,(int)Math.ceil((right-left)/longest*limit));
        int h=Math.max(1,(int)Math.ceil((bottom-top)/longest*limit));
        int[] pixels=new int[w*h];int count=0;
        double stepX=(right-left)/w,stepY=(bottom-top)/h;
        for(int row=0;row<h;row++){
            checkCancelled(cancelled);
            double py=top+(row+.5)*stepY;
            for(int col=0;col<w;col++){
                if((col&15)==0)checkCancelled(cancelled);
                double px=left+(col+.5)*stepX;
                if(!reference.containsPixel(px,py))continue;
                double[] xy=reference.pixelToWorld(px,py);
                if(requestedBounds!=null&&(xy[0]<xmin||xy[0]>xmax||xy[1]<ymin||xy[1]>ymax))continue;
                double dz=sampler.difference(xy[0],xy[1]);
                if(!Double.isFinite(dz))continue;
                pixels[row*w+col]=colors.color(xy[0],xy[1],dz);count++;
            }
        }
        double cx=(left+right)/2,cy=(top+bottom)/2;
        double cell=Math.max(reference.distanceMeters(cx,cy,cx+stepX,cy),
                reference.distanceMeters(cx,cy,cx,cy+stepY));
        return new DifferenceOverlayGrid(w,h,pixels,left,top,right,bottom,cell,count);
    }

    /** Neutral elevation relationship; these colors alone never infer cut/fill context. */
    public static int neutralColor(double x,double y,double dz) {
        if(!Double.isFinite(dz))return 0;
        return Math.abs(dz)<=NUMERICAL_EQUALITY_METERS?EQUAL_COLOR:dz>0?ABOVE_COLOR:BELOW_COLOR;
    }

    private static DifferenceOverlayGrid empty(){return new DifferenceOverlayGrid(1,1,new int[]{0},0,0,1,1,Double.NaN,0);}
    private static void checkCancelled(BooleanSupplier cancelled){
        if(Thread.currentThread().isInterrupted()||(cancelled!=null&&cancelled.getAsBoolean()))
            throw new CancellationException("Pembuatan overlay dibatalkan.");
    }
}
