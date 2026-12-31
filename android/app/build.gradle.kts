plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

android {
    namespace = "org.androlinux.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "org.androlinux.app"
        minSdk = 26
        targetSdk = 35
        versionCode = 2
        versionName = "0.2.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // arm64-v8a: phones. x86_64: emulators and Intel/AMD Chromebooks.
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
        // Folder holding manifest-<arch>.json and the images. Override for testing:
        //   ./gradlew assembleDebug -Pandrolinux.rootfsBaseUrl=http://10.0.2.2:8000/
        val rootfsBase = (project.findProperty("androlinux.rootfsBaseUrl") as String?)
            ?: "https://github.com/pkapka-org/androlinux/releases/latest/download/"
        buildConfigField("String", "ROOTFS_BASE_URL", "\"$rootfsBase\"")
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        // proot and its loader ship as lib*.so so Android unpacks them to the
        // native library folder, the one place an app may execute files from.
        jniLibs.useLegacyPackaging = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.core:core-ktx:1.15.0")

    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    // Unpacking the Linux image (.tar.xz)
    implementation("org.apache.commons:commons-compress:1.27.1")
    implementation("org.tukaani:xz:1.10")

    // Terminal (PTY + emulator + view) from the Termux project
    implementation("com.github.termux.termux-app:terminal-view:v0.118.1")
    implementation("com.github.mik3y:usb-serial-for-android:3.12.0")   // USB serial drivers, MIT

    testImplementation("junit:junit:4.13.2")

    // On-device tests (emulator, Firebase Test Lab)
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test.uiautomator:uiautomator:2.3.0")
}
