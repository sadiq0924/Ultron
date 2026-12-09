import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Keys are baked into the app at build time from secrets.properties (never committed).
val secrets = Properties().apply {
    val f = rootProject.file("secrets.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
fun secret(name: String) = (secrets.getProperty(name) ?: System.getenv(name) ?: "").trim()

android {
    namespace = "com.ultron.assistant"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.ultron.assistant"
        minSdk = 26
        targetSdk = 35
        versionCode = 13
        versionName = "5.8"
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
        // No API keys in the app: everything runs on the backend (see backend/).
        buildConfigField("String", "ULTRON_BACKEND_URL", "\"${secret("ULTRON_BACKEND_URL")}\"")
        buildConfigField("String", "ULTRON_APP_TOKEN", "\"${secret("ULTRON_APP_TOKEN")}\"")
        buildConfigField("String", "ULTRON_CONFIG_URL", "\"${secret("ULTRON_CONFIG_URL").ifEmpty { "https://raw.githubusercontent.com/sadiq0924/Ultron/main/config/ultron.json" }}\"")
    }
    buildFeatures { buildConfig = true }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    packaging {
        resources {
            excludes += setOf(
                "META-INF/DEPENDENCIES", "META-INF/LICENSE*", "META-INF/NOTICE*",
                "META-INF/*.kotlin_module", "META-INF/versions/9/previous-compilation-data.bin"
            )
        }
    }
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    // Claude API (official Anthropic Java SDK, works from Kotlin)
    // Offline, always-on speech recognition (no beep, no restarts)
    implementation("com.alphacephei:vosk-android:0.3.75")
    implementation("net.java.dev.jna:jna:5.18.1@aar")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
