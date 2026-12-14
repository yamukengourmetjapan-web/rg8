package com.rg8.mobile;

import java.io.File;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public final class FieldMapGeometryTest {
    @Rule public final TemporaryFolder temporary=new TemporaryFolder();
    private static final float[][] FULL={{0,0,0},{120,0,0},{0,120,0},{120,120,0}};
    private static final int[][] FACES={{0,1,2},{1,3,2}};

    private OrthoReference reference() throws Exception {
        double[] local={0,0,1,0,1,1,0,1};
        double[] gpts={-0.001,117,-0.001,117.001,0,117.001,0,117};
        GeoPdfMetadata pdf=GeoPdfMetadata.fromControlPoints(32750,new double[]{0,0,100,100},
                new double[]{10,90,90,10},local,local,gpts);
        return new OrthoReference(1000,1000,null,pdf);
    }
    private GeometryEngine engine(float[][] design,int[][] faces,double topoZ)throws Exception{
        File dir=temporary.newFolder();
        File a=GeometryEngineTest.writePackage(dir,"design",500000,9999880,0,design,faces);
        File b=GeometryEngineTest.writePackage(dir,"topo",500000,9999880,topoZ,FULL,FACES);
        return GeometryEngine.load(a,b,()->false,null);
    }

    @Test public void inversePdfTransformKeepsSignedViewportAndRoundTripsWorld()throws Exception{
        OrthoReference ref=reference();
        for(double[] pixel:new double[][]{{100,100},{900,900},{350,620},{-50,1200}}){
            double[] world=ref.pixelToWorld(pixel[0],pixel[1]);
            assertArrayEquals(pixel,ref.worldToPixel(world[0],world[1]),1e-6);
        }
        assertTrue(ref.containsPixel(500,500));assertFalse(ref.containsPixel(50,500));
        assertFalse(ref.containsPixel(990,990));
        // Viewport y axes are reversed, so grid north is down on this deliberately reversed map.
        double[] n=ref.northVector(500,500);
        assertEquals(1,Math.hypot(n[0],n[1]),1e-12);
        assertTrue(n[1]>.99);
        assertTrue(ref.distanceMeters(100,500,900,500)>111);
        assertTrue(ref.distanceMeters(100,500,900,500)<112);
    }

    @Test public void sampledOverlayUsesRealElevationAndExcludesPdfMargins()throws Exception{
        OrthoReference ref=reference();
        DifferenceOverlayGrid grid=DifferenceOverlayGrid.render(engine(FULL,FACES,2),ref,32750,64,()->false);
        assertTrue(grid.availableSamples>100);assertTrue(grid.width<=64&&grid.height<=64);
        int visible=0,transparent=0;
        for(int i=0;i<grid.argb.length;i++){
            if(grid.argb[i]==0)transparent++;
            else {visible++;assertEquals(DifferenceOverlayGrid.ABOVE_COLOR,grid.argb[i]);}
            double x=grid.left+(i%grid.width+.5)*(grid.right-grid.left)/grid.width;
            double y=grid.top+(i/grid.width+.5)*(grid.bottom-grid.top)/grid.height;
            if(!ref.containsPixel(x,y))assertEquals(0,grid.argb[i]);
        }
        assertEquals(grid.availableSamples,visible);assertTrue(transparent>0);
    }

    @Test public void holesRemainTransparentAndNeverBorrowNeighbourElevation()throws Exception{
        float[][] islands={{0,0,0},{40,0,0},{0,120,0},{40,120,0},
                {60,0,0},{120,0,0},{60,120,0},{120,120,0}};
        int[][] faces={{0,1,2},{1,3,2},{4,5,6},{5,7,6}};
        OrthoReference ref=reference();
        DifferenceOverlayGrid grid=DifferenceOverlayGrid.render(engine(islands,faces,-3),ref,32750,64,()->false);
        int gap=0,valid=0;
        for(int row=0;row<grid.height;row++)for(int col=0;col<grid.width;col++){
            double px=grid.left+(col+.5)*(grid.right-grid.left)/grid.width;
            double py=grid.top+(row+.5)*(grid.bottom-grid.top)/grid.height;
            double[] xy=ref.pixelToWorld(px,py);
            if(xy[0]>500041&&xy[0]<500059){assertEquals(0,grid.argb[row*grid.width+col]);gap++;}
            if(grid.argb[row*grid.width+col]!=0){assertEquals(DifferenceOverlayGrid.BELOW_COLOR,grid.argb[row*grid.width+col]);valid++;}
        }
        assertTrue(gap>0);assertTrue(valid>0);
    }

    @Test public void conflictingFacesAreTransparentAndCancellationIsBounded()throws Exception{
        float[][] conflict={{0,0,0},{120,0,0},{0,120,0},{0,0,5},{120,0,5},{0,120,5}};
        GeometryEngine e=engine(conflict,new int[][]{{0,1,2},{3,4,5}},2);
        DifferenceOverlayGrid grid=DifferenceOverlayGrid.render(e,reference(),32750,64,()->false);
        assertEquals(0,grid.availableSamples);
        AtomicInteger polls=new AtomicInteger();OrthoReference ref=reference();
        assertThrows(CancellationException.class,()->DifferenceOverlayGrid.render(e,ref,32750,512,()->polls.incrementAndGet()>10));
        assertTrue(polls.get()<=11);
    }

    @Test public void rejectsMismatchedCrsAndPreservesSmallRealDifferences()throws Exception{
        GeometryEngine e=engine(FULL,FACES,.05);OrthoReference ref=reference();
        assertThrows(IllegalArgumentException.class,()->DifferenceOverlayGrid.render(e,ref,32749,64,()->false));
        assertEquals(DifferenceOverlayGrid.ABOVE_COLOR,DifferenceOverlayGrid.neutralColor(0,0,.05));
        assertEquals(DifferenceOverlayGrid.BELOW_COLOR,DifferenceOverlayGrid.neutralColor(0,0,-.05));
        assertEquals(DifferenceOverlayGrid.EQUAL_COLOR,DifferenceOverlayGrid.neutralColor(0,0,1e-8));
    }

    @Test public void scaleAlwaysFitsAndRespondsToZoom(){
        assertEquals(100,MapScale.chooseMeters(170),0);assertEquals(50,MapScale.chooseMeters(85),0);
        assertEquals(.2,MapScale.chooseMeters(.31),1e-12);
        assertTrue(Double.isNaN(MapScale.chooseMeters(0)));
        for(double v:new double[]{.001,.1,.9,1,2,5,12,99,1000,40000}){
            double n=MapScale.chooseMeters(v);assertTrue(n>0&&n<=v);assertTrue(n>=v/5);
        }
    }

    @Test public void focusedGridClipsRequestedWindowAndImprovesResolution()throws Exception{
        GeometryEngine e=engine(FULL,FACES,2);OrthoReference ref=reference();
        DifferenceOverlayGrid global=DifferenceOverlayGrid.render(e,ref,32750,64,()->false);
        DifferenceOverlayGrid focus=DifferenceOverlayGrid.renderWorldBounds(e,ref,32750,64,()->false,
                500030,9999920,500070,9999960);
        assertTrue(focus.availableSamples>100);assertTrue(focus.width<=64&&focus.height<=64);
        assertTrue(focus.metersPerCell<global.metersPerCell/2);
        assertTrue(focus.metersPerCell<.65);
        double[] corner=ref.pixelToWorld(focus.left,focus.top);
        assertEquals(500030,corner[0],1e-4);
        assertEquals(9999920,corner[1],1e-4);
        for(int row=0;row<focus.height;row++)for(int col=0;col<focus.width;col++){
            double[] xy=ref.pixelToWorld(focus.left+(col+.5)*(focus.right-focus.left)/focus.width,
                    focus.top+(row+.5)*(focus.bottom-focus.top)/focus.height);
            if(focus.argb[row*focus.width+col]!=0){
                assertTrue(xy[0]>=500030&&xy[0]<=500070&&xy[1]>=9999920&&xy[1]<=9999960);
            }
        }
        // Requested window extends west of all model coverage: result clips at the model edge.
        DifferenceOverlayGrid clipped=DifferenceOverlayGrid.renderWorldBounds(e,ref,32750,64,()->false,
                499900,9999920,500020,9999960);
        assertEquals(500000,ref.pixelToWorld(clipped.left,clipped.top)[0],1e-4);
        DifferenceOverlayGrid outside=DifferenceOverlayGrid.renderWorldBounds(e,ref,32750,64,()->false,
                490000,9900000,490100,9900100);
        assertEquals(0,outside.availableSamples);assertTrue(Double.isNaN(outside.metersPerCell));
    }

    @Test public void focusedGridKeepsGapAndFullyTransparentWindowWithValidBounds()throws Exception{
        float[][] islands={{0,0,0},{40,0,0},{0,120,0},{40,120,0},
                {60,0,0},{120,0,0},{60,120,0},{120,120,0}};
        GeometryEngine e=engine(islands,new int[][]{{0,1,2},{1,3,2},{4,5,6},{5,7,6}},-3);
        OrthoReference ref=reference();
        DifferenceOverlayGrid focus=DifferenceOverlayGrid.renderWorldBounds(e,ref,32750,64,()->false,
                500030,9999920,500070,9999960);
        int empty=0,colored=0;
        for(int row=0;row<focus.height;row++)for(int col=0;col<focus.width;col++){
            double[] xy=ref.pixelToWorld(focus.left+(col+.5)*(focus.right-focus.left)/focus.width,
                    focus.top+(row+.5)*(focus.bottom-focus.top)/focus.height);
            int color=focus.argb[row*focus.width+col];
            if(xy[0]>500041&&xy[0]<500059){assertEquals(0,color);empty++;}
            if(color!=0){assertEquals(DifferenceOverlayGrid.BELOW_COLOR,color);colored++;}
        }
        assertTrue(empty>100&&colored>100);
        DifferenceOverlayGrid allGap=DifferenceOverlayGrid.renderWorldBounds(e,ref,32750,64,()->false,
                500045,9999920,500055,9999960);
        assertEquals(0,allGap.availableSamples);assertTrue(Double.isFinite(allGap.metersPerCell));
        assertTrue(allGap.right>allGap.left&&allGap.bottom>allGap.top);
        for(int color:allGap.argb)assertEquals(0,color);
        // Such a transparent focus must replace coarse data; availability alone cannot discard it.
        assertThrows(IllegalArgumentException.class,()->DifferenceOverlayGrid.renderWorldBounds(e,ref,32750,64,()->false,
                Double.NaN,9999920,500055,9999960));
    }

    @Test public void projectOverlayContainsPitAndDisposalAndKeepsBetweenAreaGap()throws Exception{
        float[][] pitVertices={{0,0,0},{40,0,0},{0,120,0},{40,120,0}};
        float[][] disposalVertices={{60,0,10},{120,0,10},{60,120,10},{120,120,10}};
        GeometryEngine pit=engine(pitVertices,FACES,5),disposal=engine(disposalVertices,FACES,5);
        OrthoReference ref=reference();
        DifferenceOverlayGrid grid=DifferenceOverlayGrid.render(pit,disposal,ref,32750,96,()->false);
        int pitSamples=0,disposalSamples=0,gapSamples=0;
        for(int row=0;row<grid.height;row++)for(int col=0;col<grid.width;col++){
            double px=grid.left+(col+.5)*(grid.right-grid.left)/grid.width;
            double py=grid.top+(row+.5)*(grid.bottom-grid.top)/grid.height;
            if(!ref.containsPixel(px,py))continue;
            double[] xy=ref.pixelToWorld(px,py);int color=grid.argb[row*grid.width+col];
            if(xy[1]<9999881||xy[1]>9999999)continue;
            if(xy[0]>500001&&xy[0]<500039){assertEquals(DifferenceOverlayGrid.ABOVE_COLOR,color);pitSamples++;}
            if(xy[0]>500061&&xy[0]<500110){assertEquals(DifferenceOverlayGrid.BELOW_COLOR,color);disposalSamples++;}
            if(xy[0]>500041&&xy[0]<500059){assertEquals(0,color);gapSamples++;}
        }
        assertTrue(pitSamples>100&&disposalSamples>100&&gapSamples>100);
        DifferenceOverlayGrid disposalOnly=DifferenceOverlayGrid.render(null,disposal,ref,32750,64,()->false);
        assertTrue(disposalOnly.availableSamples>100);
        for(int color:disposalOnly.argb)if(color!=0)assertEquals(DifferenceOverlayGrid.BELOW_COLOR,color);
    }

    @Test public void projectFocusNeverChoosesOneDesignInOverlappingArea()throws Exception{
        GeometryEngine pit=engine(FULL,FACES,5),disposal=engine(FULL,FACES,5);
        OrthoReference ref=reference();
        DifferenceOverlayGrid overlap=DifferenceOverlayGrid.renderWorldBounds(pit,disposal,ref,32750,64,()->false,
                500030,9999920,500070,9999960);
        assertTrue(Double.isFinite(overlap.metersPerCell));assertEquals(0,overlap.availableSamples);
        for(int color:overlap.argb)assertEquals(0,color);
    }
}
