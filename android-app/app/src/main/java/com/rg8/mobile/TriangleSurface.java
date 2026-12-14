package com.rg8.mobile;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.function.BooleanSupplier;
import java.util.concurrent.CancellationException;

/** Read-only parser for the observed MineScape TRIAFILE package variant. */
public final class TriangleSurface {
    private static final byte[] MAGIC = "TRIAFILE".getBytes(StandardCharsets.US_ASCII);
    private static final int HEADER_BYTES = 104;
    private static final int FACE_BYTES = 4;
    private static final int EDGE_WORDS = 9;
    private static final int EDGE_BYTES = EDGE_WORDS * 4;
    private static final int VERTEX_WORDS = 4;
    private static final int VERTEX_BYTES = VERTEX_WORDS * 4;
    private static final int FACE_MASK = 0x00ffffff;
    private static final int NO_FACE = FACE_MASK;
    private static final int DELETED_VERTEX_FLAG = 1 << 24;
    private static final int CHUNK_MASK = 0xffff;

    public interface ProgressListener {
        void onProgress(String stage, int percent);
    }

    public final File triFile;
    public final double originX;
    public final double originY;
    public final double originZ;
    public final String unitLabel;
    public final int allocatedFaceCount;
    public final int activeFaceCount;
    public final int zeroAreaFaceCount;
    public final int edgeCount;
    public final int activeEdgeCount;
    public final int boundaryEdgeCount;
    public final int interiorEdgeCount;
    public final int allocatedVertexCount;
    public final int activeVertexCount;
    public final int usedVertexCount;
    public final int[] faceVertices;
    public final int[] validFaceIds;
    public final int[] candidateEdgeIds;
    public final int[] candidateEdgeVertices;
    public final int[] candidateEdgeMarkers;
    private final float[] vertices;

    private TriangleSurface(
            File triFile, double originX, double originY, double originZ, String unitLabel,
            int allocatedFaceCount, int activeFaceCount, int zeroAreaFaceCount,
            int edgeCount, int activeEdgeCount, int boundaryEdgeCount, int interiorEdgeCount,
            int allocatedVertexCount, int activeVertexCount, int usedVertexCount,
            int[] faceVertices, int[] validFaceIds, int[] candidateEdgeIds,
            int[] candidateEdgeVertices, int[] candidateEdgeMarkers, float[] vertices) {
        this.triFile = triFile;
        this.originX = originX;
        this.originY = originY;
        this.originZ = originZ;
        this.unitLabel = unitLabel;
        this.allocatedFaceCount = allocatedFaceCount;
        this.activeFaceCount = activeFaceCount;
        this.zeroAreaFaceCount = zeroAreaFaceCount;
        this.edgeCount = edgeCount;
        this.activeEdgeCount = activeEdgeCount;
        this.boundaryEdgeCount = boundaryEdgeCount;
        this.interiorEdgeCount = interiorEdgeCount;
        this.allocatedVertexCount = allocatedVertexCount;
        this.activeVertexCount = activeVertexCount;
        this.usedVertexCount = usedVertexCount;
        this.faceVertices = faceVertices;
        this.validFaceIds = validFaceIds;
        this.candidateEdgeIds = candidateEdgeIds;
        this.candidateEdgeVertices = candidateEdgeVertices;
        this.candidateEdgeMarkers = candidateEdgeMarkers;
        this.vertices = vertices;
    }

    public float localX(int vertexId) { return vertices[vertexId * 3]; }
    public float localY(int vertexId) { return vertices[vertexId * 3 + 1]; }
    public float localZ(int vertexId) { return vertices[vertexId * 3 + 2]; }

    public static TriangleSurface load(File triFile) throws IOException {
        return load(triFile, () -> false, null);
    }

    public static TriangleSurface load(
            File triFile, BooleanSupplier cancelled, ProgressListener progress) throws IOException {
        return load(triFile, cancelled, progress, true);
    }

