import com.gtnewhorizons.retrofuturagradle.mcp.ReobfuscatedJar

plugins {
    id("com.gtnewhorizons.gtnhconvention")
}

version = "0.1.0"
extra["modVersion"] = version.toString()

repositories {
    maven("https://nexus.gtnewhorizons.com/repository/public/") {
        name = "GTNH Maven"
        content {
            includeGroup("com.github.GTNewHorizons")
            includeGroup("thaumcraft")
        }
    }
}

dependencies {
    compileOnly("com.github.GTNewHorizons:NotEnoughItems:2.8.176-GTNH:dev") { isTransitive = false }
    compileOnly("com.github.GTNewHorizons:CodeChickenCore:1.4.24:dev") { isTransitive = false }
    compileOnly("com.github.GTNewHorizons:GT5-Unofficial:5.09.54.277:dev") { isTransitive = false }
    compileOnly("com.github.GTNewHorizons:GTNHLib:0.11.58:dev") { isTransitive = false }
    compileOnly("com.github.GTNewHorizons:nei-custom-diagram:1.8.38:dev") { isTransitive = false }
    compileOnly("thaumcraft:Thaumcraft:1.7.10-4.2.3.5:dev") { isTransitive = false }
    compileOnly("com.github.GTNewHorizons:ForestryMC:4.11.42:api") { isTransitive = false }
    compileOnly("com.github.GTNewHorizons:StructureLib:1.4.47:dev") { isTransitive = false }
    compileOnly("com.github.GTNewHorizons:BlockRenderer6343:1.4.25:dev") { isTransitive = false }
    compileOnly("com.github.GTNewHorizons:ModularUI2:2.3.97-1.7.10:dev") { isTransitive = false }

    testImplementation("org.junit.jupiter:junit-jupiter:5.14.2")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:1.14.2")
}

// Optional mod APIs are needed by focused capture tests, never bundled into the exporter.
configurations.testImplementation {
    extendsFrom(configurations.compileOnly.get())
}

// Forge 1.7.10 scans every class in the archive, even multi-release entries.
val shadedApi = tasks.named<Jar>("shadeDowngradedApi") {
    archiveClassifier.set("dev-multirelease")
    destinationDirectory.set(layout.buildDirectory.dir("intermediates"))
}
val forgeDevJar = tasks.register<Jar>("forgeDevJar") {
    archiveClassifier.set("dev")
    from(shadedApi.flatMap { it.archiveFile }.map { zipTree(it) })
    exclude("META-INF/MANIFEST.MF", "META-INF/versions/**", "**/module-info.class")
}
val forgeReobfJar = tasks.named<ReobfuscatedJar>("reobfJar") {
    inputJar.set(forgeDevJar.flatMap { it.archiveFile })
}
extra["publishableDevJar"] = forgeDevJar

extensions.configure<com.diffplug.gradle.spotless.SpotlessExtension> {
    kotlin { clearSteps() }
    scala { clearSteps() }
}

tasks.test {
    useJUnitPlatform()
    workingDir(layout.buildDirectory.get().asFile)
    val compiledTests = tasks.named<JavaCompile>("compileTestJava").flatMap { it.destinationDirectory }
    val compiledMain = tasks.named<JavaCompile>("compileJava").flatMap { it.destinationDirectory }
    testClassesDirs = files(compiledTests)
    classpath = files(compiledTests, compiledMain) + sourceSets.test.get().runtimeClasspath
    javaLauncher.set(javaToolchains.launcherFor {
        languageVersion.set(JavaLanguageVersion.of(25))
    })
    providers.systemProperty("neonei.reobfJar").orNull?.let {
        val archive = file(it)
        mustRunAfter(forgeReobfJar)
        inputs.file(archive)
        systemProperty("neonei.reobfJar", archive.absolutePath)
    }
}
