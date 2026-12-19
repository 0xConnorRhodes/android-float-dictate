import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Version is read from version.properties (gitignored, bumped by the
// release script) so release bumps don't dirty the tracked
// build.gradle.kts.
val versionProps = Properties().apply {
    val f = rootProject.file("version.properties")
    if (f.isFile) f.inputStream().use { load(it) }
}

// Machine-local build configuration (never tracked; template:
// local.properties.example at the repo root). It lives at
// ~/.config/float-dictate/local.properties so every checkout and
// worktree on the machine shares one file. The build fails without
// it rather than silently running on placeholder values.
val machineConfig = Properties().apply {
    val f = File(System.getProperty("user.home"), ".config/float-dictate/local.properties")
    if (!f.isFile) {
        throw GradleException(
            "Missing machine-local build config: ${f.path}\n" +
                "Copy local.properties.example to that path and fill in real values."
        )
    }
    f.inputStream().use { load(it) }
}
fun machineConfigPath(key: String): File {
    val raw = machineConfig.getProperty(key)
        ?: throw GradleException(
            "Machine-local build config is missing required key: $key\n" +
                "See local.properties.example at the repo root."
        )
    val expanded = if (raw.startsWith("~")) {
        File(System.getProperty("user.home"), raw.drop(1).trimStart('/'))
    } else {
        File(raw)
    }
    if (!expanded.isFile) {
        throw GradleException(
            "Machine-local build config key $key points at a file that " +
                "does not exist: ${expanded.path}"
        )
    }
    return expanded
}
val debugKeystore = machineConfigPath("floatdictate.debugKeystore")

android {
    testOptions {
        unitTests {
            isReturnDefaultValues = true
            isIncludeAndroidResources = true
        }
    }
    namespace = "com.connor.keyboarddictate"
    compileSdk = 35
    buildToolsVersion = "35.0.0"

    defaultConfig {
        applicationId = "com.connor.keyboarddictate"
        minSdk = 33
        targetSdk = 35
        versionCode = (versionProps.getProperty("versionCode") ?: "1").toInt()
        versionName = versionProps.getProperty("versionName") ?: "1.0"
        vectorDrawables { useSupportLibrary = true }

        buildConfigField(
            "String",
            "SOURCE_HASH",
            "\"SRCHASH:" + providers.gradleProperty("app.sourceHash").getOrElse("dev") + "\""
        )
    }

    signingConfigs {
        // Explicit debug signing from the machine-local config, so the
        // keystore (the install identity) is never a silent default.
        getByName("debug") {
            storeFile = debugKeystore
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("debug")
        }
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }

    testOptions {
        // Proofreader logs via android.util.Log; unit tests run on the JVM
        // where the android.jar stub would otherwise throw.
        unitTests.isReturnDefaultValues = true
    }

    buildFeatures { compose = true; buildConfig = true }
    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)

    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui-tooling-preview")

    testImplementation("junit:junit:4.13.2")
    // Real org.json on the JVM for tests that build/parse request and
    // response bodies (on device android.jar provides the same API).
    testImplementation("org.json:json:20240303")
    testImplementation("org.robolectric:robolectric:4.15.1")
    testImplementation("androidx.test:core:1.6.1")
    testImplementation("androidx.test.ext:junit:1.2.1")
}
