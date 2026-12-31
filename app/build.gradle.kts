plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

fun signingValue(name: String) = providers.gradleProperty(name)
    .orElse(providers.environmentVariable(name)).orNull?.takeIf { it.isNotBlank() }

val keystoreFile = signingValue("ANMUSIC_KEYSTORE_FILE")
val keystorePassword = signingValue("ANMUSIC_KEYSTORE_PASSWORD")
val signingAlias = signingValue("ANMUSIC_KEY_ALIAS")
val signingPassword = signingValue("ANMUSIC_KEY_PASSWORD")

android {
    namespace = "com.anmusic.player"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.anmusic.player"
        minSdk = 26
        targetSdk = 36
        versionCode = 3
        versionName = "1.2.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    val signingValues = listOf(keystoreFile, keystorePassword, signingAlias, signingPassword)
    val releaseSigning = when {
        signingValues.all { it != null } -> signingConfigs.create("release") {
            storeFile = rootProject.file(requireNotNull(keystoreFile))
            storePassword = keystorePassword
            keyAlias = signingAlias
            keyPassword = signingPassword
        }
        signingValues.any { it != null } -> error("Incomplete AnMusic release signing configuration")
        // Only local builds without release credentials may use the debug key. Leave CI unsigned.
        providers.environmentVariable("CI").isPresent -> null
        else -> signingConfigs.getByName("debug")
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = releaseSigning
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

    buildFeatures {
        compose = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2026.09.00")
    implementation(composeBom)
    androidTestImplementation(composeBom)

    implementation("androidx.core:core-ktx:1.19.0")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.fragment:fragment-ktx:1.8.6")
    implementation("androidx.biometric:biometric:1.1.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.11.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.0")
    implementation("androidx.documentfile:documentfile:1.1.0")

    // Jetpack Compose UI (Minimalist Material 3 foundation)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")

    // Media3 / ExoPlayer for multi-track audio & video playback
    val media3Version = "1.11.2"
    implementation("androidx.media3:media3-exoplayer:$media3Version")
    implementation("androidx.media3:media3-ui:$media3Version")
    implementation("androidx.media3:media3-session:$media3Version")
    implementation("androidx.media3:media3-common:$media3Version")

    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    // Coroutines
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")

    // Unit testing
    testImplementation("com.squareup.okhttp3:okhttp-tls:4.12.0")
    testImplementation("net.sf.kxml:kxml2:2.3.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")

    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
