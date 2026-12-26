import java.io.File
import java.util.Properties

plugins {
    id("com.android.application")
}

/**
 * Reads the `.env` file at the project root (KEY=VALUE format, supports `#` comments
 * and values wrapped in quotes). This is where the release-signing and app info live.
 *
 * Example:
 *   APP_ID=ai.arena.app
 *   KEYSTORE_FILE=release.jks
 *   KEYSTORE_PASSWORD=...
 *   KEY_ALIAS=arena
 *   KEY_PASSWORD=...
 *
 * Without a `.env`, the release build is left unsigned (use the debug build to try it).
 */
fun loadEnvFile(file: File): Map<String, String> {
    if (!file.exists()) return emptyMap()
    return file.readLines()
        .asSequence()
        .map { it.trim() }
        .filter { it.isNotEmpty() && !it.startsWith("#") }
        .mapNotNull { line ->
            val idx = line.indexOf('=')
            if (idx <= 0) return@mapNotNull null
            val key = line.substring(0, idx).trim()
            var value = line.substring(idx + 1).trim()
            if (value.length >= 2 &&
                ((value.startsWith("\"") && value.endsWith("\"")) ||
                    (value.startsWith("'") && value.endsWith("'")))
            ) {
                value = value.substring(1, value.length - 1)
            }
            key to value
        }
        .toMap()
}

val env: Map<String, String> = loadEnvFile(rootProject.file(".env"))

/** Resolve a path from .env: absolute stays absolute, relative is project-root relative. */
fun envPath(value: String): File {
    val f = File(value)
    return if (f.isAbsolute) f else rootProject.file(value)
}

val hasSigningInfo: Boolean =
    env["KEYSTORE_FILE"] != null && env["KEYSTORE_PASSWORD"] != null && env["KEY_ALIAS"] != null

// Backward compatible: still works if only `keystore.properties` (the old way) is present.
val legacyKeystoreProperties = Properties().apply {
    val file = rootProject.file("keystore.properties")
    if (file.exists()) file.inputStream().use { load(it) }
}

android {
    namespace = "ai.arena.app"
    compileSdk = 36

    defaultConfig {
        applicationId = env["APP_ID"] ?: "ai.arena.app"
        minSdk = 24
        targetSdk = 36
        versionCode = (env["APP_VERSION_CODE"] ?: "1").toIntOrNull() ?: 1
        versionName = env["APP_VERSION_NAME"] ?: "1.0.0"
        vectorDrawables.useSupportLibrary = false
    }

    signingConfigs {
        if (hasSigningInfo) {
            create("release") {
                storeFile = envPath(env.getValue("KEYSTORE_FILE"))
                storePassword = env["KEYSTORE_PASSWORD"]
                keyAlias = env.getValue("KEY_ALIAS")
                keyPassword = env["KEY_PASSWORD"] ?: env["KEYSTORE_PASSWORD"]
            }
        } else if (legacyKeystoreProperties.isNotEmpty()) {
            create("release") {
                storeFile = file(legacyKeystoreProperties.getProperty("storeFile"))
                storePassword = legacyKeystoreProperties.getProperty("storePassword")
                keyAlias = legacyKeystoreProperties.getProperty("keyAlias")
                keyPassword = legacyKeystoreProperties.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
            isMinifyEnabled = false
        }
        release {
            isMinifyEnabled = false
            isShrinkResources = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (hasSigningInfo || legacyKeystoreProperties.isNotEmpty()) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        buildConfig = true
    }

    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }

    packaging {
        resources {
            excludes += setOf(
                "/META-INF/{AL2.0,LGPL2.1}",
                "/META-INF/DEPENDENCIES",
                "/META-INF/LICENSE*",
                "/META-INF/NOTICE*",
            )
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.activity:activity-ktx:1.12.4")
    implementation("androidx.webkit:webkit:1.17.1")
}