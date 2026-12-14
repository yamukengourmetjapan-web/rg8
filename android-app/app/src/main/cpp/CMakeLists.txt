cmake_minimum_required(VERSION 3.22.1)
project(rg8_gnss C)
set(CMAKE_C_STANDARD 17)
set(CMAKE_C_STANDARD_REQUIRED ON)
set(RTKLIB_SOURCES
    rtklib/rtkcmn.c rtklib/pntpos.c rtklib/ephemeris.c rtklib/preceph.c
    rtklib/sbas.c rtklib/ionex.c rtklib/geoid.c rtklib/rcvraw.c rtklib/rinex.c)
add_library(rg8_gnss SHARED rg8_jni.c rg8_gnss.c ${RTKLIB_SOURCES})
target_include_directories(rg8_gnss PRIVATE rtklib)
# GPS L1 + Galileo E1 code-only SPP; other constellations stay disabled.
target_compile_definitions(rg8_gnss PRIVATE ENAGAL)
target_compile_options(rg8_gnss PRIVATE -O2 -fvisibility=hidden -ffunction-sections -fdata-sections)
target_link_options(rg8_gnss PRIVATE -Wl,--gc-sections -Wl,-z,max-page-size=16384)
target_link_libraries(rg8_gnss m)
