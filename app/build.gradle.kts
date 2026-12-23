plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Build-time configuration: Gradle property first, then environment, empty default (feature simply off).
fun buildConfigString(name: String): String {
    val raw = (project.findProperty(name) as String?)?.takeIf { it.isNotBlank() }
        ?: System.getenv(name)?.takeIf { it.isNotBlank() }
        ?: ""
    val escaped = raw.trim().replace("\\", "\\\\").replace("\"", "\\\"")
    return "\"$escaped\""
}

android {
    namespace = "com.glassplayer.tv"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.glassplayer.tv"
        minSdk = 26
        targetSdk = 35
        versionCode = 128
        versionName = "8.9.35-tv6"

        buildConfigField("String", "TMDB_API_KEY", buildConfigString("GP_TMDB_API_KEY"))
        buildConfigField("String", "SOURCE_CONFIG_URL", buildConfigString("GP_SOURCE_CONFIG_URL"))
        buildConfigField("String", "SOURCE_CONFIG_PUBKEY", buildConfigString("GP_SOURCE_CONFIG_PUBKEY"))

        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }
    }

    val signingEnv = listOf("KEYSTORE_PATH", "KEYSTORE_PASSWORD", "KEY_ALIAS", "KEY_PASSWORD")
        .associateWith { System.getenv(it)?.takeIf(String::isNotBlank) }
    val releaseKey = if (signingEnv.values.any { it != null }) {
        require(signingEnv.values.all { it != null }) { "Provide all four release signing variables" }
        signingConfigs.create("environment") {
            storeFile = rootProject.file(signingEnv.getValue("KEYSTORE_PATH")!!)
            storePassword = signingEnv["KEYSTORE_PASSWORD"]
            keyAlias = signingEnv["KEY_ALIAS"]
            keyPassword = signingEnv["KEY_PASSWORD"]
        }
    } else signingConfigs.getByName("debug")

    buildTypes {
        release {
            isDebuggable = false
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = releaseKey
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
        compose = true
        buildConfig = true
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            // LanConfigServer then binds loopback by default, including servers a ViewModel starts itself.
            all { it.systemProperty("glassplayer.lan.loopback", "true") }
        }
    }
}

dependencies {
    implementation(project(":shared"))
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    implementation("dev.jdtech.mpv:libmpv:0.5.1")

    val media3 = "1.10.1"
    implementation("androidx.media3:media3-exoplayer:$media3")
    implementation("androidx.media3:media3-exoplayer-hls:$media3")
    implementation("androidx.media3:media3-exoplayer-dash:$media3")
    implementation("androidx.media3:media3-datasource-okhttp:$media3")
    implementation("androidx.media3:media3-common:$media3")

    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.core:core-splashscreen:1.0.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.activity:activity-compose:1.9.3")

    val composeBom = platform("androidx.compose:compose-bom:2024.10.01")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")

    // Composed D-pad gate tests on the JVM (DetailDpadScrollGateTest).
    testImplementation(composeBom)
    testImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
    testImplementation("org.robolectric:robolectric:4.14.1")

    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("io.coil-kt.coil3:coil-compose:3.0.4")
    implementation("io.coil-kt.coil3:coil-network-okhttp:3.0.4")
    implementation("com.google.zxing:core:3.5.3")
    implementation("androidx.tvprovider:tvprovider:1.0.0")
}
