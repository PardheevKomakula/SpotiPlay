import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.project.lol"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.project.lol"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"
    }

    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a", "x86_64")
            isUniversalApk = false
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    val keystoreProps = Properties().apply {
        val propsFile = rootProject.file("keystore.properties")
        if (propsFile.exists()) propsFile.inputStream().use { load(it) }
    }
    val releaseStore = providers.environmentVariable("SPOTIPLAY_KEYSTORE").orNull
        ?: keystoreProps.getProperty("storeFile")
    val releaseStorePassword = providers.environmentVariable("SPOTIPLAY_STORE_PASSWORD").orNull
        ?: keystoreProps.getProperty("storePassword")
    val releaseAlias = providers.environmentVariable("SPOTIPLAY_KEY_ALIAS").orNull
        ?: keystoreProps.getProperty("keyAlias")
    val releaseKeyPassword = providers.environmentVariable("SPOTIPLAY_KEY_PASSWORD").orNull
        ?: keystoreProps.getProperty("keyPassword")
    val signingValues = listOf(releaseStore, releaseStorePassword, releaseAlias, releaseKeyPassword)
    if (signingValues.any { it != null }) {
        require(signingValues.all { !it.isNullOrBlank() }) {
            "Incomplete SpotiPlay release signing configuration. See README.md."
        }
        signingConfigs.create("production") {
            storeFile = rootProject.file(requireNotNull(releaseStore))
            storePassword = releaseStorePassword
            keyAlias = releaseAlias
            keyPassword = releaseKeyPassword
        }
    }

    buildTypes {
        debug {
            isDebuggable = true
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = signingConfigs.findByName("production")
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

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
        jniLibs {
            useLegacyPackaging = true
        }
    }
}


dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.material)
    implementation(libs.androidx.media)
    implementation(libs.okhttp)

    // Jetpack Compose
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.graphics)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons.extended)
    implementation(libs.compose.foundation)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.runtime.compose)
    debugImplementation(libs.compose.ui.tooling)

    // Coil for async album art
    implementation(libs.coil.compose)

    // GeckoView — self-contained browser engine
    implementation(libs.geckoview)
}
tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}
