package com.rg8.mobile;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.TreeSet;

/** Immutable geometry and GPS-fix metadata for one displayed, calculated section. */
public final class SectionValidationRecord {
    private static final double GEOMETRY_EPSILON = 1e-8;
    private static final double DIRECTION_EPSILON = 1e-12;
    private static final double STATION_EPSILON = 1e-9;

    public final double centerX, centerY, directionX, directionY, halfLengthMeters;
    /** The unprimed label is the negative station endpoint; prime is positive. */
    public final double startX, startY, endX, endY, azimuthDegrees;
    /** Elevations are from the supplied model profiles, never from GPS altitude. */
    public final double centerDesignZ, centerTopoZ, centerDz;
    public final int epsg;
    public final long gpsTimeMillis;
    public final double gpsAccuracyMeters, gpsLatitude, gpsLongitude;
    public final String designSourceName, topoSourceName;
    public final String designRole;
    public final GeometryEngine.Mode workMode;
    public final SectionLabelSequence.Token section;
    private final List<List<ProfileVertex>> designSegments;
    private final List<List<ProfileVertex>> topoSegments;

    public static final class ProfileVertex {
        public final double stationMeters, elevationMeters, eastingMeters, northingMeters;

        private ProfileVertex(double station, double elevation, double easting, double northing) {
            stationMeters = station;
            elevationMeters = elevation;
            eastingMeters = easting;
            northingMeters = northing;
        }
    }

    private static final class Evaluation {
        final double z;
        final int segmentId;

        Evaluation(double z, int segmentId) {
            this.z = z;
            this.segmentId = segmentId;
        }
    }

    /**
     * Capture metadata from the same GPS fix used to calculate {@code profiles}.
     * NaN accuracy means the fix did not supply horizontal accuracy; other missing
     * or invalid GPS coordinates/timestamps are rejected. No altitude is accepted.
     */
    public SectionValidationRecord(GeometryEngine.SectionPair profiles, int epsg,
                                   long gpsTimeMillis, double gpsAccuracyMeters,
                                   double gpsLatitude, double gpsLongitude,
                                   String designSourceName, String topoSourceName) {
        this(profiles, epsg, gpsTimeMillis, gpsAccuracyMeters, gpsLatitude, gpsLongitude,
                designSourceName, topoSourceName, SectionLabelSequence.token(0));
    }

    public SectionValidationRecord(GeometryEngine.SectionPair profiles, int epsg,
                                   long gpsTimeMillis, double gpsAccuracyMeters,
                                   double gpsLatitude, double gpsLongitude,
                                   String designSourceName, String topoSourceName,
                                   SectionLabelSequence.Token section) {
        this(profiles, epsg, gpsTimeMillis, gpsAccuracyMeters, gpsLatitude, gpsLongitude,
                designSourceName, topoSourceName, section, "design", GeometryEngine.Mode.UNSET);
    }

