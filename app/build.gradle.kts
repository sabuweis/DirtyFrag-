plugins {
    id("com.android.application")
}

android {
    namespace = "com.li.df"
    compileSdk = 37
    defaultConfig {
        applicationId = "com.li.df"
        minSdk = 32
        targetSdk = 37
        versionCode = 32
        versionName = "1.15"
        ndk { abiFilters += listOf("arm64-v8a") }
    }
    signingConfigs {
        create("keystore") {
            storeFile = file("keystore.jks")
            storePassword = "dirtyfrag"
            keyAlias = "dirtyfrag"
            keyPassword = "dirtyfrag"
        }
    }
    buildTypes {
        debug { signingConfig = signingConfigs.getByName("keystore") }
        release {
            signingConfig = signingConfigs.getByName("keystore")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    androidComponents {
        onVariants { variant ->
            variant.outputs.forEach { output -> output.outputFileName.set("dirtyfrag.apk") }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    lint { checkReleaseBuilds = false }
    externalNativeBuild { cmake { path("src/main/jni/CMakeLists.txt") } }
    packaging { jniLibs { useLegacyPackaging = true } }
}
