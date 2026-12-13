// Backup inspection CLI (docs/backup-inspection.md). A plain JVM tool for the developer, not part of the APK.
plugins {
    alias(libs.plugins.kotlin.jvm)
    application
}

kotlin {
    jvmToolchain(21)
}

application {
    mainClass.set("malteish.athlete.inspect.MainKt")
    applicationName = "athlete-inspect"
}

dependencies {
    implementation(project(":core:backup"))
    implementation(project(":core:recording"))
    implementation(project(":core:hrv"))
    implementation(libs.kotlinx.serialization.json)
    testImplementation(libs.kotlin.test)
    testImplementation(libs.junit)
}

// `./gradlew :tools:inspect:run --args=...` resolves relative paths from the repository root, so the default
// output lands in the git-ignored private/ folder there.
tasks.named<JavaExec>("run") {
    workingDir = rootProject.projectDir
    standardInput = System.`in`
}
