import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
}

android {
    namespace = "app.keysagain"

    defaultConfig {
        applicationId = "app.keysagain"
        versionCode = 1
        versionName = "0.1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    signingConfigs {
        // Release signing comes from keystore.properties (local, never committed) or CI env vars. See docs/RELEASING.md.
        create("release") {
            val props = Properties().apply {
                rootProject.file("keystore.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
            }
            val path = System.getenv("KEYSAGAIN_KEYSTORE") ?: props.getProperty("storeFile")
            if (path != null) {
                storeFile = file(path)
                storePassword = System.getenv("KEYSAGAIN_KEYSTORE_PASSWORD") ?: props.getProperty("storePassword")
                keyAlias = System.getenv("KEYSAGAIN_KEY_ALIAS") ?: props.getProperty("keyAlias")
                keyPassword = System.getenv("KEYSAGAIN_KEY_PASSWORD") ?: props.getProperty("keyPassword")
            }
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("release").takeIf { it.storeFile != null } ?: signingConfigs.getByName("debug")
        }
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
}

dependencies {
    implementation(project(":core:model"))
    implementation(project(":core:designsystem"))
    implementation(project(":core:midi"))
    implementation(project(":core:audio"))
    implementation(project(":core:notation"))
    implementation(project(":core:scoring"))
    implementation(project(":core:content"))
    implementation(project(":core:data"))
    implementation(project(":core:update"))
    implementation(project(":core:remote"))
    implementation(project(":feature:learn"))
    implementation(project(":feature:coach"))
    implementation(project(":feature:importer"))
    implementation(project(":feature:progress"))

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.compose.material3.adaptive)
    implementation(libs.compose.material.icons)
    implementation(libs.activity.compose)
    implementation(libs.navigation.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    implementation(libs.androidx.hilt.navigation.compose)
    implementation(libs.androidx.hilt.work)
    ksp(libs.androidx.hilt.compiler)
    implementation(libs.work.runtime)
    implementation(libs.kotlinx.coroutines.android)
    debugImplementation(libs.compose.ui.tooling)
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(project(":core:testing")) // recorded performances + goldens for the integration check
    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.compose.ui.test.junit4)
    debugImplementation(libs.compose.ui.test.manifest)
}

apply(from = "version.gradle") // Release versionName/versionCode from the git tag (workstream 10, docs/RELEASING.md)
