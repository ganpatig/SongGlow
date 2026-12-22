pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories { google(); mavenCentral() }
}
rootProject.name = "SongGlow"
include(":engine", ":packs")
// Making song packs needs no Android tools.
if (!providers.gradleProperty("packsOnly").isPresent) include(":app")
