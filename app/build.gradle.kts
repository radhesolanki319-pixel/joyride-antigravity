plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "inc.fun.joyride.antigravity"
    compileSdk = 34

    defaultConfig {
        applicationId = "inc.fun.joyride.antigravity"
        minSdk = 29
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"
    }

    // Signing mohar repo ke bahar rehti hai. CI me keystore
    // base64 secret se decode hokar in env vars se aata hai.
    val storePath = providers.environmentVariable("JOYRIDE_ANTI_STORE").orNull
    if (storePath != null) {
        signingConfigs.create("release") {
            storeFile = file(storePath)
            storePassword = providers.environmentVariable("JOYRIDE_ANTI_PASSWORD").get()
            keyAlias = providers.environmentVariable("JOYRIDE_ANTI_ALIAS").getOrElse("joyrideanti")
            keyPassword = storePassword
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            if (storePath != null) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
        debug {
            applicationIdSuffix = ".debug"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.7.3")
}
