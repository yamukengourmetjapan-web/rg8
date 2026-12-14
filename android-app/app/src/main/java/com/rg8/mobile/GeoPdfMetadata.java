package com.rg8.mobile;

import com.tom_roush.pdfbox.cos.COSArray;
import com.tom_roush.pdfbox.cos.COSBase;
import com.tom_roush.pdfbox.cos.COSDictionary;
import com.tom_roush.pdfbox.cos.COSNumber;
import com.tom_roush.pdfbox.cos.COSString;
import com.tom_roush.pdfbox.io.MemoryUsageSetting;
import com.tom_roush.pdfbox.pdmodel.PDDocument;
import com.tom_roush.pdfbox.pdmodel.PDPage;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * ISO/Adobe geospatial PDF /VP /Measure /GEO reader.
 * Coordinates are returned relative to the entire rendered page, top-down.
 * Viewport BBox endpoints are intentionally kept signed: they define the local
 * measuring axes and must not be replaced with a normalized PDF rectangle.
 */
public final class GeoPdfMetadata {
    public final int epsg, pageIndex;
    public final double maxControlResidualMeters;
    private final double[] media, box, bounds;
    private final double a, b, c, d, e, f, determinant;

    public static GeoPdfMetadata read(File file) throws IOException {
        MemoryUsageSetting memory = MemoryUsageSetting.setupMixed(8L * 1024 * 1024)
                .setTempDir(file.getParentFile());
        try (PDDocument document = PDDocument.load(file, memory)) {
            if (document.getNumberOfPages() == 0) throw invalid("PDF tidak memiliki halaman.");
            PDPage page = document.getPage(0);
            if (page.getRotation() % 360 != 0)
                throw invalid("GeoPDF berotasi belum didukung; gunakan halaman tanpa rotasi.");
            if (Math.abs(page.getUserUnit() - 1) > 1e-9)
                throw invalid("Skala UserUnit GeoPDF belum didukung.");
            double[] media = numbers(page.getMediaBox().getCOSArray(), 4, 4, "MediaBox");
            double[] crop = numbers(page.getCropBox().getCOSArray(), 4, 4, "CropBox");
            for (int i = 0; i < 4; i++)
                if (Math.abs(media[i] - crop[i]) > 1e-4)
                    throw invalid("GeoPDF dengan CropBox berbeda belum didukung.");
            COSBase viewportObject = page.getCOSObject().getDictionaryObject("VP");
            if (!(viewportObject instanceof COSArray))
                throw invalid("PDF tidak menyimpan viewport geospasial.");
            COSArray viewports = (COSArray) viewportObject;
            COSDictionary selected = null, selectedMeasure = null;
            for (int i = 0; i < viewports.size(); i++) {
                COSBase v = viewports.getObject(i);
                if (!(v instanceof COSDictionary)) continue;
                COSDictionary viewport = (COSDictionary) v;
                COSBase m = viewport.getDictionaryObject("Measure");
                if (!(m instanceof COSDictionary)) continue;
                COSDictionary measure = (COSDictionary) m;
                if (!"GEO".equals(measure.getNameAsString("Subtype"))) continue;
                if (selected != null)
                    throw invalid("PDF memuat beberapa peta geospasial; pilihan viewport belum didukung.");
                selected = viewport; selectedMeasure = measure;
            }
            if (selected == null) throw invalid("PDF tidak memiliki georeferensi /Measure /GEO.");
            double[] box = numbers(selected.getDictionaryObject("BBox"), 4, 4, "BBox");
            double[] local = numbers(selectedMeasure.getDictionaryObject("LPTS"), 6, 128, "LPTS");
            double[] geographic = numbers(selectedMeasure.getDictionaryObject("GPTS"), 6, 128, "GPTS");
            COSBase boundsObject = selectedMeasure.getDictionaryObject("Bounds");
            double[] bounds = boundsObject == null ? new double[] {0,0,1,0,1,1,0,1}
                    : numbers(boundsObject, 6, 128, "Bounds");
            COSBase gcsObject = selectedMeasure.getDictionaryObject("GCS");
            if (!(gcsObject instanceof COSDictionary)) throw invalid("GeoPDF tidak menyimpan datum/CRS.");
            COSDictionary gcs = (COSDictionary) gcsObject;
            COSBase wktObject = gcs.getDictionaryObject("WKT");
            COSBase codeObject = gcs.getDictionaryObject("EPSG");
            Integer explicit = codeObject instanceof COSNumber ? ((COSNumber) codeObject).intValue() : null;
            String wkt = wktObject instanceof COSString ? ((COSString) wktObject).getString() : null;
            int epsg = parseEpsg(wkt, explicit);
            return fromControlPoints(epsg, media, box, bounds, local, geographic);
        }
    }

