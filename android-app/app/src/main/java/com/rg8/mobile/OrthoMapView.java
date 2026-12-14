package com.rg8.mobile;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Rect;
import android.graphics.Region;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.ViewConfiguration;

/** Offline raster overview and a GPS overlay in original-raster pixel edge coordinates. */
public final class OrthoMapView extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final ScaleGestureDetector scaleDetector;
    private final float density;
    private Bitmap bitmap;
    private Bitmap differenceOverlay;
    private Bitmap focusedDifferenceOverlay;
    private final Paint overlayPaint = new Paint(); // no filtering across no-data cells
    private final RectF overlayBounds = new RectF();
    private final RectF focusedOverlayBounds = new RectF();
    private OrthoReference geoReference;
    private double[] sectionLine;
    private String sectionLabel = "A";
    private double[] pendingBounds;
    private int rasterWidth, rasterHeight;
    private float zoom = 1f, baseScale, offsetX, offsetY;
    private float lastX, lastY, downX, downY;
    private boolean moved;
    private double gpsX = Double.NaN, gpsY = Double.NaN;
    private double radiusX, radiusY;
    private boolean fresh;
    private String emptyMessage = "Impor GeoPDF atau GeoTIFF untuk menampilkan peta.";
    private String locationMessage = "Menunggu lokasi GPS";
    private boolean showStatusMessage = true;
    private android.os.Bundle pendingViewport;
    private double[] furnitureFootprint;
    private final RectF lastHudFrame=new RectF();
    private HudLayoutListener hudLayoutListener;

    public interface HudLayoutListener { void onFrame(RectF frame); }
    public void setHudLayoutListener(HudLayoutListener listener){hudLayoutListener=listener;invalidate();}

    public void setShowStatusMessage(boolean show) { showStatusMessage = show; invalidate(); }

    public void setGeoReference(OrthoReference reference) {
        geoReference=reference;furnitureFootprint=reference==null?null:reference.pixelFootprint();invalidate();
    }

    /** Caller owns the shared image; views never recycle raster/overlay bitmaps. */
    public void setDifferenceOverlay(Bitmap image,double left,double top,double right,double bottom) {
        if(image==null||image.isRecycled()||!Double.isFinite(left+top+right+bottom)||right<=left||bottom<=top)
            throw new IllegalArgumentException("Overlay tidak valid.");
        differenceOverlay=image;overlayBounds.set((float)left,(float)top,(float)right,(float)bottom);invalidate();
    }

    public void clearDifferenceOverlay(){differenceOverlay=null;focusedDifferenceOverlay=null;invalidate();}

    /**
     * Fine grid replaces the coarse image inside these bounds, including its
     * transparent no-data cells. It is never alpha-composited over coarse colors.
     */
    public void setFocusedDifferenceOverlay(Bitmap image,double left,double top,double right,double bottom){
        if(image==null||image.isRecycled()||!Double.isFinite(left+top+right+bottom)||right<=left||bottom<=top)
            throw new IllegalArgumentException("Overlay fokus tidak valid.");
        focusedDifferenceOverlay=image;
        focusedOverlayBounds.set((float)left,(float)top,(float)right,(float)bottom);invalidate();
    }

    public void clearFocusedDifferenceOverlay(){focusedDifferenceOverlay=null;invalidate();}

    public void setSectionLine(double ax,double ay,double bx,double by,String label){
        if(!Double.isFinite(ax+ay+bx+by))throw new IllegalArgumentException("Garis section tidak valid.");
        sectionLine=new double[]{ax,ay,bx,by};
        sectionLabel=label!=null&&label.matches("[A-Z]")?label:"A";invalidate();
    }

    public void clearSectionLine(){sectionLine=null;invalidate();}

    public void zoomIn(){zoomBy(1.5f);}
    public void zoomOut(){zoomBy(1f/1.5f);}

    private void zoomBy(float factor){
        if(bitmap==null||currentScale()<=0)return;
        float px=(getWidth()/2f-offsetX)/currentScale(),py=(getHeight()/2f-offsetY)/currentScale();
        zoom=Math.max(1f,Math.min(32f,zoom*factor));
        offsetX=getWidth()/2f-px*currentScale();offsetY=getHeight()/2f-py*currentScale();
        constrainOffsets();invalidate();
    }

    /** Frames a section/local area with 16% padding in original-raster pixels. */
    public void fitToBounds(double left,double top,double right,double bottom){
        if(!Double.isFinite(left+top+right+bottom)||right<=left||bottom<=top)return;
        if(bitmap==null||getWidth()<=0||getHeight()<=0||baseScale<=0){
            pendingBounds=new double[]{left,top,right,bottom};return;
        }
        double desired=Math.min(getWidth()/(1.16*(right-left)),getHeight()/(1.16*(bottom-top)));
        zoom=(float)Math.max(1,Math.min(32,desired/baseScale));
        offsetX=getWidth()/2f-(float)((left+right)/2)*currentScale();
        offsetY=getHeight()/2f-(float)((top+bottom)/2)*currentScale();
        pendingBounds=null;constrainOffsets();invalidate();
    }

    public android.os.Bundle saveViewport() {
        if (bitmap == null || currentScale() <= 0 || rasterWidth <= 0 || rasterHeight <= 0) return null;
        android.os.Bundle state = new android.os.Bundle();
        state.putFloat("zoom", zoom);
        state.putFloat("centerX", (getWidth() / 2f - offsetX) / currentScale() / rasterWidth);
        state.putFloat("centerY", (getHeight() / 2f - offsetY) / currentScale() / rasterHeight);
        return state;
    }

    public void restoreViewport(android.os.Bundle state) {
        if (state == null) return;
        if (bitmap == null || getWidth() <= 0 || getHeight() <= 0) {
            pendingViewport = new android.os.Bundle(state); return;
        }
        float z = state.getFloat("zoom", 1f);
        float cx = state.getFloat("centerX", .5f), cy = state.getFloat("centerY", .5f);
        if (!Float.isFinite(z) || !Float.isFinite(cx) || !Float.isFinite(cy)) return;
        zoom = Math.max(1f, Math.min(32f, z));
        offsetX = getWidth() / 2f - cx * rasterWidth * currentScale();
        offsetY = getHeight() / 2f - cy * rasterHeight * currentScale();
        constrainOffsets();
        pendingViewport = null;
        invalidate();
    }

    public OrthoMapView(Context context) {
        super(context);
        density = getResources().getDisplayMetrics().density;
        setMinimumHeight(dp(100));
        setContentDescription("Peta ortho. Cubit untuk memperbesar, geser untuk memindahkan peta.");
        scaleDetector = new ScaleGestureDetector(context, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override public boolean onScale(ScaleGestureDetector detector) {
                if (bitmap == null) return false;
                float oldScale = currentScale();
                float px = (detector.getFocusX() - offsetX) / oldScale;
                float py = (detector.getFocusY() - offsetY) / oldScale;
                zoom = Math.max(1f, Math.min(32f, zoom * detector.getScaleFactor()));
                offsetX = detector.getFocusX() - px * currentScale();
                offsetY = detector.getFocusY() - py * currentScale();
                constrainOffsets();
                moved = true;
                invalidate();
                return true;
            }
        });
    }

    /** View keeps a reference; callers must not recycle this bitmap while it is displayed. */
    public void setRaster(Bitmap image, int originalWidth, int originalHeight) {
        if (image == null || image.isRecycled() || originalWidth <= 0 || originalHeight <= 0)
            throw new IllegalArgumentException("Invalid raster");
        bitmap = image;
        rasterWidth = originalWidth;
        rasterHeight = originalHeight;
        clearLocation();
        fitToMap();
    }

    public void clearRaster() {
        bitmap = null;
        geoReference=null;furnitureFootprint=null;differenceOverlay=null;focusedDifferenceOverlay=null;sectionLine=null;pendingBounds=null;
        rasterWidth = rasterHeight = 0;
        gpsX = gpsY = Double.NaN;
        radiusX = radiusY = 0;
        zoom = 1f;
        invalidate();
    }

    public void setEmptyMessage(String message) {
        emptyMessage = message == null ? "" : message;
        invalidate();
    }

    public void setLocation(double x, double y, double accuracyRadiusX, double accuracyRadiusY, boolean isFresh) {
        gpsX = x;
        gpsY = y;
        radiusX = Double.isFinite(accuracyRadiusX) ? Math.max(0, accuracyRadiusX) : 0;
        radiusY = Double.isFinite(accuracyRadiusY) ? Math.max(0, accuracyRadiusY) : 0;
        fresh = isFresh;
        invalidate();
    }

    public void clearLocation() {
        clearLocation("Menunggu lokasi GPS");
    }

    public void clearLocation(String message) {
        gpsX = gpsY = Double.NaN;
        radiusX = radiusY = 0;
        locationMessage = message;
        invalidate();
    }

    public boolean isGpsInside() {
        return bitmap != null && Double.isFinite(gpsX) && Double.isFinite(gpsY)
                && gpsX >= 0 && gpsY >= 0 && gpsX < rasterWidth && gpsY < rasterHeight;
    }

    public void fitToMap() {
        zoom = 1f;
        if (bitmap != null && getWidth() > 0 && getHeight() > 0) {
            baseScale = Math.min((float) getWidth() / rasterWidth, (float) getHeight() / rasterHeight);
            offsetX = (getWidth() - rasterWidth * baseScale) * 0.5f;
            offsetY = (getHeight() - rasterHeight * baseScale) * 0.5f;
        }
        invalidate();
    }

    public boolean centerOnGps() {
        if (!isGpsInside()) return false;
        zoom = Math.max(zoom, 4f);
        offsetX = getWidth() * 0.5f - (float) gpsX * currentScale();
        offsetY = getHeight() * 0.5f - (float) gpsY * currentScale();
        constrainOffsets();
        invalidate();
        return true;
    }

    @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        android.os.Bundle previous = null;
        if (bitmap != null && oldw > 0 && oldh > 0 && currentScale() > 0) {
            previous = new android.os.Bundle();
            previous.putFloat("zoom", zoom);
            previous.putFloat("centerX", (oldw / 2f - offsetX) / currentScale() / rasterWidth);
            previous.putFloat("centerY", (oldh / 2f - offsetY) / currentScale() / rasterHeight);
        }
        super.onSizeChanged(w, h, oldw, oldh);
        fitToMap();
        if (pendingViewport != null) restoreViewport(pendingViewport);
        else if (previous != null) restoreViewport(previous);
        if(pendingBounds!=null){double[] b=pendingBounds;fitToBounds(b[0],b[1],b[2],b[3]);}
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        canvas.drawColor(0xff0a121c);
        if (bitmap == null || bitmap.isRecycled() || baseScale <= 0) {
            notifyHudFrame(new RectF(dp(8),dp(8),getWidth()-dp(8),getHeight()-dp(8)));
            drawMessage(canvas, emptyMessage, false);
            return;
        }
        float scale = currentScale();
        RectF mapBounds = new RectF(offsetX, offsetY,
                offsetX + rasterWidth * scale, offsetY + rasterHeight * scale);
        paint.setColor(Color.WHITE);
        paint.setStyle(Paint.Style.FILL);
        canvas.drawBitmap(bitmap, null, mapBounds, paint);
        boolean hasFocus=focusedDifferenceOverlay!=null&&!focusedDifferenceOverlay.isRecycled();
        RectF focusedDestination=hasFocus?new RectF(offsetX+focusedOverlayBounds.left*scale,
                offsetY+focusedOverlayBounds.top*scale,offsetX+focusedOverlayBounds.right*scale,
                offsetY+focusedOverlayBounds.bottom*scale):null;
        if(differenceOverlay!=null&&!differenceOverlay.isRecycled()){
            int saved=canvas.save();canvas.clipRect(mapBounds);
            if(hasFocus)canvas.clipOutRect(focusedDestination);
            RectF destination=new RectF(offsetX+overlayBounds.left*scale,offsetY+overlayBounds.top*scale,
                    offsetX+overlayBounds.right*scale,offsetY+overlayBounds.bottom*scale);
            canvas.drawBitmap(differenceOverlay,null,destination,overlayPaint);canvas.restoreToCount(saved);
        }
        if(hasFocus){
            int saved=canvas.save();canvas.clipRect(mapBounds);
            canvas.drawBitmap(focusedDifferenceOverlay,null,focusedDestination,overlayPaint);
            canvas.restoreToCount(saved);
        }
        drawSectionLine(canvas,mapBounds,scale);
        if (isGpsInside()) {
            float x = offsetX + (float) gpsX * scale;
            float y = offsetY + (float) gpsY * scale;
            int color = fresh ? 0xff32dbe8 : 0xffffb45e;
            int save = canvas.save();
            canvas.clipRect(mapBounds);
            if (radiusX > 0 && radiusY > 0) {
                float rx = (float) Math.min(radiusX * scale, 10_000_000);
                float ry = (float) Math.min(radiusY * scale, 10_000_000);
                RectF accuracy = new RectF(x - rx, y - ry, x + rx, y + ry);
                paint.setColor((color & 0xffffff) | 0x33000000);
                canvas.drawOval(accuracy, paint);
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(dp(1));
                paint.setColor((color & 0xffffff) | 0xaa000000);
                canvas.drawOval(accuracy, paint);
                paint.setStyle(Paint.Style.FILL);
            }
            canvas.restoreToCount(save);
            paint.setColor(0x9907111c);
            canvas.drawCircle(x, y, dp(10), paint);
            paint.setColor(Color.WHITE);
            canvas.drawCircle(x, y, dp(8), paint);
            paint.setColor(color);
            canvas.drawCircle(x, y, dp(5), paint);
            if (showStatusMessage) drawMessage(canvas, fresh ? "GPS terkini" : "Posisi GPS terakhir", true);
        } else if (Double.isFinite(gpsX) && Double.isFinite(gpsY)) {
            if (showStatusMessage) drawMessage(canvas, "GPS di luar cakupan ortho", true);
        } else {
            if (showStatusMessage) drawMessage(canvas, locationMessage, true);
        }
        drawMapFurniture(canvas,scale);
    }

    private void drawSectionLine(Canvas canvas,RectF mapBounds,float scale){
        if(sectionLine==null)return;
        float ax=offsetX+(float)sectionLine[0]*scale,ay=offsetY+(float)sectionLine[1]*scale;
        float bx=offsetX+(float)sectionLine[2]*scale,by=offsetY+(float)sectionLine[3]*scale;
        int saved=canvas.save();canvas.clipRect(mapBounds);
        paint.setStyle(Paint.Style.STROKE);paint.setStrokeWidth(dp(5));paint.setColor(0xee07121b);
        canvas.drawLine(ax,ay,bx,by,paint);
        paint.setStrokeWidth(dp(2));paint.setColor(0xfff1f8fa);
        canvas.drawLine(ax,ay,bx,by,paint);paint.setStyle(Paint.Style.FILL);
        drawEndpoint(canvas,ax,ay,sectionLabel);drawEndpoint(canvas,bx,by,sectionLabel+"′");
        canvas.restoreToCount(saved);
    }

    private void drawEndpoint(Canvas canvas,float x,float y,String label){
        paint.setColor(0xff48e7df);canvas.drawCircle(x,y,dp(3),paint);
        paint.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);paint.setTextSize(dp(11));
        float width=paint.measureText(label)+dp(12),height=dp(22);
        float lx=Math.max(dp(2),Math.min(getWidth()-width-dp(2),x-width/2));
        float ly=y-height-dp(7);if(ly<dp(2))ly=y+dp(7);
        paint.setColor(0xee091722);canvas.drawRoundRect(new RectF(lx,ly,lx+width,ly+height),dp(5),dp(5),paint);
        paint.setColor(0xffeef8fb);canvas.drawText(label,lx+dp(6),ly+dp(15),paint);
        paint.setTypeface(android.graphics.Typeface.DEFAULT);
    }

    private void drawMapFurniture(Canvas canvas,float scale){
        if(geoReference==null||furnitureFootprint==null||scale<=0)return;
        Path footprint=new Path();footprint.setFillType(Path.FillType.EVEN_ODD);
        for(int i=0;i<furnitureFootprint.length;i+=2){
            float x=offsetX+(float)furnitureFootprint[i]*scale,y=offsetY+(float)furnitureFootprint[i+1]*scale;
            if(i==0)footprint.moveTo(x,y);else footprint.lineTo(x,y);
        }
        footprint.close();
        Region visible=new Region();visible.setPath(footprint,new Region(0,0,getWidth(),getHeight()));
        RectF frame=new RectF(visible.getBounds());frame.inset(dp(8),dp(8));
        if(frame.width()<=0||frame.height()<=0){notifyHudFrame(new RectF());return;}
        notifyHudFrame(frame);
        try{
            float barWidth=Math.min(dp(90),frame.width()-dp(18));
            RectF scaleBox=barWidth>=dp(35)?scaleBoxInside(frame,visible,Math.max(barWidth+dp(18),dp(64)),dp(34)):null;
            if(scaleBox!=null){
                float x=scaleBox.left+dp(9),y=scaleBox.top+dp(12);
                double px=(x-offsetX)/scale,py=(y-offsetY)/scale;
                double maximum=geoReference.distanceMeters(px,py,px+barWidth/scale,py);
                double meters=MapScale.chooseMeters(maximum);
                if(Double.isFinite(meters)&&meters>0){
                    float length=(float)(barWidth*meters/maximum);
                    scaleBox.right=scaleBox.left+Math.max(length+dp(18),dp(64));
                    paint.setStyle(Paint.Style.FILL);paint.setColor(0xe607121c);
                    canvas.drawRoundRect(scaleBox,dp(6),dp(6),paint);
                    paint.setColor(0xfff3f8fa);paint.setStrokeWidth(dp(1.5f));
                    canvas.drawLine(x,y,x+length,y,paint);canvas.drawLine(x,y-dp(4),x,y+dp(1),paint);
                    canvas.drawLine(x+length,y-dp(4),x+length,y+dp(1),paint);
                    paint.setTextSize(dp(9));paint.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
                    String value=meters>=1000?String.format(java.util.Locale.ROOT,"%s km",number(meters/1000)):number(meters)+" m";
                    Paint.FontMetrics metrics=paint.getFontMetrics();
                    canvas.drawText(value,x,scaleBox.bottom-dp(4)-metrics.descent,paint);
                }
            }
            if(frame.width()>=dp(80)&&frame.height()>=dp(120)){
                float cx=frame.right-dp(16),cy=frame.top+dp(11);
                double[] north=geoReference.northVector((cx-offsetX)/scale,(cy-offsetY)/scale);
                paint.setColor(0xee0b1926);paint.setStyle(Paint.Style.FILL);
                canvas.drawRoundRect(new RectF(frame.right-dp(32),frame.top,frame.right,frame.top+dp(32)),dp(6),dp(6),paint);
                int saved=canvas.save();canvas.rotate((float)Math.toDegrees(Math.atan2(north[0],-north[1])),cx,cy);
                Path arrow=new Path();arrow.moveTo(cx,cy-dp(7));arrow.lineTo(cx-dp(4),cy+dp(5));
                arrow.lineTo(cx,cy+dp(2));arrow.lineTo(cx+dp(4),cy+dp(5));arrow.close();
                paint.setColor(0xffeef8fb);canvas.drawPath(arrow,paint);canvas.restoreToCount(saved);
                paint.setTextSize(dp(8));paint.setTextAlign(Paint.Align.CENTER);paint.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
                canvas.drawText("U",cx,frame.top+dp(27),paint);paint.setTextAlign(Paint.Align.LEFT);
            }
        }catch(IllegalArgumentException unavailable){ /* Do not fabricate scale/orientation. */ }
        paint.setTypeface(android.graphics.Typeface.DEFAULT);paint.setStyle(Paint.Style.FILL);
    }

    private RectF scaleBoxInside(RectF frame,Region visible,float width,float height){
        if(width>frame.width()||height>frame.height())return null;
        // Usually the first rectangle fits. Irregular neatlines get a few nearby safe alternatives.
        Region outside=new Region();
        int[] shifts={0,8,16,32};
        for(int dy:shifts)for(int dx:shifts){
            RectF box=new RectF(frame.left+dp(dx),frame.bottom-height-dp(dy),
                    frame.left+dp(dx)+width,frame.bottom-dp(dy));
            if(!frame.contains(box))continue;
            Rect pixels=new Rect((int)Math.floor(box.left)-1,(int)Math.floor(box.top)-1,
                    (int)Math.ceil(box.right)+1,(int)Math.ceil(box.bottom)+1);
            outside.set(pixels);outside.op(visible,Region.Op.DIFFERENCE);
            if(outside.isEmpty())return box;
        }
        return null;
    }

    private void notifyHudFrame(RectF frame){
        if(hudLayoutListener==null||lastHudFrame.equals(frame))return;
        lastHudFrame.set(frame);RectF snapshot=new RectF(frame);
        post(()->{if(hudLayoutListener!=null&&lastHudFrame.equals(snapshot))hudLayoutListener.onFrame(snapshot);});
    }

    private static String number(double value){
        return value>=1?String.format(java.util.Locale.ROOT,"%.0f",value)
                :String.format(java.util.Locale.ROOT,"%.2f",value).replaceAll("0+$","").replaceAll("\\.$","");
    }

    private void drawMessage(Canvas canvas, String message, boolean top) {
        if (message == null || message.isEmpty()) return;
        paint.setStyle(Paint.Style.FILL);
        paint.setTextSize(dp(12));
        paint.setTypeface(android.graphics.Typeface.DEFAULT);
        float maxWidth = getWidth() - dp(24);
        if (maxWidth <= 0) return;
        // Wrap status/error text rather than let it overflow the map.
        String[] words = message.split("\\s+");
        java.util.ArrayList<String> lines = new java.util.ArrayList<>();
        String line = "";
        for (String word : words) {
            String candidate = line.isEmpty() ? word : line + " " + word;
            if (!line.isEmpty() && paint.measureText(candidate) > maxWidth - dp(20)) {
                lines.add(line);
                line = word;
            } else line = candidate;
        }
        if (!line.isEmpty()) lines.add(line);
        float boxHeight = dp(16 + 17 * lines.size());
        float y = top ? dp(10) : Math.max(dp(10), (getHeight() - boxHeight) / 2);
        float width = 0;
        for (String value : lines) width = Math.max(width, paint.measureText(value));
        paint.setColor(0xdd101b29);
        canvas.drawRoundRect(new RectF(dp(10), y, Math.min(getWidth() - dp(10), width + dp(30)),
                y + boxHeight), dp(8), dp(8), paint);
        paint.setColor(0xffedf5f8);
        for (int i = 0; i < lines.size(); i++)
            canvas.drawText(lines.get(i), dp(20), y + dp(21 + 17 * i), paint);
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        if (bitmap == null) return super.onTouchEvent(event);
        scaleDetector.onTouchEvent(event);
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                lastX = downX = event.getX();
                lastY = downY = event.getY();
                moved = false;
                getParent().requestDisallowInterceptTouchEvent(true);
                return true;
            case MotionEvent.ACTION_MOVE:
                if (!scaleDetector.isInProgress() && event.getPointerCount() == 1) {
                    float x = event.getX(), y = event.getY();
                    offsetX += x - lastX;
                    offsetY += y - lastY;
                    lastX = x; lastY = y;
                    int slop = ViewConfiguration.get(getContext()).getScaledTouchSlop();
                    if (Math.abs(x - downX) > slop || Math.abs(y - downY) > slop) moved = true;
                    constrainOffsets();
                    invalidate();
                }
                return true;
            case MotionEvent.ACTION_POINTER_UP:
                int remaining = event.getActionIndex() == 0 ? 1 : 0;
                lastX = event.getX(remaining);
                lastY = event.getY(remaining);
                return true;
            case MotionEvent.ACTION_UP:
                if (!moved) performClick();
                getParent().requestDisallowInterceptTouchEvent(false);
                return true;
            case MotionEvent.ACTION_CANCEL:
                getParent().requestDisallowInterceptTouchEvent(false);
                return true;
            default: return true;
        }
    }

    @Override public boolean performClick() {
        super.performClick();
        return true;
    }

    private float currentScale() { return baseScale * zoom; }

    private void constrainOffsets() {
        float width = rasterWidth * currentScale(), height = rasterHeight * currentScale();
        offsetX = width <= getWidth() ? (getWidth() - width) / 2
                : Math.max(getWidth() - width, Math.min(0, offsetX));
        offsetY = height <= getHeight() ? (getHeight() - height) / 2
                : Math.max(getHeight() - height, Math.min(0, offsetY));
    }

    private int dp(float value) { return Math.round(value * density); }
}
