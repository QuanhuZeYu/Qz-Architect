plugins {
    `java-library`
    `maven-publish`
}

group = "asia.quanhuzeyu.architect"
version = providers.gradleProperty("architectVersion").orElse(providers.provider {
    providers.exec {
        commandLine("git", "rev-parse", "--short=12", "HEAD")
    }.standardOutput.asText.get().trim()
}).get()

base { archivesName.set("core") }

java {
    toolchain.languageVersion.set(JavaLanguageVersion.of(25))
    withSourcesJar()
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.release.set(8)
}

tasks.withType<Jar>().configureEach {
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
    from(rootProject.file("LICENSE")) { into("META-INF") }
}

publishing {
    publications {
        create<MavenPublication>("core") {
            from(components["java"])
            artifactId = "core"
            pom {
                name.set("Qz-Architect Core")
                description.set("宿主独立的蓝图语义、流式作业与存储核心")
                licenses {
                    license {
                        name.set("MIT License")
                        url.set("https://opensource.org/license/mit/")
                    }
                }
            }
        }
    }
    repositories {
        maven {
            name = "Workspace"
            url = uri(providers.gradleProperty("architectPublicationRepository")
                .orElse(layout.buildDirectory.dir("maven").map { it.asFile.toURI().toString() }).get())
        }
    }
}

tasks.register("publishWorkspace") {
    group = "publishing"
    description = "将核心生产 Jar、源码和 POM 发布到明确的工作区 Maven 仓库"
    dependsOn("publishCorePublicationToWorkspaceRepository")
}