    static GeoPdfMetadata fromControlPoints(int epsg, double[] media, double[] box,
                                            double[] bounds, double[] local, double[] geographic)
            throws IOException {
        return new GeoPdfMetadata(epsg, media, box, bounds, local, geographic);
    }

    private GeoPdfMetadata(int epsg, double[] media, double[] box, double[] bounds,
                           double[] local, double[] geographic) throws IOException {
        this.epsg = epsg; pageIndex = 0;
        this.media = media.clone(); this.box = box.clone(); this.bounds = bounds.clone();
        if (media.length != 4 || box.length != 4 || media[2] <= media[0] || media[3] <= media[1]
                || Math.abs(box[2] - box[0]) < 1e-6 || Math.abs(box[3] - box[1]) < 1e-6)
            throw invalid("Batas halaman/viewport GeoPDF tidak valid.");
        for (int i = 0; i < 4; i++) {
            double low = media[i % 2], high = media[i % 2 + 2];
            if (box[i] < low - 1e-3 || box[i] > high + 1e-3)
                throw invalid("Viewport GeoPDF berada di luar halaman.");
        }
        if (local.length != geographic.length || local.length < 6 || local.length % 2 != 0 ||
                bounds.length < 6 || bounds.length % 2 != 0)
            throw invalid("Pasangan titik georeferensi PDF tidak lengkap.");
        for (double v : local) if (!Double.isFinite(v) || v < -1e-6 || v > 1.000001)
            throw invalid("Koordinat lokal GeoPDF di luar unit viewport.");
        for (double v : bounds) if (!Double.isFinite(v) || v < -1e-6 || v > 1.000001)
            throw invalid("Batas geospasial PDF tidak valid.");
        int count = local.length / 2;
        double[][] world = new double[count][];
        double[][] normal = new double[3][3];
        double[] east = new double[3], north = new double[3];
        try {
            for (int i = 0; i < count; i++) {
                world[i] = GeoTiffMetadata.projectWgs84(epsg, geographic[2*i], geographic[2*i+1]);
                double[] row = {local[2*i], local[2*i+1], 1};
                for (int j = 0; j < 3; j++) {
                    east[j] += row[j] * world[i][0]; north[j] += row[j] * world[i][1];
                    for (int k = 0; k < 3; k++) normal[j][k] += row[j] * row[k];
                }
            }
        } catch (IllegalArgumentException failure) { throw invalid(failure.getMessage()); }
        double[] x = solve(normal, east), y = solve(normal, north);
        a = x[0]; b = x[1]; c = x[2]; d = y[0]; e = y[1]; f = y[2];
        determinant = a * e - b * d;
        if (!Double.isFinite(determinant) || Math.abs(determinant) < 1e-14 *
                Math.max(Math.abs(a*e), Math.abs(b*d)) || determinant == 0)
            throw invalid("Titik acuan GeoPDF tidak membentuk bidang yang valid.");
        double residual = 0;
        for (int i = 0; i < count; i++) {
            double dx = a*local[2*i] + b*local[2*i+1] + c - world[i][0];
            double dy = d*local[2*i] + e*local[2*i+1] + f - world[i][1];
            if (epsg == 4326) {
                dx *= 111320 * Math.cos(Math.toRadians(geographic[2*i])); dy *= 111320;
            }
            residual = Math.max(residual, Math.hypot(dx, dy));
        }
        maxControlResidualMeters = residual;
        // Five decimal geographic control points have roughly one metre quantization.
        if (residual > 2.0)
            throw invalid("Titik acuan GeoPDF tidak konsisten (selisih lebih dari 2 m).");
    }

