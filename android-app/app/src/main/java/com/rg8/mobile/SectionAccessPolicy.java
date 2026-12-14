package com.rg8.mobile;

/** GPS freshness and exact TIN coverage requirements for a usable section. */
public final class SectionAccessPolicy {
    public static final long MAX_FIX_AGE_NANOS = 30_000_000_000L;
    private static final String PREFIX = "Penampang belum tersedia. ";

    private SectionAccessPolicy() { }

    public static final class Result {
        private final boolean allowed;
        private final String message;

        private Result(boolean allowed, String message) {
            this.allowed = allowed;
            this.message = message;
        }

        public boolean allowed() { return allowed; }
        public String message() { return message; }
    }

    /**
     * The caller must verify finite geographic coordinates and calculate insideMap
     * against the active georeference. Timestamps must use the same monotonic clock.
     */
    public static Result evaluate(boolean precisePermission, boolean providerEnabled,
                                  boolean mapReady, boolean hasFix, boolean gpsProvider,
                                  long fixNanos, long nowNanos, boolean insideMap) {
        if (!precisePermission)
            return denied("Izinkan akses lokasi presisi untuk menampilkan penampang.");
        if (!providerEnabled)
            return denied("Aktifkan layanan lokasi perangkat.");
        if (!mapReady)
            return denied("Data georeferensi peta belum siap.");
        if (!hasFix || !gpsProvider)
            return denied("Menunggu posisi GPS terkini.");
        if (fixNanos <= 0 || nowNanos <= 0 || fixNanos > nowNanos)
            return denied("Informasi waktu posisi GPS tidak valid. Menunggu pembaruan lokasi.");
        if (nowNanos - fixNanos > MAX_FIX_AGE_NANOS)
            return denied("Posisi GPS terakhir telah kedaluwarsa. Menunggu pembaruan lokasi.");
        if (!insideMap)
            return denied("Posisi GPS berada di luar cakupan peta.");
        return new Result(true, "");
    }

    private static Result denied(String reason) { return new Result(false, PREFIX + reason); }

    public static Result unavailable(String reason) { return denied(reason); }

    public static Result evaluateTriangles(Result gps, GeometryEngine.State design, GeometryEngine.State topo) {
        if(!gps.allowed())return gps;
        if(design==GeometryEngine.State.SURFACE_CONFLICT||topo==GeometryEngine.State.SURFACE_CONFLICT)
            return denied("Terdapat tumpang tindih elevasi pada permukaan desain atau topografi.");
        boolean designAvailable=design==GeometryEngine.State.AVAILABLE;
        boolean topoAvailable=topo==GeometryEngine.State.AVAILABLE;
        if(!designAvailable&&!topoAvailable)
            return denied("Posisi GPS berada di luar cakupan Triangle Desain dan Triangle Topo.");
        if(!designAvailable)return denied("Posisi GPS berada di luar cakupan Triangle Desain.");
        if(!topoAvailable)return denied("Posisi GPS berada di luar cakupan Triangle Topo.");
        return new Result(true,"");
    }
}
