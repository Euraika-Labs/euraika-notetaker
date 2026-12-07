// EuraikaNotetakerKit for Android: the app's logic as plain Kotlin (storage, search, sync and its encryption, recording state).
// Mirrors ios/EuraikaNotetakerKit. Crypto goes through net.euraika.notetaker.kit.crypto.Sodium so the same code runs on the JVM
// (tests, lazysodium-java) and on the phone (lazysodium-android).
plugins {
    id("org.jetbrains.kotlin.jvm")
    id("org.jetbrains.kotlin.plugin.serialization")
}

kotlin { jvmToolchain(17) }

dependencies {
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    testImplementation(kotlin("test"))
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
    testImplementation("com.goterl:lazysodium-java:5.1.4")
    testImplementation("net.java.dev.jna:jna:5.15.0")
    testImplementation("org.xerial:sqlite-jdbc:3.47.1.0")
}

tasks.test {
    useJUnitPlatform()
    // the iOS fixtures (test vectors) are shared, not copied
    systemProperty("euraika-notetaker.fixtures", rootProject.file("../ios/Fixtures").absolutePath)
}