    public double[] gpsToWorld(double latitude, double longitude) {
        return GeoTiffMetadata.projectWgs84(epsg, latitude, longitude);
    }

    private double[] gpsToLocal(double latitude, double longitude) {
        double[] world = gpsToWorld(latitude, longitude);
        double dx = world[0] - c, dy = world[1] - f;
        return new double[] {(e*dx - b*dy)/determinant, (-d*dx + a*dy)/determinant};
    }

    public double[] gpsToUnitPixel(double latitude, double longitude) {
        double[] world = gpsToWorld(latitude, longitude);
        return worldToUnitPixel(world[0], world[1]);
    }

    /** Projected east/north (or lon/lat for 4326) to whole-page image edges. */
    public double[] worldToUnitPixel(double x, double y) {
        if (!Double.isFinite(x) || !Double.isFinite(y))
            throw new IllegalArgumentException("Koordinat peta tidak valid.");
        double dx = x - c, dy = y - f;
        double[] local = {(e*dx-b*dy)/determinant, (-d*dx+a*dy)/determinant};
        double pdfX = box[0] + local[0] * (box[2] - box[0]);
        double pdfY = box[1] + local[1] * (box[3] - box[1]);
        return new double[] {(pdfX-media[0])/(media[2]-media[0]),
                1-(pdfY-media[1])/(media[3]-media[1])};
    }

    /** Exact inverse of worldToUnitPixel, including signed viewport BBox axes. */
    public double[] unitPixelToWorld(double x, double y) {
        if (!Double.isFinite(x) || !Double.isFinite(y))
            throw new IllegalArgumentException("Piksel peta tidak valid.");
        double pdfX = media[0] + x*(media[2]-media[0]);
        double pdfY = media[1] + (1-y)*(media[3]-media[1]);
        double u = (pdfX-box[0])/(box[2]-box[0]);
        double v = (pdfY-box[1])/(box[3]-box[1]);
        return new double[] {a*u+b*v+c, d*u+e*v+f};
    }

    public boolean containsGps(double latitude, double longitude) {
        double[] local = gpsToLocal(latitude, longitude);
        return inside(local[0], local[1]);
    }

    public boolean containsUnitPixel(double x, double y) {
        double pdfX = media[0] + x*(media[2]-media[0]);
        double pdfY = media[1] + (1-y)*(media[3]-media[1]);
        return inside((pdfX-box[0])/(box[2]-box[0]), (pdfY-box[1])/(box[3]-box[1]));
    }

    /** Geospatial Bounds polygon as whole-page image-edge coordinates, returned as a fresh x/y array. */
    public double[] unitPixelFootprint() {
        double[] polygon = new double[bounds.length];
        for (int i = 0; i < bounds.length; i += 2) {
            double pdfX = box[0] + bounds[i] * (box[2] - box[0]);
            double pdfY = box[1] + bounds[i+1] * (box[3] - box[1]);
            polygon[i] = (pdfX - media[0]) / (media[2] - media[0]);
            polygon[i+1] = 1 - (pdfY - media[1]) / (media[3] - media[1]);
        }
        return polygon;
    }

