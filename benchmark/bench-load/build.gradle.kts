dependencies {
    "compileOnly"("io.papermc.paper:paper-api:26.3.build.277-stable")

    "testImplementation"("io.papermc.paper:paper-api:26.3.build.277-stable")
    "testImplementation"(platform("org.junit:junit-bom:6.0.1"))
    "testImplementation"("org.junit.jupiter:junit-jupiter")
    "testRuntimeOnly"("org.junit.platform:junit-platform-launcher")
}
