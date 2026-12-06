import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

val releaseSigningPropertiesFile = project.file("key.properties")
val releaseSigningProperties = Properties()
val releaseSigningConfigured = if (releaseSigningPropertiesFile.isFile) {
    releaseSigningPropertiesFile.inputStream().use(releaseSigningProperties::load)
    val requiredProperties = listOf("storeFile", "storePassword", "keyAlias", "keyPassword")
    val missingProperties = requiredProperties.filter {
        releaseSigningProperties.getProperty(it).isNullOrBlank()
    }
    if (missingProperties.isNotEmpty()) {
        throw GradleException(
            "Missing ${missingProperties.joinToString()} in app/key.properties."
        )
    }
    val keystore = project.file(releaseSigningProperties.getProperty("storeFile"))
    if (!keystore.isFile) {
        throw GradleException("Release keystore does not exist: ${keystore.path}")
    }
    true
} else {
    false
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.10.01")
    implementation(composeBom)
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.navigation:navigation-compose:2.8.3")
    implementation("androidx.documentfile:documentfile:1.0.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    debugImplementation("androidx.compose.ui:ui-tooling")

    // Termux terminal libraries (published via JitPack)
    // terminal-view transitively depends on terminal-emulator via api.
    // NOTE: termux-shared is intentionally NOT included. The app never uses it, and it
    // pulls in org.lsposed.hiddenapibypass, which Google Play flags as an unsupported
    // API bypass SDK (breaks on the new Android runtime / Android 16).
    implementation("com.github.termux.termux-app:terminal-view:v0.118.3")
    // androidx.profileinstaller (runs at app start) needs the real ListenableFuture
    // interface. It used to come from termux-shared's Guava; the "9999.0-empty"
    // artifact contains no classes and caused a NoClassDefFoundError crash at startup.
    implementation("com.google.guava:listenablefuture:1.0")
    // Desugaring for Java 8+ APIs used by Termux libraries on older devices
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.0.2")

    // JVM unit tests for the extension platform. org.json is a real dependency
    // here because android.jar's copy is a stub that throws on every call.
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}

configurations.all {
    // Safety net: make sure no transitive dependency brings the hidden API bypass library back.
    exclude(group = "org.lsposed.hiddenapibypass", module = "hiddenapibypass")
    // Several AndroidX libraries declare the empty 9999.0 stub of listenablefuture, which
    // would win the version conflict and remove ListenableFuture from the APK.
    resolutionStrategy.force("com.google.guava:listenablefuture:1.0")
}

android {
    // Kotlin package of the source code (R class, imports). Since the package rename
    // it is the same as the installed app id below.
    namespace = "com.gratux"
    compileSdk = 37

    defaultConfig {
        // The installed package name, which decides the data directory
        // /data/data/com.gratux. "com.gratux" has exactly as many characters as
        // "com.termux", so Termux paths can be rewritten in place later on.
        applicationId = "com.gratux"
        minSdk = 30
        targetSdk = 37
        versionCode = 12
        versionName = "1.0.2"
        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64")
        }
    }

    signingConfigs {
        if (releaseSigningConfigured) {
            create("release") {
                storeFile = project.file(releaseSigningProperties.getProperty("storeFile"))
                storePassword = releaseSigningProperties.getProperty("storePassword")
                keyAlias = releaseSigningProperties.getProperty("keyAlias")
                keyPassword = releaseSigningProperties.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = if (releaseSigningConfigured) {
                signingConfigs.getByName("release")
            } else {
                null
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        // Desugaring for Java 8+ APIs used by Termux libraries on older devices
        isCoreLibraryDesugaringEnabled = true
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    packaging {
        // Termux libs include native JNI (libtermux.so) for PTY creation.
        // Keep it — TerminalSession needs it to allocate a real PTY.
        jniLibs {
            useLegacyPackaging = true
            // src/main/jniLibs/<abi>/libtermux.so is a 16 KB-aligned copy that intentionally
            // shadows the one inside the terminal-emulator AAR (see jniLibs/README.md).
            // The app module's copy is the one packaged; this just silences AGP's
            // "2 files found" warning.
            pickFirsts += setOf(
                "lib/arm64-v8a/libtermux.so",
                "lib/x86_64/libtermux.so",
                "lib/armeabi-v7a/libtermux.so",
            )
        }
        // Merge dependency notices rather than stripping them from the APK.
        resources {
            merges += setOf(
                "META-INF/AL2.0/LICENSE.md",
                "META-INF/LICENSE.md",
                "META-INF/NOTICE.md",
            )
        }
    }
}

val validateReleaseSigning = tasks.register("validateReleaseSigning") {
    doLast {
        if (!releaseSigningConfigured) {
            throw GradleException(
                "Release signing is not configured. Create app/key.properties using docs/RELEASING.md."
            )
        }
    }
}

tasks.configureEach {
    if (name in setOf("assembleRelease", "bundleRelease", "packageRelease")) {
        dependsOn(validateReleaseSigning)
    }
}
