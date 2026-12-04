pluginManagement {
    val yameDir = providers.gradleProperty("yameDir").orNull
        ?: System.getenv("YAME_DIR")
        ?: providers.gradleProperty("ngjDir").orNull
        ?: System.getenv("NGJ_DIR")
    if (!yameDir.isNullOrBlank() && file(yameDir).isDirectory) {
        includeBuild(yameDir)
    }
    repositories {
        mavenLocal()
        gradlePluginPortal()
        mavenCentral()
    }
}

val yameDir = providers.gradleProperty("yameDir").orNull
    ?: System.getenv("YAME_DIR")
    ?: providers.gradleProperty("ngjDir").orNull
    ?: System.getenv("NGJ_DIR")
if (!yameDir.isNullOrBlank() && file(yameDir).isDirectory) {
    includeBuild(yameDir)
}

rootProject.name = "chaldeas"

include(
    "host-adapters",
    "core",
    "server"
)