    private boolean inside(double x, double y) {
        if (!Double.isFinite(x) || !Double.isFinite(y)) return false;
        boolean inside = false;
        for (int i = 0, j = bounds.length-2; i < bounds.length; j=i, i+=2) {
            double ax = bounds[j], ay = bounds[j+1], bx = bounds[i], by = bounds[i+1];
            double cross = (x-ax)*(by-ay)-(y-ay)*(bx-ax);
            if (Math.abs(cross) <= 1e-9 && x >= Math.min(ax,bx)-1e-9 &&
                    x <= Math.max(ax,bx)+1e-9 && y >= Math.min(ay,by)-1e-9 &&
                    y <= Math.max(ay,by)+1e-9) return true;
            if (((ay>y)!=(by>y)) && x < (bx-ax)*(y-ay)/(by-ay)+ax) inside = !inside;
        }
        return inside;
    }

    public String description() {
        if (epsg == 4326) return "GeoPDF · WGS 84 · EPSG:4326";
        return String.format(Locale.ROOT, "GeoPDF · WGS 84 / UTM %d%s · EPSG:%d",
                epsg%100, epsg >= 32701 ? "S" : "N", epsg);
    }

    static int parseEpsg(String text, Integer explicit) throws IOException {
        if (text == null || text.trim().isEmpty()) {
            if (explicit != null && supported(explicit)) return explicit;
            throw invalid("GeoPDF belum menyimpan CRS WGS 84 yang didukung.");
        }
        Node root = new WktParser(text).parse();
        boolean projected = root.name.equals("PROJCS");
        if (!projected && !root.name.equals("GEOGCS"))
            throw invalid("Format WKT GeoPDF belum didukung.");
        Node geog = projected ? root.only("GEOGCS") : root;
        Node datum = geog.only("DATUM"), spheroid = datum.only("SPHEROID");
        String datumName = normalized(datum.string(0));
        if (!datumName.equals("DWGS1984") && !datumName.equals("WGS1984") &&
                !datumName.equals("WGS84") && !datumName.equals("WORLDGEODETICSYSTEM1984"))
            throw invalid("Datum GeoPDF bukan WGS 84.");
        near(spheroid.number(1),6378137,1e-6,"ellipsoid");
        near(spheroid.number(2),298.257223563,1e-9,"ellipsoid");
        near(geog.only("PRIMEM").number(1),0,1e-12,"meridian awal");
        near(geog.only("UNIT").number(1),Math.PI/180,1e-14,"satuan sudut");
        for (Node child : datum.children("TOWGS84"))
            for (Object v : child.values)
                if (!(v instanceof Double) || Math.abs((Double)v)>1e-12)
                    throw invalid("Transformasi datum GeoPDF tidak didukung.");
        int result = 4326;
        if (projected) {
            if (!normalized(root.only("PROJECTION").string(0)).equals("TRANSVERSEMERCATOR"))
                throw invalid("Proyeksi GeoPDF belum didukung.");
            near(root.only("UNIT").number(1),1,1e-12,"satuan meter");
            Map<String,Double> parameters = new HashMap<>();
            for (Node parameter : root.children("PARAMETER"))
                if (parameters.put(normalized(parameter.string(0)),parameter.number(1)) != null)
                    throw invalid("Parameter proyeksi GeoPDF ganda.");
            if (parameters.size() != 5) throw invalid("Parameter UTM GeoPDF tidak lengkap.");
            near(required(parameters,"FALSEEASTING"),500000,1e-6,"false easting");
            near(required(parameters,"SCALEFACTOR"),.9996,1e-12,"skala UTM");
            near(required(parameters,"LATITUDEOFORIGIN"),0,1e-12,"lintang origin");
            double central = required(parameters,"CENTRALMERIDIAN");
            int zone = (int)Math.round((central+183)/6);
            if (zone < 1 || zone > 60) throw invalid("Zona UTM GeoPDF tidak valid.");
            near(central,zone*6-183,1e-10,"meridian zona UTM");
            double north = required(parameters,"FALSENORTHING");
            if (Math.abs(north)<1e-6) result=32600+zone;
            else if (Math.abs(north-10000000)<1e-6) result=32700+zone;
            else throw invalid("False northing GeoPDF tidak sesuai UTM.");
        }
        if (explicit != null && explicit != result)
            throw invalid("Kode EPSG GeoPDF bertentangan dengan WKT.");
        return result;
    }

