plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "io.github.werewolfqnd.pixelhevc"
    compileSdk = 35
    defaultConfig {
        applicationId = "io.github.werewolfqnd.pixelhevc"
        minSdk = 33
        targetSdk = 35
        versionCode = 4
        versionName = "1.3.0"
    }
    // Fixed key from GitHub secrets (see .github/workflows/android.yml), so updates install over
    // the previous version. Without it (local builds) the default debug key is used.
    val ks = System.getenv("ANDROID_KEYSTORE_FILE")
    signingConfigs {
        if (ks != null) create("fixed") {
            storeFile = file(ks)
            storeType = "pkcs12"
            storePassword = System.getenv("ANDROID_KEYSTORE_PASSWORD")
            keyAlias = "pixelhevc"
            keyPassword = System.getenv("ANDROID_KEYSTORE_PASSWORD")
        }
    }
    buildTypes {
        getByName("debug") { if (ks != null) signingConfig = signingConfigs.getByName("fixed") }
        getByName("release") { if (ks != null) signingConfig = signingConfigs.getByName("fixed") }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    lint { abortOnError = false; checkReleaseBuilds = false }
}

dependencies {
}
