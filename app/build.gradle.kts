plugins { id("com.android.application") }

android {
    namespace = "com.volskip"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.volskip"
        minSdk = 29
        targetSdk = 35
        versionCode = 2
        versionName = "2.0"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    // Tiny library that lets us call the hidden volume-long-press API on modern Android.
    implementation("org.lsposed.hiddenapibypass:hiddenapibypass:4.3")
}