    public SectionValidationRecord(GeometryEngine.SectionPair profiles, int epsg,
                                   long gpsTimeMillis, double gpsAccuracyMeters,
                                   double gpsLatitude, double gpsLongitude,
                                   String designSourceName, String topoSourceName,
                                   SectionLabelSequence.Token section, String designRole, GeometryEngine.Mode workMode) {
        if (section == null) throw new IllegalArgumentException("Identitas section diperlukan");
        this.section = section;
        if (!"design".equals(designRole) && !"disposal".equals(designRole))
            throw new IllegalArgumentException("Peran desain section tidak valid");
        this.designRole = designRole;
        this.workMode = workMode == null ? GeometryEngine.Mode.UNSET : workMode;
        if (("design".equals(designRole) && this.workMode == GeometryEngine.Mode.FILL)
                || ("disposal".equals(designRole) && this.workMode == GeometryEngine.Mode.CUT))
            throw new IllegalArgumentException("Peran desain dan jenis pekerjaan tidak cocok");
        if (profiles == null || profiles.design == null || profiles.topo == null)
            throw new IllegalArgumentException("Kedua profil section diperlukan");
        if (epsg <= 0) throw new IllegalArgumentException("EPSG harus valid");
        if (gpsTimeMillis <= 0) throw new IllegalArgumentException("Waktu fix GPS harus tersedia");
        if ((!Double.isNaN(gpsAccuracyMeters) && !Double.isFinite(gpsAccuracyMeters))
                || gpsAccuracyMeters < 0.0)
            throw new IllegalArgumentException("Akurasi GPS harus nonnegatif atau tidak tersedia");
        if (!Double.isFinite(gpsLatitude) || Math.abs(gpsLatitude) > 90.0
                || !Double.isFinite(gpsLongitude) || Math.abs(gpsLongitude) > 180.0)
            throw new IllegalArgumentException("Lintang/bujur GPS tidak valid");

        SectionGeometry.Profile design = profiles.design;
        requireFinite(design.centerX, "Easting pusat");
        requireFinite(design.centerY, "Northing pusat");
        double norm = Math.hypot(design.directionX, design.directionY);
        if (!Double.isFinite(norm) || norm == 0.0)
            throw new IllegalArgumentException("Arah section harus finite dan tidak nol");
        if (!Double.isFinite(design.halfLengthMeters) || design.halfLengthMeters <= 0.0)
            throw new IllegalArgumentException("Setengah panjang section harus positif");
        centerX = design.centerX;
        centerY = design.centerY;
        directionX = design.directionX / norm;
        directionY = design.directionY / norm;
        halfLengthMeters = design.halfLengthMeters;
        requireMatchingGeometry(profiles.topo);
        startX = eastingAt(-halfLengthMeters);
        startY = northingAt(-halfLengthMeters);
        endX = eastingAt(halfLengthMeters);
        endY = northingAt(halfLengthMeters);
        requireFinite(startX, "Easting awal");
        requireFinite(startY, "Northing awal");
        requireFinite(endX, "Easting akhir");
        requireFinite(endY, "Northing akhir");
        azimuthDegrees = (Math.toDegrees(Math.atan2(directionX, directionY)) + 360.0) % 360.0;
        this.epsg = epsg;
        this.gpsTimeMillis = gpsTimeMillis;
        this.gpsAccuracyMeters = gpsAccuracyMeters;
        this.gpsLatitude = gpsLatitude;
        this.gpsLongitude = gpsLongitude;
        this.designSourceName = requireSourceName(designSourceName);
        this.topoSourceName = requireSourceName(topoSourceName);

        designSegments = snapshot(design.segments);
        topoSegments = snapshot(profiles.topo.segments);
        centerDesignZ = evaluate(designSegments, 0.0).z;
        centerTopoZ = evaluate(topoSegments, 0.0).z;
        centerDz = centerTopoZ - centerDesignZ;
    }

    public List<List<ProfileVertex>> designSegments() { return designSegments; }
    public List<List<ProfileVertex>> topoSegments() { return topoSegments; }
    public double eastingAt(double stationMeters) { return centerX + stationMeters * directionX; }
    public double northingAt(double stationMeters) { return centerY + stationMeters * directionY; }
    public double chainageFromStart(double stationMeters) { return stationMeters + halfLengthMeters; }
    public boolean hasCenterElevations() { return Double.isFinite(centerDesignZ) && Double.isFinite(centerTopoZ); }
    public String contextLabel() { return FieldComparison.contextLabel(workMode); }
    public FieldComparison comparison() {
        return FieldComparison.evaluateStates(GeometryEngine.State.AVAILABLE, centerDesignZ, "",
                GeometryEngine.State.AVAILABLE, centerTopoZ, "", workMode);
    }

