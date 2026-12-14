package com.rg8.mobile;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** One immutable position, with its observation/window provenance, for survey comparison. */
public final class GnssValidationRecord {
    public static final String DATUM_EGM96 = "EGM96";
    public static final String DATUM_ELLIPSOID = "WGS84_ELLIPSOID";
    public static final String STATIONARY_ACCURACY_KIND = "STATIONARY_SOURCE_ENVELOPE_NOT_CALIBRATED";

    public final String id, datum, source, status, accuracyKind;
    public final String timestampProvenance, utcTimeProvenance;
    public final int epsg, satellites;
    public final double x, y, displayedZ, ellipsoidZ, geoidN;
    public final double horizontalAccuracy, verticalAccuracy;
    public final long fixMillis, elapsedNanos, capturedMillis;
    public final boolean stationary;
    public final int stationarySamples;
    public final long stationaryStartNanos, stationaryEndNanos;

    public GnssValidationRecord(int epsg, double x, double y, double displayedZ,
                                double ellipsoidZ, double geoidN, String datum, String source,
                                long fixMillis, long elapsedNanos, long capturedMillis,
                                double horizontalAccuracy, double verticalAccuracy,
                                int satellites, String status) {
        this(epsg, x, y, displayedZ, ellipsoidZ, geoidN, datum, source,
                fixMillis, elapsedNanos, capturedMillis, horizontalAccuracy, verticalAccuracy,
                satellites, status, "UNSPECIFIED", "UNSPECIFIED");
    }

    public GnssValidationRecord(int epsg, double x, double y, double displayedZ,
                                double ellipsoidZ, double geoidN, String datum, String source,
                                long fixMillis, long elapsedNanos, long capturedMillis,
                                double horizontalAccuracy, double verticalAccuracy,
                                int satellites, String status, String timestampProvenance,
                                String utcTimeProvenance) {
        this(epsg, x, y, displayedZ, ellipsoidZ, geoidN, datum, source, fixMillis, elapsedNanos,
                capturedMillis, horizontalAccuracy, verticalAccuracy, satellites, status,
                timestampProvenance, utcTimeProvenance, null, false, 0, 0, 0);
    }

    public GnssValidationRecord(int epsg, double x, double y, double displayedZ,
                                double ellipsoidZ, double geoidN, String datum, String source,
                                long fixMillis, long elapsedNanos, long capturedMillis,
                                double horizontalAccuracy, double verticalAccuracy,
                                int satellites, String status, String timestampProvenance,
                                String utcTimeProvenance, String accuracyKindOverride,
                                boolean stationary, int stationarySamples,
                                long stationaryStartNanos, long stationaryEndNanos) {
        if (!((epsg >= 32601 && epsg <= 32660) || (epsg >= 32701 && epsg <= 32760)))
            throw new IllegalArgumentException("Ekspor titik memerlukan WGS 84 / UTM yang terverifikasi.");
        finite(x, "X"); finite(y, "Y"); finite(displayedZ, "Z"); finite(ellipsoidZ, "Tinggi elipsoid");
        if (DATUM_EGM96.equals(datum)) {
            finite(geoidN, "Undulasi geoid");
            if (Math.abs(displayedZ - (ellipsoidZ - geoidN)) > 1e-5)
                throw new IllegalArgumentException("Z EGM96 harus berasal dari h dikurangi N pada fix yang sama.");
        } else if (DATUM_ELLIPSOID.equals(datum)) {
            if (!Double.isNaN(geoidN) || Math.abs(displayedZ - ellipsoidZ) > 1e-5)
                throw new IllegalArgumentException("Z elipsoid tidak boleh diberi koreksi geoid tersirat.");
        } else throw new IllegalArgumentException("Acuan vertikal hasil belum dikenali.");
        if (fixMillis <= 0 || capturedMillis <= 0 || elapsedNanos < 0)
            throw new IllegalArgumentException("Waktu pengukuran tidak valid.");
        accuracy(horizontalAccuracy); accuracy(verticalAccuracy);
        if (satellites < 0 || satellites > 256)
            throw new IllegalArgumentException("Jumlah satelit tidak valid.");
        this.epsg = epsg; this.x = x; this.y = y; this.displayedZ = displayedZ;
        this.ellipsoidZ = ellipsoidZ; this.geoidN = geoidN; this.datum = datum;
        this.source = oneLine(source, "Sumber"); this.status = oneLine(status, "Status");
        if (stationary) {
            if (stationaryStartNanos <= 0 || stationaryEndNanos <= stationaryStartNanos
                    || stationaryEndNanos != elapsedNanos
                    || stationaryEndNanos - stationaryStartNanos < 30_000_000_000L
                    || stationaryEndNanos - stationaryStartNanos > 60_000_000_000L
                    || stationarySamples < 20 || stationarySamples > 61
                    || stationarySamples > (stationaryEndNanos - stationaryStartNanos) / 1_000_000_000L + 1
                    || !Double.isFinite(horizontalAccuracy) || horizontalAccuracy <= 0
                    || !Double.isFinite(verticalAccuracy) || verticalAccuracy <= 0
                    || !STATIONARY_ACCURACY_KIND.equals(accuracyKindOverride))
                throw new IllegalArgumentException("Rentang dan ketidakpastian pengolahan diam tidak valid.");
        } else if (stationarySamples != 0 || stationaryStartNanos != 0 || stationaryEndNanos != 0
                || STATIONARY_ACCURACY_KIND.equals(accuracyKindOverride)) {
            throw new IllegalArgumentException("Fix langsung tidak boleh menyatakan rentang pengolahan diam.");
        }
        accuracyKind = accuracyKindOverride != null ? oneLine(accuracyKindOverride, "Jenis ketidakpastian")
                : "RTKLIB_SPP".equals(source) ? "RTKLIB_FORMAL_HORIZONTAL_DRMS_VERTICAL_1SIGMA"
                : "ANDROID_GNSS".equals(source) ? "ANDROID_ESTIMATE_68_PERCENT" : "SOURCE_ESTIMATE_UNSPECIFIED";
        this.stationary = stationary;
        this.stationarySamples = stationarySamples;
        this.stationaryStartNanos = stationaryStartNanos;
        this.stationaryEndNanos = stationaryEndNanos;
        this.timestampProvenance = oneLine(timestampProvenance, "Sumber waktu monotonik");
        this.utcTimeProvenance = oneLine(utcTimeProvenance, "Sumber waktu UTC");
        this.fixMillis = fixMillis; this.elapsedNanos = elapsedNanos; this.capturedMillis = capturedMillis;
        this.horizontalAccuracy = horizontalAccuracy; this.verticalAccuracy = verticalAccuracy;
        this.satellites = satellites;
        id = "RG8_GNSS_" + fixMillis + "_" + UUID.randomUUID().toString().replace("-", "");
    }

