plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

kotlin {
    compilerOptions.jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17
}
java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

dependencies {
    api(libs.coroutines.core)
    api(libs.serialization.json)
    implementation(libs.bouncycastle)
    implementation(libs.zxing.core)
    testImplementation(libs.junit)
}

tasks.test {
    maxParallelForks = (Runtime.getRuntime().availableProcessors() - 1).coerceAtLeast(1)
    // The end-to-end tests run the real PHP server from ../server.
    inputs.dir(rootDir.resolve("server"))
    environment("VOUCHERIE_SERVER_DIR", rootDir.resolve("server").path)
}
