plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
    alias(libs.plugins.room)
    alias(libs.plugins.hilt)
}

// Version comes from the release pipeline; local builds get a development version.
val appVersionName = providers.gradleProperty("athlete.versionName").orElse("0.0.0-dev")
val appVersionCode = providers.gradleProperty("athlete.versionCode").map(String::toInt).orElse(1)

/** Signing material is supplied through the environment by the release job only. */
fun signingEnv(channel: String): Map<String, String>? {
    val prefix = "ATHLETE_${channel.uppercase()}_"
    val keys = listOf("KEYSTORE_FILE", "KEYSTORE_PASSWORD", "KEY_ALIAS", "KEY_PASSWORD")
    val values = keys.associateWith { System.getenv(prefix + it) }
    return if (values.values.all { !it.isNullOrBlank() }) values.mapValues { it.value!! } else null
}

android {
    namespace = "malteish.athlete"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "malteish.athlete"
        minSdk = 34
        targetSdk = 37
        versionCode = appVersionCode.get()
        versionName = appVersionName.get()
        ndk { abiFilters += "arm64-v8a" }
    }

    signingConfigs {
        listOf("stable", "nightly").forEach { channel ->
            signingEnv(channel)?.let { env ->
                create(channel) {
                    storeFile = file(env.getValue("KEYSTORE_FILE"))
                    storePassword = env.getValue("KEYSTORE_PASSWORD")
                    keyAlias = env.getValue("KEY_ALIAS")
                    keyPassword = env.getValue("KEY_PASSWORD")
                }
            }
        }
    }

    flavorDimensions += "channel"
    productFlavors {
        create("stable") {
            dimension = "channel"
            signingConfig = signingConfigs.findByName("stable")
        }
        create("nightly") {
            dimension = "channel"
            applicationIdSuffix = ".nightly"
            versionNameSuffix = "-nightly"
            signingConfig = signingConfigs.findByName("nightly")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    sourceSets.getByName("main").assets.directories.add("schemas")

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    packaging {
        resources.excludes += setOf("META-INF/{AL2.0,LGPL2.1}", "META-INF/DEPENDENCIES")
    }

    lint {
        warningsAsErrors = false
        abortOnError = true
    }
}

kotlin {
    jvmToolchain(21)
}

room3 {
    schemaDirectory("$projectDir/schemas")
}

dependencies {
    implementation(project(":core:plan"))
    implementation(project(":core:recording"))
    implementation(project(":core:hrv"))
    implementation(project(":core:backup"))
    implementation(project(":core:strength"))
    implementation(project(":core:training"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    debugImplementation(libs.compose.ui.tooling)

    implementation(libs.room.runtime)
    implementation(libs.sqlite.bundled)
    ksp(libs.room.compiler)

    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)

    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.polar.ble.sdk)

    testImplementation(libs.junit)
    testImplementation(libs.kotlin.test)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.kotlinx.serialization.json)
    // Desktop build of the bundled SQLite driver, so migrations run in plain JVM tests.
    testImplementation(libs.sqlite.bundled.jvm)
}
