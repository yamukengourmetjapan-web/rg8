package com.rg8.mobile;

import org.junit.Test;
import java.io.IOException;
import static org.junit.Assert.*;

public final class GeoPdfMetadataTest {
    static final String WKT = "PROJCS[\"WGS_1984_UTM_Zone_50S\",GEOGCS[\"GCS_WGS_1984\","
            + "DATUM[\"D_WGS_1984\",SPHEROID[\"WGS_1984\",6378137.0,298.257223563]],"
            + "PRIMEM[\"Greenwich\",0.0],UNIT[\"Degree\",0.0174532925199433]],"
            + "PROJECTION[\"Transverse_Mercator\"],PARAMETER[\"False_Easting\",500000.0],"
            + "PARAMETER[\"False_Northing\",10000000.0],PARAMETER[\"Central_Meridian\",117.0],"
            + "PARAMETER[\"Scale_Factor\",0.9996],PARAMETER[\"Latitude_Of_Origin\",0.0],UNIT[\"Meter\",1.0]]";
    // Exact vertical suffix emitted by ArcMap 10.8 in a sample GeoPDF.
    private static final String VERTICAL = "VERTCS[\"unknown\",VDATUM[\"unknown\"],"
            + "PARAMETER[\"Vertical_Shift\",0.0],PARAMETER[\"Direction\",1.0],UNIT[\"Meter\",1.0]]";
    private static final double[] MEDIA = {0,0,1190.23937,842.25827};
    private static final double[] BOX = {31.19767,811.77824,1161.27315,30.45744};
    private static final double[] LOCAL = {0,1,0,0,1,0,1,1};
    private static final double[] GPTS = {-1.15433,114.57632,-1.14436,114.57633,
            -1.14437,114.59066,-1.15434,114.59065};

    private GeoPdfMetadata actual() throws IOException {
        return GeoPdfMetadata.fromControlPoints(32750,MEDIA,BOX,LOCAL,LOCAL,GPTS);
    }

    @Test public void readsActualPdfWktParametersAndNeverUsesZoneNameAlone() throws Exception {
        assertEquals(32750,GeoPdfMetadata.parseEpsg(WKT,null));
        // Deliberately leave title Zone_50S unchanged: authoritative lon0=111 means zone49.
        assertEquals(32749,GeoPdfMetadata.parseEpsg(WKT.replace("117.0","111.0"),null));
        assertEquals(32750,GeoPdfMetadata.parseEpsg(null,32750));
        assertThrows(IOException.class,()->GeoPdfMetadata.parseEpsg("PROJCS[\"WGS_1984_UTM_Zone_50S\"]",null));
    }

    @Test public void readsObservedArcMapHorizontalWktWithVerticalTail() throws Exception {
        assertEquals(32750,GeoPdfMetadata.parseEpsg(WKT+","+VERTICAL,null));
        assertEquals(32750,GeoPdfMetadata.parseEpsg(" \n"+WKT+" , \n"+VERTICAL+" \t",32750));
        // A vertical datum name is descriptive only; this reader performs no height conversion.
        assertEquals(32750,GeoPdfMetadata.parseEpsg(WKT+","+VERTICAL.replace("unknown","Local height"),null));
    }

    @Test public void mapsFreshLhlPdfControlPointsAgainstIndependentProjection() throws Exception {
        double[] media={0,0,1190.23937,841.49291};
        double[] box={28.36798,821.83651,1162.07906,23.62793};
        double[] controls={-1.15911,114.56341,-1.13251,114.56343,
                -1.13254,114.60097,-1.15915,114.60095};
        GeoPdfMetadata geo=GeoPdfMetadata.fromControlPoints(
                GeoPdfMetadata.parseEpsg(WKT+","+VERTICAL,null),media,box,LOCAL,LOCAL,controls);
        // Independent PROJ/least-squares calculation, using the PDF's rounded controls.
        assertEquals(0.2562619693542387,geo.maxControlResidualMeters,0.0001);
        double[] point=geo.gpsToUnitPixel(-1.13779,114.58133);
        assertEquals(0.478115270966401,point[0],1e-6);
        assertEquals(0.2111012575144553,point[1],1e-6);
        assertTrue(geo.containsGps(-1.13779,114.58133));
        assertTrue(geo.containsUnitPixel(point[0],point[1]));
    }

