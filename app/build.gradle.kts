import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
}

val localProps = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.exists()) file.inputStream().use { load(it) }
}

val keystoreProps = Properties().apply {
    val file = rootProject.file("keystore.properties")
    if (file.exists()) file.inputStream().use { load(it) }
}

fun configProp(gradleName: String, localKey: String, envKey: String, default: String): String {
    return (findProperty(gradleName) as? String)
        ?: localProps.getProperty(localKey)
        ?: System.getenv(envKey)
        ?: default
}

fun escapeBuildConfig(value: String): String =
    value.replace("\\", "\\\\").replace("\"", "\\\"")

android {
    namespace = "com.auramusic.tv"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.lunaglass.tv"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        minSdk = 26
        targetSdk = 35
        versionCode = 121
        versionName = "1.2.1-4k"

        val updateUrls = configProp("updateManifestUrls", "lunaglass.updateManifestUrls",
            "LUNAGLASS_UPDATE_MANIFEST_URLS", "https://mymusic.enlibb.cn/latest.json")
        val telemetryUrl = configProp("telemetryEndpoint", "lunaglass.telemetryEndpoint",
            "LUNAGLASS_TELEMETRY_ENDPOINT", "https://mymusic.enlibb.cn/api/telemetry")
        buildConfigField("String", "UPDATE_MANIFEST_URLS", "\"${escapeBuildConfig(updateUrls)}\"")
        buildConfigField("String", "TELEMETRY_ENDPOINT", "\"${escapeBuildConfig(telemetryUrl)}\"")
    }

    val releaseStorePath = keystoreProps.getProperty("storeFile")
        ?: System.getenv("LUNAGLASS_KEYSTORE_PATH")
        ?: ""
    val releaseStoreFile = if (releaseStorePath.isNotBlank()) rootProject.file(releaseStorePath) else null
    val hasFormalReleaseKeystore = releaseStoreFile != null && releaseStoreFile.exists()

    signingConfigs {
        if (hasFormalReleaseKeystore) {
            create("release") {
                storeFile = releaseStoreFile
                storePassword = keystoreProps.getProperty("storePassword")
                    ?: System.getenv("LUNAGLASS_KEYSTORE_PASSWORD")
                    ?: ""
                keyAlias = keystoreProps.getProperty("keyAlias")
                    ?: System.getenv("LUNAGLASS_KEY_ALIAS")
                    ?: ""
                keyPassword = keystoreProps.getProperty("keyPassword")
                    ?: System.getenv("LUNAGLASS_KEY_PASSWORD")
                    ?: ""
            }
        }
    }

    buildTypes {
        release {
            buildConfigField("boolean", "TEST_BUILD", (!hasFormalReleaseKeystore).toString())
            isMinifyEnabled = true
            isShrinkResources = true
            // Use formal release keystore when keystore.properties / env vars are configured;
            // fall back to local debug keystore so local sideload builds work out of the box.
            signingConfig = if (hasFormalReleaseKeystore) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        debug {
            buildConfigField("boolean", "TEST_BUILD", "true")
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
    buildFeatures {
        compose = true
        buildConfig = true
    }
    packaging {
        resources {
            excludes += setOf(
                "/META-INF/{AL2.0,LGPL2.1}",
                "META-INF/INDEX.LIST",
                "META-INF/io.netty.versions.properties"
            )
        }
    }
}

dependencies {
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test:core:1.6.1")
    implementation(project(":core-design"))
    implementation(project(":core-audio"))
    implementation(project(":core-data"))
    implementation(project(":core-webserver"))
    implementation(project(":feature-player"))
    implementation(project(":feature-library"))
    implementation(project(":feature-settings"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.work.runtime.ktx)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.animation)
    implementation(libs.androidx.tv.material)

    implementation(libs.coil.compose)
    implementation(libs.coil.network.okhttp)

    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    implementation(libs.hilt.navigation.compose)
    implementation(libs.hilt.work)
    ksp(libs.hilt.work.compiler)
}
