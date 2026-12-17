import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Release signing comes from key.properties (written by CI from repository secrets).
val keyProps = Properties().apply {
    val f = rootProject.file("key.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

// Version comes from the git tag in CI: -PappVersionName=1.2.3 (tag v1.2.3).
// versionCode = major*10000 + minor*100 + patch, the same formula the in-app updater uses.
val appVersionName = (findProperty("appVersionName") as String?) ?: "0.0.1"
val appVersionCode = Regex("""^(\d+)\.(\d{1,2})\.(\d{1,2})$""").matchEntire(appVersionName)
    ?.destructured?.let { (a, b, c) -> a.toInt() * 10000 + b.toInt() * 100 + c.toInt() }
    ?: error("appVersionName must look like 1.2.3 (minor and patch 0-99), got \"$appVersionName\"")

android {
    namespace = "com.rgbpos.arnelkape.staff"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.rgbpos.arnelkape.staff"
        minSdk = 26
        targetSdk = 35
        versionCode = appVersionCode
        versionName = appVersionName
        buildConfigField("String", "BASE_URL", "\"https://ak.rgbpos.com\"")
        buildConfigField("String", "UPDATE_REPO", "\"buscatoriogreg/arnelkape-staff-android\"")
    }

    buildFeatures {
        buildConfig = true
    }

    signingConfigs {
        if (keyProps.isNotEmpty()) {
            create("release") {
                storeFile = file(keyProps.getProperty("storeFile"))
                storePassword = keyProps.getProperty("storePassword")
                keyAlias = keyProps.getProperty("keyAlias")
                keyPassword = keyProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Without key.properties a local release build is debug-signed; CI refuses to publish that.
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}
