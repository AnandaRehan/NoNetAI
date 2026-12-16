import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.google.devtools.ksp)
    alias(libs.plugins.roborazzi)
}

val requestedTaskNames = gradle.startParameter.taskNames.map { it.substringAfterLast(':') }
// Only packaging tasks need a complete release signing config. Release tests and lint
// should still work on a machine without signing secrets.
val isReleaseBuild = requestedTaskNames.any { name ->
    name.contains("Release", ignoreCase = true) &&
        listOf("assemble", "bundle", "package", "install", "publish")
            .any { prefix -> name.startsWith(prefix, ignoreCase = true) }
}
val isDebugBuild = requestedTaskNames.any { it.contains("Debug", ignoreCase = true) }

// Read local.properties directly so release signing can live there like the SDK path.
val localProps = Properties().apply {
    val localFile = rootProject.file("local.properties")
    if (localFile.exists()) {
        localFile.inputStream().use { load(it) }
    }
}

// Look up a secret without printing its value.
fun getSecret(key: String, name: String? = null): String? {
    val sourceAndValue = listOf(
        "envProvider" to providers.environmentVariable(key).orNull,
        "gradleProp" to providers.gradleProperty(key).orNull,
        "localProp" to localProps.getProperty(key),
    ).firstOrNull { !it.second.isNullOrBlank() }

    if (name != null) {
        val status = if (sourceAndValue != null) "ADA (${sourceAndValue.first})" else "TIDAK ADA"
        println("$name $key -> $status")
    }

    return sourceAndValue?.second
        ?.trim()
        ?.removeSurrounding("\"")
        ?.removeSurrounding("'")
        ?.takeIf { it.isNotBlank() }
}

// Release signing is read from environment variables (CI), user-level Gradle properties
// in ~/.gradle/gradle.properties, or local.properties (never commit signing secrets):
//   RELEASE_STORE_FILE, RELEASE_STORE_PASSWORD, RELEASE_KEY_ALIAS, RELEASE_KEY_PASSWORD
// All four are required for release packaging. Debug builds do not need them.
val signingKeys = listOf(
    "RELEASE_STORE_FILE",
    "RELEASE_STORE_PASSWORD",
    "RELEASE_KEY_ALIAS",
    "RELEASE_KEY_PASSWORD",
)

val releaseSigning: Map<String, String> = signingKeys.mapNotNull { name ->
    getSecret(name, if (!isDebugBuild) "[SIGNING] " else null)?.let { name to it }
}.toMap()

if (isReleaseBuild) {
    check(releaseSigning.size == signingKeys.size) {
        "Incomplete release signing config. Missing: ${signingKeys - releaseSigning.keys}"
    }
}

android {
    namespace = "com.ehan.nonetai"
    // Compose 1.12.x (BOM 2026.09.00) requires compileSdk 37.
    // targetSdk stays at 36, so runtime behavior is unchanged.
    compileSdk = 37

    defaultConfig {
        applicationId = "com.ehan.nonetai"
        // kmp-ai (llama.cpp) requires Android 8.0+.
        minSdk = 26
        targetSdk = 36
        versionCode = 4
        versionName = "1.3"

        manifestPlaceholders["appLabel"] = "NoNet AI"
    }

    signingConfigs {
        if (releaseSigning.size == signingKeys.size) {
            create("release") {
                storeFile = file(releaseSigning.getValue("RELEASE_STORE_FILE"))
                storePassword = releaseSigning.getValue("RELEASE_STORE_PASSWORD")
                keyAlias = releaseSigning.getValue("RELEASE_KEY_ALIAS")
                keyPassword = releaseSigning.getValue("RELEASE_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        debug {
            // Local debug builds get their own package so they do not replace an installed
            // NoNet AI. Use -PnoDebugSuffix to build a debug APK that can update the main app.
            if (!providers.gradleProperty("noDebugSuffix").isPresent) {
                applicationIdSuffix = ".debug"
                versionNameSuffix = "-debug"
                // Only the launcher label differs so both apps can be told apart.
                manifestPlaceholders["appLabel"] = "NoNet AI (Debug)"
            }
        }

        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = signingConfigs.findByName("release")
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    testOptions {
        unitTests {
            // Robolectric needs the merged manifest and resources.
            isIncludeAndroidResources = true
            all {
                // Robolectric downloads its android-all jars itself at test runtime,
                // outside Gradle's repositories. Maven Central rate-limits bursty CI
                // downloads with HTTP 429, so use Google's mirror of Maven Central.
                it.systemProperty(
                    "robolectric.dependency.repo.url",
                    "https://maven-central.storage-download.googleapis.com/maven2",
                )
                it.systemProperty("robolectric.dependency.repo.id", "mavenCentralMirror")
            }
        }
    }
}

roborazzi {
    // Screenshots are written here instead of build/outputs/roborazzi.
    // Recording on plain `testDebugUnitTest` is switched on in gradle.properties.
    outputDir.set(file("src/test/screenshots"))
}

tasks.withType<Test>().configureEach {
    // Gradle's default 512 MB test heap is tight for Robolectric + Compose.
    maxHeapSize = "2g"
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material.icons.extended)

    // Navigation & lifecycle
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)

    // Persistence
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)
    implementation(libs.androidx.datastore.preferences)

    // Coroutines & networking (model download only)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.okhttp)

    // On-device LLM runtimes: LiteRT-LM (.litertlm) and llama.cpp (.gguf)
    implementation(libs.litertlm.android)
    implementation(libs.kmpai.llm)

    // Offline document text extraction
    implementation(libs.pdfbox.android)

    // implementation(libs.androidx.compose.material.icons.core)

    // implementation(libs.androidx.media3.ui)
    // implementation(libs.androidx.media3.ui.compose)
    // implementation(libs.androidx.media3.ui.compose.material3)
    // implementation(libs.androidx.media3.exoplayer)

    debugImplementation(libs.androidx.compose.ui.tooling)
    // Registers ComponentActivity in the manifest so Compose tests can launch it.
    debugImplementation(libs.androidx.compose.ui.test.manifest)

    androidTestImplementation(libs.junit)
    androidTestImplementation(libs.androidx.test.ext.junit)

    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.junit)
    testImplementation(libs.androidx.test.ext.junit)
    testImplementation(libs.androidx.compose.ui.test.junit4)
    testImplementation(libs.robolectric)
    testImplementation(libs.roborazzi)
    testImplementation(libs.roborazzi.compose)
    testImplementation(libs.roborazzi.junit.rule)
}
