plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

// Pure-Kotlin MIDI analysis and match scoring shared by :backend (search) and the app (imports, track picking).
dependencies {
    api(project(":core:model"))
    testImplementation(libs.junit)
}
