import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.mxlike.player"
    compileSdk = 36
    buildToolsVersion = "36.1.0"

    defaultConfig {
        applicationId = "com.mxlike.player"
        minSdk = 26
        targetSdk = 36
        versionCode = providers.gradleProperty("APP_VERSION_CODE").getOrElse("78").toInt()
        versionName = providers.gradleProperty("APP_VERSION").getOrElse("0.0.0")
    }

    // 按 ABI 出两个独立的包：arm64 给平板/手机，x86_64 给模拟器和 x86 设备（如 WSA）。
    // 不打成合成包是为了体积：libVLC 每个 ABI 约 40MB，合成后接近 80MB。
    flavorDimensions += "abi"
    productFlavors {
        create("arm64") {
            dimension = "abi"
            ndk { abiFilters += listOf("arm64-v8a") }
        }
        create("x86") {
            dimension = "abi"
            ndk { abiFilters += listOf("x86_64") }
        }
    }

    // 固定签名：本地有 keystore/benbenyu.jks + keystore.properties 时用它，保证版本能覆盖升级。
    // 这两个文件不进仓库（见 .gitignore）；没有它们时自动退回 Android 默认 debug 签名，
    // 所以 CI 和别的机器也能直接 assembleDebug。
    val keystoreFile = rootProject.file("keystore/benbenyu.jks")
    val keystoreProps = Properties().apply {
        val f = rootProject.file("keystore.properties")
        if (f.exists()) f.inputStream().use { load(it) }
    }
    val hasStableKey = keystoreFile.exists()

    signingConfigs {
        if (hasStableKey) {
            create("stable") {
                storeFile = keystoreFile
                storePassword = keystoreProps.getProperty("storePassword", "")
                keyAlias = keystoreProps.getProperty("keyAlias", "benbenyu")
                keyPassword = keystoreProps.getProperty("keyPassword", "")
            }
        }
    }

    buildTypes {
        debug {
            if (hasStableKey) signingConfig = signingConfigs.getByName("stable")
        }
        release {
            // beta 起开启 R8：体积明显下降；keep 规则见 app/proguard-rules.pro
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            if (hasStableKey) signingConfig = signingConfigs.getByName("stable")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlin {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }

    buildFeatures {
        buildConfig = true
        compose = true
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
    }

    lint {
        // ComponentActivity 不依赖 Fragment，这条检查对本工程是误报
        disable += "InvalidFragmentVersionForActivityResult"
        abortOnError = true
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.06.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.media:media:1.7.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.9.2")

    implementation("org.videolan.android:libvlc-all:3.6.2")

    implementation("eu.agno3.jcifs:jcifs-ng:2.1.10")
    implementation("org.slf4j:slf4j-nop:1.7.36")

    // 纯逻辑单元测试（JVM，不需要设备）
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlin:kotlin-test-junit:2.5.0")
}