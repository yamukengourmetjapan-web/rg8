package com.rg8.mobile;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;

/** Transactional, cancellable copy of user-selected files into private app storage. */
public final class ImportCoordinator {
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    public interface Listener {
        void onProgress(int percent, String message);
        void onSuccess(JSONObject record);
        void onFailure(String message, boolean cancelled);
    }

    public static final class Task {
        private final AtomicBoolean cancelled = new AtomicBoolean(false);
        private Future<?> future;

        public void cancel() {
            cancelled.set(true);
        }

        public boolean isCancelled() {
            return cancelled.get();
        }

        private void checkCancelled() {
            if (cancelled.get() || Thread.currentThread().isInterrupted()) {
                throw new CancellationException("Impor dibatalkan");
            }
        }
    }

    private interface Work {
        JSONObject run(Task task) throws Exception;
    }

    private static final class Component {
        final Uri uri;
        final String displayName;
        final String stem;
        final String type;

        Component(Uri uri, String displayName, String stem, String type) {
            this.uri = uri;
            this.displayName = displayName;
            this.stem = stem;
            this.type = type;
        }
    }

    private static final class CopyRecord {
        final long bytes;
        final String sha256;

        CopyRecord(long bytes, String sha256) {
            this.bytes = bytes;
            this.sha256 = sha256;
        }
    }

    private ImportCoordinator() { }

    public static Task importTriangle(
            Context context, ProjectStore store, String role, List<Uri> selected, Listener listener) {
        Context app = context.getApplicationContext();
        return submit(listener, task -> {
            if (!"design".equals(role) && !"disposal".equals(role) && !"topo".equals(role)) {
                throw new IOException("Peran paket triangle tidak dikenal");
            }
            if (store.hasInput(role)) {
                throw new IOException("Hapus data " + role + " aktif sebelum mengimpor pengganti");
            }
            List<Component> parts = matchTriangleComponents(app.getContentResolver(), selected);
            File staging = store.stagingDirectory();
            boolean activated = false;
            try {
                File tri = new File(staging, "surface.tri");
                File edg = new File(staging, "surface.tri.edg");
                File vrt = new File(staging, "surface.tri.vrt");
                JSONObject hashes = new JSONObject();

                CopyRecord triRecord = copy(app, parts.get(0).uri, tri, task, listener, 0, 3, "Menyalin TRI");
                put(hashes, "tri", triRecord.sha256);
                CopyRecord edgRecord = copy(app, parts.get(1).uri, edg, task, listener, 1, 3, "Menyalin EDG");
                put(hashes, "edg", edgRecord.sha256);
                CopyRecord vrtRecord = copy(app, parts.get(2).uri, vrt, task, listener, 2, 3, "Menyalin VRT");
                put(hashes, "vrt", vrtRecord.sha256);

                task.checkCancelled();
                JSONObject header = TriHeaderValidator.validate(tri, edg, vrt);
                TriangleSurface surface = TriangleSurface.load(tri, task::isCancelled,
                        (stage, percent) -> progress(listener, 92 + percent * 6 / 100,
                                "Memvalidasi topologi TRI: " + stage));
                task.checkCancelled();
                if (surface.validFaceIds.length == 0)
                    throw new IOException("Triangle tidak memiliki permukaan yang dapat digunakan. Periksa paket sumber.");
                JSONObject metadata = new JSONObject();
                put(metadata, "kind", "TRIANGLE_PACKAGE");
                if ("design".equals(role) || "disposal".equals(role)) {
                    put(metadata, "workContext", "disposal".equals(role) ? "FILL" : "CUT");
                    put(metadata, "workContextSource", "EXPLICIT_IMPORT_ROLE");
                }
                put(metadata, "sourceName", parts.get(0).stem + ".tri");
                put(metadata, "importedAtEpochMs", System.currentTimeMillis());
                put(metadata, "sha256", hashes);
                put(metadata, "componentBytes", new long[] {triRecord.bytes, edgRecord.bytes, vrtRecord.bytes});
                put(metadata, "header", header);
                put(metadata, "validationStatus", "NATIVE_TOPOLOGY_TESTED_PASS");
                put(metadata, "topologyStatus", "TESTED_PASS");
                put(metadata, "activeFaces", surface.activeFaceCount);
                put(metadata, "validFaces", surface.validFaceIds.length);
                put(metadata, "zeroAreaFaces", surface.zeroAreaFaceCount);
                put(metadata, "usedVertices", surface.usedVertexCount);
                put(metadata, "activeEdges", surface.activeEdgeCount);
                put(metadata, "candidateLineEdges", surface.candidateEdgeIds.length);

                task.checkCancelled();
                store.activateDataset(role, staging, metadata);
                activated = true;
                progress(listener, 100, "Paket lokal lulus pemeriksaan topologi TRI");
                return metadata;
            } finally {
                if (!activated) {
                    ProjectStore.deleteTree(staging);
                }
            }
        });
    }

