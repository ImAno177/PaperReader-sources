pluginManagement {
    repositories {
        google()
        maven(providers.gradleProperty("paperreader.mavenCentralMirror").get()) {
            name = "MavenCentralMirror"
        }
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        maven(providers.gradleProperty("paperreader.mavenCentralMirror").get()) {
            name = "MavenCentralMirror"
        }
        mavenCentral()
    }
}

rootProject.name = "PaperReader-sources"
val sdkPath = providers.gradleProperty("paperReaderSdkPath")
    .orElse("PaperReader")
    .get()
val sdkDir = file(sdkPath)
if (sdkDir.resolve("extension-api").isDirectory) {
    includeBuild(sdkDir) { dependencySubstitution { substitute(module("dev.paperreader:extension-api")).using(project(":extension-api")) } }
}
include(":source-common", ":source-semanticscholar", ":source-crossref", ":source-arxiv", ":source-europepmc", ":source-openalex", ":source-dblp", ":source-openreview", ":source-inspire")
include(":samples:source", ":samples:theme")
