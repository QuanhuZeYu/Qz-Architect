
plugins {
    id("com.github.ElytraServers.elytra-conventions") version("v1.1.2")
    id("com.gtnewhorizons.gtnhconvention")
}

// 桌面入口只借用本仓生产输出；运行依赖独立装配，不继承 Forge/Minecraft classpath。
val desktop by sourceSets.creating {
    compileClasspath += sourceSets.main.get().output
    runtimeClasspath += sourceSets.main.get().output
}
val desktopUilibVersion = providers.gradleProperty("uilibVersion").get()
dependencies {
    add(desktop.implementationConfigurationName, "asia.quanhuzeyu.uilib:desktop:$desktopUilibVersion")
}
tasks.named<JavaCompile>(desktop.compileJavaTaskName) {
    javaCompiler.set(javaToolchains.compilerFor { languageVersion.set(JavaLanguageVersion.of(21)) })
    options.release.set(21)
}
// 普通 Mod 检查只遍历生产 source set；桌面预览按需编译、检查，不加入 build 的工具链与依赖解析路径。
val modChecks = sourceSets.matching { it.name != desktop.name }
extensions.configure<org.gradle.api.plugins.quality.CheckstyleExtension> {
    setSourceSets(modChecks)
}
tasks.register("desktopCheck") {
    group = "verification"
    description = "编译并检查建筑师桌面预览"
    dependsOn(desktop.classesTaskName, "checkstyleDesktop")
}
fun architectDesktopTask(name: String) = tasks.register<JavaExec>(name) {
    group = "application"
    description = "打开 Architect 桌面广场：位置圆盘、实例工作面与共享设置"
    classpath = desktop.runtimeClasspath
    mainClass.set("club.heiqi.qz_architect.client.ui.ArchitectDesktop")
    javaLauncher.set(javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(21)) })
    jvmArgs("-Dfile.encoding=UTF-8", "-Xmx1g")
    val directory = layout.buildDirectory.dir("architect-desktop").get().asFile
    workingDir(directory)
    doFirst { directory.mkdirs() }
}
architectDesktopTask("desktopGallery")
architectDesktopTask("runArchitectDesktop")
