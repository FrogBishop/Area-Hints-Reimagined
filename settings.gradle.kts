pluginManagement {
    repositories {
        maven("https://maven.fabricmc.net/")
        maven("https://maven.kikugie.dev/releases")
        mavenCentral()
        gradlePluginPortal()
    }
    resolutionStrategy.eachPlugin {
        when (requested.id.id) {
            "dev.kikugie.stonecutter" -> if (requested.version != null) useModule("dev.kikugie:stonecutter:${requested.version}")
            "net.fabricmc.fabric-loom" -> useModule("net.fabricmc:fabric-loom:${requested.version}")
        }
    }
}

plugins {
    id("dev.kikugie.stonecutter") version "0.9.8"
}

rootProject.name = "area-hints-reimagined"
val minecraftVersions = providers.gradleProperty("minecraftVersions").get().split(',').map(String::trim)
require(minecraftVersions.distinct().size == minecraftVersions.size &&
        minecraftVersions.all { it.matches(Regex("[0-9][0-9A-Za-z.-]*")) }) {
    "minecraftVersions must contain distinct Minecraft version IDs"
}
stonecutter {
    create(rootProject) {
        minecraftVersions.forEach { version(it) }
        vcsVersion = "26.3"
    }
}