    private static double required(Map<String,Double> values,String key) throws IOException {
        Double v=values.get(key); if(v==null) throw invalid("Parameter UTM hilang: "+key); return v;
    }
    private static boolean supported(int epsg) {
        return epsg==4326 || epsg>=32601&&epsg<=32660 || epsg>=32701&&epsg<=32760;
    }
    private static void near(double actual,double expected,double tolerance,String label) throws IOException {
        if(!Double.isFinite(actual)||Math.abs(actual-expected)>tolerance)
            throw invalid("GeoPDF memiliki "+label+" yang belum didukung.");
    }
    private static String normalized(String value) { return value.replaceAll("[ _-]","").toUpperCase(Locale.ROOT); }
    private static IOException invalid(String message) { return new IOException(message); }
    private static double[] numbers(COSBase base,int min,int max,String label) throws IOException {
        if(!(base instanceof COSArray)) throw invalid("GeoPDF tidak menyimpan "+label+".");
        COSArray array=(COSArray)base;
        if(array.size()<min||array.size()>max) throw invalid("Ukuran "+label+" GeoPDF tidak valid.");
        double[] out=new double[array.size()];
        for(int i=0;i<out.length;i++){
            COSBase v=array.getObject(i);
            if(!(v instanceof COSNumber)) throw invalid("Nilai "+label+" GeoPDF tidak valid.");
            out[i]=((COSNumber)v).doubleValue();
            if(!Double.isFinite(out[i])) throw invalid("Nilai "+label+" GeoPDF tidak finite.");
        }
        return out;
    }
    private static double[] solve(double[][] matrix,double[] rhs) throws IOException {
        double[][] m=new double[3][4];
        for(int i=0;i<3;i++){System.arraycopy(matrix[i],0,m[i],0,3);m[i][3]=rhs[i];}
        for(int col=0;col<3;col++){
            int pivot=col; for(int row=col+1;row<3;row++) if(Math.abs(m[row][col])>Math.abs(m[pivot][col])) pivot=row;
            if(Math.abs(m[pivot][col])<1e-12) throw invalid("Titik acuan GeoPDF segaris/tidak cukup.");
            double[] temp=m[col];m[col]=m[pivot];m[pivot]=temp;
            double divisor=m[col][col];for(int j=col;j<4;j++)m[col][j]/=divisor;
            for(int row=0;row<3;row++)if(row!=col){double k=m[row][col];for(int j=col;j<4;j++)m[row][j]-=k*m[col][j];}
        }
        return new double[]{m[0][3],m[1][3],m[2][3]};
    }
    /** Small structural WKT1 parser: coordinates are not inferred from its title. */
    private static final class Node {
        final String name; final List<Object> values;
        Node(String name,List<Object> values){this.name=name.toUpperCase(Locale.ROOT);this.values=values;}
        List<Node> children(String key){List<Node> out=new ArrayList<>();for(Object v:values)if(v instanceof Node&&((Node)v).name.equals(key))out.add((Node)v);return out;}
        Node only(String key)throws IOException{List<Node> list=children(key);if(list.size()!=1)throw invalid("WKT GeoPDF tidak lengkap: "+key);return list.get(0);}
        String string(int i)throws IOException{if(i>=values.size()||!(values.get(i) instanceof String))throw invalid("Nama WKT GeoPDF tidak valid.");return (String)values.get(i);}
        double number(int i)throws IOException{if(i>=values.size()||!(values.get(i) instanceof Double))throw invalid("Angka WKT GeoPDF tidak valid.");return (Double)values.get(i);}
    }
    private static final class WktParser {
        final String text;int at,nodes;
        WktParser(String text)throws IOException{if(text.length()>32768)throw invalid("WKT GeoPDF terlalu besar.");this.text=text;}
        Node parse()throws IOException{
            Node root=node(0);
            space();
            // ArcMap can append an Esri vertical CRS after its horizontal WKT.
            // Parse and validate the whole tail, but use only the horizontal CRS
            // for this 2D map. This does not establish an elevation datum.
            if(at<text.length()&&text.charAt(at)==','){
                if(!root.name.equals("PROJCS")&&!root.name.equals("GEOGCS"))
                    throw invalid("Format WKT GeoPDF belum didukung.");
                at++;
                validateVerticalTail(node(0));
                space();
            }
            if(at!=text.length())throw invalid("WKT GeoPDF tidak valid.");
            return root;
        }
        private void validateVerticalTail(Node vertical)throws IOException{
            if(!vertical.name.equals("VERTCS"))
                throw invalid("Tambahan CRS GeoPDF belum didukung.");
            vertical.string(0);
            Node datum=vertical.only("VDATUM"),unit=vertical.only("UNIT");
            datum.string(0);unit.string(0);
            if(datum.values.size()!=1||unit.values.size()!=2||unit.number(1)<=0)
                throw invalid("CRS vertikal GeoPDF tidak valid.");
            Map<String,Double> parameters=new HashMap<>();
            for(int i=1;i<vertical.values.size();i++){
                Object value=vertical.values.get(i);
                if(!(value instanceof Node))throw invalid("CRS vertikal GeoPDF tidak valid.");
                Node child=(Node)value;
                if(child.name.equals("VDATUM")||child.name.equals("UNIT"))continue;
                if(!child.name.equals("PARAMETER")||child.values.size()!=2)
                    throw invalid("Tambahan CRS vertikal GeoPDF belum didukung.");
                String name=normalized(child.string(0));
                double amount=child.number(1);
                if((!name.equals("VERTICALSHIFT")&&!name.equals("DIRECTION"))
                        ||parameters.put(name,amount)!=null)
                    throw invalid("Parameter CRS vertikal GeoPDF belum didukung.");
                if(name.equals("DIRECTION")&&amount!=1&&amount!=-1)
                    throw invalid("Arah CRS vertikal GeoPDF tidak valid.");
            }
        }
        Node node(int depth)throws IOException{
            if(depth>16||++nodes>256)throw invalid("WKT GeoPDF terlalu rumit.");
            space();int start=at;while(at<text.length()&&(Character.isLetterOrDigit(text.charAt(at))||text.charAt(at)=='_'))at++;
            if(at==start)throw invalid("WKT GeoPDF tidak valid.");String name=text.substring(start,at);space();
            char open=take();if(open!='['&&open!='(')throw invalid("WKT GeoPDF tidak valid.");
            char close=open=='['?']':')';List<Object> values=new ArrayList<>();
            while(true){space();if(at>=text.length())throw invalid("WKT GeoPDF terpotong.");char ch=text.charAt(at);
                if(ch=='"'){at++;StringBuilder s=new StringBuilder();boolean ended=false;while(at<text.length()){char c=text.charAt(at++);if(c=='"'){if(at<text.length()&&text.charAt(at)=='"'){s.append('"');at++;}else{ended=true;break;}}else s.append(c);}if(!ended)throw invalid("WKT GeoPDF terpotong.");values.add(s.toString());}
                else if(Character.isLetter(ch))values.add(node(depth+1));
                else{int begin=at;while(at<text.length()&&"+-.eE0123456789".indexOf(text.charAt(at))>=0)at++;try{double n=Double.parseDouble(text.substring(begin,at));if(!Double.isFinite(n))throw new NumberFormatException();values.add(n);}catch(NumberFormatException failure){throw invalid("Angka WKT GeoPDF tidak valid.");}}
                space();char separator=take();if(separator==close)break;if(separator!=',')throw invalid("WKT GeoPDF tidak valid.");
                if(values.size()>256)throw invalid("WKT GeoPDF terlalu besar.");
            }
            return new Node(name,values);
        }
        void space(){while(at<text.length()&&Character.isWhitespace(text.charAt(at)))at++;}
        char take()throws IOException{if(at>=text.length())throw invalid("WKT GeoPDF terpotong.");return text.charAt(at++);}
    }
}
