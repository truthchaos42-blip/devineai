pluginManagement {
  repositories {
    google {
      content {
        includeGroupByRegex("com\\.android.*")
        includeGroupByRegex("com\\.google.*")
        includeGroupByRegex("androidx.*")
      }
    }
    mavenCentral()
    gradlePluginPortal()
  }
}

plugins { id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0" }

dependencyResolutionManagement {
  repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
  repositories {
    google()
    mavenCentral()
  }
}

rootProject.name = "TraceShield"

include(":core-firewall")
include(":core-retrace")
include(":core-verifier")
include(":devinehelp-android")
include(":zero-phi-triage-app")

// Optional local sibling modules when opened inside a multi-project parent folder
listOf(
  "app",
  "shift-preceptor-android",
  "medpass-safety-lab",
  "chaos-eye-wear",
  "chaos-eye-watchface",
).forEach { dirName ->
  if (file("$dirName/build.gradle.kts").exists() || file("$dirName/build.gradle").exists()) {
    include(":$dirName")
  }
}