    @Test public void verticalTailDoesNotOverrideHorizontalDatumOrProjection() throws Exception {
        assertEquals(32749,GeoPdfMetadata.parseEpsg(WKT.replace("117.0","111.0")+","+VERTICAL,null));
        assertThrows(IOException.class,()->GeoPdfMetadata.parseEpsg(
                WKT.replace("D_WGS_1984","D_Other_Datum")+","+VERTICAL,null));
        assertThrows(IOException.class,()->GeoPdfMetadata.parseEpsg(
                WKT.replace("0.9996","0.9999")+","+VERTICAL,null));
        assertThrows(IOException.class,()->GeoPdfMetadata.parseEpsg(WKT+","+VERTICAL,32650));
    }

    @Test public void rejectsUnsupportedOrMultipleCrsTails() {
        assertThrows(IOException.class,()->GeoPdfMetadata.parseEpsg(WKT+","+WKT,null));
        assertThrows(IOException.class,()->GeoPdfMetadata.parseEpsg(WKT+","+VERTICAL+","+VERTICAL,null));
        assertThrows(IOException.class,()->GeoPdfMetadata.parseEpsg(WKT+","+VERTICAL+"garbage",null));
        assertThrows(IOException.class,()->GeoPdfMetadata.parseEpsg(WKT+","+VERTICAL.replace("VERTCS[","LOCAL_CS["),null));
    }

    @Test public void rejectsTruncatedOrMalformedVerticalTail() {
        assertThrows(IOException.class,()->GeoPdfMetadata.parseEpsg(WKT+",",null));
        assertThrows(IOException.class,()->GeoPdfMetadata.parseEpsg(WKT+","+VERTICAL.substring(0,VERTICAL.length()-1),null));
        assertThrows(IOException.class,()->GeoPdfMetadata.parseEpsg(WKT+","+VERTICAL.replace("0.0]","0.0"),null));
        assertThrows(IOException.class,()->GeoPdfMetadata.parseEpsg(WKT+","+VERTICAL.replace("VDATUM[\"unknown\"]","VDATUM[123]"),null));
        assertThrows(IOException.class,()->GeoPdfMetadata.parseEpsg(WKT+","+VERTICAL.replace("UNIT[\"Meter\",1.0]","UNIT[\"Meter\",0.0]"),null));
    }

    @Test public void rejectsUnexpectedVerticalParametersAndDuplicateNodes() {
        assertThrows(IOException.class,()->GeoPdfMetadata.parseEpsg(WKT+","+VERTICAL.replace("Vertical_Shift","Central_Meridian"),null));
        assertThrows(IOException.class,()->GeoPdfMetadata.parseEpsg(WKT+","+VERTICAL.replace("\"Direction\",1.0","\"Direction\",0.0"),null));
        assertThrows(IOException.class,()->GeoPdfMetadata.parseEpsg(WKT+","+VERTICAL.replace("\"Direction\",1.0","\"Vertical_Shift\",1.0"),null));
        assertThrows(IOException.class,()->GeoPdfMetadata.parseEpsg(WKT+","+VERTICAL.replace("VDATUM[\"unknown\"]","VDATUM[\"unknown\"],VDATUM[\"unknown\"]"),null));
    }

    @Test public void signedViewportPlacesSouthAtPageBottomAndNorthAtTop() throws Exception {
        GeoPdfMetadata geo=actual();
        double[] southWest=geo.gpsToUnitPixel(GPTS[0],GPTS[1]);
        double[] northWest=geo.gpsToUnitPixel(GPTS[2],GPTS[3]);
        assertEquals(BOX[0]/MEDIA[2],southWest[0],1e-5);
        assertEquals(1-BOX[3]/MEDIA[3],southWest[1],1e-5);
        assertEquals(BOX[0]/MEDIA[2],northWest[0],1e-5);
        assertEquals(1-BOX[1]/MEDIA[3],northWest[1],1e-5);
        assertTrue(southWest[1]>northWest[1]);
        // Independent PROJ calculation of the actual PDF's rounded controls: 0.00323932m.
        assertEquals(0.00323932,geo.maxControlResidualMeters,0.0001);
    }

    @Test public void mapsCenterAndRejectsPageMarginOutsideMapViewport() throws Exception {
        GeoPdfMetadata geo=actual();
        double[] center=geo.gpsToUnitPixel(-1.14935,114.58349);
        assertEquals((BOX[0]+BOX[2])/2/MEDIA[2],center[0],1e-4);
        assertEquals(1-(BOX[1]+BOX[3])/2/MEDIA[3],center[1],1e-4);
        assertTrue(geo.containsGps(-1.14935,114.58349));
        assertTrue(geo.containsUnitPixel(center[0],center[1]));
        assertFalse(geo.containsUnitPixel(0.001,0.5));
        assertFalse(geo.containsUnitPixel(0.5,0.999));
        assertFalse(geo.containsGps(-1.2,114.6));
    }

