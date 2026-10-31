plugins {
    id("com.github.ElytraServers.elytra-conventions") version("v1.1.2")
    id("com.gtnewhorizons.gtnhconvention")
}

// 桌面入口复用本仓生产输出，运行依赖按独立 source set 装配。
val desktop by sourceSets.creating {
    compileClasspath += sourceSets.main.get().output
    runtimeClasspath += sourceSets.main.get().output
}
val desktopUilibVersion = providers.gradleProperty("uilibVersion").get()
dependencies {
    add(desktop.implementationConfigurationName, "asia.quanhuzeyu.uilib:desktop:$desktopUilibVersion")
    add(
        desktop.implementationConfigurationName,
        "asia.quanhuzeyu.uilib:minecraft-host:${findProperty("uilibHostVersion") ?: desktopUilibVersion}:development-java8"
    ) {
        isTransitive = false
    }
}
tasks.named<JavaCompile>(desktop.compileJavaTaskName) {
    javaCompiler.set(javaToolchains.compilerFor {
        languageVersion.set(JavaLanguageVersion.of(21))
    })
    options.release.set(21)
}
// Mod 构建检查生产 source set，desktopCheck 按需编译和检查桌面预览。
val modChecks = sourceSets.matching { it.name != desktop.name }
extensions.configure<org.gradle.api.plugins.quality.CheckstyleExtension> {
    setSourceSets(modChecks)
}
tasks.register("desktopCheck") {
    group = "verification"
    description = "编译并检查建筑师桌面预览"
    dependsOn(desktop.classesTaskName, "checkstyleDesktop")
}
tasks.register<JavaExec>("desktopGallery") {
    group = "application"
    description = "打开 Architect 桌面广场：位置圆盘、实例工作面与共享设置"
    classpath = desktop.runtimeClasspath
    mainClass.set("club.heiqi.qz_architect.client.ui.ArchitectDesktop")
    javaLauncher.set(javaToolchains.launcherFor {
        languageVersion.set(JavaLanguageVersion.of(21))
    })
    jvmArgs("-Dfile.encoding=UTF-8", "-Xmx1g")
    val directory = layout.buildDirectory.dir("architect-desktop").get().asFile
    workingDir(directory)
    doFirst { directory.mkdirs() }
}