    /** The displayed XYZ is the primary result; diagnostic height fields preserve its provenance. */
    public String coordinateCsv() {
        return "point_id,horizontal_epsg,x_easting_m,y_northing_m,z_displayed_m,vertical_datum,"
                + "position_source,fix_time_utc,fix_time_epoch_ms,fix_elapsed_realtime_ns,captured_time_utc,"
                + "gnss_ellipsoid_height_m,geoid_undulation_m,horizontal_uncertainty_m,"
                + "vertical_uncertainty_m,uncertainty_kind,satellites_used,quality_status,reference_point,ground_offset_applied_m,"
                + "monotonic_timestamp_source,utc_timestamp_source,processing_mode,stationary_sample_count,"
                + "stationary_start_elapsed_realtime_ns,stationary_end_elapsed_realtime_ns\n"
                + csv(id) + ',' + epsg + ',' + number(x) + ',' + number(y) + ',' + number(displayedZ) + ','
                + csv(datum) + ',' + csv(source) + ',' + csv(Instant.ofEpochMilli(fixMillis).toString()) + ','
                + fixMillis + ',' + elapsedNanos + ',' + csv(Instant.ofEpochMilli(capturedMillis).toString()) + ','
                + number(ellipsoidZ) + ',' + number(geoidN) + ',' + number(horizontalAccuracy) + ','
                + number(verticalAccuracy) + ',' + csv(accuracyKind) + ',' + satellites + ',' + csv(status) + ','
                + csv("PHONE_GNSS_REFERENCE_NOT_GROUND_CORRECTED") + ",0.0,"
                + csv(timestampProvenance) + ',' + csv(utcTimeProvenance) + ','
                + csv(stationary ? "STATIONARY_ROBUST_MEAN" : "RAW_CURRENT_FIX") + ','
                + stationarySamples + ',' + stationaryStartNanos + ',' + stationaryEndNanos + '\n';
    }

