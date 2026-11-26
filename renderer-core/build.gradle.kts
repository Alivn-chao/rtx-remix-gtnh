plugins {
    `java-library`
}

java.toolchain.languageVersion.set(JavaLanguageVersion.of(21))

repositories {
    if (System.getenv("GITHUB_ACTIONS") != "true") {
        maven("https://maven.aliyun.com/repository/central")
    }
    mavenCentral()
}

sourceSets {
    main {
        java.setSrcDirs(listOf("src", rootProject.file("rtxremix-java/src")))
    }
    test {
        java.setSrcDirs(listOf("test"))
    }
}

dependencies {
    compileOnly("org.joml:joml:1.10.8")
    testImplementation("org.joml:joml:1.10.8")
    testImplementation(platform("org.junit:junit-bom:5.9.2"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.withType<JavaCompile>().configureEach {
    options.release.set(17)
}

tasks.test {
    useJUnitPlatform()
}
