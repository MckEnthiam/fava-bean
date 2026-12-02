import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Signature : variables d'environnement (GitHub Actions) ou android/keystore.properties (local, non versionné)
val keyProps = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
fun key(name: String): String? = System.getenv(name) ?: keyProps.getProperty(name)

android {
    namespace = "io.github.favabean"
    compileSdk = 36

    defaultConfig {
        applicationId = "io.github.favabean"
        minSdk = 26
        targetSdk = 35
        versionCode = (System.getenv("VERSION_CODE") ?: "5").toInt()
        versionName = System.getenv("VERSION_NAME") ?: "0.5.0"
    }

    signingConfigs {
        create("release") {
            val store = key("KEYSTORE_FILE")
            if (store != null) {
                storeFile = file(store)
                storePassword = key("KEYSTORE_PASSWORD")
                keyAlias = key("KEY_ALIAS") ?: "favabean"
                keyPassword = key("KEY_PASSWORD") ?: key("KEYSTORE_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (key("KEYSTORE_FILE") != null) signingConfig = signingConfigs.getByName("release")
        }
    }

    // Les personnages viennent du dossier commun au projet de bureau
    sourceSets["main"].assets.srcDir(layout.buildDirectory.dir("generated/fava-assets"))

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { compose = true }
}

kotlin {
    jvmToolchain(17)
}

val copyCharacters by tasks.registering(Copy::class) {
    from(rootProject.file("../characters"))
    into(layout.buildDirectory.dir("generated/fava-assets/characters"))
    exclude("**/__pycache__/**")
}
tasks.named("preBuild") { dependsOn(copyCharacters) }

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2025.08.00")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.9.2")
    implementation("androidx.lifecycle:lifecycle-process:2.9.2")
    implementation("androidx.work:work-runtime-ktx:2.10.3")
    implementation("io.coil-kt:coil-compose:2.7.0")
}
