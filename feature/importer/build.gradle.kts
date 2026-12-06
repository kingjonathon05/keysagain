plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
}

android {
    namespace = "app.keysagain.importer"
    buildFeatures { compose = true }
    // Models (Basic Pitch .tflite, MediaPipe .task) must stay uncompressed so they can be memory-mapped.
    androidResources { noCompress += listOf("tflite", "task") }
    testOptions { unitTests.isReturnDefaultValues = true }
}

dependencies {
    api(project(":core:model"))
    implementation(project(":core:designsystem"))
    implementation(project(":core:notation"))
    // ws4's arrangement simplifier lives here; until it lands we use our own DefaultSimplifier (see simplify/Simplifier.kt).
    implementation(project(":core:content"))
    // Find Notes: MIDI analysis (track picking, extract), library storage and the backend client.
    implementation(project(":core:songmatch"))
    implementation(project(":core:data"))
    implementation(project(":core:remote"))
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons)
    implementation(libs.compose.foundation)
    implementation(libs.activity.compose)
    implementation(libs.navigation.compose)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.lifecycle.runtime.compose)
    debugImplementation(libs.compose.ui.tooling)
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    implementation(libs.androidx.hilt.navigation.compose)

    // Camera (page scan + posture)
    implementation("androidx.camera:camera-core:1.7.0")
    implementation("androidx.camera:camera-camera2:1.7.0")
    implementation("androidx.camera:camera-lifecycle:1.7.0")
    implementation("androidx.camera:camera-view:1.7.0")
    // Hand landmarks (posture)
    implementation("com.google.mediapipe:tasks-vision:1.3.0")
    // Basic Pitch audio-to-notes
    implementation("com.google.ai.edge.litert:litert:2.4.1")

    testImplementation(project(":core:testing"))
    testImplementation(libs.kotlinx.coroutines.test)
}
