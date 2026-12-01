plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Version numbers come from CI: every push to main is a new build and a new release.
val runNumber = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1
val ver = rootProject.file("version.properties").readLines()
    .mapNotNull { l -> l.split("=", limit = 2).takeIf { it.size == 2 }?.let { it[0].trim() to it[1].trim() } }.toMap()

android {
    namespace = "com.jondude.deskghost"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.jondude.deskghost"
        minSdk = 29
        targetSdk = 34
        versionCode = runNumber
        versionName = "${ver["major"] ?: "2"}.${ver["minor"] ?: "0"}.$runNumber"
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
    }

    // One permanent key, so every new build installs over the last one.
    signingConfigs {
        create("deskghost") {
            storeFile = rootProject.file("keystore/deskghost.jks")
            storePassword = "deskghost"
            keyAlias = "deskghost"
            keyPassword = "deskghost"
        }
    }
    buildTypes {
        release { isMinifyEnabled = false; signingConfig = signingConfigs.getByName("deskghost") }
        debug { signingConfig = signingConfigs.getByName("deskghost") }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { buildConfig = true }
    lint { abortOnError = false; checkReleaseBuilds = false }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation(files("libs/sherpa-onnx-1.13.8.aar"))
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
