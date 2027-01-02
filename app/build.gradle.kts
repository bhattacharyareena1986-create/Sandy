import java.util.Properties
import org.gradle.api.tasks.testing.logging.TestExceptionFormat
import org.gradle.api.tasks.testing.logging.TestLogEvent


plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.kotlin.compose)
  alias(libs.plugins.google.devtools.ksp)
  alias(libs.plugins.secrets)
}

val googleServicesCandidates = listOf(
  file("google-services.json"),
  file("src/debug/google-services.json"),
  file("src/release/google-services.json"),
  file("src/main/google-services.json")
)
val hasValidGoogleServicesJson = googleServicesCandidates.any { candidate ->
  candidate.isFile && candidate.length() > 2L &&
    candidate.readText().trim().let { it.startsWith("{") && it.endsWith("}") }
}
if (hasValidGoogleServicesJson) {
  apply(plugin = libs.plugins.google.services.get().pluginId)
} else {
  logger.warn("Sandy OS Build: google-services.json not found or empty — skipping com.google.gms.google-services plugin so debug APK builds cleanly without Firebase config.")
}

android {
  namespace = "com.example"
  compileSdk { version = release(36) { minorApiLevel = 1 } }

  defaultConfig {
    applicationId = "com.sandyos.supermixed.app"
    minSdk = 24
    targetSdk = 36
    versionCode = 1
    versionName = "1.0"

    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

    val localProperties = Properties()
    val localFile = rootProject.file("local.properties")
    if (localFile.exists()) {
      localProperties.load(localFile.inputStream())
    }
    fun getSecret(name: String): String {
      val value = System.getenv(name) ?: localProperties.getProperty(name) ?: ""
      return "\"$value\""
    }

    buildConfigField("String", "GEMINI_API_KEY", getSecret("GEMINI_API_KEY"))
    buildConfigField("String", "OPENROUTER_API_KEY", getSecret("OPENROUTER_API_KEY"))
    buildConfigField("String", "NVIDIA_API_KEY", getSecret("NVIDIA_API_KEY"))
    buildConfigField("String", "GROQ_API_KEY", getSecret("GROQ_API_KEY"))
    buildConfigField("String", "MISTRAL_API_KEY", getSecret("MISTRAL_API_KEY"))
    buildConfigField("String", "CEREBRAS_API_KEY", getSecret("CEREBRAS_API_KEY"))
    val manualWebClientId = System.getenv("MANUAL_GOOGLE_WEB_CLIENT_ID")?.takeIf { it.isNotBlank() }
      ?: localProperties.getProperty("MANUAL_GOOGLE_WEB_CLIENT_ID")?.takeIf { it.isNotBlank() }
      ?: "348151557212-rai2b6c3dpa938mg8e37knoogk3mb27d.apps.googleusercontent.com"
    buildConfigField("String", "MANUAL_GOOGLE_WEB_CLIENT_ID", "\"$manualWebClientId\"")
    val defaultSmartGatewayUrl = System.getenv("DEFAULT_SMART_GATEWAY_URL")?.takeIf { it.isNotBlank() }
      ?: localProperties.getProperty("DEFAULT_SMART_GATEWAY_URL")?.takeIf { it.isNotBlank() }
      ?: "https://sandy.bhattacharyareena1986.workers.dev"
    buildConfigField("String", "DEFAULT_SMART_GATEWAY_URL", "\"$defaultSmartGatewayUrl\"")
  }

  // Do not remove or modify these signingConfigs. They are necessary for building, installing,
  // and updating Android apps in AI Studio.
  signingConfigs {
    create("release") {
      val keystorePath = System.getenv("KEYSTORE_PATH") ?: "${rootDir}/my-upload-key.jks"
      storeFile = file(keystorePath)
      storePassword = System.getenv("STORE_PASSWORD")
      keyAlias = "upload"
      keyPassword = System.getenv("KEY_PASSWORD")
    }
    create("debugConfig") {
      storeFile = file("${rootDir}/debug.keystore")
      storePassword = "android"
      keyAlias = "androiddebugkey"
      keyPassword = "android"
    }
  }

  buildTypes {
    release {
      isCrunchPngs = false
      isMinifyEnabled = true
      isShrinkResources = true
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
      // Do not remove or modify this signingConfig assignment. It is necessary for Android apps in
      // AI Studio.
      signingConfig = signingConfigs.getByName("release")
    }
    debug {
      // Do not remove or modify this signingConfig assignment. It is necessary for Android apps in
      // AI Studio.
      signingConfig = signingConfigs.getByName("debugConfig")
    }
  }
  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
  }
  buildFeatures {
    compose = true
    buildConfig = true
  }
  testOptions {
    unitTests {
      isIncludeAndroidResources = true
      isReturnDefaultValues = true
      all {
        it.maxHeapSize = "2048m"
        it.maxParallelForks = 1
        it.forkEvery = 20
      }
    }
  }
  dependenciesInfo {
    includeInApk = false
    includeInBundle = true
  }
  packaging {
    jniLibs {
      useLegacyPackaging = false
    }
  }
}

