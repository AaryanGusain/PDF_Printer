plugins {
    id("com.android.application") version "8.13.2"
    id("org.jetbrains.kotlin.android") version "2.1.21"
    id("org.jetbrains.kotlin.plugin.compose") version "2.1.21"
}

val revenueCatAndroidKey = providers.gradleProperty("PDF_PRINTER_REVENUECAT_ANDROID_KEY")
    .orElse(providers.environmentVariable("PDF_PRINTER_REVENUECAT_ANDROID_KEY"))
    .getOrElse("").trim()
require(revenueCatAndroidKey.isEmpty() || revenueCatAndroidKey.matches(Regex("goog_[A-Za-z0-9_]+"))) {
    "Set PDF_PRINTER_REVENUECAT_ANDROID_KEY to the public RevenueCat Google Play SDK key."
}

val postHogToken = providers.gradleProperty("PDF_PRINTER_POSTHOG_TOKEN")
    .orElse(providers.environmentVariable("PDF_PRINTER_POSTHOG_TOKEN")).getOrElse("")
require(postHogToken.isEmpty() || postHogToken.matches(Regex("phc_[A-Za-z0-9_]+")))

android {
    namespace = "com.widgetpreneur.pdfprinter"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.widgetpreneur.pdfprinter"
        minSdk = 28
        targetSdk = 36
        buildConfigField("String", "POSTHOG_TOKEN", "\"$postHogToken\"")
        versionCode = 3
        versionName = "1.0.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    buildTypes {
        debug {
            buildConfigField("String", "REVENUECAT_ANDROID_KEY", "\"$revenueCatAndroidKey\"")
        }
        release {
            // RevenueCat requires the publishable Google Play SDK key in the client.
            val playKey = revenueCatAndroidKey.ifEmpty { "goog_qqxgPnlrdCSitPZoTwDSpqOeLjv" }
            buildConfigField("String", "REVENUECAT_ANDROID_KEY", "\"$playKey\"")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
    }
    packaging.resources.excludes.addAll(setOf(
        "META-INF/DEPENDENCIES", "META-INF/LICENSE", "META-INF/LICENSE.txt",
        "META-INF/NOTICE", "META-INF/NOTICE.txt", "META-INF/versions/9/OSGI-INF/MANIFEST.MF"
    ))
}

kotlin { jvmToolchain(17) }

dependencies {
    implementation("com.posthog:posthog-android:4.2.3")
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.9.0")
    implementation("com.revenuecat.purchases:purchases:10.15.1")
    implementation(platform("androidx.compose:compose-bom:2025.05.01"))
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.ui:ui")
    implementation("com.google.android.gms:play-services-mlkit-document-scanner:16.0.0")
    implementation("com.google.mlkit:text-recognition:16.0.1")
    implementation("com.dineshdev:pdfbox-android:2.0.27.1")
    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation(platform("androidx.compose:compose-bom:2025.05.01"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
