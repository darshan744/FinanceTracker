import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// Pure Kotlin JVM library module: zero Android imports, so it compiles and tests
// quickly anywhere a JDK is available (including GitHub Actions).
plugins {
    alias(libs.plugins.kotlin.jvm)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    // Statement file loading
    implementation(libs.apache.commons.csv)
    implementation(libs.apache.poi)
    implementation(libs.apache.poi.ooxml)
    // JUnit 5 BOM keeps all JUnit artifact versions aligned
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)

    // Test-only: generates real binary .xls/.xlsx workbooks to cross-validate our zero-dep readers
    testImplementation(libs.apache.poi)
    testImplementation(libs.apache.poi.ooxml)
}

tasks.test {
    useJUnitPlatform()
    testLogging {
        events("passed", "skipped", "failed")
    }
}
