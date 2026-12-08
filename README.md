# MESHTop Android

Native Android companion client for MeshCore Companion Radio, based on the user-supplied MESHTop upstream source snapshot.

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

The first protocol-alpha screen can discover MeshCore radios, connect to the Nordic UART service, subscribe to notifications, run the companion handshake, and display radio/contact/channel/conversation summaries. Full messaging UI, CoreScope, maps and persistence remain in later milestones.

## Protocol regression test
On a host with a C++20 compiler:

```bash
./scripts/test-upstream-radio-core.sh
```

This runs the upstream fake-radio protocol regression test. It does not replace testing with a real radio and Android phone.

## Project notes
- `docs/REPOSITORY_AUDIT.md`: source findings and validation record.
- `docs/IMPLEMENTATION_PLAN.md`: current state and remaining work.
- `LICENSE`: upstream MIT licence.
- `CREDITS-UPSTREAM.md`: upstream third-party credits and licence inventory.
- `UPSTREAM_NOTICES.md`: project-specific reuse notes.
