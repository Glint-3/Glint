import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// CI run number becomes the version code so each new APK installs over the previous one.
// CI: the Actions run number. Local builds for a TV, and the Release workflow: -PbuildNumber=N, which comes first
// (9 Dec: a release built as run 1 would have been build 1, below every Glint already on the TVs).
val buildNumber = (findProperty("buildNumber") as String?)?.toIntOrNull()
    ?: System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1

// Glint test builds (the Test branch): ./gradlew assembleRelease -PglintTest=N
// A separate app ("Glint test") that installs beside the normal one and never replaces it.
val glintTest = (findProperty("glintTest") as String?)?.toIntOrNull()

android {
    namespace = "com.osama.xtreamtv"
    compileSdk = 36

    defaultConfig {
        // Glint 3.0 is a new app on the TV (owner, 2 and 10 Dec): app.glint.tv installs beside 2.5 and never
        // replaces it. The Glint test app keeps the ID it has on the TVs (com.osama.xtreamtv.glinttest), so its
        // data stays and Glint can still ask it for its library (LibraryShare).
        applicationId = if (glintTest != null) "com.osama.xtreamtv" else "app.glint.tv"
        minSdk = 23
        targetSdk = 35
        versionCode = buildNumber
        versionName = "3.0.1"
        if (glintTest != null) {
            versionNameSuffix = " test $glintTest"
            applicationIdSuffix = ".glinttest"
        }
        manifestPlaceholders["appLabel"] = if (glintTest != null) "Glint test" else "Glint"
        // The library page may be opened from the laptop in the Glint test app only (emulator checks).
        // The library page is started from inside the app in test builds too ("--ez open true"): never open to other apps (27 Nov).
        manifestPlaceholders["libraryExported"] = "false"
        buildConfigField("boolean", "GLINT_TEST", (glintTest != null).toString())
        multiDexEnabled = true
        // Weekly QA (qa/README.md): UI tests on an Android TV emulator against a fake Xtream server.
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        testInstrumentationRunnerArguments["useTestStorageService"] = "true"
    }

    testOptions {
        // Each test runs in its own process: one crash fails one test, not the whole run.
        execution = "ANDROIDX_TEST_ORCHESTRATOR"
        animationsDisabled = true
    }

    // The signing keys are never in the project (it is public): the key files sit beside this file (ignored by
    // Git) and their passwords in local.properties, on the owner's computer only (owner, 10 Dec: the release is
    // built there, the key never goes to GitHub). Two keys:
    //   glint.keystore    Glint 3.0, the released app (app.glint.tv); made once with scripts/make_key.py
    //   release.keystore  the key the Glint test app on the TVs was installed with; test builds keep it, or a
    //                     new test build could not install over the one a TV has
    // Without a key (GitHub's checks and test builds, the pretend TVs) the build is signed with Android's own
    // debug key, which is enough for testing; scripts/release.py refuses to release such a build.
    val localProps = Properties().apply {
        rootProject.file("local.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
    }
    fun secret(name: String): String? = System.getenv(name) ?: localProps.getProperty(name)
    val keyFile = file(if (glintTest != null) "release.keystore" else "glint.keystore")
    val keyNames = if (glintTest != null) "GLINT" else "GLINT3"
    val signed = keyFile.exists() && secret("${keyNames}_STORE_PASSWORD") != null && secret("${keyNames}_KEY_ALIAS") != null && secret("${keyNames}_KEY_PASSWORD") != null
    signingConfigs {
        if (signed) create("release") {
            storeFile = keyFile
            storePassword = secret("${keyNames}_STORE_PASSWORD")
            keyAlias = secret("${keyNames}_KEY_ALIAS")
            keyPassword = secret("${keyNames}_KEY_PASSWORD")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
        debug {
            // The Glint test app's debug build keeps its key (it installs over the test app on a TV). A debug build of
            // the released app never carries Glint's own key (review 10 Dec: it would install over the family's Glint
            // with the test doors open).
            signingConfig = (if (glintTest != null) signingConfigs.findByName("release") else null) ?: signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        buildConfig = true
    }

    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }
}

dependencies {
    val media3 = "1.10.1"
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("androidx.media3:media3-exoplayer:$media3")
    implementation("androidx.media3:media3-exoplayer-hls:$media3")
    implementation("androidx.media3:media3-ui:$media3")
    // Video over OkHttp so IPv4 can be tried first (see PlaybackTuning.http).
    implementation("androidx.media3:media3-datasource-okhttp:$media3")
    // "Now playing" for the TV (the mini player's title, remote media keys).
    implementation("androidx.media3:media3-session:$media3")
    // Reading a file's tracks without playing it (CopyTracks); its own piece since Media3 1.9.
    implementation("androidx.media3:media3-inspector:$media3")
    implementation("io.coil-kt:coil:2.7.0")
    // QR code for sending the ratings key from a phone (1.1E).
    implementation("com.google.zxing:core:3.5.3")
    // Installs the startup profile (src/main/baseline-prof.txt) on sideloaded installs too.
    implementation("androidx.profileinstaller:profileinstaller:1.3.1")
    implementation("androidx.tvprovider:tvprovider:1.0.0")

    // Debug builds only (GitHub's pretend TVs): finds screens kept in memory after they closed (DebugChecks).
    debugImplementation("com.squareup.leakcanary:leakcanary-android:2.14")

    // Weekly QA tests only (never inside the APK the TV installs).
    testImplementation("junit:junit:4.13.2")
    // The golden set of title names (qa/golden) is read as JSON; Android's own org.json is not there on a computer.
    testImplementation("org.json:json:20240303")
    // The library upgrade test opens a real database on this computer (LibraryUpgradeTest).
    testImplementation("org.robolectric:robolectric:4.14.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test:rules:1.6.1")
    androidTestImplementation("androidx.test:core-ktx:1.6.1")
    androidTestImplementation("androidx.test.ext:junit-ktx:1.2.1")
    androidTestImplementation("androidx.test.uiautomator:uiautomator:2.3.0")
    androidTestImplementation("androidx.test.services:storage:1.5.0")
    androidTestUtil("androidx.test:orchestrator:1.5.1")
    androidTestUtil("androidx.test.services:test-services:1.5.0")
}

// The matching bench (scripts/bench.py) holds a few million names in memory: more room for it, and only for it.
tasks.withType<Test>().configureEach {
    if (System.getenv("GLINT_BENCH") == "1") maxHeapSize = "5g"
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}
