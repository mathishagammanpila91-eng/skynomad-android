import java.security.MessageDigest
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Release key: local.properties -> skynomad.signing=<path to signing.properties>, or the
// SKYNOMAD_SIGNING environment variable (GitHub Actions). Both live outside the repository.
val signingFile = Properties().apply {
    rootProject.file("local.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
}.getProperty("skynomad.signing") ?: System.getenv("SKYNOMAD_SIGNING")
val signingProps = signingFile?.let { path -> Properties().apply { file(path).inputStream().use { load(it) } } }

// The on-phone voice (Piper, US English, female, trained on the public-domain LJ Speech recordings).
// It is fetched at build time, checked, and put inside the app, so the repository stays small.
val piperName = "vits-piper-en_US-ljspeech-medium-int8"
val piperArchive = layout.buildDirectory.file("piper/$piperName.tar.bz2")
val piperAssets = layout.buildDirectory.dir("piper/assets")
val fetchPiper by tasks.registering {
    val out = piperArchive
    val url = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/$piperName.tar.bz2"
    val wanted = "24dc3bd77dd48c291e52c297878d3437c9492f245d823d7f6a06c4bbb67f4b6b"
    outputs.file(out)
    doLast {
        val file = out.get().asFile.apply { parentFile.mkdirs() }
        uri(url).toURL().openStream().use { input -> file.outputStream().use { input.copyTo(it) } }
        val got = MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }
        check(got == wanted) { "The Piper voice download doesn't match: $got" }
    }
}
val unpackPiper by tasks.registering(Sync::class) {
    dependsOn(fetchPiper)
    from(tarTree(resources.bzip2(piperArchive.get().asFile))) {
        // English is all this voice reads.
        include("*/*.onnx", "*/tokens.txt", "*/espeak-ng-data/en_dict", "*/espeak-ng-data/phon*",
            "*/espeak-ng-data/intonations", "*/espeak-ng-data/lang/gmw/en*", "*/espeak-ng-data/voices/**")
        eachFile { relativePath = RelativePath(true, "piper", *relativePath.segments.drop(1).toTypedArray()) }
        includeEmptyDirs = false
    }
    into(piperAssets)
}
tasks.named("preBuild") { dependsOn(unpackPiper) }

// Two small English listening models, fetched the same way: one spots "Hey Skynomad",
// the other shows words while they are being spoken. Both run on the phone only.
fun listeningModel(task: String, release: String, name: String, sha: String, folder: String, files: List<String>) {
    val archive = layout.buildDirectory.file("models/$name.tar.bz2")
    val fetch = tasks.register("fetch$task") {
        outputs.file(archive)
        doLast {
            val file = archive.get().asFile.apply { parentFile.mkdirs() }
            uri("https://github.com/k2-fsa/sherpa-onnx/releases/download/$release/$name.tar.bz2").toURL().openStream()
                .use { input -> file.outputStream().use { input.copyTo(it) } }
            val got = MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }
            check(got == sha) { "The $name download doesn't match: $got" }
        }
    }
    val out = layout.buildDirectory.dir("models/$folder-assets")
    val unpack = tasks.register("unpack$task", Sync::class) {
        dependsOn(fetch)
        from(tarTree(resources.bzip2(archive.get().asFile))) {
            include(files.map { "*/$it" })
            eachFile { relativePath = RelativePath(true, folder, relativePath.lastName) }
            includeEmptyDirs = false
        }
        into(out)
    }
    tasks.named("preBuild") { dependsOn(unpack) }
    android.sourceSets["main"].assets.srcDir(out)
}


android {
    sourceSets["main"].assets.srcDir(piperAssets)
    namespace = "com.skydive.assistant"
    compileSdk = 35
    buildToolsVersion = "35.0.0"

    defaultConfig {
        applicationId = "com.skydive.assistant"
        minSdk = 26
        targetSdk = 35
        versionCode = 12
        versionName = "1.7.3"

        // The on-phone model runtime is large: ship it for real phones only.
        ndk { abiFilters += "arm64-v8a" }

        vectorDrawables {
            useSupportLibrary = true
        }
    }

    signingConfigs {
        if (signingProps != null) create("release") {
            storeFile = file(signingProps.getProperty("storeFile"))
            storePassword = signingProps.getProperty("storePassword")
            keyAlias = signingProps.getProperty("keyAlias")
            keyPassword = signingProps.getProperty("storePassword")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = signingConfigs.getByName(if (signingProps != null) "release" else "debug")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        debug {
            isDebuggable = true
            // Debug builds also run on the x86 emulator used for testing.
            ndk { abiFilters += "x86_64" }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

listeningModel(
    "WakeWord", "kws-models", "sherpa-onnx-kws-zipformer-gigaspeech-3.3M-2024-01-01",
    "f170013b4716e41b62b9bfd809687c207cef798ef9bc6534d524e17af9b6561a", "kws",
    listOf("encoder-epoch-12-avg-2-chunk-16-left-64.int8.onnx", "decoder-epoch-12-avg-2-chunk-16-left-64.onnx",
        "joiner-epoch-12-avg-2-chunk-16-left-64.int8.onnx", "tokens.txt")
)
listeningModel(
    "LiveWords", "asr-models", "sherpa-onnx-streaming-zipformer-en-20M-2023-02-17",
    "9c559283e8498d3fe95913c79ca1cb454bb26281ac2b102b41306c7d752765d9", "live",
    listOf("encoder-epoch-99-avg-1.int8.onnx", "decoder-epoch-99-avg-1.onnx", "joiner-epoch-99-avg-1.int8.onnx", "tokens.txt")
)

// Lint in this build plugin crashes on the Kotlin version the on-phone model needs. Turn back on after a plugin upgrade.
android { lint { checkReleaseBuilds = false } }

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.6")
    implementation("androidx.activity:activity-compose:1.9.2")

    implementation(platform("androidx.compose:compose-bom:2024.09.02"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.google.ai.edge.litertlm:litertlm-android:0.19.1")
    implementation("com.github.k2-fsa.sherpa-onnx:sherpa-onnx:v2.0.4")

    debugImplementation("androidx.compose.ui:ui-tooling")
    testImplementation("junit:junit:4.13.2")
    // Android's own org.json is an empty stub in unit tests.
    testImplementation("org.json:json:20240303")
}