    public String metadataText() {
        return "RG8 — REKAMAN TITIK GNSS\n"
                + "ID titik: " + id + "\n"
                + "Sumber hasil: " + source + "\n"
                + "Status saat direkam: " + status + "\n"
                + "Koordinat horizontal: WGS 84 / UTM (EPSG:" + epsg + ")\n"
                + "X / Easting (m): " + number(x) + "\nY / Northing (m): " + number(y) + "\n"
                + "Z hasil yang ditampilkan (m): " + number(displayedZ) + "\n"
                + "Acuan Z: " + datum + "\n"
                + (DATUM_EGM96.equals(datum)
                    ? "Z = tinggi elipsoid WGS84 − undulasi EGM96 dari grid offline RTKLIB.\n"
                    : "Z merupakan tinggi terhadap elipsoid WGS84; koreksi geoid tidak diterapkan.\n")
                + "Tinggi elipsoid WGS84 / h (m): " + number(ellipsoidZ) + "\n"
                + "Undulasi geoid / N (m): " + available(geoidN) + "\n"
                + "Waktu fix (UTC): " + Instant.ofEpochMilli(fixMillis) + "\n"
                + "Waktu fix (epoch ms): " + fixMillis + "\n"
                + "Waktu fix monotonik sejak boot (ns): " + elapsedNanos + "\n"
                + "Sumber waktu monotonik: " + timestampProvenance + "\n"
                + "Sumber waktu UTC: " + utcTimeProvenance + "\n"
                + "Waktu rekaman dibekukan (UTC): " + Instant.ofEpochMilli(capturedMillis) + "\n"
                + "Ketidakpastian horizontal dari sumber (m): " + available(horizontalAccuracy) + "\n"
                + "Ketidakpastian vertikal dari sumber (m): " + available(verticalAccuracy) + "\n"
                + "Jenis estimasi ketidakpastian: " + accuracyKind + "\n"
                + (stationary ? "Pengolahan: rata-rata robust satu sumber saat HP memenuhi syarat diam.\n"
                    + "Jumlah sampel yang digunakan: " + stationarySamples + "\n"
                    + "Awal rentang monotonik (ns): " + stationaryStartNanos + "\n"
                    + "Akhir rentang monotonik (ns): " + stationaryEndNanos + "\n"
                    + "Durasi rentang (detik): " + ((stationaryEndNanos - stationaryStartNanos) / 1e9) + "\n"
                    + "Waktu fix menunjukkan pengamatan terakhir; XYZ mewakili rentang di atas, bukan satu epoch.\n"
                    + "Ketidakpastian mempertahankan envelope sumber dan sebaran sampel; tidak dibagi akar jumlah sampel.\n"
                    + "Envelope ini bukan interval kepercayaan baru yang terkalibrasi.\n"
                    : "Pengolahan: fix langsung dari satu sumber terpilih.\n")
                + "Jumlah satelit terpakai (0 = tidak tersedia): " + satellites + "\n\n"
                + GnssQuality.explanation(true, horizontalAccuracy, verticalAccuracy) + "\n\n"
                + (stationary ? "X, Y dan Z dibekukan bersama dari hasil rentang pengolahan; pembaruan posisi berikutnya tidak mengubah rekaman.\n"
                    : "X, Y dan Z dibekukan dari satu fix terpilih; pembaruan posisi berikutnya tidak mengubah rekaman.\n")
                + "Referensi pengukuran adalah solusi GNSS internal HP. Offset antena/HP terhadap tanah belum dikoreksi.\n"
                + "Acuan Z belum disamakan dengan datum elevasi/RL proyek atau RTK tim survei.\n"
                + "Ketidakpastian adalah estimasi/formal dari sumber, bukan hasil validasi terhadap BM.\n"
                + "Android melaporkan estimasi 68%; RTKLIB melaporkan DRMS horizontal dan simpangan baku formal komponen Up.\n"
                + "CALLBACK_RECEIPT_ESTIMATE berarti waktu penerimaan callback, bukan timestamp hardware pengamatan.\n"
                + "Ketidakpastian tersebut tidak mencakup seluruh kesalahan geoid, datum proyek, atau tinggi antena.\n"
                + "RTKLIB SPP adalah solusi mandiri; bukan RTK fixed dan bukan klaim ketelitian 10–20 cm.\n"
                + "Bandingkan dengan titik survei independen pada datum, titik fisik, dan waktu yang sesuai.\n"
                + "CSV memakai titik desimal; nilai diagnostik kosong berarti tidak tersedia.\n"
                + "Tidak ada nilai elevasi triangle topo/desain yang dipakai untuk memaksa Z pengukuran.\n";
    }

    /** Writes and closes a complete ZIP; callers must treat close failures as failures. */
    public void writeZip(OutputStream destination) throws IOException {
        if (destination == null) throw new IOException("Lokasi tujuan tidak dapat ditulis.");
        try (ZipOutputStream zip = new ZipOutputStream(destination, StandardCharsets.UTF_8)) {
            entry(zip, "positions.csv", coordinateCsv());
            entry(zip, "metadata.txt", metadataText());
        }
    }

    private void entry(ZipOutputStream zip, String name, String text) throws IOException {
        ZipEntry entry = new ZipEntry(name); entry.setTime(capturedMillis);
        zip.putNextEntry(entry); zip.write(text.getBytes(StandardCharsets.UTF_8)); zip.closeEntry();
    }

    private static String csv(String value) { return '"' + value.replace("\"", "\"\"") + '"'; }
    private static String number(double value) { return Double.isFinite(value) ? Double.toString(value) : ""; }
    private static String available(double value) { return Double.isFinite(value) ? number(value) : "Tidak tersedia"; }
    private static void finite(double value, String name) {
        if (!Double.isFinite(value)) throw new IllegalArgumentException(name + " belum tersedia.");
    }
    private static void accuracy(double value) {
        if ((!Double.isNaN(value) && !Double.isFinite(value)) || value < 0)
            throw new IllegalArgumentException("Ketidakpastian harus nonnegatif atau tidak tersedia.");
    }
    private static String oneLine(String value, String name) {
        if (value == null || value.trim().isEmpty() || value.length() > 512
                || value.indexOf('\n') >= 0 || value.indexOf('\r') >= 0 || value.indexOf('\0') >= 0)
            throw new IllegalArgumentException(name + " harus berupa keterangan satu baris.");
        return value;
    }
}
