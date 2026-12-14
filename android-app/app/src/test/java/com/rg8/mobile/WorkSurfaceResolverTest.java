package com.rg8.mobile;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import java.io.File;
import java.io.IOException;
import static org.junit.Assert.*;

public final class WorkSurfaceResolverTest {
    @Rule public final TemporaryFolder temporary=new TemporaryFolder();
    private static final int[][] FACES={{0,1,2},{1,3,2}};

    private File square(File dir,String name,double x,double z,float size) throws Exception {
        return GeometryEngineTest.writePackage(dir,name,x,0,z,
                new float[][]{{0,0,0},{size,0,0},{0,size,0},{size,size,0}},FACES);
    }

    @Test public void selectsPitOrDisposalOnlyFromActualCoverage() throws Exception {
        File dir=temporary.newFolder();
        File pitFile=square(dir,"pit",0,10,10), disposalFile=square(dir,"disposal",20,20,10);
        File topo=square(dir,"topo",0,15,40);
        GeometryEngine pit=GeometryEngine.load(pitFile,topo,()->false,null);
        GeometryEngine disposal=GeometryEngine.loadWithSharedTopo(disposalFile,pit,()->false,null);
        WorkSurfaceResolver.Result first=WorkSurfaceResolver.resolve(pit,disposal,2,3);
        assertTrue(first.available());assertEquals("design",first.selectedRole);
        assertEquals(10,first.design.elevationMeters,0);assertEquals(15,first.topo.elevationMeters,0);
        WorkSurfaceResolver.Result second=WorkSurfaceResolver.resolve(pit,disposal,22,3);
        assertTrue(second.available());assertEquals("disposal",second.selectedRole);
        assertEquals(20,second.design.elevationMeters,0);assertEquals(15,second.topo.elevationMeters,0);
        assertEquals(WorkSurfaceResolver.State.OUTSIDE_DESIGN,WorkSurfaceResolver.resolve(pit,disposal,15,3).state);
    }

    @Test public void disposalOnlyAndPitOnlyAreUsableWithoutTheOtherRole() throws Exception {
        File dir=temporary.newFolder();
        GeometryEngine engine=GeometryEngine.load(square(dir,"design",0,10,10),square(dir,"topo",0,15,10),()->false,null);
        assertEquals("design",WorkSurfaceResolver.resolve(engine,null,2,3).selectedRole);
        assertEquals("disposal",WorkSurfaceResolver.resolve(null,engine,2,3).selectedRole);
        assertTrue(WorkSurfaceResolver.resolve(null,engine,2,3).available());
    }

    @Test public void overlappingRolesNeverChooseTheHigherOrFirstSurface() throws Exception {
        File dir=temporary.newFolder();
        GeometryEngine pit=GeometryEngine.load(square(dir,"pit",0,10,10),square(dir,"topo",0,15,10),()->false,null);
        GeometryEngine disposal=GeometryEngine.loadWithSharedTopo(square(dir,"disposal",0,20,10),pit,()->false,null);
        WorkSurfaceResolver.Result result=WorkSurfaceResolver.resolve(pit,disposal,2,3);
        assertEquals(WorkSurfaceResolver.State.OVERLAP,result.state);
        assertFalse(result.available());assertNull(result.selectedRole);assertNull(result.design);
        assertTrue(result.message.contains("bertumpuk"));
    }

    @Test public void triangleHoleDoesNotBecomeCoverageFromBoundingBox() throws Exception {
        File dir=temporary.newFolder();
        File half=GeometryEngineTest.writePackage(dir,"half",0,0,10,
                new float[][]{{0,0,0},{10,0,0},{0,10,0}},new int[][]{{0,1,2}});
        GeometryEngine pit=GeometryEngine.load(half,square(dir,"topo",0,15,10),()->false,null);
        GeometryEngine disposal=GeometryEngine.loadWithSharedTopo(square(dir,"disposal",0,20,10),pit,()->false,null);
        WorkSurfaceResolver.Result result=WorkSurfaceResolver.resolve(pit,disposal,8,8);
        assertTrue(result.available());assertEquals("disposal",result.selectedRole);
        assertEquals(WorkSurfaceResolver.State.OVERLAP,WorkSurfaceResolver.resolve(pit,disposal,2,2).state);
    }

    @Test public void conflictsBlockSelectionEvenWhenOtherDesignIsValid() throws Exception {
        File dir=temporary.newFolder();
        File conflict=GeometryEngineTest.writePackage(dir,"conflict",0,0,0,
                new float[][]{{0,0,0},{10,0,0},{0,10,0},{0,0,2},{10,0,2},{0,10,2}},
                new int[][]{{0,1,2},{3,4,5}});
        GeometryEngine pit=GeometryEngine.load(conflict,square(dir,"topo",0,15,10),()->false,null);
        GeometryEngine disposal=GeometryEngine.loadWithSharedTopo(square(dir,"disposal",0,20,10),pit,()->false,null);
        assertEquals(WorkSurfaceResolver.State.SURFACE_CONFLICT,WorkSurfaceResolver.resolve(pit,disposal,2,3).state);
    }

    @Test public void selectedDesignStillRequiresTopoAtTheSamePoint() throws Exception {
        File dir=temporary.newFolder();
        GeometryEngine pit=GeometryEngine.load(square(dir,"pit",0,10,10),square(dir,"topo",0,15,3),()->false,null);
        WorkSurfaceResolver.Result result=WorkSurfaceResolver.resolve(pit,null,8,8);
        assertEquals(WorkSurfaceResolver.State.TOPO_UNAVAILABLE,result.state);
        assertFalse(result.available());assertEquals("design",result.selectedRole);
        assertEquals(10,result.design.elevationMeters,0);
        assertEquals(GeometryEngine.State.DATA_UNAVAILABLE,result.topo.state);
    }

    @Test public void missingModelsAndInvalidCoordinatesNeverBecomeAvailable() throws Exception {
        assertEquals(WorkSurfaceResolver.State.NO_MODELS,WorkSurfaceResolver.resolve(null,null,1,1).state);
        File dir=temporary.newFolder();
        GeometryEngine engine=GeometryEngine.load(square(dir,"design",0,10,10),square(dir,"topo",0,15,10),()->false,null);
        for(double value:new double[]{Double.NaN,Double.POSITIVE_INFINITY,Double.NEGATIVE_INFINITY})
            assertFalse(WorkSurfaceResolver.resolve(engine,null,value,2).available());
    }

    @Test public void secondDesignSharesTopoAndCancellationLeavesFirstModelUsable() throws Exception {
        File dir=temporary.newFolder();
        File disposalFile=square(dir,"disposal",20,20,10);
        GeometryEngine pit=GeometryEngine.load(square(dir,"pit",0,10,10),square(dir,"topo",0,15,40),()->false,null);
        GeometryEngine disposal=GeometryEngine.loadWithSharedTopo(disposalFile,pit,()->false,null);
        assertTrue(pit.sharesTopoWith(disposal));
        assertEquals(pit.sampleTopo(22,3).elevationMeters,disposal.sampleTopo(22,3).elevationMeters,0);
        assertThrows(IOException.class,()->GeometryEngine.loadWithSharedTopo(disposalFile,pit,()->true,null));
        assertTrue(WorkSurfaceResolver.resolve(pit,null,2,3).available());
    }
}
