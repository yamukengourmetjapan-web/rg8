# Native regression tests

`test_native.c` executes the actual `rg8_gnss.c` adapter and pinned RTKLIB core.

Fixtures are historical upstream data, not smartphone field measurements:

- `real_fixture.h`: one epoch from GSI Japan RINEX
  `test/data/rinex/07590920.05o` and matching `07590920.05n`, 2005-04-02.
  Eight GPS observations are passed through the production SPP adapter, both
  with a seed and cold-start. RINEX approximate ECEF coordinates are used only
  for a coarse regression check (<30m), not as centimeter-level survey truth.
  This RINEX file has no C/N0 observation column: the test supplies a fixed
  45 dB-Hz solely to exercise the weighting path and zero absent Doppler.
  These fixture quality values are not represented as recorded measurements.
- `navigation_fixture.h`: actual GPS PRN18 LNAV words from
  `test/data/rcvraw/ubx_20080526.ubx`. The u-blox receiver supplied parity-stripped
  24-bit words; the fixture repacks them into Android 30-bit word slots with
  placeholder parity. This tests word layout and ephemeris decoding, not RF
  reception or Android's hardware parity status.
- Both files originate at the pinned RTKLIB commit listed in `../README.md`.
  Expected week, IODE, Toe, eccentricity and semimajor axis are extracted
  independently in `work/gnss-rtklib-20261114/native/generate_fixture.py`.
- Three geoid expected values are calculated from the pinned embedded float
  grid with separate bilinear interpolation. They check numerical consistency,
  not accuracy of EGM96 against local survey control.

Coverage: malformed/out-of-order navigation, inconsistent IODE, healthy/stale
ephemeris handling, duplicate and insufficient observations, real SPP replay,
seed independence, covariance finiteness, geoid boundary/invalid coordinates.

## Windows execution with Zig 0.14.1

From the project root, use the script below with a local Zig compiler. The host
script retains the exact upstream `rcvraw.c` decoder prefix and omits only its
unused receiver-I/O dispatch tail, because the Windows COFF linker resolves
those unused receiver dependencies before garbage collection. All solver and
decoder functions under test are unchanged. Android builds the original full
file with ELF section garbage collection. Compilers stay outside sources.

```powershell
& ./android-app/app/src/main/cpp/tests/run_native_tests.ps1 -ZigExe 'D:/tools/zig/zig.exe'
```

The raw log and machine-readable result are written to
`work/gnss-rtklib-20261114/native/`. A successful replay is not a field accuracy
claim, nor a replacement for Android device tests.
