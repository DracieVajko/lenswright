import java.io.File
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    // Keep serialization plugin for @Serializable annotations
    id("org.jetbrains.kotlin.plugin.serialization") version "1.9.24"
}

android {
    // Code namespace (Kotlin packages, R class). Renamed from the old
    // eu.odysseus.diffusion in 0.8.0.
    namespace = "eu.dracievajko.lenswright"
    compileSdk = 34
    ndkVersion = "27.3.13750724"

    defaultConfig {
        // Deliberately NOT the namespace: keeping the old id means the new
        // APK installs as an update, so settings and downloaded models
        // survive. Changing it would look like a brand-new app.
        applicationId = "eu.odysseus.diffusion"
        minSdk = 29
        targetSdk = 34
        versionCode = 5
        versionName = "0.9.3"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk {
            abiFilters += listOf("arm64-v8a")
        }
        // Only complete translations are shipped. The other values-xx folders
        // cover a part of the app and would mix two languages on one screen.
        resourceConfigurations += listOf("en", "sk")
    }

    buildFeatures {
        buildConfig = true
    }

    // Release signing is optional. When keystore.properties (or the matching
    // env vars) is absent the release variant is signed with the debug key so
    // `assembleRelease` still produces an installable APK for side-loading.
    // `java` resolves to the java extension here, so use the imported Properties.
    val keystoreProps = Properties().apply {
        val f = rootProject.file("keystore.properties")
        if (f.exists()) f.inputStream().use { load(it) }
    }
    val releaseStoreFile = (keystoreProps.getProperty("storeFile")
        ?: System.getenv("LENSWRIGHT_KEYSTORE_FILE"))?.takeIf { it.isNotBlank() }?.let(::file)
    val hasReleaseKey = releaseStoreFile != null && releaseStoreFile.exists()

    signingConfigs {
        if (hasReleaseKey) {
            create("release") {
                storeFile = releaseStoreFile
                storePassword = keystoreProps.getProperty("storePassword")
                    ?: System.getenv("LENSWRIGHT_KEYSTORE_PASSWORD")
                keyAlias = keystoreProps.getProperty("keyAlias")
                    ?: System.getenv("LENSWRIGHT_KEY_ALIAS")
                keyPassword = keystoreProps.getProperty("keyPassword")
                    ?: System.getenv("LENSWRIGHT_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            // R8 currently fails on the Ktor + Netty + ONNX Runtime + Gson
            // combination (com.android.build.gradle.internal.tasks.R8Task
            // "Compilation failed to complete") and there is no ProGuard
            // config covering those libraries yet. Shipping an installable,
            // un-minified APK is better than shipping a build that does not
            // exist; re-enable once proguard-rules.pro covers the stack and
            // the result has been smoke-tested on a device.
            isMinifyEnabled = false
            isShrinkResources = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = if (hasReleaseKey) {
                signingConfigs.getByName("release")
            } else {
                // A published APK must never fall back to the debug key: phones would refuse the update.
                check(!project.hasProperty("requireReleaseKey")) { "the release keystore is missing" }
                logger.warn("lenswright: no release keystore, signing release with the debug key")
                versionNameSuffix = "-dev"
                signingConfigs.getByName("debug")
            }
        }
        debug {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
        // litertlm-android 0.19.0 ships kotlin-stdlib/kotlin-reflect 2.4.0 whose
        // metadata is newer than this 1.9.24 compiler accepts by default; the
        // same flag is required by Google's own sample (litert-samples
        // receipt_to_json, which uses it with a 2.3.0 compiler).
        freeCompilerArgs = freeCompilerArgs + listOf("-Xskip-metadata-version-check")
    }
    val lwCleanBase = (project.findProperty("lwCleanBase") as String?)?.toBoolean() ?: false

    // The shared parity allowlist is the single source of truth; copy it into
    // assets at build time instead of committing a second copy.
    val syncParityAllowlist by tasks.registering(Copy::class) {
        from(rootProject.file("../shared/parity/allowlist.json"))
        into(layout.projectDirectory.dir("src/main/assets"))
        rename { "parity_allowlist.json" }
    }
    tasks.named("preBuild") { dependsOn(syncParityAllowlist) }
    packaging {
        resources {
            excludes += setOf("**/*.bin", "**/*.param", "**/*.gguf", "META-INF/INDEX.LIST", "META-INF/io.netty.versions.properties", "META-INF/DEPENDENCIES")
        }
        // The optional FFmpeg CLI runs as a real file from nativeLibraryDir,
        // so native libraries must be extracted instead of loaded from the APK.
        jniLibs {
            useLegacyPackaging = true
            // The static sherpa-onnx AAR also carries x86 onnxruntime copies;
            // this app ships arm64-v8a only, so drop the other ABIs.
            excludes += setOf("lib/x86/**", "lib/x86_64/**", "lib/armeabi-v7a/**")
            // Clean base APK: do not bundle engines fetched/built into the
            // developer's local jniLibs. They are optional RuntimePackManager
            // downloads selected by the runtime catalog instead.
            if (lwCleanBase) {
                excludes += setOf(
                    "**/libsd.so", "**/libffmpeg.so", "**/libllamomni.so",
                    "**/liblwllama.so", "**/liblw_native.so",
                )
            }
        }
    }

    sourceSets {
        getByName("main") {
            // Prebuilt ncnn shared lib (gitignored; see tools/fetch_ncnn.ps1).
            jniLibs.srcDir("src/main/cpp/third_party/ncnn-jni")
        }
    }

    testOptions.unitTests {
        isIncludeAndroidResources = true
        all {
            it.maxHeapSize = "1536m"
            // -PscreenshotDir=<folder> saves a picture of every screen.
            (project.findProperty("screenshotDir") as String?)?.let { dir -> it.systemProperty("screenshotDir", dir) }
        }
    }

    lint {
        abortOnError = true
        // Partial translations stay in the repository but are not shipped; see resourceConfigurations.
        checkDependencies = false
    }

    val ndkPresent = findNdkDir() != null
    if (ndkPresent) {
        externalNativeBuild {
            cmake {
                path = file("src/main/cpp/CMakeLists.txt")
                version = "3.22.1"
            }
        }
    } else {
        logger.warn("odysseus: NDK not found → Kotlin-only build (libwhisper.so will not be in the APK, audio uses the stub)")
    }
}

fun findNdkDir(): File? {
    val explicit = System.getenv("ANDROID_NDK_HOME")?.let(::file)
    if (explicit != null && explicit.isDirectory) return explicit
    val props = Properties()
    rootProject.file("local.properties").takeIf { it.exists() }?.inputStream()?.use { props.load(it) }
    val sdkRoot = (props.getProperty("sdk.dir") as String?)?.let(::file)
        ?: System.getenv("ANDROID_HOME")?.let(::file)
        ?: System.getenv("ANDROID_SDK_ROOT")?.let(::file)
    val ndkRoot = sdkRoot?.resolve("ndk") ?: return null
    return ndkRoot.listFiles()?.firstOrNull { it.isDirectory }?.takeIf { it.resolve("build/cmake/android.toolchain.cmake").exists() }
        ?: ndkRoot.listFiles()?.firstOrNull { it.isDirectory }
}


dependencies {
    val ktor = "2.3.13"
    implementation("io.ktor:ktor-server-core:$ktor")
    implementation("io.ktor:ktor-server-cio:$ktor")
    implementation("io.ktor:ktor-server-content-negotiation:$ktor")
    implementation("io.ktor:ktor-server-status-pages:$ktor")
implementation("io.ktor:ktor-server-websockets:$ktor")
    // Use Gson for JSON parsing to avoid kotlinx.serialization version conflicts
    implementation("io.ktor:ktor-serialization-gson:$ktor")
    implementation("io.ktor:ktor-client-core:$ktor")
    implementation("io.ktor:ktor-client-okhttp:$ktor")
    implementation("io.ktor:ktor-client-websockets:$ktor")
    implementation("com.google.code.gson:gson:2.10.1")
    // Keep kotlinx-serialization for @Serializable annotations (needed for data classes)
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.5.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.7.0")
    implementation("com.google.android.material:material:1.12.0")
    // Background scheduling for folder-transcription tasks (15 min floor).
    implementation("androidx.work:work-runtime-ktx:2.9.1")
    // SAF tree traversal for user-picked recording folders.
    implementation("androidx.documentfile:documentfile:1.0.1")

    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.20.0")
    // Neural TTS + voice cloning (sherpa-onnx static runtime; no libonnxruntime conflict).
    implementation(files("libs/sherpa-onnx-2.0.4.aar"))
    // tar.bz2 extraction for sherpa-onnx TTS model archives.
    implementation("org.apache.commons:commons-compress:1.27.1")
    // SmolVLM native runtime (llama.cpp + libmtmd) in its own CMake project
    implementation(project(":smolvlm"))
    // OCR: Xiaomi-OCR-0 through LiteRT-LM (Kotlin API + liblitertlm_jni.so,
    // arm64-v8a, minSdk 24). Brings kotlin-stdlib/reflect 2.4.0 via its POM.
    implementation("com.google.ai.edge.litertlm:litertlm-android:0.19.0")
    // EXIF orientation for OCR input photos (litertlm applies none itself).
    implementation("androidx.exifinterface:exifinterface:1.4.1")
    // Gemini Nano via ML Kit GenAI API (on-device summarization, cleanup, rewrite)
    // Optional: works on Pixel 8+, Samsung S24+, Xiaomi, Motorola with NPU support.
    // Falls back gracefully on unsupported devices (summarize returns 503).
    implementation("com.google.mlkit:genai-prompt:1.0.0-beta5")
    // Text-layer extraction for PDF attachments in the local chat.
    implementation("com.tom-roush:pdfbox-android:2.0.27.0")
    // OCR fallback for screenshot/photo attachments in the local chat.
    implementation("com.google.mlkit:text-recognition:16.0.1")

    // Security constraints: transitive versions with known advisories.
    // Guava arrives through Ktor/coroutines, BouncyCastle through pdfbox-android.
    constraints {
        implementation("org.apache.commons:commons-lang3") {
            version { strictly("3.18.0") }
            because("CVE-2025-48924: uncontrolled recursion")
        }
        implementation("com.google.guava:guava:33.7.2-android")
        // 1.87: bcutil 1.85 duplicated IANAObjectIdentifiers with bcprov -> dex clash.
        implementation("org.bouncycastle:bcprov-jdk15to18:1.87")
        implementation("org.bouncycastle:bcpkix-jdk15to18:1.87")
    }

    // JVM unit tests (Task 5: LiveCapture.awaitPending drain contract).
    testImplementation("junit:junit:4.13.2")
    // Runs the real screens on the PC: crash, layout and accessibility checks, and the pictures for the docs.
    testImplementation("org.robolectric:robolectric:4.13")

    // On-device smoke tests (Espresso + ActivityScenario).
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test:rules:1.6.1")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.6.1")
    // Android's org.json is a stub in local JVM tests; use the real implementation.
    testImplementation("org.json:json:20240303")

    // ONNX Runtime GenAI: NOT used. The artifact com.microsoft.onnxruntime:onnxruntime-genai:0.4.0
    // is not published on Maven Central or Google Maven. SmolVlmOnnxEngine.kt only has
    // commented-out TODO references to the GenAI API; actual VLM work uses LiteRT-LM
    // and ML Kit GenAI instead. Kept as a commented placeholder for future integration.
    // implementation("com.microsoft.onnxruntime:onnxruntime-genai:0.4.0")
}