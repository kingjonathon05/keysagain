plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ktor)
    application
}

group = "app.keysagain"
version = "0.1.0"

application {
    mainClass.set("app.keysagain.backend.MainKt")
}

ktor {
    fatJar {
        archiveFileName.set("keysagain-backend.jar")
    }
}

dependencies {
    implementation(project(":core:model"))
    implementation(project(":core:songmatch"))
    implementation(libs.ktor.server.core)
    implementation(libs.ktor.server.netty)
    implementation(libs.ktor.server.content.negotiation)
    implementation(libs.ktor.server.auth)
    implementation(libs.ktor.server.auth.jwt)
    implementation(libs.ktor.server.sse)
    implementation(libs.ktor.serialization.json)
    implementation("io.ktor:ktor-server-status-pages:3.6.2")
    implementation("io.ktor:ktor-server-call-logging:3.6.2")
    implementation("io.ktor:ktor-server-forwarded-header:3.6.2")
    implementation(libs.ktor.client.core)
    implementation(libs.ktor.client.cio)
    implementation(libs.ktor.client.content.negotiation)
    implementation(libs.mcp.kotlin.server)
    implementation("org.xerial:sqlite-jdbc:3.54.1.0")
    implementation("ch.qos.logback:logback-classic:1.5.18")
    // Lenient HTML parser for the Find Notes source connectors (MIT).
    implementation("org.jsoup:jsoup:1.21.2")

    testImplementation(libs.ktor.server.test.host)
    testImplementation("io.ktor:ktor-client-mock:3.6.2")
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation("org.jetbrains.kotlin:kotlin-test-junit:2.4.21")
}
