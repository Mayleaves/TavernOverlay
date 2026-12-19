plugins { id("com.android.application"); id("org.jetbrains.kotlin.plugin.compose") }
android {
    namespace = "pet.zaizai.noveltavern"
    compileSdk { version = release(37) }
    defaultConfig {
        applicationId = "pet.zaizai.noveltavern"
        minSdk = 26; targetSdk = 37
        versionCode = 9; versionName = "0.5.4"
    }
    buildFeatures { compose = true }
    val localDebugKey = rootProject.file(".android/debug.keystore")
    if (localDebugKey.isFile) {
        signingConfigs { getByName("debug") { storeFile = localDebugKey } }
    }
    buildTypes { release { isMinifyEnabled = false } }
}
dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.09.00"))
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
}
