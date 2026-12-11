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

rootProject.name = "Chatbot Academy"

include(":app")
include(":devinehelp-android")
include(":shift-preceptor-android")
include(":medpass-safety-lab")
include(":core-firewall")
include(":core-retrace")
include(":core-verifier")
include(":zero-phi-triage-app")
include(":chaos-eye-wear")
include(":chaos-eye-watchface")
