package com.rg8.mobile;

/** Offline GPS L1 / Galileo E1 broadcast SPP from the pinned RTKLIB-EX native library.
 * This is not an RTK ambiguity-fixed solution. Formal sigma is unvalidated.
 */
public final class NativeRtkLib implements AutoCloseable {
    public static final String VERSION = "RTKLIB-EX 2.5.1";
    public static final String COMMIT = "755e6379ae600e71980b6b20d846d6d35ca8a1aa";
    private static final boolean LOADED;
    static {
        boolean loaded;
        try { System.loadLibrary("rg8_gnss"); loaded = true; }
        catch (LinkageError | SecurityException unavailable) { loaded = false; }
        LOADED = loaded;
    }
    private long handle;

    public static boolean available() { return LOADED; }
    public NativeRtkLib() {
        if (LOADED) handle = createNative();
    }
    public synchronized boolean isOpen() { return handle != 0; }

    /** Caller must have checked Android navigation status PARITY_PASSED/REBUILT.
     * Returns whether this message was structurally accepted; a usable ephemeris
     * requires consistent subframes 1, 2 and 3. It may still be stale/unhealthy.
     */
    public synchronized boolean addGpsNavigation(int svid, int submessageId, byte[] data) {
        return handle != 0 && data != null && data.length == 40 &&
                navigationNative(handle, svid, submessageId, data);
    }
    public synchronized int ephemerisCount() { return handle == 0 ? 0 : countNative(handle); }

    /** Load an uncompressed RINEX 2/3 navigation file, at most 16 MiB.
     * A positive count means parsed GPS/Galileo records, NOT fresh coverage at this time.
     * Failed imports leave the previous navigation cache intact. Dates are never
     * changed to make an old file appear current. Processing occurs in native code. */
    public synchronized int importNavigation(String absolutePath) {
        return handle == 0 || absolutePath == null || absolutePath.isEmpty()
                ? -1 : importNative(handle, absolutePath);
    }

    public synchronized Diagnostics diagnostics() {
        if (handle == 0) return new Diagnostics(null, "Native engine is closed");
        return new Diagnostics(diagnosticsNative(handle), diagnosticMessageNative(handle));
    }

    /** Immutable snapshot; counts refer to the last solve, frame counters to this engine lifetime. */
    public static final class Diagnostics {
        private static final String[] STATUSES = {"IDLE", "SOLVED", "INVALID_INPUT",
                "INSUFFICIENT_OBSERVATIONS", "EPHEMERIS_MISSING", "EPHEMERIS_STALE",
                "EPHEMERIS_UNHEALTHY", "SOLVER_REJECTED", "INVALID_RESULT",
                "NAV_IMPORTED", "NAV_IMPORT_FAILED"};
        public final String status, message, navigationSource;
        public final int inputRows, validObservations, matchedEphemerides, usedSatellites;
        public final int missingEphemerides, staleEphemerides, unhealthyEphemerides;
        public final int navFramesAccepted, navFramesRejected, navEphemeridesDecoded, importedRecords;
        public final int validGps, validGalileo, matchedGps, matchedGalileo, usedGps, usedGalileo;
        public final int requiredObservations, importedGpsRecords, importedGalileoRecords;
        private Diagnostics(int[] values, String message) {
            int[] v = values != null && values.length == 22 ? values : new int[22];
            status = values == null ? "CLOSED" : values.length != 22 ? "INVALID_RESULT"
                    : v[0] >= 0 && v[0] < STATUSES.length ? STATUSES[v[0]] : "INVALID_RESULT";
            this.message = message == null ? "" : message;
            inputRows=v[1]; validObservations=v[2]; matchedEphemerides=v[3]; usedSatellites=v[4];
            missingEphemerides=v[5]; staleEphemerides=v[6]; unhealthyEphemerides=v[7];
            navFramesAccepted=v[8]; navFramesRejected=v[9]; navEphemeridesDecoded=v[10]; importedRecords=v[11];
            navigationSource = v[12] == 1 ? "LIVE" : v[12] == 2 ? "FILE" : v[12] == 3 ? "MIXED" : "NONE";
            validGps=v[13]; validGalileo=v[14]; matchedGps=v[15]; matchedGalileo=v[16];
            usedGps=v[17]; usedGalileo=v[18]; requiredObservations=v[19];
            importedGpsRecords=v[20]; importedGalileoRecords=v[21];
        }
    }

    /** measurements: rows of [GPS svid, pseudorange m, Doppler Hz, C/N0 dBHz,
     * carrier cycles (NaN allowed)]. Return [lat deg, lon deg, ellipsoid m,
     * horizontal formal sigma m, Up formal sigma m, satellites used] or null.
     */
    public synchronized double[] solve(int gpsWeek, double towSeconds, double[] measurements,
                                      double guessLatDeg, double guessLonDeg, double guessEllipsoidM) {
        if (handle == 0) return null;
        return solveNative(handle, gpsWeek, towSeconds, measurements,
                guessLatDeg, guessLonDeg, guessEllipsoidM);
    }
    /** GPS/Galileo code observations: rows of [Android constellation (1/6), svid,
     * pseudorange m, Doppler Hz, C/N0 dBHz, signal (1=C, 2=B, 3=X),
     * transmit-time-derived pseudorange sigma m, Doppler sigma Hz].
     * No carrier phase is synthesized. Return format is identical to solve(). */
    public synchronized double[] solveMixed(int gpsWeek, double towSeconds, double[] measurements,
                                           double guessLatDeg, double guessLonDeg, double guessEllipsoidM) {
        if (handle == 0) return null;
        return solveMixedNative(handle, gpsWeek, towSeconds, measurements,
                guessLatDeg, guessLonDeg, guessEllipsoidM);
    }
    /** Coarse embedded EGM96 1-degree grid. Not a calibrated project datum. */
    public static double geoidSeparation(double latDeg, double lonDeg) {
        return LOADED ? geoidNative(latDeg, lonDeg) : Double.NaN;
    }
    @Override public synchronized void close() {
        if (handle != 0) { destroyNative(handle); handle = 0; }
    }
    private static native long createNative();
    private static native void destroyNative(long handle);
    private static native boolean navigationNative(long handle, int svid, int subframe, byte[] data);
    private static native int countNative(long handle);
    private static native int importNative(long handle, String absolutePath);
    private static native int[] diagnosticsNative(long handle);
    private static native String diagnosticMessageNative(long handle);
    private static native double[] solveNative(long handle, int week, double tow, double[] rows,
                                              double lat, double lon, double height);
    private static native double[] solveMixedNative(long handle, int week, double tow, double[] rows,
                                                   double lat, double lon, double height);
    private static native double geoidNative(double lat, double lon);
}