    /** Human-readable detail for the captured section; coordinates are UTM metres. */
    public String validationText() {
        return String.format(Locale.ROOT,
                "POSISI PADA PENAMPANG %s–%s\n"
                        + "Pusat GPS · Sta 0,000 m · Chainage %.3f m\n"
                        + "E %.6f m\nN %.6f m\n\n"
                        + "%s · Sta %.3f m · Chainage 0,000 m\nE %.6f m\nN %.6f m\n\n"
                        + "%s · Sta +%.3f m · Chainage %.3f m\nE %.6f m\nN %.6f m\n\n"
                        + "Panjang %.3f m\nAzimut %s %.6f°\n"
                        + "Z desain pada pusat: %s\nZ topo pada pusat: %s\n"
                        + "DZ topo − desain: %s\n\n%s",
                section.label, section.endLabel(), halfLengthMeters, centerX, centerY,
                section.label, -halfLengthMeters, startX, startY, section.endLabel(), halfLengthMeters, 2.0 * halfLengthMeters,
                endX, endY, 2.0 * halfLengthMeters, section.arrowLabel(), azimuthDegrees,
                displayElevation(centerDesignZ), displayElevation(centerTopoZ), displayElevation(centerDz),
                metadataText());
    }

    /** Source/GPS/CRS notes kept separate from machine-readable CSV tables. */
    public String metadataText() {
        String crs = epsg == 32750 ? "WGS 84 / UTM zona 50S (EPSG:32750)" : "EPSG:" + epsg;
        return "Identitas section: " + section.arrowLabel() + "\n"
                + "Urutan ekspor perangkat: " + section.sequence + "\n"
                + "Peran desain: " + designRole + "\n"
                + "Konteks pekerjaan: " + workMode.name() + " (" + contextLabel() + ")\n"
                + "Klasifikasi pusat: " + comparison().label + "\n"
                + "Sistem koordinat horizontal: " + crs + "\n"
                + "Satuan koordinat model: meter\n"
                + "Waktu fix GPS (UTC): " + Instant.ofEpochMilli(gpsTimeMillis) + "\n"
                + "Waktu fix GPS (epoch ms): " + gpsTimeMillis + "\n"
                + "Lintang GPS: " + Double.toString(gpsLatitude) + "\n"
                + "Bujur GPS: " + Double.toString(gpsLongitude) + "\n"
                + "Akurasi horizontal GPS: " + (Double.isFinite(gpsAccuracyMeters)
                    ? String.format(Locale.ROOT, "±%.2f m", gpsAccuracyMeters) : "Tidak tersedia") + "\n"
                + "Desain: " + plainLine(designSourceName) + "\n"
                + "Topo: " + plainLine(topoSourceName) + "\n"
                + "Posisi merupakan fix GPS yang digunakan saat penampang dihitung.\n"
                + "Z desain dan Z topo berasal dari TIN; bukan elevasi GPS atau pengukuran tanah baru.\n"
                + "Datum vertikal model belum diverifikasi secara independen.\n"
                + "Chainage = station relatif pusat + " + Double.toString(halfLengthMeters) + " m.\n"
                + "Arah station meningkat dari " + section.label + " menuju " + section.endLabel() + ". DZ = Z topo − Z desain.\n"
                + "Profil mempertahankan segmen asli; jangan menghubungkan segment_id berbeda.\n"
                + "Kolom Z/DZ kosong berarti data tidak tersedia pada station tersebut.\n"
                + "Berkas ini belum diverifikasi di MineScape.";
    }

    public String sectionLineCsv() {
        StringBuilder csv = new StringBuilder("section_id,epsg,start_e_m,start_n_m,center_e_m,center_n_m,"
                + "end_e_m,end_n_m,direction_e,direction_n,azimuth_deg_clockwise_from_north,length_m,"
                + "start_station_m,center_station_m,end_station_m,start_chainage_m,center_chainage_m,"
                + "end_chainage_m,center_design_z_m,center_topo_z_m,center_dz_topo_minus_design_m,"
                + "design_role,work_context,center_classification\n");
        appendRow(csv, section.csvId(), epsg, startX, startY, centerX, centerY, endX, endY,
                directionX, directionY, azimuthDegrees, halfLengthMeters * 2.0,
                -halfLengthMeters, 0.0, halfLengthMeters, 0.0, halfLengthMeters,
                halfLengthMeters * 2.0, centerDesignZ, centerTopoZ, centerDz,
                designRole, workMode.name(), comparison().label);
        return csv.toString();
    }

