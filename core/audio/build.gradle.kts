plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
}

android {
    namespace = "app.keysagain.audio"
    ndkVersion = "30.0.16248370"

    defaultConfig {
        externalNativeBuild {
            cmake {
                // Oboe's prefab package is built against the shared STL.
                arguments += listOf("-DANDROID_STL=c++_shared")
                cppFlags += listOf("-std=c++17", "-fno-exceptions", "-fno-rtti")
            }
        }
        ndk {
            // The reference device (Galaxy S26 Ultra) is arm64; x86_64 covers the emulator. Other ABIs fall
            // back to a silent synth at runtime (see OboeSynth).
            abiFilters += listOf("arm64-v8a", "x86_64")
        }
    }
    buildFeatures { prefab = true }
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.31.6"
        }
    }
}

dependencies {
    api(project(":core:model"))
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    implementation(libs.oboe)
    implementation("androidx.lifecycle:lifecycle-process:2.10.0")
    testImplementation(project(":core:testing"))
}
