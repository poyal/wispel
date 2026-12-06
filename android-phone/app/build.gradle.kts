plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}
android {
    namespace = "app.wispel.phone"
    compileSdk = 35
    defaultConfig {
        applicationId = "app.wispel.phone"
        minSdk = 28
        targetSdk = 35
        versionCode = providers.gradleProperty("wispelVersionCode").orElse("6").get().toInt()
        versionName = providers.gradleProperty("wispelVersionName").orElse("1.2.1").get()
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    signingConfigs {
        create("production") {
            val folder = rootProject.file("../.signing")
            storeFile = folder.resolve("wispel-release.p12")
            storePassword = folder.resolve("password").takeIf { it.isFile }?.readText()?.trim()
            keyAlias = "wispel"
            keyPassword = storePassword
        }
    }
    buildTypes { getByName("release") { signingConfig = signingConfigs.getByName("production") } }
    buildFeatures { compose = true; buildConfig = true }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
}
dependencies {
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    implementation(platform("androidx.compose:compose-bom:2025.02.00"))
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.compose.material3:material3")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("androidx.work:work-runtime-ktx:2.10.0")
    implementation("com.journeyapps:zxing-android-embedded:4.3.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.8.1")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
}
