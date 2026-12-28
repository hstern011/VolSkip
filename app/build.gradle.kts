plugins { id("com.android.application") }

android {
    namespace = "com.volskip"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.volskip"
        minSdk = 33 // Android 13+
        targetSdk = 35
        versionCode = 11
        versionName = "6.3"
    }
    // One fixed debug key, so every build (local or GitHub Actions) can be installed over the last
    // one. Reinstalling would otherwise mean uninstalling, which drops the adb-granted permission.
    signingConfigs {
        getByName("debug") {
            storeFile = rootProject.file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    // Tiny library that lets us call the hidden volume-long-press API on modern Android.
    implementation("org.lsposed.hiddenapibypass:hiddenapibypass:4.3")
    // Shizuku mode: lets VolSkip run one read-only shell command (reading the volume keys) via Shizuku.
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
}
