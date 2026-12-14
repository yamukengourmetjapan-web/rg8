# RG8 native GNSS integration

Pinned upstream: RTKLIB-EX 2.5.1, commit
`755e6379ae600e71980b6b20d846d6d35ca8a1aa`,
https://github.com/rtklibexplorer/RTKLIB .
Seven C sources remain unmodified. Local changes to `rinex.c`, `pntpos.c` and
`rtklib.h` are recorded in `rtklib/rg8-rinex-compatibility.patch` and
`rtklib/rg8-mixed-spp.patch`. `rtklib/UPSTREAM.json` contains original and current
SHA-256 hashes. BSD attribution is preserved in `rtklib/LICENSE.txt` and the
Android license asset. Wrapper/JNI code belongs to RG8.

## Implemented scope

Actual offline code-based GPS L1 C/A and Galileo E1 B/C/X single-point positioning
uses `pntpos`. Android coordinates are an optional initialization seed, never an
input pseudo-observation. The native engine does not contact the network. This
is not RTK/PPK, PPP, carrier-phase ambiguity resolution or a demonstrated survey
accuracy improvement. Other constellations remain disabled.

`rg8_gnss_solve` keeps the legacy five-column GPS API. Phase is ignored. The new
`rg8_gnss_solve_mixed` receives eight columns per satellite:

`Android constellation, SVID, pseudorange m, Doppler Hz, C/N0 dBHz, code, sigmaP m, sigmaD Hz`.

Constellations are 1=GPS and 6=Galileo. Codes are 1=C, 2=B, 3=X; GPS accepts C
only. Java establishes carrier frequency and complete unambiguous TOW before
forming these rows. Unknown Galileo code or fractional-only E1C time is not
made into an E1 pseudorange. There is no phase column in the mixed API.

## Navigation and integrity gates

- Live GPS LNAV remains the existing parity-checked 40-byte Android decoder.
  Ten big-endian 30-bit words contain two leading padding bits and six parity
  bits each. Preamble, subframe ID, TOW and IODE/IODC consistency are checked.
  Galileo currently uses imported navigation, not a fabricated live callback.
- Optional uncompressed RINEX2 GPS or RINEX3 GPS/Galileo NAV supports 16 MiB and
  16,384 supported records. Header, ASCII, record framing, date, numeric/integer
  ranges, orbit, issue numbers and decoded record count are validated before
  atomic cache replacement. Invalid imports preserve the previous cache.
  Compressed NAV, OBS and RINEX4 are not accepted.
- All imported epochs remain available; dates are never changed to the import
  date or shifted by 1024 weeks. Only live GPS 10-bit LNAV has era reconciliation.
  Unknown TTR sentinels exactly `999999999.999` and `999900000.0` remain missing
  (`gtime_t` zero) for GPS and Galileo. TOE/TOC remain mandatory and unchanged.
- GPS selects its closest TOE, then checks health, URA and both TOE/TOC age
  against two hours. IODE must match the low eight bits of IODC.
- Galileo uses I/NAV source bits0/2, clock-pair bit9 and BGD E1/E5b (`tgd[1]`).
  F/NAV records are structurally parsed but not eligible for this E1 path.
  Source/clock bits must form a valid known combination. The chosen TOE must
  precede signal transmission; TOE and TOC must be within the existing upstream
  four-hour Galileo limit. SISA indices0..125 are eligible; NAPA/reserved SISA
  is rejected. E1 and E5b DVS/health bits (`0x1c7`) must be healthy. E5a-only flags
  do not veto an E1/E5b solution. Original ephemerides keep their full flags.
- Galileo orbit validation allows the eccentricity of genuine eccentric Galileo
  satellites (the supplied BKG R file includes E14 at e=0.16957); the old GPS
  e<0.1 guard remains unchanged for GPS.
