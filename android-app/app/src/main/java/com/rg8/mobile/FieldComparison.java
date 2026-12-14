package com.rg8.mobile;

import java.util.Locale;

/** Point comparison; cut/fill labels require an explicitly identified design role. */
public final class FieldComparison {
    public enum State { ABOVE, BELOW, NEAR_ZERO, UNAVAILABLE, CONFLICT }

    /** Numerical equality only. This is not a survey accuracy or work acceptance tolerance. */
    public static final double NUMERICAL_ZERO_METERS = 1e-7;
    public static final int ABOVE_COLOR = 0xffffb45e;
    public static final int BELOW_COLOR = 0xffff5b7b;
    public static final int NEAR_ZERO_COLOR = 0xff48e7df;
    public static final int UNAVAILABLE_COLOR = 0xff92a5b5;

    public final State state;
    public final double designZ, topoZ, dz;
    public final String label, description;
    public final int colorArgb;

    private FieldComparison(State state, double designZ, double topoZ, double dz,
                            String label, String description, int colorArgb) {
        this.state = state;
        this.designZ = designZ;
        this.topoZ = topoZ;
        this.dz = dz;
        this.label = label;
        this.description = description;
        this.colorArgb = colorArgb;
    }

    public static FieldComparison evaluate(GeometryEngine.Sample design, GeometryEngine.Sample topo) {
        return evaluate(design, topo, GeometryEngine.Mode.UNSET);
    }

    public static FieldComparison evaluate(GeometryEngine.Sample design, GeometryEngine.Sample topo,
                                           GeometryEngine.Mode mode) {
        return evaluateStates(design == null ? null : design.state,
                design == null ? Double.NaN : design.elevationMeters,
                design == null ? "" : design.detail,
                topo == null ? null : topo.state,
                topo == null ? Double.NaN : topo.elevationMeters,
                topo == null ? "" : topo.detail, mode);
    }

    static FieldComparison evaluateStates(GeometryEngine.State designState, double designZ, String designDetail,
                                          GeometryEngine.State topoState, double topoZ, String topoDetail) {
        return evaluateStates(designState, designZ, designDetail, topoState, topoZ, topoDetail,
                GeometryEngine.Mode.UNSET);
    }

    static FieldComparison evaluateStates(GeometryEngine.State designState, double designZ, String designDetail,
                                          GeometryEngine.State topoState, double topoZ, String topoDetail,
                                          GeometryEngine.Mode mode) {
        FieldComparison value = evaluateNeutralStates(designState, designZ, designDetail, topoState, topoZ, topoDetail);
        if (mode == null || mode == GeometryEngine.Mode.UNSET
                || (value.state != State.ABOVE && value.state != State.BELOW)) return value;
        boolean above = value.state == State.ABOVE;
        String description = "Topografi lebih " + (above ? "tinggi" : "rendah")
                + " daripada desain " + (mode == GeometryEngine.Mode.CUT ? "pit" : "disposal") + " pada posisi ini.";
        return new FieldComparison(value.state, value.designZ, value.topoZ, value.dz,
                above ? labelAbove(mode) : labelBelow(mode), description, value.colorArgb);
    }

    public static String labelAbove(GeometryEngine.Mode mode) {
        return mode == GeometryEngine.Mode.CUT ? "UNDERCUT"
                : mode == GeometryEngine.Mode.FILL ? "OVERFILL" : "Topo di atas desain";
    }

    public static String labelBelow(GeometryEngine.Mode mode) {
        return mode == GeometryEngine.Mode.CUT ? "OVERCUT"
                : mode == GeometryEngine.Mode.FILL ? "UNDERFILL" : "Topo di bawah desain";
    }

    public static String contextLabel(GeometryEngine.Mode mode) {
        return mode == GeometryEngine.Mode.CUT ? "Pit · Galian"
                : mode == GeometryEngine.Mode.FILL ? "Disposal · Timbunan" : "Jenis pekerjaan belum dikonfirmasi";
    }