tasks.withType(Test::class.java).configureEach {
  testLogging {
    events(TestLogEvent.FAILED, TestLogEvent.SKIPPED)
    exceptionFormat = TestExceptionFormat.FULL
    showExceptions = true
    showCauses = true
    showStackTraces = true
    showStandardStreams = false
  }
}

configurations.configureEach {
  exclude(group = "org.tensorflow", module = "tensorflow-lite")
  exclude(group = "org.tensorflow", module = "tensorflow-lite-api")
  exclude(group = "org.tensorflow", module = "tensorflow-lite-support")
  exclude(group = "org.tensorflow", module = "tensorflow-lite-metadata")
}

// Configure the Secrets Gradle Plugin to use .env and .env.example files
// to match the convention used in Web projects.
secrets {
  propertiesFileName = ".env"
  defaultPropertiesFileName = ".env.example"
  ignoreList.add("FIREBASE_APPCHECK_DEBUG_TOKEN")
}

// Some unused dependencies are commented out below instead of being removed.
// This makes it easy to add them back in the future if needed.
dependencies {
  implementation(platform(libs.androidx.compose.bom))
  implementation(platform(libs.firebase.bom))
  // implementation(libs.accompanist.permissions)
  implementation(libs.androidx.activity.compose)
  implementation(libs.androidx.camera.camera2)
  implementation(libs.androidx.camera.core)
  implementation(libs.androidx.camera.lifecycle)
  implementation(libs.androidx.camera.view)
  implementation(libs.androidx.compose.material.icons.core)
  implementation(libs.androidx.compose.material.icons.extended)
  implementation(libs.androidx.compose.material3)
  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.compose.ui.graphics)
  implementation(libs.androidx.compose.ui.tooling.preview)
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.datastore.preferences)
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.lifecycle.runtime.ktx)
  implementation(libs.androidx.lifecycle.viewmodel.compose)
  implementation(libs.androidx.navigation.compose)
  implementation(libs.androidx.room.ktx)
  implementation(libs.androidx.room.runtime)
  implementation(libs.androidx.work.runtime.ktx)
  implementation(libs.coil.compose)
  implementation(libs.androidx.media3.exoplayer)
  implementation(libs.androidx.media3.ui)
  implementation(libs.androidx.media3.transformer)
  implementation(libs.androidx.media3.effect)
  implementation(libs.androidx.media3.effect.lottie)
  implementation(libs.androidx.media3.inspector)
  implementation(libs.androidx.media3.inspector.frame)
  implementation(libs.androidx.media3.common)
  implementation(libs.airbnb.lottie)
  implementation(libs.play.services.mlkit.subject.segmentation)
  implementation(libs.converter.moshi)
  implementation(libs.firebase.ai)
  implementation(libs.firebase.firestore)

  // Uncomment ALL FOUR of the following dependencies together to use Firebase Auth and Google
  // Sign-In via Credential Manager:
  implementation(libs.firebase.auth)
  implementation(libs.androidx.credentials)
  implementation(libs.androidx.credentials.play.services)
  implementation(libs.googleid)
  implementation(libs.firebase.appcheck.recaptcha)
  debugImplementation(libs.firebase.appcheck.debug)
  implementation(libs.kotlinx.coroutines.android)
  implementation(libs.kotlinx.coroutines.core)
  implementation(libs.logging.interceptor)
  implementation(libs.moshi.kotlin)
  implementation(libs.okhttp)
  implementation(libs.litert)
  implementation(libs.litert.api)
  implementation(libs.litert.gpu)
  // implementation(libs.litert.support)
  // implementation(libs.litert.metadata)
  // implementation(libs.play.services.location)
  implementation(libs.retrofit)
  testImplementation(libs.androidx.compose.ui.test.junit4)
  testImplementation(libs.androidx.core)
  testImplementation(libs.androidx.junit)
  testImplementation(libs.androidx.work.testing)
  testImplementation(libs.junit)
  testImplementation(libs.kotlinx.coroutines.test)
  testImplementation(libs.okhttp.mockwebserver)
  testImplementation(libs.robolectric)
  androidTestImplementation(platform(libs.androidx.compose.bom))
  androidTestImplementation(libs.androidx.compose.ui.test.junit4)
  androidTestImplementation(libs.androidx.espresso.core)
  androidTestImplementation(libs.androidx.junit)
  androidTestImplementation(libs.androidx.runner)
  debugImplementation(libs.androidx.compose.ui.test.manifest)
  debugImplementation(libs.androidx.compose.ui.tooling)
  "ksp"(libs.androidx.room.compiler)
  "ksp"(libs.moshi.kotlin.codegen)
}
