# MESHTop Android

Native Android companion client for MeshCore Companion Radio, based on the user-supplied MESHTop upstream source snapshot. Current development version: 0.3.3 Phase 5 (live radio map and packet visualisation).

## Toolchain
- Android Studio with Android SDK Platform 35
- JDK 17
- Android NDK 27.0.12077973
- CMake 3.22.1
- Gradle 8.11.1 (Android Gradle Plugin 8.9.2)

## Build
Open this directory in Android Studio, allow Gradle sync, and install the requested SDK/NDK/CMake components.

```bash
gradle assembleDebug
gradle assembleRelease
gradle bundleRelease
```

The release build must be signed by the project owner before distribution. The repository does not contain a signing key. A Gradle wrapper JAR is not included yet.

## MeshCore radio
The app targets MeshCore Companion Radio BLE firmware using the Nordic UART service. The UUIDs and protocol implementation are imported from the upstream project. The Android BLE layer transports complete notification/write frames to the upstream C++ `st::Companion` implementation through JNI.

The app discovers MeshCore radios, connects over Nordic UART, completes the companion handshake, and supports direct and channel messaging. The 0.3.3 Phase 5 increment adds a MapLibre live map for geolocated radio contacts and adverts, plus a local feed of packet metadata reported by the companion radio. Packet paths are drawn only when every hop resolves unambiguously to a geolocated contact. The current basemap is online; offline PMTiles and CoreScope integration remain future increments.

## Protocol regression test
On a host with a C++20 compiler:

```bash
./scripts/test-upstream-radio-core.sh
```

This runs the upstream fake-radio protocol regression test. It does not replace testing with a real radio and Android phone.

## Project notes
- `docs/REPOSITORY_AUDIT.md`: source findings and validation record.
- `docs/IMPLEMENTATION_PLAN.md`: current state and remaining work.
- MapLibre Native Android renders the map; OpenFreeMap Fiord is the current online style. The style supplies its map attribution.
- `LICENSE`: upstream MIT licence.
- `CREDITS-UPSTREAM.md`: upstream third-party credits and licence inventory.
- `UPSTREAM_NOTICES.md`: project-specific reuse notes.
