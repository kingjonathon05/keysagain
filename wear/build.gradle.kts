plugins {
    alias(libs.plugins.android.application)
}

android {
    // Same applicationId as the phone app: the Wearable Data Layer only pairs apps with matching ids and signatures.
    namespace = "app.keysagain.wear"

    defaultConfig {
        applicationId = "app.keysagain"
        minSdk = 30
        versionCode = 1
        versionName = "0.1.0"
    }
    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }
}

dependencies {
    implementation(libs.wear.tiles)
    implementation("androidx.wear.protolayout:protolayout:1.4.2")
    implementation("androidx.wear.protolayout:protolayout-expression:1.4.2")
    implementation("androidx.concurrent:concurrent-futures:1.3.0")
    implementation("com.google.android.gms:play-services-wearable:19.0.0")
    implementation(libs.kotlinx.coroutines.android)
    testImplementation(libs.junit)
}
