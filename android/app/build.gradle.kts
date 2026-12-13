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
        versionCode = 26121301
        versionName = "2026.12.13"
        buildConfigField("String", "PRO_PRODUCT_ID", "\"pro_monthly\"")
        // smstend.com: the hosted website for Pro (Sign in with Google). The web OAuth client is the ID tokens' audience.
        buildConfigField("String", "HOSTED_URL", "\"https://smstend.com\"")
        buildConfigField("String", "GOOGLE_WEB_CLIENT_ID", "\"563082219463-4s4o62vuon3niaarmuk5l2fb3d2hmpqo.apps.googleusercontent.com\"")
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
            // R8: shrinks and optimizes the release app (smaller, less memory). The libraries bring their own keep
            // rules; app/proguard-rules.pro holds ours.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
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
    // Google Play services ask for androidx.fragment 1.1.0 (2019); Play flags that version, so use a current one.
    implementation("androidx.fragment:fragment:1.9.1")
    testImplementation("junit:junit:4.13.2")
    // Tablets and foldables: the conversation opens beside the list (activity embedding, res/xml/split_rules.xml).
    implementation("androidx.window:window:1.3.0")
    // Sign in with Google (Credential Manager) for smstend.com: the system's account sheet, no Google password typed here.
    implementation("androidx.credentials:credentials:1.5.0")
    implementation("androidx.credentials:credentials-play-services-auth:1.5.0")
    implementation("com.google.android.libraries.identity.googleid:googleid:1.1.1")
}