- GPS-only/Galileo-only need at least five used satellites. Mixed GPS+Galileo
  needs six, because the solver estimates an additional Galileo clock bias.
  The requirement is recalculated after NAV selection and after solver/RAIM
  exclusions. Missing Galileo NAV does not disable an otherwise valid GPS fix.
- Duplicate satellites are chosen by lower reported sigmaP, then stronger C/N0.
  No repeated SVID can inflate the satellite count within its constellation.
- Existing residual thresholds, 15-degree elevation mask and GDOP limit30 remain.
  A chi-square failure now returns failure to RTKLIB so its existing RAIM can
  test single-satellite exclusion. Every RAIM candidate must retain one redundant
  range beyond XYZ and the active system clocks; a mixed five-range candidate is
  rejected. Trial messages are cleared to avoid stale/uninitialized text.
  Successful exclusion is tested against an independently clean subset. RAIM
  does not establish certified survey integrity or eliminate multipath.

## Measurement weighting and vertical interpretation

The existing elevation/C/N0 measurement model remains. Android satellite-time
uncertainty is converted to meters by Java and passed as upstream `Pstd` (a
float in meters, not a quantized exponent). `opt.err[7]=1` adds `sigmaP^2` to the
existing variance. Reported sigmaP=0 means no additional component, never zero
total uncertainty; sigmaP above the existing100ns limit is rejected. Missing or
invalid Doppler removes velocity input only, not an otherwise valid code range.
A documented local `Dstd` field adds reported Doppler variance to the existing
velocity model. Doppler in `pntpos` estimates velocity after position; it does
not add extra XYZ observations. RINEX observations initialize this added field
to zero when no Android uncertainty is present.

The existing broadcast Klobuchar ionosphere and Saastamoinen troposphere model
remain. GPS coefficients are applied at the common L1/E1 frequency; Galileo
NeQuick is not implemented. Upstream default Klobuchar coefficients apply when
usable broadcast coefficients are absent. No base corrections are present.

ECEF covariance becomes ENU: horizontal output is `sqrt(varE+varN)` and vertical
is `sqrt(varUp)`. These are formal model statistics, not calibrated field
accuracy percentages or RTK truth. The embedded one-degree EGM96 grid gives
`H=h-N`; it does not establish project RL datum or antenna-to-ground height.
TRI surface elevations remain separate in the Java application.

## Diagnostics and build

JNI keeps the original13 diagnostics integers and appends:
13 validGps,14 validGalileo,15 matchedGps,16 matchedGalileo,17 usedGps,
18 usedGalileo,19 requiredObservations,20 importedGpsRecords,
21 importedGalileoRecords. Navigation provenance remains NONE/LIVE/FILE/MIXED.
A successful import and cached healthy SV count are not current epoch coverage.

CMake defines `ENAGAL` consistently for all translation units. Android NDK
28.2.13676358, API>=26, CMake>=3.22.1 build the shared library with16KiB ELF
page alignment. `NativeRtkLib` serializes each native instance. No desktop test
executables or fixture data are packaged into the APK.

## Verification

At project root, `work/gnss-galileo-20261116/native/run_native_tests.py` and
`run_mixed_tests.py` run normal or `--sanitize` (undefined-behavior trap) builds.
They cover unchanged archived GPS solutions/live LNAV, atomic invalid imports,
full-week staleness, actual BKG GPS/Galileo NAV, genuine recorded mixed phone
ranges, mixed minimum and exclusion, health/SISA/source rejection, GPS fallback,
100ns boundary, absent Doppler, duplicate choice, BGD and additive variance.
`fixture-provenance.json` distinguishes actual data from explicitly injected
negative tests. `native-final-checks.json` records final production hashes.

Primary Galileo field definitions:
https://www.gsc-europa.eu/gsc-products/galileo-rinex-navigation-parameters

Raw GNSS support varies by phone. A NAV file can supply missing ephemerides; it
cannot create raw observations, carrier phase, better sky visibility or a base
station. This release has no established10-20cm vertical field accuracy.