    /** Topography interpolation needs connectivity, but not design-line marker arrays. */
    public static TriangleSurface load(
            File triFile, BooleanSupplier cancelled, ProgressListener progress,
            boolean retainLineCandidates) throws IOException {
        if (triFile == null || !triFile.getName().toLowerCase(java.util.Locale.ROOT).endsWith(".tri")) {
            throw new IOException("Pilih komponen .tri; EDG dan VRT pasangannya juga diperlukan");
        }
        File edgeFile = new File(triFile.getPath() + ".edg");
        File vertexFile = new File(triFile.getPath() + ".vrt");
        if (!triFile.isFile() || !edgeFile.isFile() || !vertexFile.isFile()) {
            throw new IOException("Paket TRI tidak lengkap: TRI, EDG, dan VRT harus tersedia");
        }

        checkCancelled(cancelled);
        byte[] header = new byte[HEADER_BYTES];
        try (FileInputStream input = new FileInputStream(triFile)) {
            int offset = 0;
            while (offset < header.length) {
                int read = input.read(header, offset, header.length - offset);
                if (read < 0) break;
                offset += read;
            }
            if (offset != HEADER_BYTES) throw new IOException("Header TRI lebih pendek dari 104 byte");
        }
        for (int i = 0; i < MAGIC.length; i++) {
            if (header[i] != MAGIC[i]) throw new IOException("Signature TRI tidak didukung; harus TRIAFILE");
        }
        ByteBuffer h = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN);
        double ox = h.getDouble(8), oy = h.getDouble(16), oz = h.getDouble(24);
        if (!Double.isFinite(ox) || !Double.isFinite(oy) || !Double.isFinite(oz)) {
            throw new IOException("Origin TRI berisi angka tidak finite");
        }
        String unit = new String(header, 32, 16, StandardCharsets.US_ASCII).replace("\u0000", "").trim();
        String unitLower = unit.toLowerCase(java.util.Locale.ROOT);
        if (!(unitLower.equals("metre") || unitLower.equals("metres")
                || unitLower.equals("meter") || unitLower.equals("meters"))) {
            throw new IOException("Unit TRI tidak dikenal: " + unit + "; mesin ini hanya menerima metres");
        }

        long[] words = new long[10];
        for (int i = 0; i < words.length; i++) words[i] = Integer.toUnsignedLong(h.getInt(64 + i * 4));
        if (words[0] != 0 || words[8] != 1 || words[9] != 0xffffffffL) {
            throw new IOException("Penanda header tidak cocok dengan varian TRIAFILE yang didukung");
        }
        int faceCount = checkedCount(words[1], "face");
        int edgeCount = checkedCount(words[2], "edge");
        int vertexCount = checkedCount(words[3], "vertex");
        if (faceCount <= 0 || edgeCount <= 0 || vertexCount <= 0) {
            throw new IOException("TRI menyatakan tabel face, edge, atau vertex kosong");
        }
        if (faceCount >= NO_FACE) throw new IOException("Jumlah face melewati rentang referensi 24-bit");
        if (words[4] > faceCount || words[6] > vertexCount) {
            throw new IOException("Jumlah record terhapus pada header melebihi tabel yang dialokasikan");
        }
        requireSize(triFile, HEADER_BYTES + (long) faceCount * FACE_BYTES, "TRI");
        requireSize(edgeFile, (long) edgeCount * EDGE_BYTES, "EDG");
        requireSize(vertexFile, (long) vertexCount * VERTEX_BYTES, "VRT");
        if (progress != null) progress.onProgress("header_and_sizes_validated", 8);

        MappedByteBuffer tri = map(triFile);
        MappedByteBuffer edges = map(edgeFile);
        MappedByteBuffer vrt = map(vertexFile);
        int activeFaceCount = 0;
        for (int face = 0; face < faceCount; face++) {
            if ((face & CHUNK_MASK) == 0) checkCancelled(cancelled);
            int word = tri.getInt(HEADER_BYTES + face * FACE_BYTES);
            if ((word & 1) == 0) {
                activeFaceCount++;
            }
        }
        if (faceCount - activeFaceCount != words[4]) {
            throw new IOException("Jumlah face aktif/terhapus berbeda dari header TRI");
        }

        float[] xyz = new float[Math.multiplyExact(vertexCount, 3)];
        boolean[] deletedVertices = new boolean[vertexCount];
        int deletedVertexCount = 0;
        for (int vertex = 0; vertex < vertexCount; vertex++) {
            if ((vertex & CHUNK_MASK) == 0) checkCancelled(cancelled);
            int base = vertex * VERTEX_BYTES;
            float x = vrt.getFloat(base), y = vrt.getFloat(base + 4), z = vrt.getFloat(base + 8);
            if (!Float.isFinite(x) || !Float.isFinite(y) || !Float.isFinite(z)) {
                throw new IOException("VRT memuat koordinat XYZ tidak finite pada record " + vertex);
            }
            int flags = vrt.getInt(base + 12);
            xyz[vertex * 3] = x;
            xyz[vertex * 3 + 1] = y;
            xyz[vertex * 3 + 2] = z;
            deletedVertices[vertex] = (flags & DELETED_VERTEX_FLAG) != 0;
            if (deletedVertices[vertex]) deletedVertexCount++;
        }
        if (deletedVertexCount != words[6]) {
            throw new IOException("Jumlah vertex aktif/terhapus berbeda dari flag VRT dan header TRI");
        }
        if (progress != null) progress.onProgress("face_and_vertex_flags_validated", 20);

