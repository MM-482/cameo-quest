plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }

// OneDrive can lock generated test directories. Script builds keep all outputs local.
providers.gradleProperty("povBuildRoot").orNull?.let { layout.buildDirectory.set(file(it)) }

android {
    namespace = "dev.pov.tv"
    compileSdk = 36
    defaultConfig {
        applicationId = "dev.pov.tv"
        minSdk = 26
        targetSdk = 35
        versionCode = 13
        versionName = "0.4.5"
        testInstrumentationRunner = "dev.pov.tv.PlaybackAuditInstrumentation"
    }
    buildFeatures { buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildTypes {
        release { isMinifyEnabled = false }
        // The same code and resources as the debug preview, packaged for the Hisense TV: not debuggable, so
        // Android runs it fully compiled instead of in its slower debugging mode; 32-bit ARM libraries only
        // (the TV's own kind), which makes the package a quarter of the size; signed with the same local key,
        // so it installs over the preview and keeps every setting. Nothing is shrunk or renamed.
        create("hisense") {
            initWith(getByName("release"))
            isDebuggable = false
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("debug")
            ndk { abiFilters += "armeabi-v7a" }
            matchingFallbacks += "release"
        }
        // Universal, signed distribution for Android TV, phones, and foldables.
        create("distribution") {
            initWith(getByName("release"))
            isDebuggable = false
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += "release"
        }

        // The same again for a current phone or foldable (the Galaxy Z Fold): 64-bit ARM libraries, which is all
        // such a phone accepts. Not debuggable, same local signing key, nothing shrunk or renamed.
        create("phone") {
            initWith(getByName("release"))
            isDebuggable = false
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("debug")
            ndk { abiFilters += "arm64-v8a" }
            matchingFallbacks += "release"
        }

        // Meta Quest 3 (Horizon OS, Android 14): Cameo's window in the room, through Meta's Spatial SDK. 64-bit ARM,
        // not debuggable, the same local signing key. Only this build carries the Spatial SDK (src/quest).
        create("quest") {
            initWith(getByName("release"))
            isDebuggable = false
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("debug")
            ndk { abiFilters += "arm64-v8a" }
            matchingFallbacks += "release"
        }
    }
    testOptions { unitTests.isIncludeAndroidResources = true }
    packaging { resources.excludes += setOf("META-INF/DEPENDENCIES", "META-INF/LICENSE*", "META-INF/NOTICE*") }
}

kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

// The Quest build is always a TV (CameoDevice.isTelevision) inside visionOS's window and ornaments, so the phone's
// screens and the TV's tvOS shell look and behave differently there by design: their tests, and every other test of
// the shared code, run in the debug build. The Quest build runs its own tests (src/testQuest).
tasks.withType<Test>().matching { it.name == "testQuestUnitTest" }.configureEach {
    filter { includeTestsMatching("dev.pov.tv.CameoQuest*") }
}

dependencies {
    // Embed the engine; the separate VLC application is not required.
    implementation("org.videolan.android:libvlc-all:3.7.7")
    implementation("androidx.media3:media3-exoplayer:1.8.0")
    implementation("androidx.media3:media3-exoplayer-hls:1.8.0")
    implementation("androidx.media3:media3-exoplayer-dash:1.8.0")
    implementation("androidx.media3:media3-ui:1.8.0")
    implementation("androidx.media3:media3-session:1.8.0")
    // QR codes on the TV sign-in screens, so a phone can open the sign-in page without typing.
    implementation("com.google.zxing:core:3.5.3")
    // Meta's Spatial SDK, for the Quest build only.
    "questImplementation"("com.meta.spatial:meta-spatial-sdk:0.15.0")
    "questImplementation"("com.meta.spatial:meta-spatial-sdk-toolkit:0.15.0")
    "questImplementation"("com.meta.spatial:meta-spatial-sdk-vr:0.15.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.16")
}
