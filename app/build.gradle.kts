plugins { id("com.android.application") version "9.5.2" }
android {
    namespace = "io.mikudream.nativedesk"
    compileSdk { version = release(37) { minorApiLevel = 0 } }
    buildToolsVersion = "37.0.0"
    defaultConfig {
        applicationId = "io.mikudream.nativedesk"
        minSdk = 37
        targetSdk = 37
        versionCode = 19
        versionName = "0.2.0-alpha14"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildTypes { release { isMinifyEnabled = false } } // LSPosed loads the entry point by name.
}
dependencies { compileOnly("de.robv.android.xposed:api:82") }
