val mainClassName = "io.github.apple050620312.lightcone.benchmark.loadgen.Main"

dependencies {
    "testImplementation"(platform("org.junit:junit-bom:6.0.1"))
    "testImplementation"("org.junit.jupiter:junit-jupiter")
    "testRuntimeOnly"("org.junit.platform:junit-platform-launcher")
}

tasks.named<Jar>("jar") {
    manifest {
        attributes("Main-Class" to mainClassName, "Implementation-Version" to project.version)
    }
}

tasks.named<Test>("test") {
    useJUnitPlatform { excludeTags("soak") }
}

// 100 個 bot 連線 60 秒並記錄資源用量，花的時間長，不放進一般測試
tasks.register<Test>("soakTest") {
    group = "verification"
    description = "100 個 bot 對假伺服器連線 60 秒"
    val testSources = project.the<SourceSetContainer>()["test"]
    testClassesDirs = testSources.output.classesDirs
    classpath = testSources.runtimeClasspath
    useJUnitPlatform { includeTags("soak") }
    testLogging.showStandardStreams = true
    outputs.upToDateWhen { false }
}
