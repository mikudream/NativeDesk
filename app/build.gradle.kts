plugins {
    id("com.android.application") version "9.5.2"
    id("org.jetbrains.kotlin.plugin.compose") version "2.4.0"
}
android {
    namespace = "io.mikudream.nativedesk"
    compileSdk { version = release(37) { minorApiLevel = 0 } }
    buildToolsVersion = "37.0.0"
    defaultConfig {
        applicationId = "io.mikudream.nativedesk"
        minSdk = 37
        targetSdk = 37
        versionCode = 20
        versionName = "0.2.0-alpha15"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
    }
    buildTypes { release { isMinifyEnabled = false } } // LSPosed loads the entry point by name.
}
dependencies {
    compileOnly("de.robv.android.xposed:api:82")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("top.yukonga.miuix.kmp:miuix-ui:0.9.4")
    implementation("top.yukonga.miuix.kmp:miuix-preference:0.9.4")
    implementation("top.yukonga.miuix.kmp:miuix-icons:0.9.4")
}
