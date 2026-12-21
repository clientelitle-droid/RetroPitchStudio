plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val ciVersionCode = providers.environmentVariable("GITHUB_RUN_NUMBER")
    .orNull
    ?.toIntOrNull()
    ?: 2

dependencies {
    testImplementation("junit:junit:4.13.2")
}

android {
    namespace = "com.glowteddy.retropitchstudio"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.glowteddy.retropitchstudio"
        minSdk = 21
        targetSdk = 28
        versionCode = ciVersionCode.coerceAtLeast(2)
        versionName = "0.2.${ciVersionCode}"
    }

    buildTypes {
        release { isMinifyEnabled = false }
        debug {
            applicationIdSuffix = ""
            versionNameSuffix = ""
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