    public static Task importOrtho(
            Context context, ProjectStore store, Uri selected, Listener listener) {
        Context app = context.getApplicationContext();
        return submit(listener, task -> {
            String sourceName = displayName(app.getContentResolver(), selected);
            String extension = extension(sourceName);
            if (!".tif".equals(extension) && !".tiff".equals(extension) && !".pdf".equals(extension))
                throw new IOException("Pilih GeoPDF atau GeoTIFF (.pdf, .tif, .tiff) yang menyimpan koordinat.");
            File staging = store.stagingDirectory();
            boolean activated = false;
            try {
                String fileName = "ortho" + extension;
                File destination = new File(staging, fileName);
                CopyRecord copy = copy(app, selected, destination, task, listener, 0, 1, "Menyalin ortho");
                task.checkCancelled();
                progress(listener, 93, "Membaca citra dan koordinat peta");
                OrthoRaster.Result raster = OrthoRaster.decode(destination);
                OrthoReference reference;
                try {
                    reference = OrthoReference.read(destination, raster.sourceWidth, raster.sourceHeight);
                } finally {
                    raster.bitmap.recycle();
                }

                JSONObject metadata = new JSONObject();
                put(metadata, "kind", "ORTHO_FILE");
                put(metadata, "sourceName", sourceName);
                put(metadata, "fileName", fileName);
                put(metadata, "importedAtEpochMs", System.currentTimeMillis());
                put(metadata, "bytes", copy.bytes);
                put(metadata, "sha256", copy.sha256);
                put(metadata, "georeferencingStatus", "VALIDATED");
                put(metadata, "previewStatus", "DECODED");
                put(metadata, "formatStatus", "GEOREFERENCED_MAP");
                put(metadata, "epsg", reference.epsg);
                put(metadata, "crs", reference.description());

                task.checkCancelled();
                store.replaceOrthoDataset(staging, metadata);
                activated = true;
                progress(listener, 100, "Peta siap dihubungkan ke GPS");
                return metadata;
            } finally {
                if (!activated) {
                    ProjectStore.deleteTree(staging);
                }
            }
        });
    }

    private static Task submit(Listener listener, Work work) {
        Task task = new Task();
        task.future = WORKER.submit(() -> {
            try {
                JSONObject result = work.run(task);
                MAIN.post(() -> listener.onSuccess(result));
            } catch (CancellationException cancelled) {
                MAIN.post(() -> listener.onFailure("Impor dibatalkan; dataset parsial tidak diaktifkan", true));
            } catch (Exception failure) {
                String message = failure.getMessage();
                if (message == null || message.trim().isEmpty()) {
                    message = failure.getClass().getSimpleName();
                }
                String lower = message.toLowerCase(Locale.ROOT);
                final String errorMessage;
                if (lower.contains("no space") || lower.contains("enospc")
                        || lower.contains("not enough space") || lower.contains("storage full")) {
                    errorMessage = "Penyimpanan lokal tidak cukup. Impor dibatalkan dan data parsial tidak diaktifkan.";
                } else {
                    errorMessage = message;
                }
                MAIN.post(() -> listener.onFailure(errorMessage, false));
            }
        });
        return task;
    }

    private static List<Component> matchTriangleComponents(
            ContentResolver resolver, List<Uri> selected) throws IOException {
        if (selected == null || selected.size() != 3) {
            throw new IOException("Pilih tepat tiga file: .tri, .tri.edg, dan .tri.vrt");
        }
        ArrayList<Component> components = new ArrayList<>();
        for (Uri uri : selected) {
            String name = displayName(resolver, uri);
            String lower = name.toLowerCase(Locale.ROOT);
            if (lower.endsWith(".tri.edg")) {
                components.add(new Component(uri, name, name.substring(0, name.length() - 8), "edg"));
            } else if (lower.endsWith(".tri.vrt")) {
                components.add(new Component(uri, name, name.substring(0, name.length() - 8), "vrt"));
            } else if (lower.endsWith(".tri")) {
                components.add(new Component(uri, name, name.substring(0, name.length() - 4), "tri"));
            } else {
                throw new IOException("Nama file tidak cocok dengan komponen TRI: " + name);
            }
        }
        String stem = components.get(0).stem.toLowerCase(Locale.ROOT);
        boolean tri = false, edg = false, vrt = false;
        for (Component part : components) {
            if (!stem.equals(part.stem.toLowerCase(Locale.ROOT))) {
                throw new IOException("Ketiga komponen harus berasal dari nama paket yang sama");
            }
            if ("tri".equals(part.type)) {
                if (tri) throw new IOException("Komponen .tri dipilih lebih dari sekali");
                tri = true;
            } else if ("edg".equals(part.type)) {
                if (edg) throw new IOException("Komponen .tri.edg dipilih lebih dari sekali");
                edg = true;
            } else if ("vrt".equals(part.type)) {
                if (vrt) throw new IOException("Komponen .tri.vrt dipilih lebih dari sekali");
                vrt = true;
            }
        }
        if (!tri || !edg || !vrt) {
            throw new IOException("Paket belum lengkap: butuh TRI, EDG, dan VRT");
        }
        components.sort((a, b) -> rank(a.type) - rank(b.type));
        return components;
    }