    public String profileVerticesCsv() {
        StringBuilder csv = new StringBuilder("model,segment_id,vertex_index,station_relative_center_m,"
                + "chainage_from_start_m,easting_m,northing_m,elevation_model_z_m,epsg,section_id,design_role,work_context\n");
        appendVertices(csv, "design", designSegments);
        appendVertices(csv, "topo", topoSegments);
        return csv.toString();
    }

    /**
     * Original breakpoints from both models plus the center and line endpoints.
     * Linear evaluation occurs only inside an existing profile segment. No new
     * interval sampling, smoothing, extrapolation, or interpolation over gaps.
     */
    public String comparisonStationsCsv() {
        TreeSet<Double> stations = new TreeSet<>();
        stations.add(-halfLengthMeters);
        stations.add(0.0);
        stations.add(halfLengthMeters);
        addStations(stations, designSegments);
        addStations(stations, topoSegments);
        StringBuilder csv = new StringBuilder("station_relative_center_m,chainage_from_start_m,easting_m,"
                + "northing_m,design_z_m,topo_z_m,dz_topo_minus_design_m,design_segment_id,topo_segment_id,"
                + "is_center,availability,epsg,section_id,design_role,work_context,classification\n");
        for (double station : stations) {
            Evaluation design = evaluate(designSegments, station);
            Evaluation topo = evaluate(topoSegments, station);
            boolean available = Double.isFinite(design.z) && Double.isFinite(topo.z);
            appendRow(csv, station, chainageFromStart(station), eastingAt(station), northingAt(station),
                    design.z, topo.z, available ? topo.z - design.z : Double.NaN,
                    design.segmentId == 0 ? "" : design.segmentId,
                    topo.segmentId == 0 ? "" : topo.segmentId, station == 0.0 ? 1 : 0,
                    available ? "BOTH_AVAILABLE" : "DATA_UNAVAILABLE", epsg, section.csvId(), designRole, workMode.name(),
                    FieldComparison.evaluateStates(GeometryEngine.State.AVAILABLE, design.z, "",
                            GeometryEngine.State.AVAILABLE, topo.z, "", workMode).label);
        }
        return csv.toString();
    }

    private void requireMatchingGeometry(SectionGeometry.Profile profile) {
        double norm = Math.hypot(profile.directionX, profile.directionY);
        if (!Double.isFinite(profile.centerX) || !Double.isFinite(profile.centerY)
                || !Double.isFinite(norm) || norm == 0.0 || !Double.isFinite(profile.halfLengthMeters)
                || Math.abs(profile.centerX - centerX) > GEOMETRY_EPSILON
                || Math.abs(profile.centerY - centerY) > GEOMETRY_EPSILON
                || Math.abs(profile.halfLengthMeters - halfLengthMeters) > STATION_EPSILON
                || Math.abs(profile.directionX / norm - directionX) > DIRECTION_EPSILON
                || Math.abs(profile.directionY / norm - directionY) > DIRECTION_EPSILON)
            throw new IllegalArgumentException("Geometri profil desain dan topo harus sama");
    }

