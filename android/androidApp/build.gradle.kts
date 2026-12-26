import java.util.Properties

plugins {
    alias(libs.plugins.android.app)
    alias(libs.plugins.kotlin.compose)
}

// The release key stays out of git. Without it, release builds come out unsigned.
val signing = rootProject.file("keystore/keystore.properties").takeIf { it.exists() }?.let { file -> Properties().apply { file.inputStream().use(::load) } }

android {
    namespace = "com.seanti.gphotosfreer"
    compileSdk { version = release(37) { minorApiLevel = 1 } }
    defaultConfig {
        applicationId = "com.seanti.gphotosfreer"
        minSdk = 26
        targetSdk = 36
        versionCode = 9
        versionName = "1.5.1"
    }
    signingConfigs {
        if (signing != null) create("release") {
            storeFile = rootProject.file("keystore/release.jks")
            storePassword = signing.getProperty("password")
            keyAlias = "release"
            keyPassword = signing.getProperty("password")
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            signingConfig = signingConfigs.findByName("release")
        }
    }
    buildFeatures { compose = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    packaging { resources.excludes += "/META-INF/{AL2.0,LGPL2.1,DEPENDENCIES}" }
}

// The same Google Photos website helpers the PC tool uses.
val webHelpers = tasks.register<Sync>("webHelpers") {
    from(rootProject.file("../gphotos_freer/webapi.js"))
    into(layout.buildDirectory.dir("generated/web"))
}
android.sourceSets["main"].assets.srcDir(layout.buildDirectory.dir("generated/web").get().asFile.path)
tasks.named("preBuild") { dependsOn(webHelpers) }

dependencies {
    implementation(project(":shared"))
    implementation(libs.activity.compose)
    implementation(libs.coroutines.android)
    implementation(libs.play.basement) // only for Google's account picker
    constraints { implementation(libs.androidx.fragment) } // the picker library asks for a very old one
}
