plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// The release workflow passes the tag's version. 1.2.3 becomes version code 10203, so later versions always install over earlier ones.
val appVersion = providers.gradleProperty("appVersion").getOrElse("1.10")
val appVersionCode = Regex("""(\d+)\.(\d{1,2})(?:\.(\d{1,2}))?(?:-[0-9A-Za-z.-]+)?""").matchEntire(appVersion)?.let { m ->
    val (major, minor, patch) = m.destructured
    major.toInt() * 10000 + minor.toInt() * 100 + (patch.toIntOrNull() ?: 0)
} ?: error("Version $appVersion should look like 1.3 or 1.3.1")

// Release builds use this key when it is set, and the machine's own debug key when it isn't.
val keystorePath = providers.environmentVariable("WIMWAVE_KEYSTORE").orNull?.takeIf { it.isNotBlank() }

android {
    namespace = "com.wimwave"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.wimwave"
        minSdk = 26
        targetSdk = 35
        versionCode = appVersionCode
        versionName = appVersion
    }
    signingConfigs {
        if (keystorePath != null) create("release") {
            storeFile = file(keystorePath)
            storePassword = System.getenv("WIMWAVE_KEYSTORE_PASSWORD")
            keyAlias = "wimwave"
            keyPassword = System.getenv("WIMWAVE_KEYSTORE_PASSWORD")
        }
    }
    buildTypes {
        release { isMinifyEnabled = false; signingConfig = signingConfigs.getByName(if (keystorePath != null) "release" else "debug") }
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true }
    testOptions { unitTests { isIncludeAndroidResources = true; all { it.maxHeapSize = "2g"; it.systemProperty("roborazzi.test.record", "true"); it.testLogging.showStandardStreams = true } } }
}
dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    testImplementation("io.github.takahirom.roborazzi:roborazzi:1.32.2")
    testImplementation("io.github.takahirom.roborazzi:roborazzi-compose:1.32.2")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
