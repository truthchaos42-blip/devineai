import java.util.Properties
import org.gradle.api.GradleException

plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.kotlin.compose)
  alias(libs.plugins.google.devtools.ksp)
}

val customBuildDir = System.getenv("ZERO_PHI_BUILD_DIR")?.takeIf { it.isNotBlank() }
  ?: "${System.getProperty("user.home")}/.gradle-builds/zero-phi-triage-app"
layout.buildDirectory.set(file(customBuildDir))

val keystorePropsFile = file("keystore.properties")
val keystoreProps = Properties().apply {
  if (keystorePropsFile.exists()) {
    keystorePropsFile.inputStream().use { load(it) }
  }
}

fun resolveSigningProp(propKey: String, envKey: String): String =
  (findProperty(propKey) as? String)?.trim()?.takeIf { it.isNotEmpty() }
    ?: System.getenv(envKey)?.trim()?.takeIf { it.isNotEmpty() }
    ?: keystoreProps.getProperty(propKey)?.trim().orEmpty()

val releaseStoreFilePath = resolveSigningProp("storeFile", "RELEASE_STORE_FILE")
val releaseStorePassword = resolveSigningProp("storePassword", "RELEASE_STORE_PASSWORD")
val releaseKeyAlias = resolveSigningProp("keyAlias", "RELEASE_KEY_ALIAS")
val releaseKeyPassword = resolveSigningProp("keyPassword", "RELEASE_KEY_PASSWORD")
val hasValidReleaseKeystore = releaseStoreFilePath.isNotEmpty() &&
  file(releaseStoreFilePath).isFile &&
  releaseStorePassword.isNotEmpty() &&
  releaseKeyAlias.isNotEmpty() &&
  releaseKeyPassword.isNotEmpty()

android {
  namespace = "com.devineai.zerophitriage"
  compileSdk { version = release(37) { minorApiLevel = 1 } }

  defaultConfig {
    applicationId = "com.devineai.zerophitriage"
    minSdk = 26
    targetSdk = 37
    versionCode = 2
    versionName = "1.1.0"

    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
  }

  signingConfigs {
    create("release") {
      if (hasValidReleaseKeystore) {
        storeFile = file(releaseStoreFilePath)
        storePassword = releaseStorePassword
        keyAlias = releaseKeyAlias
        keyPassword = releaseKeyPassword
      }
    }
  }

  buildTypes {
    release {
      isMinifyEnabled = true
      isShrinkResources = true
      proguardFiles(
        getDefaultProguardFile("proguard-android-optimize.txt"),
        "proguard-rules.pro"
      )
      // Security gate: NEVER fall back to universal debug keystore for release APKs.
      signingConfig = signingConfigs.getByName("release")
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

  sourceSets {
    getByName("test").assets.directories.add("$projectDir/schemas")
    getByName("androidTest").assets.directories.add("$projectDir/schemas")
  }

  testOptions {
    unitTests {
      isIncludeAndroidResources = true
      isReturnDefaultValues = true
    }
  }
}

abstract class ValidateReleaseSigningTask : org.gradle.api.DefaultTask() {
  @get:org.gradle.api.tasks.Input
  abstract val keystoreConfigured: org.gradle.api.provider.Property<Boolean>

  @org.gradle.api.tasks.TaskAction
  fun verify() {
    if (!keystoreConfigured.get()) {
      throw GradleException(
        "Refusing to package release APK without a valid release keystore. " +
          "Provide zero-phi-triage-app/keystore.properties or RELEASE_STORE_FILE / " +
          "RELEASE_STORE_PASSWORD / RELEASE_KEY_ALIAS / RELEASE_KEY_PASSWORD env vars. " +
          "Debug-key fallback is permanently disabled for clinical builds."
      )
    }
  }
}

val validateReleaseSigning = tasks.register<ValidateReleaseSigningTask>("validateReleaseSigning") {
  keystoreConfigured.set(hasValidReleaseKeystore)
}

tasks.matching { it.name == "packageRelease" || it.name == "bundleRelease" }.configureEach {
  dependsOn(validateReleaseSigning)
}

ksp {
  arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
  implementation(project(":core-firewall"))
  implementation(project(":core-retrace"))
  implementation(project(":core-verifier"))

  val composeBom = platform(libs.androidx.compose.bom)
  implementation(composeBom)

  implementation(libs.androidx.activity.compose)
  implementation(libs.androidx.compose.material.icons.core)
  implementation(libs.androidx.compose.material.icons.extended)
  implementation(libs.androidx.compose.material3)
  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.compose.ui.graphics)
  implementation(libs.androidx.compose.ui.tooling.preview)
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.lifecycle.runtime.ktx)
  implementation(libs.androidx.lifecycle.viewmodel.compose)
  implementation(libs.kotlinx.coroutines.android)

  // Direct on-device ML Kit GenAI (AICore Binder IPC, zero Firebase cloud surface, zero INTERNET permission)
  implementation(libs.mlkit.genai.common)
  implementation(libs.mlkit.genai.decision)
  implementation(libs.mlkit.genai.prompt)
  implementation(libs.mlkit.genai.schema)
  ksp(libs.mlkit.genai.schema.compiler)

  // Encrypted Room v3 audit & latency persistence (SQLCipher + Android Keystore AES-256-GCM wrapped key) + DataStore
  implementation(libs.androidx.datastore.preferences)
  implementation(libs.androidx.room.runtime)
  implementation(libs.androidx.room.ktx)
  implementation(libs.androidx.sqlite.ktx)
  implementation(libs.sqlcipher.android)
  ksp(libs.androidx.room.compiler)

  implementation(libs.play.services.wearable)

  testImplementation(libs.junit)
  testImplementation(libs.kotlinx.coroutines.test)
  testImplementation(libs.robolectric)
  testImplementation(libs.androidx.core)
  testImplementation(libs.androidx.room.testing)

  debugImplementation(libs.androidx.compose.ui.tooling)
}