        byte[] referencesPerFace = new byte[faceCount];
        int[] incidentEdges = new int[Math.multiplyExact(faceCount, 3)];
        int activeEdges = 0, boundaryEdges = 0, interiorEdges = 0;
        int candidateCount = 0;
        int initialCandidates = retainLineCandidates ? Math.min(edgeCount, 1024) : 0;
        int[] candidateIds = new int[initialCandidates];
        int[] candidateVertices = new int[Math.multiplyExact(initialCandidates, 2)];
        int[] candidateMarkers = new int[initialCandidates];

        for (int edge = 0; edge < edgeCount; edge++) {
            if ((edge & CHUNK_MASK) == 0) checkCancelled(cancelled);
            int base = edge * EDGE_BYTES;
            int ref0 = edges.getInt(base + 8) & FACE_MASK;
            int ref1 = edges.getInt(base + 12) & FACE_MASK;
            int count = 0;
            if (ref0 != NO_FACE) {
                addIncident(edge, ref0, faceCount, tri, referencesPerFace, incidentEdges);
                count++;
            }
            if (ref1 != NO_FACE) {
                addIncident(edge, ref1, faceCount, tri, referencesPerFace, incidentEdges);
                count++;
            }
            if (count > 2) throw new IOException("EDG record " + edge + " memiliki lebih dari dua face");
            if (count == 1) boundaryEdges++;
            if (count == 2) interiorEdges++;
            if (count > 0) {
                activeEdges++;
                long v0 = Integer.toUnsignedLong(edges.getInt(base));
                long v1 = Integer.toUnsignedLong(edges.getInt(base + 4));
                if (v0 >= vertexCount || v1 >= vertexCount) {
                    throw new IOException("EDG record " + edge + " merujuk vertex di luar rentang VRT");
                }
                int marker = edges.getInt(base + 8 * 4);
                if (retainLineCandidates && marker != 0) {
                    if (candidateCount == candidateIds.length) {
                        int next = Math.min(edgeCount, Math.max(16, candidateIds.length * 2));
                        candidateIds = Arrays.copyOf(candidateIds, next);
                        candidateVertices = Arrays.copyOf(candidateVertices, next * 2);
                        candidateMarkers = Arrays.copyOf(candidateMarkers, next);
                    }
                    candidateIds[candidateCount] = edge;
                    candidateVertices[candidateCount * 2] = (int) v0;
                    candidateVertices[candidateCount * 2 + 1] = (int) v1;
                    candidateMarkers[candidateCount] = marker;
                    candidateCount++;
                }
            }
        }
        if (boundaryEdges != words[7]) {
            throw new IOException("Jumlah edge batas berbeda dari field header TRI yang diamati");
        }
        for (int face = 0; face < faceCount; face++) {
            if ((face & CHUNK_MASK) == 0) checkCancelled(cancelled);
            boolean active = (tri.getInt(HEADER_BYTES + face * FACE_BYTES) & 1) == 0;
            if (active && referencesPerFace[face] != 3) {
                throw new IOException("Face aktif " + face + " tidak mempunyai tepat tiga referensi EDG");
            }
            if (!active && referencesPerFace[face] != 0) {
                throw new IOException("EDG merujuk face yang ditandai tidak aktif: " + face);
            }
        }
        if (progress != null) progress.onProgress("edge_references_validated", 50);

