import java.io.File

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val gitCommit = providers.environmentVariable("GIT_COMMIT").orElse("unknown").get()

// Optional owner-local signing. Set the four MeshHalla-prefixed properties in
// GRADLE_USER_HOME/gradle.properties, never in the checked-in project properties.
// No credentials or keystore are required for an unsigned release build.
val signingPropertyNames = listOf(
    "meshHallaSigningStoreFile",
    "meshHallaSigningStorePassword",
    "meshHallaSigningKeyAlias",
    "meshHallaSigningKeyPassword"
)
val signingValues = signingPropertyNames.associateWith { providers.gradleProperty(it).orNull }
val localSigningRequested = signingValues.values.any { it != null }
if (localSigningRequested) {
    val missing = signingPropertyNames.filter { signingValues[it].isNullOrBlank() }
    require(missing.isEmpty()) {
        "Incomplete MeshHalla release signing configuration. Set or remove all four local properties. Missing: " +
            missing.joinToString(", ")
    }
}
val releaseKeyStore = if (localSigningRequested) {
    val candidate = File(signingValues.getValue("meshHallaSigningStoreFile")!!)
    require(candidate.isAbsolute && candidate.isFile) {
        "MeshHalla release keystore must be an existing file at an absolute path. Check meshHallaSigningStoreFile."
    }
    candidate
} else {
    null
}

android {
    namespace = "org.meshtop.android"
    compileSdk = 35
    ndkVersion = "27.0.12077973"

    defaultConfig {
        applicationId = "org.meshtop.android"
        minSdk = 29
        targetSdk = 35
        versionCode = 45
        versionName = "0.5.0-RC1"
        buildConfigField("String", "GIT_COMMIT", "\"$gitCommit\"")
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        externalNativeBuild {
            cmake { cppFlags += listOf("-std=c++17", "-fexceptions", "-frtti") }
        }
    }

    // Do not change debug signing or substitute a debug key for release.
    val localReleaseSigning = releaseKeyStore?.let { keyStoreFile ->
        signingConfigs.create("localRelease") {
            storeFile = keyStoreFile
            storePassword = signingValues.getValue("meshHallaSigningStorePassword")!!
            keyAlias = signingValues.getValue("meshHallaSigningKeyAlias")!!
            keyPassword = signingValues.getValue("meshHallaSigningKeyPassword")!!
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
        release {
            if (localReleaseSigning != null) {
                signingConfig = localReleaseSigning
            }
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    externalNativeBuild {
        cmake { path = file("src/main/cpp/CMakeLists.txt"); version = "3.22.1" }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    packaging { resources.excludes += "/META-INF/{AL2.0,LGPL2.1}" }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2025.02.00")
    implementation(composeBom)
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.10.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.animation:animation")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.navigation:navigation-compose:2.8.7")
    implementation("org.maplibre.gl:android-sdk:11.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    debugImplementation("androidx.compose.ui:ui-tooling")
    testImplementation("junit:junit:4.13.2")
}
