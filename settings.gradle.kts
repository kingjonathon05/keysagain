pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}
rootProject.name = "KeysAgain"

include(":app")
include(":wear")
include(":backend")
include(":core:model", ":core:designsystem", ":core:testing")
include(":core:songmatch")
include(":core:midi", ":core:audio", ":core:notation", ":core:scoring", ":core:content", ":core:data", ":core:update", ":core:remote")
include(":feature:learn", ":feature:coach", ":feature:importer", ":feature:progress")
