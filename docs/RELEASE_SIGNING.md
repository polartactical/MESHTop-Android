# MeshHalla local release signing

PR #50 adds optional local signing to the existing Android release build. It does not create a key, upload credentials or require signing for development.

## Configure once on the build computer

Use the **same release keystore and alias used for the signed PR #49 APK** if you intend to install the release candidate as an update. Keep a secure backup of the keystore and its passwords.

1. Locate your Gradle user home: normally `C:/Users/<your-user>/.gradle` on Windows or `~/.gradle` on Linux/macOS. If you set GRADLE_USER_HOME, use that directory instead.
2. Open or create `gradle.properties` **in the Gradle user home, not the MeshHalla repository**. Append these properties, replacing all placeholders with your own local settings:

```properties
meshHallaSigningStoreFile=C:/path/outside/repository/MeshHalla-release.jks
meshHallaSigningStorePassword=YOUR_KEYSTORE_PASSWORD
meshHallaSigningKeyAlias=YOUR_EXISTING_ALIAS
meshHallaSigningKeyPassword=YOUR_KEY_PASSWORD
```

Use an absolute path to an existing keystore. On Windows, use forward slashes or escaped double backslashes. Do not wrap values in quotation marks; Java properties syntax interprets literal backslashes as escapes (write two backslashes for one literal backslash). Restrict access to this local file; the passwords are stored as plain text. Do not copy this file into the repository, post it, put passwords on the command line, or share verbose build reports/build scans containing credentials. Keep the keystore outside the repository as well.

3. Sync Gradle again. No project-file changes are needed.

## Build locally

From the repository root on Windows:

```powershell
.\gradlew.bat :app:assembleRelease
Get-ChildItem .\app\build\outputs\apk\release -Filter *.apk
```

With a complete, valid signing configuration, the APK is normally `app/build/outputs/apk/release/app-release.apk`. If no signing properties are present, the release build remains unsigned (normally `app-release-unsigned.apk`). A partial configuration or a missing/non-absolute keystore path gives a configuration error, including during Gradle sync; correct the local settings or remove all four properties. A bad key password or alias fails the signed build rather than falling back to unsigned output. Do not mistake an old APK left from an earlier build for the current artifact.

Debug builds still use normal Android debug signing and the separate `.debug` application ID. `:app:bundleRelease` uses the same optional release signing setup if an Android App Bundle is needed. APK is the direct-install format.

If you prefer Android Studio's Generate Signed Bundle/APK wizard, keep all four optional properties absent and use the existing release key through the wizard. Do not create a new signing identity for an update.

## Verify the actual APK

Using the Android SDK Build Tools 35.0.0 apksigner on Windows (adjust the SDK path if needed):

```powershell
& "$env:LOCALAPPDATA\Android\Sdk\build-tools\35.0.0\apksigner.bat" verify --print-certs ".\app\build\outputs\apk\release\app-release.apk"
```

The command must report a valid signature. Compare the certificate SHA-256 digest with the signed PR #49 APK to confirm that the same release key was used. Verify version 0.5.0-RC2, versionCode 46 and the version in About. Test an in-place update without uninstalling or clearing app data.

Keep automatic GitHub building disabled as before (manual workflow only); this local signing configuration is not intended for repository-hosted signing or uploading secrets.

References:
- https://developer.android.com/studio/publish/app-signing
- https://docs.gradle.org/current/userguide/build_environment.html
