dependencies {
    "compileOnly"("io.papermc.paper:paper-api:26.3.build.277-stable")

    "testImplementation"("com.google.code.gson:gson:2.14.0")
    "testImplementation"(platform("org.junit:junit-bom:6.0.1"))
    "testImplementation"("org.junit.jupiter:junit-jupiter")
    "testRuntimeOnly"("org.junit.platform:junit-platform-launcher")
}

tasks.named<ProcessResources>("processResources") {
    // 放在區塊裡，設定快取才能序列化
    val pluginVersion = "0.1.0"
    inputs.property("pluginVersion", pluginVersion)
    filesMatching("plugin.yml") {
        expand("version" to pluginVersion)
    }
}

tasks.named<Test>("test") {
    val contract = rootProject.layout.projectDirectory.dir("contract")
    val output = layout.buildDirectory.dir("contract-check")
    inputs.dir(contract)
    outputs.dir(output)
    systemProperty("bench.contractDir", contract.asFile.path)
    systemProperty("bench.checkDir", output.get().asFile.path)
    maxHeapSize = "512m"
}
