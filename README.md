# RG8 — Rock Geometry Eight

RG8 compares a mine design with survey pickup so Engineering and Production teams can review differences in bench geometry and floor elevation. The Android application works offline with imported project data. The Python reference engine provides inspectable geometry calculations and tests.

## Android

The source snapshot is 0.9.9-gnss. From `android-app`, use the Gradle wrapper with JDK 17, Android SDK 36, NDK 28.2.13676358 and CMake 3.22.1. On Windows run `gradlew.bat testDebugUnitTest assembleDebug`. Run instrumentation tests with a compatible device or emulator. Import a design and survey data that you are authorized to use. GNSS error depends on the receiver, correction data and the field conditions.

## Python reference engine

Use Python 3.11 or later. From the project root run `python -m pip install -e ".[test]"` and then `python -m pytest`. The reference tests construct their own geometry.

## Licensing

See [LICENSE](LICENSE) for the original software and [NOTICE.md](NOTICE.md) for third-party components.
