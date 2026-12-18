import java.net.URI

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.vixion"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.vixion"
        minSdk = 28 // StrongBox keystore + CameraX 60 fps analysis floor
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
        // OpenCV and ONNX Runtime ship all ABIs; keep the APK to real-device + emulator targets.
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
    }

    buildTypes {
        debug {
            // Lets the debug build talk to a LAN / emulator backend over http.
            manifestPlaceholders["cleartextTraffic"] = "true"
            // Developer LAN default, editable in the app at runtime. Override per network without editing files:
            //   gradlew assembleDebug -PvixionVerifierUrl=http://<laptop-ip>:8011   (scripts/serve-lan.ps1 prints it)
            val verifierUrl = providers.gradleProperty("vixionVerifierUrl").getOrElse("http://10.165.159.142:8011")
            buildConfigField("String", "DEFAULT_BASE_URL", "\"$verifierUrl\"")
            // Depth veto preset, on by default (needs the ONNX model: gradlew downloadDepthModel). Geometry-only build:
            //   gradlew assembleDebug -PvixionDepthVeto=false
            val depthVeto = providers.gradleProperty("vixionDepthVeto").getOrElse("true").toBoolean()
            buildConfigField("boolean", "DEPTH_VETO", depthVeto.toString())
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            manifestPlaceholders["cleartextTraffic"] = "false"
            buildConfigField("String", "DEFAULT_BASE_URL", "\"\"") // release has no built-in verifier: it must be configured
            buildConfigField("boolean", "DEPTH_VETO", "false")
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true // BuildConfig.DEBUG gates developer-only capture labels
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    androidResources { noCompress += "onnx" }

    packaging { jniLibs.useLegacyPackaging = false }

    testOptions {
        unitTests.isReturnDefaultValues = true
        // Golden files in ../contracts are shared with backend-verifier and feasibility-spike tests.
        // Rewrite them from Kotlin only after an intended format change: gradlew testDebugUnitTest -PregenerateContracts=true
        unitTests.all { test ->
            val contracts = rootProject.projectDir.resolve("../contracts").canonicalFile
            test.inputs.dir(contracts)
            test.systemProperty("vixion.contracts", contracts.path)
            test.systemProperty("vixion.regenerateContracts", providers.gradleProperty("regenerateContracts").getOrElse("false"))
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        allWarningsAsErrors.set(true)
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    debugImplementation(libs.androidx.compose.ui.tooling)

    implementation(libs.androidx.camera.core)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)
    implementation(libs.androidx.camera.video)

    implementation(libs.onnxruntime.android)
    implementation(libs.opencv)

    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}

// Depth Anything V2 Small (Apache-2.0), ONNX export by onnx-community. ~100 MB, so it is never committed.
// Run once:  gradlew downloadDepthModel   -> app/src/main/assets/depth_anything_v2_small.onnx
tasks.register("downloadDepthModel") {
    group = "vixion"
    description = "Downloads the Depth Anything V2 Small ONNX model into the app assets."
    val target = layout.projectDirectory.file("src/main/assets/depth_anything_v2_small.onnx").asFile
    val source = "https://huggingface.co/onnx-community/depth-anything-v2-small/resolve/main/onnx/model.onnx"
    outputs.file(target)
    onlyIf { !target.exists() }
    doLast {
        target.parentFile.mkdirs()
        URI(source).toURL().openStream().use { input -> target.outputStream().use(input::copyTo) }
    }
}
