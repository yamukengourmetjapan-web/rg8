package com.rg8.mobile;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;

/** Local point interpolation and DZ comparison over the supplied TIN connectivity. */
public final class GeometryEngine {
    public enum State { AVAILABLE, DATA_UNAVAILABLE, SURFACE_CONFLICT }
    public enum Mode { UNSET, CUT, FILL }

    public static final class Sample {
        public final State state;
        public final double elevationMeters;
        public final int[] faceIds;
        public final String detail;

        private Sample(State state, double z, int[] faceIds, String detail) {
            this.state = state; this.elevationMeters = z; this.faceIds = faceIds; this.detail = detail;
        }
    }

    public static final class Comparison {
        public final State state;
        public final double designZ, topoZ, dz;
        public final String label;
        public final String detail;

        private Comparison(State state, double designZ, double topoZ, double dz, String label, String detail) {
            this.state = state; this.designZ = designZ; this.topoZ = topoZ; this.dz = dz;
            this.label = label; this.detail = detail;
        }
    }

    public static final class SectionPair {
        public final SectionGeometry.Profile design;
        public final SectionGeometry.Profile topo;
        private SectionPair(SectionGeometry.Profile design, SectionGeometry.Profile topo) {
            this.design = design; this.topo = topo;
        }
    }

    public interface ProgressListener { void onProgress(String message, int percent); }

    private static final double BARYCENTRIC_EPSILON = 1e-12;
    private static final double SURFACE_CONFLICT_EPSILON = 1e-7;
    private static final double TOLERANCE_METERS = 0.10;
    private final TriangleSurface design;
    private final TriangleSurface topo;
    private final SpatialIndex designIndex;
    private final SpatialIndex topoIndex;
    private LineReferenceNetwork lineReferences;

    private GeometryEngine(TriangleSurface design, TriangleSurface topo,
                           SpatialIndex designIndex, SpatialIndex topoIndex) {
        this.design = design; this.topo = topo;
        this.designIndex = designIndex; this.topoIndex = topoIndex;
    }

    public static GeometryEngine load(
            File designTri, File topoTri, BooleanSupplier cancelled, ProgressListener progress) throws IOException {
        TriangleSurface design = TriangleSurface.load(designTri, cancelled,
                (stage, percent) -> { if (progress != null) progress.onProgress("Membaca desain: " + stage, percent / 2); });
        checkCancelled(cancelled);
        if (progress != null) progress.onProgress("Membangun indeks desain", 51);
        SpatialIndex designIndex = new SpatialIndex(design, cancelled);
        checkCancelled(cancelled);
        if (progress != null) progress.onProgress("Membaca topo", 55);
        TriangleSurface topo = TriangleSurface.load(topoTri, cancelled,
                (stage, percent) -> { if (progress != null) progress.onProgress("Membaca topo: " + stage, 55 + percent * 35 / 100); }, false);
        checkCancelled(cancelled);
        if (progress != null) progress.onProgress("Membangun indeks topo", 92);
        SpatialIndex topoIndex = new SpatialIndex(topo, cancelled);
        if (progress != null) progress.onProgress("Mesin elevasi siap", 100);
        return new GeometryEngine(design, topo, designIndex, topoIndex);
    }

    /** Add a second design without loading a duplicate copy of the shared topography. */
    public static GeometryEngine loadWithSharedTopo(File designTri, GeometryEngine shared,
                                                    BooleanSupplier cancelled, ProgressListener progress) throws IOException {
        if (shared == null) throw new IllegalArgumentException("Model topografi bersama belum tersedia.");
        checkCancelled(cancelled);
        TriangleSurface design = TriangleSurface.load(designTri, cancelled,
                (stage, percent) -> { if (progress != null) progress.onProgress("Membaca desain: " + stage, percent * 90 / 100); });
        checkCancelled(cancelled);
        if (progress != null) progress.onProgress("Membangun indeks desain", 92);
        SpatialIndex index = new SpatialIndex(design, cancelled);
        checkCancelled(cancelled);
        if (progress != null) progress.onProgress("Desain dan topografi bersama siap", 100);
        return new GeometryEngine(design, shared.topo, index, shared.topoIndex);
    }

