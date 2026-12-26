plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val mozartVersionCode = System.getenv("MOZART_VERSION_CODE")?.toIntOrNull()
    ?: (project.findProperty("mozartVersionCode")?.toString()?.toIntOrNull() ?: 2)
val mozartVersionName = System.getenv("MOZART_VERSION_NAME")
    ?.takeIf { it.isNotBlank() }
    ?: "0.2.0-local"

val keystorePath = System.getenv("MOZART_KEYSTORE_PATH")
val keystorePassword = System.getenv("MOZART_KEYSTORE_PASSWORD")
val keyAliasValue = System.getenv("MOZART_KEY_ALIAS")
val keyPasswordValue = System.getenv("MOZART_KEY_PASSWORD")
val hasReleaseSigning = !keystorePath.isNullOrBlank() &&
    !keystorePassword.isNullOrBlank() &&
    !keyAliasValue.isNullOrBlank() &&
    !keyPasswordValue.isNullOrBlank() &&
    file(keystorePath).exists()

android {
    namespace = "dev.opentoinnovate.mozart"
    compileSdk = 36

    buildFeatures {
        buildConfig = true
    }

    defaultConfig {
        applicationId = "dev.opentoinnovate.mozarthome"
        minSdk = 29
        targetSdk = 34
        versionCode = mozartVersionCode
        versionName = mozartVersionName
    }

    flavorDimensions += "distribution"
    productFlavors {
        create("github") {
            dimension = "distribution"
            targetSdk = 34
            buildConfigField("boolean", "IS_PLAY_STORE", "false")
        }
        create("play") {
            dimension = "distribution"
            targetSdk = 36
            buildConfigField("boolean", "IS_PLAY_STORE", "true")
        }
    }

    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = file(keystorePath!!)
                storePassword = keystorePassword
                keyAlias = keyAliasValue
                keyPassword = keyPasswordValue
                enableV1Signing = true
                enableV2Signing = true
                enableV3Signing = false
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            isShrinkResources = false
            vcsInfo {
                include = false
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
        debug {
            applicationIdSuffix = ".dev"
            isDebuggable = true
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    lint {
        abortOnError = true
        warningsAsErrors = false
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
}
