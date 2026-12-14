package com.rg8.mobile;

import java.io.File;
import java.io.IOException;
import java.util.Locale;

/** Maps GPS onto the exact page/image decoded for the map view. */
public final class OrthoReference {
    public final int width, height, epsg;
    private final GeoTiffMetadata tiff;
    private final GeoPdfMetadata pdf;

    OrthoReference(int width, int height, GeoTiffMetadata tiff, GeoPdfMetadata pdf) {
        this.width = width;
        this.height = height;
        this.tiff = tiff;
        this.pdf = pdf;
        this.epsg = tiff == null ? pdf.epsg : tiff.epsg;
    }

    public static OrthoReference read(File file, int width, int height) throws IOException {
        if (file.getName().toLowerCase(Locale.ROOT).endsWith(".pdf")) {
            GeoPdfMetadata pdf = GeoPdfMetadata.read(file);
            if (pdf.pageIndex != 0) throw new IOException("Georeferensi harus berada di halaman pertama PDF.");
            return new OrthoReference(width, height, null, pdf);
        }
        GeoTiffMetadata tiff = GeoTiffMetadata.read(file);
        if (tiff.width != width || tiff.height != height)
            throw new IOException("Ukuran citra dan georeferensi TIFF tidak sama.");
        return new OrthoReference(width, height, tiff, null);
    }

    public double[] gpsToPixel(double lat, double lon) {
        if (tiff != null) return tiff.gpsToPixel(lat, lon);
        double[] p = pdf.gpsToUnitPixel(lat, lon);
        return new double[] {p[0] * width, p[1] * height};
    }

    public String description() { return tiff == null ? pdf.description() : tiff.description(); }

    /** Both axes use the map's explicit CRS; no datum or zone is inferred. */
    public double[] worldToPixel(double x, double y) {
        if (tiff != null) return tiff.worldToPixel(x, y);
        double[] p = pdf.worldToUnitPixel(x, y);
        return new double[] {p[0]*width, p[1]*height};
    }

    public double[] pixelToWorld(double x, double y) {
        if (tiff != null) return tiff.pixelToWorld(x, y);
        return pdf.unitPixelToWorld(x/width, y/height);
    }

    public boolean containsPixel(double x, double y) {
        if (!Double.isFinite(x) || !Double.isFinite(y) || x<0 || y<0 || x>width || y>height)
            return false;
        return pdf == null || pdf.containsUnitPixel(x/width, y/height);
    }

    /** Georeferenced boundary in original raster pixels, not a decoded-bitmap or NoData mask. */
    public double[] pixelFootprint() {
        if (pdf == null) return new double[] {0, 0, width, 0, width, height, 0, height};
        double[] polygon = pdf.unitPixelFootprint();
        for (int i = 0; i < polygon.length; i += 2) {
            polygon[i] *= width;
            polygon[i+1] *= height;
        }
        return polygon;
    }

    /** Projected grid distance; geographic maps use great-circle distance. */
    public double distanceMeters(double px1, double py1, double px2, double py2) {
        double[] a=pixelToWorld(px1,py1), b=pixelToWorld(px2,py2);
        if(epsg!=4326)return Math.hypot(b[0]-a[0],b[1]-a[1]);
        double dlat=Math.toRadians(b[1]-a[1]), dlon=Math.toRadians(b[0]-a[0]);
        double h=Math.sin(dlat/2)*Math.sin(dlat/2)
                +Math.cos(Math.toRadians(a[1]))*Math.cos(Math.toRadians(b[1]))
                *Math.sin(dlon/2)*Math.sin(dlon/2);
        return 6371008.8*2*Math.atan2(Math.sqrt(Math.max(0,Math.min(1,h))),
                Math.sqrt(Math.max(0,1-h)));
    }

    /** Unit raster vector pointing to grid north (true north for EPSG:4326). */
    public double[] northVector(double pixelX,double pixelY) {
        double[] world=pixelToWorld(pixelX,pixelY);
        double[] north=worldToPixel(world[0],world[1]+(epsg==4326?0.0001:10));
        double dx=north[0]-pixelX,dy=north[1]-pixelY,length=Math.hypot(dx,dy);
        if(!Double.isFinite(length)||length<=0)throw new IllegalArgumentException("Arah utara tidak tersedia.");
        return new double[]{dx/length,dy/length};
    }

    public boolean containsGps(double lat, double lon) {
        if (pdf != null) return pdf.containsGps(lat, lon);
        double[] p = tiff.gpsToPixel(lat, lon);
        return p[0] >= 0 && p[1] >= 0 && p[0] <= width && p[1] <= height;
    }
}