    private static FieldComparison evaluateNeutralStates(GeometryEngine.State designState, double designZ, String designDetail,
                                          GeometryEngine.State topoState, double topoZ, String topoDetail) {
        boolean designAvailable = designState == GeometryEngine.State.AVAILABLE && Double.isFinite(designZ);
        boolean topoAvailable = topoState == GeometryEngine.State.AVAILABLE && Double.isFinite(topoZ);
        double validDesign = designAvailable ? designZ : Double.NaN;
        double validTopo = topoAvailable ? topoZ : Double.NaN;
        boolean designConflict = designState == GeometryEngine.State.SURFACE_CONFLICT;
        boolean topoConflict = topoState == GeometryEngine.State.SURFACE_CONFLICT;
        if (designConflict || topoConflict) {
            String source = designConflict && topoConflict ? "desain dan topografi"
                    : designConflict ? "desain" : "topografi";
            String detail = designConflict && topoConflict
                    ? joinDetails(designDetail, topoDetail) : designConflict ? designDetail : topoDetail;
            return new FieldComparison(State.CONFLICT, validDesign, validTopo, Double.NaN,
                    "Konflik permukaan", appendDetail("Elevasi " + source + " bertumpang tindih pada posisi ini.", detail),
                    UNAVAILABLE_COLOR);
        }
        if (!designAvailable || !topoAvailable) {
            String source = !designAvailable && !topoAvailable ? "desain dan topografi"
                    : !designAvailable ? "desain" : "topografi";
            String detail = !designAvailable && !topoAvailable
                    ? joinDetails(designDetail, topoDetail) : !designAvailable ? designDetail : topoDetail;
            return new FieldComparison(State.UNAVAILABLE, validDesign, validTopo, Double.NaN,
                    "Perbandingan belum tersedia", appendDetail("Elevasi " + source + " belum tersedia pada posisi ini.", detail),
                    UNAVAILABLE_COLOR);
        }
        double dz = topoZ - designZ;
        if (!Double.isFinite(dz)) {
            return new FieldComparison(State.UNAVAILABLE, validDesign, validTopo, Double.NaN,
                    "Perbandingan belum tersedia", "Selisih elevasi kedua model tidak dapat dihitung.",
                    UNAVAILABLE_COLOR);
        }
        if (Math.abs(dz) <= NUMERICAL_ZERO_METERS) {
            return new FieldComparison(State.NEAR_ZERO, designZ, topoZ, dz,
                    "Perbedaan mendekati nol", "Elevasi kedua model hampir sama pada posisi ini.", NEAR_ZERO_COLOR);
        }
        return dz > 0
                ? new FieldComparison(State.ABOVE, designZ, topoZ, dz, "Topo di atas desain",
                        "Elevasi topografi lebih tinggi daripada desain pada posisi ini.", ABOVE_COLOR)
                : new FieldComparison(State.BELOW, designZ, topoZ, dz, "Topo di bawah desain",
                        "Elevasi topografi lebih rendah daripada desain pada posisi ini.", BELOW_COLOR);
    }

    public boolean available() {
        return state == State.ABOVE || state == State.BELOW || state == State.NEAR_ZERO;
    }

    /** A display value only; the unrounded signed difference remains available in dz. */
    public String differenceText() {
        return available() ? String.format(Locale.ROOT, "%+.3f m", dz == 0.0 ? 0.0 : dz) : "—";
    }

    public String elevationsText() {
        return "Desain " + elevationText(designZ) + "  ·  Topo " + elevationText(topoZ);
    }

    private static String elevationText(double z) {
        return Double.isFinite(z) ? String.format(Locale.ROOT, "%.3f m", z) : "—";
    }

    private static String appendDetail(String sentence, String detail) {
        return detail == null || detail.trim().isEmpty() ? sentence : sentence + " " + detail.trim();
    }

    private static String joinDetails(String first, String second) {
        String a = first == null ? "" : first.trim(), b = second == null ? "" : second.trim();
        if (a.isEmpty()) return b;
        if (b.isEmpty() || a.equals(b)) return a;
        return a + " " + b;
    }
}
