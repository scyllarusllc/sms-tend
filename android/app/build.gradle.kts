import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Play upload key, from android/keystore.properties (git-ignored): storeFile, passwordFile, keyAlias.
// Without that file, release builds are unsigned (anyone can still build).
val uploadKey = rootProject.file("keystore.properties").takeIf { it.exists() }?.let { f ->
    Properties().apply { f.inputStream().use { load(it) } }
}

android {
    namespace = "com.example.smstend"   // Kotlin package; the installed app id is applicationId below
    compileSdk = 36

    defaultConfig {
        applicationId = "com.smstend.app"   // registered on Google Play (Scyllarus, LLC); never change it
        minSdk = 26
        targetSdk = 36
        // CalVer, like the publish-android convention: YYYY.M.D and YYMMDDxx (xx = release of the day).
        versionCode = 26112901
        versionName = "2026.11.29"
        buildConfigField("String", "PRO_PRODUCT_ID", "\"pro_monthly\"")
    }

    signingConfigs {
        if (uploadKey != null) create("upload") {
            storeFile = file(uploadKey.getProperty("storeFile"))
            val password = file(uploadKey.getProperty("passwordFile")).readText().trim()
            storePassword = password
            keyPassword = password
            keyAlias = uploadKey.getProperty("keyAlias")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            if (uploadKey != null) signingConfig = signingConfigs.getByName("upload")
        }
    }
    buildFeatures {
        buildConfig = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

// Debug builds keep the old id, so the development install (with its default-SMS role and settings) stays as it is.
androidComponents {
    onVariants(selector().withBuildType("debug")) { variant ->
        variant.applicationId.set("com.example.smstend")
    }
}

dependencies {
    // Google Play Billing: the SMS Tend Pro subscription. Play requires a recent major version for new apps.
    implementation("com.android.billingclient:billing-ktx:8.0.0")
    // The + on Messages scans the website's connect QR code. Google Play services shows the camera: no camera permission.
    implementation("com.google.android.gms:play-services-code-scanner:16.1.0")
}
