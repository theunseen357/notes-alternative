import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
}

val keystorePropsFile = rootProject.file("keystore.properties")
val keystoreProps = Properties().apply {
    if (keystorePropsFile.exists()) {
        keystorePropsFile.inputStream().use { load(it) }
    }
}

android {
    namespace = "com.notesalternative.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.notesalternative.app"
        minSdk = 26
        // Modern targetSdk (34 / Android 14) with early HiddenApiBypass in attachBaseContext()
        // so Onyx SDK works at full zero-latency speed without older-SDK install security warnings.
        targetSdk = 34
        // 0.X versioning scheme: 0.1 -> versionCode 101, 0.4 -> 104, 0.11 -> 111, 0.103 -> 203
        // (always > 10 so in-place upgrades over earlier builds work seamlessly without uninstalling)
        versionCode = 203
        versionName = "0.103"

        ndk {
            abiFilters += listOf("armeabi-v7a", "arm64-v8a")
        }
    }

    signingConfigs {
        if (keystorePropsFile.exists()) {
            create("release") {
                storeFile = file(keystoreProps.getProperty("storeFile", "inkcraft-release.jks"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
                enableV1Signing = true
                enableV2Signing = true
                enableV3Signing = true
                enableV4Signing = true
            }
        }
    }

    buildTypes {
        release {
            signingConfig = if (keystorePropsFile.exists()) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
            isDebuggable = false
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

    buildFeatures {
        viewBinding = true
        buildConfig = true
    }

    packaging {
        resources {
            excludes += setOf(
                "META-INF/DEPENDENCIES",
                "META-INF/LICENSE",
                "META-INF/LICENSE.txt",
                "META-INF/license.txt",
                "META-INF/NOTICE",
                "META-INF/NOTICE.txt",
                "META-INF/notice.txt",
                "META-INF/ASL2.0",
                "META-INF/AL2.0",
                "META-INF/LGPL2.1"
            )
        }
        jniLibs {
            pickFirsts += setOf("lib/*/libc++_shared.so")
            excludes += setOf("lib/*/libc++.so")
        }
    }

    lint {
        abortOnError = false
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.recyclerview)
    implementation(libs.androidx.core.ktx)

    // Official Onyx Pen SDK — exact artifact & version from onyx-intl/OnyxAndroidDemo (OnyxPenDemo)
    implementation(libs.onyx.sdk.pen) {
        exclude(group = "com.android.support")
    }
    implementation(libs.hiddenapibypass)
    implementation(libs.zxing.core)
    implementation(libs.pdfbox.android)
    implementation(libs.mlkit.digital.ink)

    testImplementation(libs.junit)
}
