pluginManagement {
    repositories {
        gradlePluginPortal()
        maven("https://repo.papermc.io/repository/maven-public/")
    }
}

plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

rootProject.name = "lightcone"

for (name in listOf("lightcone-api", "lightcone-server")) {
    include(name)
    file(name).mkdirs()
}

gradle.lifecycle.beforeProject {
    val mcVersion = providers.gradleProperty("mcVersion").get().trim()
    val channel = providers.gradleProperty("channel").get().trim()
    // LightCone 自己的版本，沒有指定 BUILD_NUMBER 時用 0。外掛從 getBukkitVersion() 看到的是 gradle.properties 的 paperBuild
    val buildNumber = providers.environmentVariable("BUILD_NUMBER").orNull?.trim()?.toInt() ?: 0
    version = "$mcVersion.build.$buildNumber-${channel.lowercase()}"
}