        // Each face's three incident edges are consumed together below. Reusing
        // their slots for its vertices avoids a second ~40 MB array on large TINs.
        int[] faceVertices = incidentEdges;
        boolean[] usedVertices = new boolean[vertexCount];
        int usedVertexCount = 0;
        int zeroAreaCount = 0;
        int[] validFaceIds = new int[activeFaceCount];
        int validCount = 0;
        for (int face = 0; face < faceCount; face++) {
            int faceWord = tri.getInt(HEADER_BYTES + face * FACE_BYTES);
            if ((faceWord & 1) != 0) continue;
            if ((face & CHUNK_MASK) == 0) checkCancelled(cancelled);
            int incidentBase = face * 3;
            int pointer = faceWord >>> 1;
            if (pointer < 0 || pointer >= edgeCount) {
                throw new IOException("Pointer face " + face + " merujuk edge di luar tabel EDG");
            }
            boolean pointerMatches = false;
            for (int i = 0; i < 3; i++) pointerMatches |= incidentEdges[incidentBase + i] == pointer;
            if (!pointerMatches) throw new IOException("Pointer face " + face + " tidak merujuk edge insidennya");

            int e0 = incidentEdges[incidentBase] * EDGE_BYTES;
            int e1 = incidentEdges[incidentBase + 1] * EDGE_BYTES;
            int e2 = incidentEdges[incidentBase + 2] * EDGE_BYTES;
            int a = (int) Integer.toUnsignedLong(edges.getInt(e0));
            int b = (int) Integer.toUnsignedLong(edges.getInt(e0 + 4));
            int x = (int) Integer.toUnsignedLong(edges.getInt(e1));
            int y = (int) Integer.toUnsignedLong(edges.getInt(e1 + 4));
            int px = (int) Integer.toUnsignedLong(edges.getInt(e2));
            int py = (int) Integer.toUnsignedLong(edges.getInt(e2 + 4));
            if (a == b) throw new IOException("Face " + face + " mempunyai edge nol panjang");
            boolean xOld = x == a || x == b;
            boolean yOld = y == a || y == b;
            if (xOld == yOld) throw new IOException("Tiga edge face " + face + " tidak membentuk siklus 3 vertex");
            int c = xOld ? y : x;
            int oldVertex = xOld ? x : y;
            int otherOld = oldVertex == a ? b : a;
            boolean closes = (px == c && py == otherOld) || (py == c && px == otherOld);
            if (!closes || a == c || b == c) throw new IOException("Tiga edge face " + face + " tidak menutup triangle");

            int dst = face * 3;
            faceVertices[dst] = a;
            faceVertices[dst + 1] = b;
            faceVertices[dst + 2] = c;
            if (!usedVertices[a]) { usedVertices[a] = true; usedVertexCount++; }
            if (!usedVertices[b]) { usedVertices[b] = true; usedVertexCount++; }
            if (!usedVertices[c]) { usedVertices[c] = true; usedVertexCount++; }
            if (deletedVertices[a] || deletedVertices[b] || deletedVertices[c]) {
                throw new IOException("Face aktif " + face + " merujuk vertex yang tidak aktif");
            }

            double ax = xyz[a * 3], ay = xyz[a * 3 + 1];
            double bx = xyz[b * 3], by = xyz[b * 3 + 1];
            double cx = xyz[c * 3], cy = xyz[c * 3 + 1];
            double cross = (bx - ax) * (cy - ay) - (by - ay) * (cx - ax);
            if (cross == 0.0) zeroAreaCount++;
            else validFaceIds[validCount++] = face;
        }
        if (progress != null) progress.onProgress("topology_validated", 95);
        checkCancelled(cancelled);

        return new TriangleSurface(
                triFile.getCanonicalFile(), ox, oy, oz, unit, faceCount, activeFaceCount,
                zeroAreaCount, edgeCount, activeEdges, boundaryEdges, interiorEdges,
                vertexCount, vertexCount - deletedVertexCount, usedVertexCount,
                faceVertices, Arrays.copyOf(validFaceIds, validCount),
                Arrays.copyOf(candidateIds, candidateCount),
                Arrays.copyOf(candidateVertices, candidateCount * 2),
                Arrays.copyOf(candidateMarkers, candidateCount), xyz);
    }

    private static void addIncident(
            int edge, int face, int faceCount, ByteBuffer tri,
            byte[] referencesPerFace, int[] incidentEdges) throws IOException {
        if (face < 0 || face >= faceCount) throw new IOException("EDG memuat face reference di luar TRI");
        if ((tri.getInt(HEADER_BYTES + face * FACE_BYTES) & 1) != 0) {
            throw new IOException("EDG merujuk face yang ditandai tidak aktif: " + face);
        }
        int count = referencesPerFace[face];
        if (count >= 3) throw new IOException("Face " + face + " memiliki lebih dari tiga referensi EDG");
        incidentEdges[face * 3 + count] = edge;
        referencesPerFace[face] = (byte) (count + 1);
    }

    private static MappedByteBuffer map(File file) throws IOException {
        long length = file.length();
        if (length <= 0 || length > Integer.MAX_VALUE) {
            throw new IOException(file.getName() + " terlalu besar untuk pemetaan Android ini");
        }
        try (FileInputStream input = new FileInputStream(file);
             FileChannel channel = input.getChannel()) {
            MappedByteBuffer mapped = channel.map(FileChannel.MapMode.READ_ONLY, 0, length);
            mapped.order(ByteOrder.LITTLE_ENDIAN);
            return mapped;
        }
    }

    private static int checkedCount(long value, String label) throws IOException {
        if (value > Integer.MAX_VALUE) throw new IOException("Jumlah " + label + " terlalu besar");
        return (int) value;
    }

    private static void requireSize(File file, long expected, String label) throws IOException {
        if (file.length() != expected) {
            throw new IOException(label + " size mismatch: expected " + expected + " bytes, found " + file.length());
        }
    }

    private static void checkCancelled(BooleanSupplier cancelled) throws IOException {
        if (Thread.currentThread().isInterrupted() || (cancelled != null && cancelled.getAsBoolean())) {
            throw new CancellationException("Pembacaan TRI dibatalkan");
        }
    }
}
