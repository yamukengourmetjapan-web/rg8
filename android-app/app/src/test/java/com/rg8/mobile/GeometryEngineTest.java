package com.rg8.mobile;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.io.RandomAccessFile;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public final class GeometryEngineTest {
    private static final int NO_FACE = 0x00ffffff;
    private static final float[][] SQUARE = {
            {0, 0, 0}, {10, 0, 0}, {0, 10, 0}, {10, 10, 0}
    };
    private static final int[][] SQUARE_FACES = {{0, 1, 2}, {1, 3, 2}};

    @Rule public final TemporaryFolder temporary = new TemporaryFolder();

    @Test public void readsTopologyAndInterpolatesWorldCoordinates() throws Exception {
        File folder = temporary.newFolder();
        File designFile = writePackage(folder, "design", 1000, 2000, 0, SQUARE, SQUARE_FACES);
        File topoFile = writePackage(folder, "topo", 1000, 2000, 0.1, SQUARE, SQUARE_FACES);

        TriangleSurface design = TriangleSurface.load(designFile);
        assertEquals(2, design.activeFaceCount);
        assertEquals(2, design.validFaceIds.length);
        assertEquals(5, design.activeEdgeCount);
        assertEquals(4, design.boundaryEdgeCount);
        assertEquals(4, design.usedVertexCount);
        assertEquals(1, design.candidateEdgeIds.length);

        GeometryEngine engine = GeometryEngine.load(designFile, topoFile, () -> false, null);
        GeometryEngine.Comparison interior = engine.compare(1002, 2003, GeometryEngine.Mode.UNSET);
        assertEquals(GeometryEngine.State.AVAILABLE, interior.state);
        assertEquals(0.0, interior.designZ, 1e-12);
        assertEquals(0.1, interior.topoZ, 1e-12);
        assertEquals(0.1, interior.dz, 1e-12);
        assertEquals("Elevasi dalam toleransi ±0,10 m", interior.label);

        GeometryEngine.Comparison sharedEdge = engine.compare(1005, 2005, GeometryEngine.Mode.UNSET);
        assertEquals(GeometryEngine.State.AVAILABLE, sharedEdge.state);
        assertEquals(0.1, sharedEdge.dz, 1e-12);

        GeometryEngine.Comparison outside = engine.compare(1011, 2005, GeometryEngine.Mode.UNSET);
        assertEquals(GeometryEngine.State.DATA_UNAVAILABLE, outside.state);
    }

    @Test public void classifiesCutFillAndUnselectedMode() throws Exception {
        File folder = temporary.newFolder();
        File design = writePackage(folder, "design", 0, 0, 0, SQUARE, SQUARE_FACES);
        File lowTopo = writePackage(folder, "low", 0, 0, -0.2, SQUARE, SQUARE_FACES);
        File highTopo = writePackage(folder, "high", 0, 0, 0.2, SQUARE, SQUARE_FACES);

        GeometryEngine low = GeometryEngine.load(design, lowTopo, () -> false, null);
        assertEquals("Overcut", low.compare(2, 3, GeometryEngine.Mode.CUT).label);
        assertEquals("Underfill", low.compare(2, 3, GeometryEngine.Mode.FILL).label);
        assertEquals("Di bawah desain", low.compare(2, 3, GeometryEngine.Mode.UNSET).label);

        GeometryEngine high = GeometryEngine.load(design, highTopo, () -> false, null);
        assertEquals("Undercut", high.compare(2, 3, GeometryEngine.Mode.CUT).label);
        assertEquals("Overfill", high.compare(2, 3, GeometryEngine.Mode.FILL).label);
        assertEquals("Di atas desain", high.compare(2, 3, GeometryEngine.Mode.UNSET).label);
    }

    @Test public void reportsOverlappingFacesWithDifferentElevations() throws Exception {
        File folder = temporary.newFolder();
        float[][] overlapping = {
                {0, 0, 0}, {10, 0, 0}, {0, 10, 0},
                {0, 0, 2}, {10, 0, 2}, {0, 10, 2}
        };
        File design = writePackage(folder, "overlap", 0, 0, 0, overlapping,
                new int[][] {{0, 1, 2}, {3, 4, 5}});
        File topo = writePackage(folder, "topo", 0, 0, 0, SQUARE, SQUARE_FACES);
        GeometryEngine engine = GeometryEngine.load(design, topo, () -> false, null);
        assertEquals(GeometryEngine.State.SURFACE_CONFLICT,
                engine.compare(2, 3, GeometryEngine.Mode.UNSET).state);
    }

    @Test public void rejectsIncompleteComponentAndExcludesZeroAreaFaces() throws Exception {
        File folder = temporary.newFolder();
        File incomplete = writePackage(folder, "incomplete", 0, 0, 0, SQUARE, SQUARE_FACES);
        File edge = new File(incomplete.getPath() + ".edg");
        try (RandomAccessFile file = new RandomAccessFile(edge, "rw")) {
            file.setLength(file.length() - 1);
        }
        assertThrows(IOException.class, () -> TriangleSurface.load(incomplete));

        float[][] line = {{0, 0, 0}, {5, 0, 1}, {10, 0, 2}};
        File degenerate = writePackage(folder, "degenerate", 0, 0, 0, line,
                new int[][] {{0, 1, 2}});
        TriangleSurface surface = TriangleSurface.load(degenerate);
        assertEquals(1, surface.zeroAreaFaceCount);
        assertEquals(0, surface.validFaceIds.length);
    }

    @Test public void buildsPerpendicularSectionProfilesOnOneWorldLine() throws Exception {
        File folder = temporary.newFolder();
        float[][] plane = {{0, 0, 0}, {10, 0, 10}, {0, 10, 10}, {10, 10, 20}};
        File design = writePackage(folder, "plane-design", 0, 0, 0, plane, SQUARE_FACES);
        File topo = writePackage(folder, "plane-topo", 0, 0, 0.1, plane, SQUARE_FACES);
        GeometryEngine engine = GeometryEngine.load(design, topo, () -> false, null);

        GeometryEngine.SectionPair profiles = engine.section(5, 5, 0, 1, 5);
        assertEquals(1, profiles.design.segments.size());
        assertEquals(1, profiles.topo.segments.size());
        assertEquals(-5, profiles.design.segments.get(0).get(0).stationMeters, 1e-9);
        int last = profiles.design.segments.get(0).size() - 1;
        assertEquals(5, profiles.design.segments.get(0).get(last).stationMeters, 1e-9);
        assertEquals(5, profiles.design.segments.get(0).get(0).elevationMeters, 1e-9);
        assertEquals(15, profiles.design.segments.get(0).get(last).elevationMeters, 1e-9);
        assertEquals(5.1, profiles.topo.segments.get(0).get(0).elevationMeters, 1e-9);
        assertEquals(profiles.design.directionX, profiles.topo.directionX, 0.0);
        assertEquals(profiles.design.directionY, profiles.topo.directionY, 0.0);
    }

    @Test public void selectsNativeLineReferenceAndStationsAtThirtyMeterIntervals() throws Exception {
        File folder = temporary.newFolder();
        File design = writePackage(folder, "line-design", 0, 0, 0, SQUARE, SQUARE_FACES);
        TriangleSurface surface = TriangleSurface.load(design);
        LineReferenceNetwork lines = LineReferenceNetwork.build(surface);
        LineReferenceNetwork.Nearest nearest = lines.closest(5, 5);
        assertEquals(LineReferenceNetwork.State.RESOLVED, nearest.state);
        assertEquals(5, nearest.selected().distanceMeters, 1e-9);
        assertEquals(1, nearest.selected().tangentX, 1e-9);
        assertEquals(1, Math.abs(nearest.selected().sectionY()), 1e-9);

        float[][] longer = {{0, 0, 0}, {30, 0, 0}, {0, 10, 0}, {30, 10, 0}};
        File stationDesign = writePackage(folder, "station-design", 0, 0, 0, longer, SQUARE_FACES);
        List<LineReferenceNetwork.Station> stations = LineReferenceNetwork.build(
                TriangleSurface.load(stationDesign)).stations(30.0);
        assertEquals(2, stations.size());
        assertEquals(0, stations.get(0).chainStationMeters, 1e-9);
        assertEquals(30, stations.get(1).chainStationMeters, 1e-9);
        assertEquals(false, stations.get(1).needsSelection);
    }

    @Test public void reportsAmbiguousLineAtCornerAndRequiresExplicitEdgeChoice() throws Exception {
        File folder = temporary.newFolder();
        float[][] corner = {{0, 0, 0}, {10, 0, 0}, {0, 10, 0}};
        File design = writePackage(folder, "corner", 0, 0, 0, corner, new int[][] {{0, 1, 2}}, 2);
        LineReferenceNetwork lines = LineReferenceNetwork.build(TriangleSurface.load(design));
        LineReferenceNetwork.Nearest ambiguous = lines.closest(10, 0);
        assertEquals(LineReferenceNetwork.State.AMBIGUOUS, ambiguous.state);
        assertEquals(2, ambiguous.choices.size());
        LineReferenceNetwork.Nearest selected = lines.closest(10, 0, ambiguous.choices.get(0).edgeId, null);
        assertEquals(LineReferenceNetwork.State.RESOLVED, selected.state);
        assertEquals(1, selected.choices.size());
        assertEquals(true, lines.stations(10.0).stream().anyMatch(station -> station.needsSelection));
    }

    @Test public void preservesNoDataGapsAndRejectsConflictingSectionSurfaces() throws Exception {
        File folder = temporary.newFolder();
        float[][] separated = {
                {0, 0, 0}, {4, 0, 0}, {0, 10, 0}, {4, 10, 0},
                {6, 0, 0}, {10, 0, 0}, {6, 10, 0}, {10, 10, 0}
        };
        File gapFile = writePackage(folder, "gap", 0, 0, 0, separated,
                new int[][] {{0, 1, 2}, {1, 3, 2}, {4, 5, 6}, {5, 7, 6}});
        TriangleSurface gap = TriangleSurface.load(gapFile);
        SectionGeometry.Profile profile = SectionGeometry.compute(gap, new SpatialIndex(gap),
                5, 5, 1, 0, 5);
        assertEquals(2, profile.segments.size());
        assertEquals(-1, profile.segments.get(0).get(profile.segments.get(0).size() - 1).stationMeters, 1e-9);
        assertEquals(1, profile.segments.get(1).get(0).stationMeters, 1e-9);

        float[][] overlapping = {
                {0, 0, 0}, {10, 0, 0}, {0, 10, 0},
                {0, 0, 2}, {10, 0, 2}, {0, 10, 2}
        };
        File conflictFile = writePackage(folder, "section-conflict", 0, 0, 0, overlapping,
                new int[][] {{0, 1, 2}, {3, 4, 5}});
        TriangleSurface conflict = TriangleSurface.load(conflictFile);
        assertThrows(IOException.class, () -> SectionGeometry.compute(conflict, new SpatialIndex(conflict),
                5, 5, 0, 1, 5));
    }

    @Test public void individualCoveragePreservesHolesAndRequiresEachSurface() throws Exception {
        File folder = temporary.newFolder();
        float[][] islands = {{0,0,0},{4,0,0},{0,10,0},{4,10,0},
                {6,0,0},{10,0,0},{6,10,0},{10,10,0}};
        File design=writePackage(folder,"islands",1000,2000,12,islands,
                new int[][]{{0,1,2},{1,3,2},{4,5,6},{5,7,6}});
        File topo=writePackage(folder,"topo-cover",1000,2000,15,SQUARE,SQUARE_FACES);
        GeometryEngine engine=GeometryEngine.load(design,topo,()->false,null);
        assertArrayEquals(new double[]{1000,2000,1010,2010},engine.designBounds(),0);
        assertEquals(GeometryEngine.State.DATA_UNAVAILABLE,engine.sampleDesign(1005,2005).state);
        assertEquals(GeometryEngine.State.AVAILABLE,engine.sampleTopo(1005,2005).state);
        assertEquals(GeometryEngine.State.AVAILABLE,engine.sampleDesign(1004,2005).state);
        assertEquals(12,engine.sampleDesign(1004,2005).elevationMeters,1e-12);
        assertEquals(GeometryEngine.State.DATA_UNAVAILABLE,engine.sampleDesign(1011,2005).state);
        assertEquals(GeometryEngine.State.DATA_UNAVAILABLE,engine.sampleTopo(Double.NaN,2005).state);
        assertEquals(GeometryEngine.State.DATA_UNAVAILABLE,engine.sampleDesign(1001,Double.POSITIVE_INFINITY).state);
    }

    @Test public void topoCanSkipLineMarkersWithoutLosingTopologyOrInterpolation() throws Exception {
        File file=writePackage(temporary.newFolder(),"marker-heavy",100,200,5,SQUARE,SQUARE_FACES,5);
        TriangleSurface normal=TriangleSurface.load(file);
        TriangleSurface compact=TriangleSurface.load(file,()->false,null,false);
        assertEquals(5,normal.candidateEdgeIds.length);
        assertEquals(0,compact.candidateEdgeIds.length);
        assertArrayEquals(normal.faceVertices,compact.faceVertices);
        assertArrayEquals(normal.validFaceIds,compact.validFaceIds);
        SectionGeometry.Profile p=SectionGeometry.compute(compact,new SpatialIndex(compact),105,205,1,0,5);
        assertEquals(1,p.segments.size());
        assertEquals(5,p.segments.get(0).get(0).elevationMeters,1e-12);
        try(RandomAccessFile edge=new RandomAccessFile(file.getPath()+".edg","rw")){
            edge.seek(0);edge.write(new byte[]{(byte)255,(byte)255,(byte)255,(byte)127});
        }
        assertThrows(IOException.class,()->TriangleSurface.load(file,()->false,null,false));
    }

    @Test public void indexAndSectionCooperateWithCancellation() throws Exception {
        File file=writePackage(temporary.newFolder(),"cancel",0,0,0,SQUARE,SQUARE_FACES);
        TriangleSurface surface=TriangleSurface.load(file);
        assertThrows(CancellationException.class,()->new SpatialIndex(surface,()->true));
        AtomicInteger calls=new AtomicInteger();
        assertThrows(CancellationException.class,()->new SpatialIndex(surface,()->calls.incrementAndGet()>=3));
        SpatialIndex index=new SpatialIndex(surface);
        assertThrows(CancellationException.class,()->SectionGeometry.compute(surface,index,5,5,1,0,5,()->true));
        calls.set(0);
        assertThrows(CancellationException.class,()->SectionGeometry.compute(surface,index,5,5,1,0,5,
                ()->calls.incrementAndGet()>=4));
    }

    @Test public void spatialQueriesRejectNonfiniteAndDistantBoundsBeforeVisitingFaces() throws Exception {
        File file=writePackage(temporary.newFolder(),"bounds",0,0,0,SQUARE,SQUARE_FACES);
        SpatialIndex index=new SpatialIndex(TriangleSurface.load(file));
        AtomicInteger visited=new AtomicInteger();
        index.forEachCandidate(1e20,5,face->visited.incrementAndGet());
        index.forEachCandidate(Double.NaN,5,face->visited.incrementAndGet());
        assertEquals(0,visited.get());
        assertEquals(0,index.candidatesInBounds(20,20,30,30).length);
        assertEquals(0,index.candidatesInBounds(0,0,Double.POSITIVE_INFINITY,10).length);
        assertTrue(index.candidatesInBounds(0,0,10,10).length>0);
    }

    private static final class Edge {
        int id, a, b, firstFace = NO_FACE, secondFace = NO_FACE, marker;
        Edge(int id, int a, int b) { this.id = id; this.a = a; this.b = b; }
    }

    static File writePackage(
            File folder, String stem, double ox, double oy, double oz,
            float[][] vertices, int[][] faces) throws IOException {
        return writePackage(folder, stem, ox, oy, oz, vertices, faces, 1);
    }

    private static File writePackage(
            File folder, String stem, double ox, double oy, double oz,
            float[][] vertices, int[][] faces, int markedEdges) throws IOException {
        LinkedHashMap<Long, Edge> edgeMap = new LinkedHashMap<>();
        int[] pointers = new int[faces.length];
        for (int face = 0; face < faces.length; face++) {
            int[] ids = faces[face];
            int[][] sides = {{ids[0], ids[1]}, {ids[1], ids[2]}, {ids[2], ids[0]}};
            for (int side = 0; side < sides.length; side++) {
                int a = sides[side][0], b = sides[side][1];
                int low = Math.min(a, b), high = Math.max(a, b);
                long key = (((long) low) << 32) | (high & 0xffffffffL);
                Edge edge = edgeMap.get(key);
                if (edge == null) {
                    edge = new Edge(edgeMap.size(), a, b);
                    edgeMap.put(key, edge);
                }
                if (edge.firstFace == NO_FACE) edge.firstFace = face;
                else if (edge.secondFace == NO_FACE) edge.secondFace = face;
                else throw new IOException("fixture edge has more than two faces");
                if (side == 0) pointers[face] = edge.id;
            }
        }
        List<Edge> edges = new ArrayList<>(edgeMap.values());
        for (int i = 0; i < Math.min(markedEdges, edges.size()); i++) edges.get(i).marker = 1;
        int boundaryCount = 0;
        for (Edge edge : edges) if (edge.secondFace == NO_FACE) boundaryCount++;

        byte[] headerBytes = new byte[104];
        ByteBuffer header = ByteBuffer.wrap(headerBytes).order(ByteOrder.LITTLE_ENDIAN);
        header.put(0, (byte) 'T'); header.put(1, (byte) 'R'); header.put(2, (byte) 'I'); header.put(3, (byte) 'A');
        header.put(4, (byte) 'F'); header.put(5, (byte) 'I'); header.put(6, (byte) 'L'); header.put(7, (byte) 'E');
        header.putDouble(8, ox); header.putDouble(16, oy); header.putDouble(24, oz);
        byte[] unit = "Metres".getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(unit, 0, headerBytes, 32, unit.length);
        header.position(64);
        header.putInt(0).putInt(faces.length).putInt(edges.size()).putInt(vertices.length)
                .putInt(0).putInt(0).putInt(0).putInt(boundaryCount).putInt(1).putInt(-1);

        File tri = new File(folder, stem + ".tri");
        ByteBuffer triData = ByteBuffer.allocate(104 + faces.length * 4).order(ByteOrder.LITTLE_ENDIAN);
        triData.put(headerBytes);
        for (int pointer : pointers) triData.putInt(pointer << 1);
        Files.write(tri.toPath(), triData.array());

        ByteBuffer edgeData = ByteBuffer.allocate(edges.size() * 36).order(ByteOrder.LITTLE_ENDIAN);
        for (Edge edge : edges) {
            int start = edgeData.position();
            edgeData.putInt(edge.a).putInt(edge.b).putInt(edge.firstFace).putInt(edge.secondFace);
            edgeData.putInt(0).putInt(0).putInt(0).putInt(0).putInt(edge.marker);
            if (edgeData.position() != start + 36) throw new IOException("fixture EDG record length error");
        }
        Files.write(new File(tri.getPath() + ".edg").toPath(), edgeData.array());

        ByteBuffer vertexData = ByteBuffer.allocate(vertices.length * 16).order(ByteOrder.LITTLE_ENDIAN);
        for (float[] vertex : vertices) {
            vertexData.putFloat(vertex[0]).putFloat(vertex[1]).putFloat(vertex[2]).putInt(0);
        }
        Files.write(new File(tri.getPath() + ".vrt").toPath(), vertexData.array());
        return tri;
    }
}
