import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val keystorePropsFile = rootProject.file("keystore.properties")
val keystoreProps = Properties().apply {
    if (keystorePropsFile.isFile) {
        keystorePropsFile.inputStream().use { load(it) }
    }
}

val ciKeystore = System.getenv("BASTION_KEYSTORE_PATH")

android {
    namespace = "com.bastion.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "io.github.djcapps.bastion"
        minSdk = 28
        targetSdk = 36
        versionCode = 12
        versionName = "1.2.0"
        resValue("string", "app_name", "Bastion")
        // The store build is a remote desktop and terminal. A private build
        // can also opt into direct prompts to self-hosted HTTP models.
        val enableHttpHarness = providers.gradleProperty("enableHttpHarness").orNull.toBoolean()
        buildConfigField("boolean", "ENABLE_HTTP_HARNESS", enableHttpHarness.toString())
        testInstrumentationRunner = "com.bastion.app.rdp.RdpInstrumentation"

        ndk {
            abiFilters += listOf("arm64-v8a", "x86_64")
        }
    }

    signingConfigs {
        if (keystorePropsFile.isFile || ciKeystore != null) {
            create("release") {
                storeFile = rootProject.file(System.getenv("BASTION_KEYSTORE_PATH") ?: keystoreProps.getProperty("storeFile"))
                storePassword = System.getenv("BASTION_STORE_PASSWORD") ?: keystoreProps.getProperty("storePassword")
                keyAlias = System.getenv("BASTION_KEY_ALIAS") ?: keystoreProps.getProperty("keyAlias")
                keyPassword = System.getenv("BASTION_KEY_PASSWORD") ?: keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        // Isolated internal prototype. Keep the installed app, its pairing data and signing intact.
        create("typing") {
            initWith(getByName("debug"))
            applicationIdSuffix = ".typing"
            versionNameSuffix = "-typing"
            resValue("string", "app_name", "Bastion Test")
            matchingFallbacks += listOf("debug")
        }

        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfigs.findByName("release")?.let { signingConfig = it }
        }
    }

    if (providers.gradleProperty("testTyping").orNull.toBoolean()) {
        testBuildType = "typing"
        sourceSets.getByName("typing").manifest.srcFile("src/debug/AndroidManifest.xml")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        buildConfig = true
        compose = true
    }
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    val composeBom = platform("androidx.compose:compose-bom:2025.02.00")
    implementation(composeBom)
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.activity:activity-compose:1.10.0")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    // Camera frames and selected QR images are decoded locally.
    val cameraX = "1.4.1"
    implementation("androidx.camera:camera-core:$cameraX")
    implementation("androidx.camera:camera-camera2:$cameraX")
    implementation("androidx.camera:camera-lifecycle:$cameraX")
    implementation("androidx.camera:camera-view:$cameraX")
    implementation("com.google.zxing:core:3.5.4")
}
