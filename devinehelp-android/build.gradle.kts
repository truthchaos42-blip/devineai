import java.util.Properties

plugins {
  alias(libs.plugins.android.application)
}

layout.buildDirectory.set(file("${System.getProperty("user.home")}/.gradle-builds/devinehelp-android"))

val keystorePropsFile = file("keystore.properties")
val keystoreProps = Properties().apply {
  if (keystorePropsFile.exists()) {
    keystorePropsFile.inputStream().use { load(it) }
  }
}
val releaseStoreFilePath = keystoreProps.getProperty("storeFile")?.trim().orEmpty()
val hasValidReleaseKeystore = releaseStoreFilePath.isNotEmpty() && file(releaseStoreFilePath).isFile

android {
  namespace = "com.devinehelp.app"
  compileSdk { version = release(37) { minorApiLevel = 1 } }

  defaultConfig {
    applicationId = "com.devinehelp.app"
    minSdk = 26
    targetSdk = 37
    versionCode = 1
    versionName = "1.0.0"
  }

  signingConfigs {
    create("release") {
      if (hasValidReleaseKeystore) {
        storeFile = file(releaseStoreFilePath)
        storePassword = keystoreProps.getProperty("storePassword")
        keyAlias = keystoreProps.getProperty("keyAlias")
        keyPassword = keystoreProps.getProperty("keyPassword")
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
      if (hasValidReleaseKeystore) {
        signingConfig = signingConfigs.getByName("release")
      }
    }
  }

  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
  }
}

// Use Sync (not Copy) so stale Vite hashed bundles are pruned from assets/www on every build.
// Guarded with onlyIf so clean checkouts without dist/ never wipe pre-bundled offline assets.
val syncDevinehelpWebAssets = tasks.register<Sync>("syncDevinehelpWebAssets") {
  val distDir = rootProject.file("dist")
  onlyIf { distDir.isDirectory && distDir.resolve("index.html").isFile }
  from(distDir)
  into(layout.projectDirectory.dir("src/main/assets/www"))
}

tasks.named("preBuild") {
  dependsOn(syncDevinehelpWebAssets)
}

dependencies {
  implementation(project(":core-firewall"))
  implementation(project(":core-retrace"))
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.activity.compose)
  implementation(libs.kotlinx.coroutines.android)

  testImplementation(libs.junit)
  testImplementation(libs.kotlinx.coroutines.test)
}
