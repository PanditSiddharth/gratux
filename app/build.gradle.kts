plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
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
    // terminal-view transitively depends on terminal-emulator via api
    implementation("com.termux.termux-app:terminal-view:0.118.0")
    implementation("com.termux.termux-app:termux-shared:0.118.0")
    // Avoid Guava ListenableFuture duplicate-class conflicts with Termux libs
    implementation("com.google.guava:listenablefuture:9999.0-empty-to-avoid-conflict-with-guava")
    // Desugaring for Java 8+ APIs used by Termux libraries on older devices
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.0.2")

    // JVM unit tests for the extension platform. org.json is a real dependency
    // here because android.jar's copy is a stub that throws on every call.
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}

android {
    // Kotlin package of the source code (R class, imports). Since the package rename
    // it is the same as the installed app id below.
    namespace = "com.gratux"
    compileSdk = 35
    buildToolsVersion = "34.0.0"

    defaultConfig {
        // The installed package name, which decides the data directory
        // /data/data/com.gratux. "com.gratux" has exactly as many characters as
        // "com.termux", so Termux paths can be rewritten in place later on.
        applicationId = "com.gratux"
        minSdk = 26
        // Intentionally 28 (same approach as Termux): on targetSdk >= 29 Android blocks
        // exec() of files in the app data dir (W^X), which the bundled Linux userland needs.
        targetSdk = 28
        versionCode = 6
        versionName = "0.1.5"
    }

    lint {
        // Only relevant for Google Play uploads; this app is distributed as an APK.
        disable += "ExpiredTargetSdkVersion"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // An unsigned release APK is rejected by Android ("package appears to be invalid").
            // Sign with the debug key so the APK installs directly. Use your own keystore
            // here if you ever publish the app.
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        // Desugaring for Java 8+ APIs used by Termux libraries on older devices
        isCoreLibraryDesugaringEnabled = true
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    packagingOptions {
        // Termux libs include native JNI (libtermux.so) for PTY creation.
        // Keep it — TerminalSession needs it to allocate a real PTY.
        // Exclude META-INF duplicates that can appear from multiple AARs.
        exclude("META-INF/AL2.0/LICENSE.md")
        exclude("META-INF/LICENSE.md")
        exclude("META-INF/NOTICE.md")
    }
}
