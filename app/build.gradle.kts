plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "org.weathervoice.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "org.weathervoice.app"
        minSdk = 26
        targetSdk = 36
        // CI passes its run number so each APK installs as an update over the last one.
        versionCode = (findProperty("versionCode") as String?)?.toInt() ?: 1
        versionName = "1.7"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        // Test-only key, committed on purpose: every build must share a signature or phones
        // refuse to update. Never use it for a Play Store release.
        getByName("debug") {
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }
    buildTypes {
        debug { applicationIdSuffix = ".debug" }
        release { isMinifyEnabled = false }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    // Languages are chosen inside the app, so all of them must ship in every install.
    bundle { language { enableSplit = false } }
    lint {
        abortOnError = true
        textReport = true
        disable += "GradleDependency" // only test libraries, updated when there is a reason to
    }
}

// ScriptTest reads them.
tasks.withType<Test>().configureEach { inputs.files("../tools/emulator-test.sh", fileTree("src/androidTest")) }

dependencies {
    // The app itself uses only the Android platform; these are for tests.
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test.uiautomator:uiautomator:2.3.0")
}