    private List<List<ProfileVertex>> snapshot(List<List<SectionGeometry.Point>> segments) {
        if (segments == null) throw new IllegalArgumentException("Segmen profil diperlukan");
        List<List<ProfileVertex>> result = new ArrayList<>();
        double previousEnd = Double.NEGATIVE_INFINITY;
        double previousEndZ = Double.NaN;
        for (List<SectionGeometry.Point> segment : segments) {
            if (segment == null || segment.isEmpty())
                throw new IllegalArgumentException("Segmen profil tidak boleh kosong");
            List<ProfileVertex> copy = new ArrayList<>();
            double previous = Double.NEGATIVE_INFINITY;
            for (SectionGeometry.Point point : segment) {
                if (point == null || !Double.isFinite(point.stationMeters) || !Double.isFinite(point.elevationMeters)
                        || point.stationMeters <= previous
                        || point.stationMeters < -halfLengthMeters - STATION_EPSILON
                        || point.stationMeters > halfLengthMeters + STATION_EPSILON)
                    throw new IllegalArgumentException("Vertex profil tidak valid atau tidak terurut");
                double station = point.stationMeters == 0.0 ? 0.0 : point.stationMeters;
                copy.add(new ProfileVertex(station, point.elevationMeters, eastingAt(station), northingAt(station)));
                previous = point.stationMeters;
            }
            ProfileVertex first = copy.get(0), last = copy.get(copy.size() - 1);
            if (first.stationMeters < previousEnd
                    || (first.stationMeters == previousEnd && Math.abs(first.elevationMeters - previousEndZ) > 1e-7))
                throw new IllegalArgumentException("Segmen profil bertumpang tindih atau berkonflik");
            previousEnd = last.stationMeters;
            previousEndZ = last.elevationMeters;
            result.add(Collections.unmodifiableList(copy));
        }
        return Collections.unmodifiableList(result);
    }

    private static Evaluation evaluate(List<List<ProfileVertex>> segments, double station) {
        for (int segmentIndex = 0; segmentIndex < segments.size(); segmentIndex++) {
            List<ProfileVertex> segment = segments.get(segmentIndex);
            if (station < segment.get(0).stationMeters || station > segment.get(segment.size() - 1).stationMeters)
                continue;
            for (int i = 0; i < segment.size(); i++) {
                ProfileVertex right = segment.get(i);
                if (station == right.stationMeters) return new Evaluation(right.elevationMeters, segmentIndex + 1);
                if (station < right.stationMeters && i > 0) {
                    ProfileVertex left = segment.get(i - 1);
                    double fraction = (station - left.stationMeters) / (right.stationMeters - left.stationMeters);
                    return new Evaluation(left.elevationMeters + fraction * (right.elevationMeters - left.elevationMeters),
                            segmentIndex + 1);
                }
            }
        }
        return new Evaluation(Double.NaN, 0);
    }

    private void appendVertices(StringBuilder csv, String model, List<List<ProfileVertex>> segments) {
        for (int segmentIndex = 0; segmentIndex < segments.size(); segmentIndex++) {
            List<ProfileVertex> segment = segments.get(segmentIndex);
            for (int vertexIndex = 0; vertexIndex < segment.size(); vertexIndex++) {
                ProfileVertex vertex = segment.get(vertexIndex);
                appendRow(csv, model, segmentIndex + 1, vertexIndex + 1, vertex.stationMeters,
                        chainageFromStart(vertex.stationMeters), vertex.eastingMeters, vertex.northingMeters,
                        vertex.elevationMeters, epsg, section.csvId(), designRole, workMode.name());
            }
        }
    }

    private static void addStations(TreeSet<Double> stations, List<List<ProfileVertex>> segments) {
        for (List<ProfileVertex> segment : segments)
            for (ProfileVertex vertex : segment) stations.add(vertex.stationMeters);
    }

    private static void appendRow(StringBuilder csv, Object... cells) {
        for (int i = 0; i < cells.length; i++) {
            if (i > 0) csv.append(',');
            Object cell = cells[i];
            if (cell instanceof Double && !Double.isFinite((Double) cell)) continue;
            csv.append(cell);
        }
        csv.append('\n');
    }

    private static void requireFinite(double value, String field) {
        if (!Double.isFinite(value)) throw new IllegalArgumentException(field + " harus finite");
    }

    private static String requireSourceName(String name) {
        if (name == null || name.trim().isEmpty()) throw new IllegalArgumentException("Nama sumber model diperlukan");
        return name;
    }

    private static String plainLine(String value) { return value.replace('\r', ' ').replace('\n', ' '); }
    private static String displayElevation(double z) {
        return Double.isFinite(z) ? String.format(Locale.ROOT, "%.3f m", z) : "Data tidak tersedia";
    }
}
