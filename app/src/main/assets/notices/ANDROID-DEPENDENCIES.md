# Android dependency notices

Source-level inventory for MeshHalla 0.4.1-49.

The portable companion implementation is based on the MIT-licensed original project; the original license, credits and notices are available separately in About.

Direct Android library families declared in app/build.gradle.kts:

- AndroidX Core, Activity, Lifecycle, Compose, Material and Navigation (Apache License 2.0): https://github.com/androidx/androidx
- Kotlin and kotlinx.coroutines (Apache License 2.0): https://github.com/JetBrains/kotlin and https://github.com/Kotlin/kotlinx.coroutines
- MapLibre Native Android SDK 11.11.0 (BSD 2-Clause project license): https://github.com/maplibre/maplibre-native/tree/android-v11.11.0
- JUnit 4.13.2 (EPL 1.0; local test dependency, not an app runtime dependency): https://github.com/junit-team/junit4

The Apache 2.0 text and copyright notice are sourced from kotlinx.coroutines 1.9.0 (LICENSE.txt); the MapLibre Native project license is sourced from android-v11.11.0 (LICENSE.md). They are packaged alongside this inventory.

Mapping data and online tile services have separate attribution and terms. See the MapLibre map attribution and any imported map pack attribution.

This is a source inventory, not an exhaustive audit of the resolved Android runtime, native libraries, bundled resources, or final APK. Before distribution, inspect the locally resolved release dependencies (including transitive libraries and native code), collect all required copyright, license and NOTICE material, and verify the signed APK contains those notices. Existing packaging exclusions for META-INF/AL2.0 and LGPL2.1 must also be covered by that review. Do not treat this document alone as evidence of complete license compliance.
