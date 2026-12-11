pluginManagement {
  repositories {
    google {
      content {
        includeGroupByRegex("com\\.android.*")
        includeGroupByRegex("com\\.google.*")
        includeGroupByRegex("androidx.*")
      }
    }
    maven { url = uri("https://maven-central.storage-download.googleapis.com/maven2/") }
    mavenCentral()
    gradlePluginPortal()
  }
}

plugins { id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0" }

dependencyResolutionManagement {
  repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
  repositories {
    google()
    // Google-hosted Maven Central mirror avoids transient 429 rate limits from repo.maven.apache.org.
    maven { url = uri("https://maven-central.storage-download.googleapis.com/maven2/") }
    mavenCentral()
    // JitPack is restricted to the groups only published there
    // (com.github.* and cz.adaptech tesseract4android) so it can never
    // shadow artifacts that should come from Google/Maven Central.
    maven {
      url = uri("https://jitpack.io")
      content {
        includeGroupByRegex("com\\.github\\..*")
        includeGroupByRegex("cz\\.adaptech(\\..*)?")
      }
    }
  }
}

rootProject.name = "Habib Advance Editor"

include(":app")
