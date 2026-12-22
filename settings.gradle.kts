pluginManagement {
    repositories {
        gradlePluginPortal()
        maven("https://repo.papermc.io/repository/maven-public/")
    }
}

plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

rootProject.name = "endrod"

for (name in listOf("endrod-api", "endrod-server")) {
    include(name)
    file(name).mkdirs()
}

gradle.lifecycle.beforeProject {
    val mcVersion = providers.gradleProperty("mcVersion").get().trim()
    val channel = providers.gradleProperty("channel").get().trim()
    // 外掛會解析這個版本字串，格式要和官方版本相同；沒有指定 BUILD_NUMBER 時用 0
    val buildNumber = providers.environmentVariable("BUILD_NUMBER").orNull?.trim()?.toInt() ?: 0
    version = "$mcVersion.build.$buildNumber-${channel.lowercase()}"
}
