#ifndef RG8_GNSS_H
#define RG8_GNSS_H
#include <stddef.h>
#include <stdint.h>
#include "rtklib/rtklib.h"

#define RG8_NAV_MAX_BYTES (16L * 1024L * 1024L)
#define RG8_NAV_MAX_RECORDS 16384
enum rg8_status { RG8_IDLE, RG8_SOLVED, RG8_INVALID_INPUT,
    RG8_INSUFFICIENT_OBSERVATIONS, RG8_EPHEMERIS_MISSING, RG8_EPHEMERIS_STALE,
    RG8_EPHEMERIS_UNHEALTHY, RG8_SOLVER_REJECTED, RG8_INVALID_RESULT,
    RG8_NAV_IMPORTED, RG8_NAV_IMPORT_FAILED };
typedef struct {
    int status, input_rows, valid_observations, matched_ephemerides, used_satellites;
    int missing_ephemerides, stale_ephemerides, unhealthy_ephemerides;
    int nav_frames_accepted, nav_frames_rejected, nav_ephemerides_decoded;
    int imported_records, navigation_source; /* 0 NONE, 1 LIVE, 2 FILE, 3 MIXED */
    int valid_gps, valid_galileo, matched_gps, matched_galileo;
    int used_gps, used_galileo, required_observations;
    int imported_gps_records, imported_galileo_records;
    char message[256];
} rg8_diagnostics;

/* Real GPS L1/Galileo E1 single-point positioning. No base/RTK corrections. */
typedef struct {
    nav_t nav;
    eph_t ephemerides[32];
    eph_t selected_ephemerides[MAXSAT];
    eph_t *imported_ephemerides;
    int imported_count;
    double live_ion[8], imported_ion[8];
    int live_ion_valid, imported_ion_valid;
    uint8_t frames[32][150];
    unsigned int frame_masks[32];
    rg8_diagnostics diagnostics;
} rg8_gnss;

rg8_gnss *rg8_gnss_create(void);
void rg8_gnss_destroy(rg8_gnss *context);
int rg8_gnss_navigation(rg8_gnss *context, int svid, int subframe,
                        const uint8_t *android_words, size_t length);
int rg8_gnss_ephemeris_count(const rg8_gnss *context);
/* RINEX 2/3 NAV only. File import is atomic and does not make stale data fresh.
 * Positive = structural GPS + Galileo records; negative = input/read/format failure.
 * Health, age and satellite match are rechecked against each observation epoch. */
int rg8_gnss_import_navigation(rg8_gnss *context, const char *path);
const rg8_diagnostics *rg8_gnss_diagnostics(const rg8_gnss *context);
/* Legacy GPS rows: svid, pseudorange m, Doppler Hz, C/N0 dBHz, ignored phase.
 * out: latitude deg, longitude deg, ellipsoid height m, formal H sigma m,
 *      formal Up sigma m, used satellites. Sigma is NOT field-validated accuracy. */
int rg8_gnss_solve(rg8_gnss *context, int week, double tow, const double *rows,
                   size_t row_count, const double *guess_llh_deg, double out[6]);
/* rows8: Android constellation (1 GPS,6 Galileo), svid, P(m), D(Hz), C/N0,
 * code (1 C,2 B,3 X), sigmaP(m), sigmaD(Hz). GPS accepts C; Galileo E1 B/C/X.
 * Reported zero sigmaP adds no variance; the conservative base model remains.
 * No carrier phase, RTK ambiguity, base correction, or accuracy guarantee. */
int rg8_gnss_solve_mixed(rg8_gnss *context, int week, double tow, const double *rows,
                         size_t row_count, const double *guess_llh_deg, double out[6]);
double rg8_gnss_geoid(double latitude_deg, double longitude_deg);
#endif