    @Test public void rejectsDifferentDatumAndNonUtmProjectionEvenWithFamiliarName() {
        assertThrows(IOException.class,()->GeoPdfMetadata.parseEpsg(WKT.replace("D_WGS_1984","D_Other_Datum"),null));
        assertThrows(IOException.class,()->GeoPdfMetadata.parseEpsg(WKT.replace("0.9996","0.9999"),null));
        assertThrows(IOException.class,()->GeoPdfMetadata.parseEpsg(WKT.replace("298.257223563","298.0"),null));
        assertThrows(IOException.class,()->GeoPdfMetadata.parseEpsg(WKT,32650));
    }

    @Test public void rejectsInconsistentAndCollinearControlPoints() {
        double[] wrong=GPTS.clone();wrong[6]-=.01;
        assertThrows(IOException.class,()->GeoPdfMetadata.fromControlPoints(32750,MEDIA,BOX,LOCAL,LOCAL,wrong));
        double[] line={0,0,.3,0,.6,0,1,0};
        assertThrows(IOException.class,()->GeoPdfMetadata.fromControlPoints(32750,MEDIA,BOX,LOCAL,line,GPTS));
    }

    @Test public void validatesViewportAndHandlesSignedHorizontalAxis() throws Exception {
        double[] backwards={BOX[2],BOX[1],BOX[0],BOX[3]};
        GeoPdfMetadata reversed=GeoPdfMetadata.fromControlPoints(32750,MEDIA,backwards,LOCAL,LOCAL,GPTS);
        double[] sw=reversed.gpsToUnitPixel(GPTS[0],GPTS[1]);
        assertEquals(BOX[2]/MEDIA[2],sw[0],1e-5);
        double[] outside={-20,BOX[1],BOX[2],BOX[3]};
        assertThrows(IOException.class,()->GeoPdfMetadata.fromControlPoints(32750,MEDIA,outside,LOCAL,LOCAL,GPTS));
    }

    @Test public void footprintPreservesReversedAxesAndNonzeroPageOrigin() throws Exception {
        double[] local={0,0,1,0,1,1,0,1};
        GeoPdfMetadata geo=GeoPdfMetadata.fromControlPoints(4326,
                new double[]{10,20,110,220},new double[]{90,200,30,40},local,local,
                new double[]{-1,114,-1,115,0,115,0,114});
        // The viewport occupies page X=20%-80%, Y=10%-90%, with both local axes reversed.
        assertArrayEquals(new double[]{.8,.1,.2,.1,.2,.9,.8,.9},geo.unitPixelFootprint(),1e-12);
        OrthoReference reference=new OrthoReference(1000,2000,null,geo);
        assertArrayEquals(new double[]{800,200,200,200,200,1800,800,1800},reference.pixelFootprint(),1e-9);
        // Reading the footprint must not affect the existing coordinate transform.
        assertArrayEquals(new double[]{114.5,-.5},geo.unitPixelToWorld(.5,.5),1e-9);
        assertArrayEquals(new double[]{.5,.5},geo.worldToUnitPixel(114.5,-.5),1e-9);
    }

    @Test public void footprintReturnsBoundsPolygonAndCannotMutateGeoreference() throws Exception {
        double[] local={0,0,1,0,1,1,0,1};
        double[] triangle={0,0,1,0,.5,1};
        GeoPdfMetadata geo=GeoPdfMetadata.fromControlPoints(4326,
                new double[]{10,20,110,220},new double[]{90,200,30,40},triangle,local,
                new double[]{-1,114,-1,115,0,115,0,114});
        double[] expected={.8,.1,.2,.1,.5,.9};
        double[] first=geo.unitPixelFootprint();
        assertArrayEquals(expected,first,1e-12);
        first[0]=Double.NaN;
        assertArrayEquals(expected,geo.unitPixelFootprint(),1e-12);
        OrthoReference reference=new OrthoReference(1000,2000,null,geo);
        double[] pixels=reference.pixelFootprint();pixels[0]=-999;
        assertArrayEquals(new double[]{800,200,200,200,500,1800},reference.pixelFootprint(),1e-9);
        assertTrue(reference.containsPixel(500,1000));
        assertFalse(reference.containsPixel(750,1600));
    }
}
