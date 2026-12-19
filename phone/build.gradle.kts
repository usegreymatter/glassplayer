import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val localProperties = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.isFile) file.inputStream().use { load(it) }
}

// Gradle property, then local.properties, then environment. Empty means "not configured".
fun buildConfigString(name: String): String {
    val raw = listOf(
        project.findProperty(name) as String?,
        localProperties.getProperty(name),
        System.getenv(name)
    ).firstOrNull { !it.isNullOrBlank() }.orEmpty()
    val escaped = raw.trim().replace("\\", "\\\\").replace("\"", "\\\"")
    return "\"$escaped\""
}

android {
    namespace = "com.glassplayer.phone"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.glassplayer.phone"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "1.0.0"

        buildConfigField("String", "TRAKT_CLIENT_ID", buildConfigString("GP_TRAKT_CLIENT_ID"))
        buildConfigField("String", "TMDB_API_KEY", buildConfigString("GP_TMDB_API_KEY"))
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

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all { test ->
                // Where the screenshot tests write. A relative path starts at the repo root.
                (project.findProperty("GP_PNG_DIR") as String?)?.let {
                    test.systemProperty("gp.png.dir", rootProject.file(it).absolutePath)
                }
            }
        }
    }
}

dependencies {
    implementation(project(":shared"))
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.security:security-crypto:1.1.0-alpha06")

    val composeBom = platform("androidx.compose:compose-bom:2024.10.01")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")

    implementation("io.coil-kt.coil3:coil-compose:3.0.4")
    implementation("io.coil-kt.coil3:coil-network-okhttp:3.0.4")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
