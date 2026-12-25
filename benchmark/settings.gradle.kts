plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

rootProject.name = "lightcone-benchmark"

// 只納入已經存在的模組，各模組可以分開開發
for (name in listOf("bench-scenario", "bench-metrics", "bench-load", "loadgen")) {
    if (file("$name/build.gradle.kts").exists()) {
        include(name)
    }
}
