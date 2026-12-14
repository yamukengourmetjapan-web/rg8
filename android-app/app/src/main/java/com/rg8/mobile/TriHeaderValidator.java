package com.rg8.mobile;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/** Strict package-header and record-size gate for the observed TRIAFILE sample variant. */
public final class TriHeaderValidator {
    private static final byte[] MAGIC = new byte[] {84, 82, 73, 65, 70, 73, 76, 69};
    private static final int HEADER_BYTES = 104;
    private static final long NO_FACE = 0x00ffffffL;

    private TriHeaderValidator() { }

    public static JSONObject validate(File tri, File edg, File vrt) throws IOException {
        if (!tri.isFile() || !edg.isFile() || !vrt.isFile()) {
            throw new IOException("Paket harus berisi file .tri, .tri.edg, dan .tri.vrt");
        }
        byte[] header = new byte[HEADER_BYTES];
        try (FileInputStream input = new FileInputStream(tri)) {
            int offset = 0;
            while (offset < header.length) {
                int count = input.read(header, offset, header.length - offset);
                if (count < 0) {
                    throw new IOException("Header TRI terpotong");
                }
                offset += count;
            }
        }
        for (int i = 0; i < MAGIC.length; i++) {
            if (header[i] != MAGIC[i]) {
                throw new IOException("Signature TRI tidak dikenal; paket ini belum didukung");
            }
        }

        ByteBuffer bytes = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN);
        bytes.position(8);
        double originX = bytes.getDouble();
        double originY = bytes.getDouble();
        double originZ = bytes.getDouble();
        if (!Double.isFinite(originX) || !Double.isFinite(originY) || !Double.isFinite(originZ)) {
            throw new IOException("Origin TRI tidak valid");
        }

        byte[] unitBytes = new byte[16];
        System.arraycopy(header, 32, unitBytes, 0, unitBytes.length);
        int unitLength = unitBytes.length;
        while (unitLength > 0 && (unitBytes[unitLength - 1] == 0 || unitBytes[unitLength - 1] == ' ')) {
            unitLength--;
        }
        String unit = new String(unitBytes, 0, unitLength, StandardCharsets.US_ASCII).trim();
        if (!"metre".equalsIgnoreCase(unit)
                && !"metres".equalsIgnoreCase(unit)
                && !"meter".equalsIgnoreCase(unit)
                && !"meters".equalsIgnoreCase(unit)) {
            throw new IOException("Unit TRI harus meter; unit paket ini tidak dikenali");
        }

        bytes.position(64);
        long[] words = new long[10];
        for (int i = 0; i < words.length; i++) {
            words[i] = Integer.toUnsignedLong(bytes.getInt());
        }
        long faces = words[1];
        long edges = words[2];
        long vertices = words[3];
        if (words[0] != 0 || words[8] != 1 || words[9] != 0xffffffffL) {
            throw new IOException("Marker header tidak cocok dengan varian TRI yang didukung");
        }
        if (faces == 0 || edges == 0 || vertices == 0 || faces >= NO_FACE) {
            throw new IOException("Jumlah record TRI/EDG/VRT tidak masuk akal");
        }
        if (words[4] > faces || words[6] > vertices) {
            throw new IOException("Jumlah record terhapus pada header tidak valid");
        }

        long expectedTri = HEADER_BYTES + faces * 4L;
        long expectedEdg = edges * 36L;
        long expectedVrt = vertices * 16L;
        if (tri.length() != expectedTri || edg.length() != expectedEdg || vrt.length() != expectedVrt) {
            throw new IOException("Ukuran file tidak sesuai jumlah record header; impor dibatalkan");
        }

        JSONObject result = new JSONObject();
        try {
            result.put("signature", "TRIAFILE");
            result.put("unit", unit);
            result.put("origin", new double[] {originX, originY, originZ});
            result.put("allocatedFaces", faces);
            result.put("allocatedEdges", edges);
            result.put("allocatedVertices", vertices);
            result.put("note", "Header dan ukuran record tervalidasi; validasi referensi/topologi penuh masih menunggu port engine Android.");
        } catch (JSONException impossible) {
            throw new IOException("Tidak dapat merekam hasil validasi header", impossible);
        }
        return result;
    }
}
