plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Permanent signing key: supplied only through environment variables
// (GitHub Actions secrets in CI). When absent, the default debug
// signing is used so local builds keep working.
val nsKeystorePath = System.getenv("NS_KEYSTORE_PATH")
val hasNsSigningKey = !nsKeystorePath.isNullOrBlank() &&
    java.io.File(nsKeystorePath).exists()

android {
    namespace = "com.asazex.player"
    compileSdk = 35
    buildToolsVersion = "35.0.0"

    defaultConfig {
        applicationId = "com.asazex.player"
        minSdk = 26
        targetSdk = 35
        versionCode = 12
        versionName = "2.1"
    }

    signingConfigs {
        if (hasNsSigningKey) {
            create("nsRelease") {
                storeFile = file(nsKeystorePath!!)
                storePassword = System.getenv("NS_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("NS_KEY_ALIAS")
                keyPassword = System.getenv("NS_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        debug {
            if (hasNsSigningKey) {
                signingConfig = signingConfigs.getByName("nsRelease")
            }
        }
        release {
            if (hasNsSigningKey) {
                signingConfig = signingConfigs.getByName("nsRelease")
            }
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        viewBinding = true
    }
    packaging {
        resources {
            excludes += setOf(
                "META-INF/DEPENDENCIES",
                "META-INF/LICENSE",
                "META-INF/LICENSE.txt",
                "META-INF/NOTICE",
                "META-INF/NOTICE.txt"
            )
        }
    }
    lint {
        abortOnError = false
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("com.google.android.material:material:1.12.0")

    val media3Version = "1.5.1"
    implementation("androidx.media3:media3-exoplayer:$media3Version")
    implementation("androidx.media3:media3-ui:$media3Version")
}