    private static int rank(String type) {
        if ("tri".equals(type)) return 0;
        if ("edg".equals(type)) return 1;
        return 2;
    }

    private static String displayName(ContentResolver resolver, Uri uri) throws IOException {
        try (Cursor cursor = resolver.query(uri, new String[] {OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (index >= 0) {
                    String name = cursor.getString(index);
                    if (name != null && !name.trim().isEmpty()) {
                        return new File(name).getName();
                    }
                }
            }
        } catch (RuntimeException failure) {
            throw new IOException("Tidak dapat membaca nama file dari penyedia dokumen", failure);
        }
        String fallback = uri.getLastPathSegment();
        if (fallback == null || fallback.trim().isEmpty()) {
            throw new IOException("Penyedia dokumen tidak memberi nama file");
        }
        return new File(fallback).getName();
    }

    private static String extension(String name) {
        int slash = Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\'));
        String base = name.substring(slash + 1);
        int dot = base.lastIndexOf('.');
        if (dot < 0 || dot == base.length() - 1) {
            return ".bin";
        }
        String ext = base.substring(dot).toLowerCase(Locale.ROOT);
        if (!ext.matches("\\.[a-z0-9]{1,8}")) {
            return ".bin";
        }
        return ext;
    }

    private static CopyRecord copy(
            Context context, Uri uri, File output, Task task, Listener listener,
            int fileIndex, int totalFiles, String label) throws IOException {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IOException("SHA-256 tidak tersedia", impossible);
        }
        ContentResolver resolver = context.getContentResolver();
        long copied = 0;
        try (InputStream input = resolver.openInputStream(uri);
             FileOutputStream out = new FileOutputStream(output)) {
            if (input == null) {
                throw new IOException("Penyedia dokumen tidak dapat membuka file");
            }
            byte[] buffer = new byte[1024 * 1024];
            int count;
            long lastNotice = 0;
            while ((count = input.read(buffer)) != -1) {
                task.checkCancelled();
                out.write(buffer, 0, count);
                digest.update(buffer, 0, count);
                copied += count;
                if (copied - lastNotice >= 8L * 1024 * 1024) {
                    int percent = Math.min(90, 10 + (fileIndex * 75 / Math.max(1, totalFiles)) + 5);
                    progress(listener, percent, label + " (" + humanBytes(copied) + ")");
                    lastNotice = copied;
                }
            }
            out.flush();
            out.getFD().sync();
        }
        int percent = Math.min(92, 10 + ((fileIndex + 1) * 75 / Math.max(1, totalFiles)));
        progress(listener, percent, label + " selesai (" + humanBytes(copied) + ")");
        return new CopyRecord(copied, hex(digest.digest()));
    }

    private static String humanBytes(long value) {
        if (value >= 1024L * 1024L) {
            return String.format(Locale.ROOT, "%.1f MB", value / (1024.0 * 1024.0));
        }
        return String.format(Locale.ROOT, "%.0f KB", value / 1024.0);
    }

    private static String hex(byte[] value) {
        StringBuilder result = new StringBuilder(value.length * 2);
        for (byte item : value) {
            result.append(String.format(Locale.ROOT, "%02x", item & 0xff));
        }
        return result.toString();
    }

    private static void put(JSONObject object, String key, Object value) throws IOException {
        try {
            object.put(key, value);
        } catch (JSONException failure) {
            throw new IOException("Tidak dapat menyimpan metadata impor", failure);
        }
    }

    private static void progress(Listener listener, int percent, String message) {
        MAIN.post(() -> listener.onProgress(percent, message));
    }
}
