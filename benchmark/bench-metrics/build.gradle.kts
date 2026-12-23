dependencies {
    "compileOnly"("io.papermc.paper:paper-api:26.3.build.277-stable")

    "testImplementation"("com.google.code.gson:gson:2.14.0")
    "testImplementation"(platform("org.junit:junit-bom:6.0.1"))
    "testImplementation"("org.junit.jupiter:junit-jupiter")
    "testRuntimeOnly"("org.junit.platform:junit-platform-launcher")
}

tasks.named<ProcessResources>("processResources") {
    val pluginVersion = "0.1.0"
    inputs.property("pluginVersion", pluginVersion)
    filesMatching("plugin.yml") {
        expand("version" to pluginVersion)
    }
}

tasks.named<Test>("test") {
    val contract = rootProject.layout.projectDirectory.dir("contract")
    inputs.dir(contract.dir("examples"))
    inputs.dir(contract.dir("metrics-cases"))
    systemProperty("bench.contractDir", contract.asFile.path)
    systemProperty("bench.replayDir", layout.buildDirectory.dir("contract-check").get().asFile.path)
    outputs.dir(layout.buildDirectory.dir("contract-check"))
    maxHeapSize = "512m"
    testLogging.showStandardStreams = true
}

// 量測熱路徑每次記錄的時間與配置量，結果寫在 README
tasks.register<JavaExec>("hotPathCost") {
    group = "verification"
    description = "量測熱路徑每次記錄的成本"
    val testSources = project.the<SourceSetContainer>()["test"]
    classpath = testSources.runtimeClasspath
    jvmArgs("-Dstdout.encoding=UTF-8")
    mainClass = "io.github.apple050620312.lightcone.benchmark.metrics.HotPathCost"
    javaLauncher = project.the<JavaToolchainService>().launcherFor(project.the<JavaPluginExtension>().toolchain)
    maxHeapSize = "512m"
}