    /** Package-level audit of the intended memory-sharing invariant. */
    boolean sharesTopoWith(GeometryEngine other) {
        return other != null && topo == other.topo && topoIndex == other.topoIndex;
    }

    public Comparison compare(double xMeters, double yMeters, Mode mode) {
        if (!Double.isFinite(xMeters) || !Double.isFinite(yMeters)) {
            return unavailable("Koordinat X/Y harus finite", mode);
        }
        Sample designSample = sample(design, designIndex, xMeters, yMeters);
        Sample topoSample = sample(topo, topoIndex, xMeters, yMeters);
        if (designSample.state == State.SURFACE_CONFLICT) {
            return conflict("Konflik pada desain: " + designSample.detail);
        }
        if (topoSample.state == State.SURFACE_CONFLICT) {
            return conflict("Konflik pada topo: " + topoSample.detail);
        }
        if (designSample.state != State.AVAILABLE || topoSample.state != State.AVAILABLE) {
            String detail = designSample.state != State.AVAILABLE
                    ? "Desain: " + designSample.detail : "Topo: " + topoSample.detail;
            return unavailable(detail, mode);
        }
        double dz = topoSample.elevationMeters - designSample.elevationMeters;
        String label;
        if (Math.abs(dz) <= TOLERANCE_METERS) label = "Elevasi dalam toleransi ±0,10 m";
        else if (mode == Mode.CUT) label = dz < -TOLERANCE_METERS ? "Overcut" : "Undercut";
        else if (mode == Mode.FILL) label = dz < -TOLERANCE_METERS ? "Underfill" : "Overfill";
        else label = dz < 0.0 ? "Di bawah desain" : "Di atas desain";
        return new Comparison(State.AVAILABLE, designSample.elevationMeters,
                topoSample.elevationMeters, dz, label, "");
    }

    /** Exact TIN interpolation, including holes and conflicting overlapping faces. */
    public Sample sampleDesign(double xMeters, double yMeters) {
        return sample(design, designIndex, xMeters, yMeters);
    }

    public Sample sampleTopo(double xMeters, double yMeters) {
        return sample(topo, topoIndex, xMeters, yMeters);
    }

    public double[] designBounds() { return designIndex.worldBounds(); }
    public double[] topoBounds() { return topoIndex.worldBounds(); }

    public synchronized LineReferenceNetwork designLineReferences() {
        if (lineReferences == null) lineReferences = LineReferenceNetwork.build(design);
        return lineReferences;
    }

    public SectionPair section(double xMeters, double yMeters, double directionX, double directionY,
                               double halfLengthMeters) throws IOException {
        return section(xMeters, yMeters, directionX, directionY, halfLengthMeters, () -> false);
    }

    public SectionPair section(double xMeters, double yMeters, double directionX, double directionY,
                               double halfLengthMeters, BooleanSupplier cancelled) throws IOException {
        SectionGeometry.Profile designProfile = SectionGeometry.compute(
                design, designIndex, xMeters, yMeters, directionX, directionY, halfLengthMeters, cancelled);
        SectionGeometry.Profile topoProfile = SectionGeometry.compute(
                topo, topoIndex, xMeters, yMeters, directionX, directionY, halfLengthMeters, cancelled);
        return new SectionPair(designProfile, topoProfile);
    }

