import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.kmp)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.compose)
}

kotlin {
    android {
        namespace = "com.seanti.gphotosfreer.shared"
        compileSdk { version = release(37) { minorApiLevel = 1 } }
        minSdk = 26
        compilerOptions { jvmTarget = JvmTarget.JVM_17 }
    }
    // Runs the tests on a PC. It isn't shipped.
    jvm { compilerOptions { jvmTarget = JvmTarget.JVM_17 } }
    // Not built yet; keeps Android-only code out of the shared part.
    iosArm64()
    iosSimulatorArm64()

    sourceSets {
        commonMain.dependencies {
            api(libs.compose.runtime)
            api(libs.compose.foundation)
            api(libs.compose.ui)
            api(libs.compose.material3)
            api(libs.coroutines.core)
            api(libs.ktor.core)
            implementation(libs.serialization.json)
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation(libs.coroutines.test)
            implementation(libs.ktor.mock)
        }
        androidMain.dependencies { api(libs.ktor.okhttp) }
        jvmMain.dependencies {
            implementation(libs.ktor.okhttp)
            implementation(compose.desktop.currentOs)
        }
        iosMain.dependencies { implementation(libs.ktor.darwin) }
    }
}

// Pictures of the screens: ./gradlew :shared:jvmTest --tests "*ScreensTest*" -Pshots=<folder>
tasks.withType<Test>().configureEach {
    providers.gradleProperty("shots").orNull?.let { systemProperty("shots", it) }
}
