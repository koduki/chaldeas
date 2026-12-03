pluginManagement {
    val ngjDir = providers.gradleProperty("ngjDir").orNull ?: System.getenv("NGJ_DIR")
    if (!ngjDir.isNullOrBlank() && file(ngjDir).isDirectory) {
        includeBuild(ngjDir)
    }
    repositories {
        mavenLocal()
        gradlePluginPortal()
        mavenCentral()
    }
}

val ngjDir = providers.gradleProperty("ngjDir").orNull ?: System.getenv("NGJ_DIR")
if (!ngjDir.isNullOrBlank() && file(ngjDir).isDirectory) {
    includeBuild(ngjDir)
}

rootProject.name = "chaldeas"

include(
    "host-adapters",
    "core",
    "server"
)