    private static Sample sample(TriangleSurface surface, SpatialIndex index, double xMeters, double yMeters) {
        if (!Double.isFinite(xMeters) || !Double.isFinite(yMeters))
            return new Sample(State.DATA_UNAVAILABLE, Double.NaN, new int[0], "Koordinat X/Y tidak valid");
        double x = xMeters - surface.originX;
        double y = yMeters - surface.originY;
        List<Integer> hitFaces = new ArrayList<>();
        double[] zRange = {Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY};
        index.forEachCandidate(x, y, face -> {
            int base = face * 3;
            int ia = surface.faceVertices[base], ib = surface.faceVertices[base + 1], ic = surface.faceVertices[base + 2];
            double ax = surface.localX(ia), ay = surface.localY(ia), az = surface.localZ(ia);
            double bx = surface.localX(ib), by = surface.localY(ib), bz = surface.localZ(ib);
            double cx = surface.localX(ic), cy = surface.localY(ic), cz = surface.localZ(ic);
            double v0x = bx - ax, v0y = by - ay, v1x = cx - ax, v1y = cy - ay;
            double dx = x - ax, dy = y - ay;
            double denominator = v0x * v1y - v0y * v1x;
            if (denominator == 0.0) return;
            double beta = (dx * v1y - dy * v1x) / denominator;
            double gamma = (v0x * dy - v0y * dx) / denominator;
            double alpha = 1.0 - beta - gamma;
            if (alpha < -BARYCENTRIC_EPSILON || beta < -BARYCENTRIC_EPSILON || gamma < -BARYCENTRIC_EPSILON) return;
            double z = alpha * az + beta * bz + gamma * cz + surface.originZ;
            hitFaces.add(face);
            zRange[0] = Math.min(zRange[0], z);
            zRange[1] = Math.max(zRange[1], z);
        });
        if (hitFaces.isEmpty()) {
            return new Sample(State.DATA_UNAVAILABLE, Double.NaN, new int[0], "Tidak ada triangle valid pada XY ini");
        }
        int[] ids = new int[hitFaces.size()];
        for (int i = 0; i < ids.length; i++) ids[i] = hitFaces.get(i);
        if (zRange[1] - zRange[0] > SURFACE_CONFLICT_EPSILON) {
            return new Sample(State.SURFACE_CONFLICT, Double.NaN, ids,
                    "Beberapa face memberi elevasi yang berbeda; perlu pemilihan permukaan");
        }
        double elevation = 0.0;
        for (int face : ids) {
            int base = face * 3;
            int ia = surface.faceVertices[base], ib = surface.faceVertices[base + 1], ic = surface.faceVertices[base + 2];
            double ax = surface.localX(ia), ay = surface.localY(ia), az = surface.localZ(ia);
            double bx = surface.localX(ib), by = surface.localY(ib), bz = surface.localZ(ib);
            double cx = surface.localX(ic), cy = surface.localY(ic), cz = surface.localZ(ic);
            double den = (bx - ax) * (cy - ay) - (by - ay) * (cx - ax);
            double beta = ((x - ax) * (cy - ay) - (y - ay) * (cx - ax)) / den;
            double gamma = ((bx - ax) * (y - ay) - (by - ay) * (x - ax)) / den;
            double alpha = 1.0 - beta - gamma;
            elevation += alpha * az + beta * bz + gamma * cz + surface.originZ;
        }
        elevation /= ids.length;
        return new Sample(State.AVAILABLE, elevation, ids, "");
    }

    private static Comparison unavailable(String detail, Mode mode) {
        return new Comparison(State.DATA_UNAVAILABLE, Double.NaN, Double.NaN, Double.NaN,
                "DATA TIDAK TERSEDIA", detail);
    }

    private static Comparison conflict(String detail) {
        return new Comparison(State.SURFACE_CONFLICT, Double.NaN, Double.NaN, Double.NaN,
                "KONFLIK PERMUKAAN / PERLU PEMILIHAN", detail);
    }

    private static void checkCancelled(BooleanSupplier cancelled) throws IOException {
        if (Thread.currentThread().isInterrupted() || (cancelled != null && cancelled.getAsBoolean())) {
            throw new IOException("Pemuatan mesin geometri dibatalkan");
        }
    }
}
