package com.rg8.mobile;

import java.io.File;

/** Cheap import-receipt and file checks; never decodes maps or loads triangle models. */
public final class ProjectReadiness {
    public static final class Input {
        private final boolean valid, present;
        private final String label, reason;

        private Input(boolean valid, boolean present, String label, String reason) {
            this.valid = valid;
            this.present = present;
            this.label = label;
            this.reason = reason;
        }
        public boolean isValid() { return valid; }
        public boolean isPresent() { return present; }
        public String label() { return label; }
        public String reason() { return reason; }
    }

    private final Input design, disposal, topo, ortho;

    public ProjectReadiness(Input design, Input topo, Input ortho) {
        this(design, null, topo, ortho);
    }

    public ProjectReadiness(Input design, Input disposal, Input topo, Input ortho) {
        this.design = design == null ? missing() : design;
        this.disposal = disposal == null ? missing() : disposal;
        this.topo = topo == null ? missing() : topo;
        this.ortho = ortho == null ? missing() : ortho;
    }

    public Input input(String role) {
        if ("design".equals(role)) return design;
        if ("disposal".equals(role)) return disposal;
        if ("topo".equals(role)) return topo;
        if ("ortho".equals(role)) return ortho;
        throw new IllegalArgumentException("Unknown input role: " + role);
    }

    public boolean isReady() {
        return (design.valid || disposal.valid) && topo.valid && ortho.valid
                && (!design.present || design.valid) && (!disposal.present || disposal.valid);
    }
    public int validCount() {
        return (design.valid ? 1 : 0) + (disposal.valid ? 1 : 0) + (topo.valid ? 1 : 0) + (ortho.valid ? 1 : 0);
    }
    public int expectedCount() { return 2 + Math.max(1, (design.present ? 1 : 0) + (disposal.present ? 1 : 0)); }

    public String message() {
        if (isReady()) return "Data proyek sudah valid. Peta Desain siap dibuka.";
        StringBuilder names = new StringBuilder();
        if (!design.present && !disposal.present) names.append("Triangle Desain Pit atau Disposal");
        else {
            if (design.present) appendName(names, design, "Triangle Desain Pit");
            if (disposal.present) appendName(names, disposal, "Triangle Desain Disposal");
        }
        appendName(names, topo, "Triangle Topo");
        appendName(names, ortho, "Ortho / Peta");
        return "Peta Desain terkunci. Lengkapi data valid: " + names + ".";
    }

    private static void appendName(StringBuilder target, Input item, String name) {
        if (item.valid) return;
        if (target.length() > 0) target.append(", ");
        target.append(name);
    }

    public static Input missing() {
        return new Input(false, false, "BELUM DIIMPOR", "Impor berkas untuk melengkapi data proyek.");
    }

    public static Input invalid(String reason) { return new Input(false, true, "TIDAK VALID", reason); }

    private static Input needsValidation() {
        return new Input(false, true, "PERLU VALIDASI", "Impor ulang berkas agar pemeriksaan data selesai.");
    }

    private static Input ready() { return new Input(true, true, "VALID", "Data lolos pemeriksaan impor."); }

    public static Input triangle(boolean present, File directory, String kind,
                                 String validation, String topology,
                                 long faces, long edges, long vertices, long validFaces) {
        if (!present) return missing();
        if (!"TRIANGLE_PACKAGE".equals(kind)
                || !"NATIVE_TOPOLOGY_TESTED_PASS".equals(validation)
                || !"TESTED_PASS".equals(topology)) return needsValidation();
        if (faces <= 0 || faces >= 0x00ffffffL || edges <= 0 || edges > Integer.MAX_VALUE
                || vertices <= 0 || vertices > Integer.MAX_VALUE
                || validFaces <= 0 || validFaces > faces)
            return invalid("Hasil pemeriksaan triangle tidak lengkap. Impor ulang paket triangle.");
        // The header counts define the observed TRIAFILE component sizes exactly.
        if (!matches(directory, "surface.tri", 104L + faces * 4L)
                || !matches(directory, "surface.tri.edg", edges * 36L)
                || !matches(directory, "surface.tri.vrt", vertices * 16L))
            return invalid("Paket triangle hilang, tidak lengkap, atau ukurannya berubah. Impor ulang paket.");
        return ready();
    }

    public static Input ortho(boolean present, File directory, String kind, String fileName,
                              String georeferencing, String preview, String format, long bytes) {
        if (!present) return missing();
        if (!"ORTHO_FILE".equals(kind) || !"VALIDATED".equals(georeferencing)
                || !"DECODED".equals(preview) || !"GEOREFERENCED_MAP".equals(format))
            return needsValidation();
        if (!"ortho.pdf".equals(fileName) && !"ortho.tif".equals(fileName)
                && !"ortho.tiff".equals(fileName))
            return invalid("Berkas ortho tidak dikenali. Impor ulang GeoPDF atau GeoTIFF.");
        if (!matches(directory, fileName, bytes))
            return invalid("Berkas ortho hilang, tidak dapat dibaca, atau ukurannya berubah. Impor ulang peta.");
        return ready();
    }

    private static boolean matches(File directory, String name, long expectedBytes) {
        if (directory == null || expectedBytes <= 0) return false;
        try {
            File file = new File(directory, name);
            return file.isFile() && file.canRead() && file.length() == expectedBytes;
        } catch (SecurityException inaccessible) {
            return false;
        }
    }
}
