# MeshHalla first-release checklist

PR #49 (0.4.1-49, versionCode 44) is a source-only preparation increment. It does not certify any release APK or change the MeshCore protocol.

## Owner's local acceptance

- [ ] Open a clean source checkout in Android Studio, sync the checked-in Gradle wrapper, JDK 17, SDK 35, NDK 27.0.12077973 and CMake 3.22.1. Preserve the previously working toolchain; verify compatibility on the clean checkout.
- [ ] Run `gradlew.bat :app:testDebugUnitTest :app:assembleDebug` locally (Windows).
- [ ] Install over the prior matching debug variant and signing key; check About, version, upstream credits and the new offline notices. Verify Back and rotation.
- [ ] Verify the existing map markers, offline pack, contacts, saved history/favorites, channel and direct messages, radio settings, adverts, landscape layout, composer and reconnect. Repeater/multi-hop operation and actual RF frequency change/read-back still require appropriate hardware and a suitable test opportunity.
- [ ] Review unredacted diagnostics locally before sharing any export. Confirm the privacy description matches observed behavior.

## Distribution readiness

- [ ] Resolve release dependencies locally with `gradlew.bat :app:dependencies --configuration releaseRuntimeClasspath`. Review licenses and notices of all resolved dependencies, native libraries and assets, including required notices for excluded META-INF resources. Include them in the distributed app and source as applicable. The packaged direct-family inventory is only a starting point.
- [ ] Use Android Studio's Generate Signed Bundle/APK with the owner's release key. Retain the same signing identity for future updates of the same app ID. Do not commit keys, passwords or machine-specific settings.
- [ ] Verify the generated APK with Android SDK Build Tools' `apksigner verify --print-certs <signed-apk>`. Verify the application ID, version, packaged notices, and upgrade behavior on a device. The debug suffix remains separate from release.
- [ ] Confirm the release artifact, changelog, license/credits, privacy notice and supported features before distribution. No Play Store readiness claim is made by this checklist.

Official Android signing guide: https://developer.android.com/studio/publish/app-signing

## Clean MeshHalla repository (after PR #50 is merged and tested)

- Keep the existing MESHTop-Android repository and its history intact.
- Create the separate MeshHalla repository from the owner-validated source revision. Agree on repository visibility with the owner.
- Include source, Android build configuration, wrapper files (including JAR), original license/credits, documentation and verified notices. Exclude tracked or untracked generated build directories, machine-local configuration, cache, signing files and artifacts. Preserve the origin and validated revision in the new README.
- Keep application ID, namespace, storage names and debug-export schema identifier stable. Update project links only once the new repository exists. No app data reset or key change should be needed for an otherwise compatible upgrade.
- Verify the new repository's clean checkout and file inventory before publishing the first release. The existing repository's tracked generated files are not removed by PR #49's ignore rules.
