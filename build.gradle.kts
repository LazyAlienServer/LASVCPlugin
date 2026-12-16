import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import org.jetbrains.gradle.ext.settings
import org.jetbrains.gradle.ext.taskTriggers
import java.io.File
import java.io.OutputStream
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.HexFormat
import java.util.jar.JarFile

plugins {
    kotlin("jvm") version "2.4.20"
    kotlin("kapt") version "2.4.20"
    id("com.gradleup.shadow") version "9.4.3"
    id("eclipse")
    id("org.jetbrains.gradle.plugin.idea-ext") version "1.4.1"
    id("xyz.jpenilla.run-velocity") version "3.0.2"
}

group = "com.LZAlien"
version = "1.1.0-rc.2"

// Use the same pinned release for compilation, annotation processing and local runs.
val velocityApiVersion = providers.gradleProperty("velocityVersion").get()

repositories {
    mavenCentral()
    maven("https://repo.papermc.io/repository/maven-public/") {
        name = "papermc-repo"
    }
}

dependencies {
    compileOnly("com.velocitypowered:velocity-api:$velocityApiVersion")
    implementation("com.google.code.gson:gson:2.14.0")
    kapt("com.velocitypowered:velocity-api:$velocityApiVersion")
    implementation("org.jetbrains.kotlin:kotlin-stdlib-jdk8")
    testImplementation(platform("org.junit:junit-bom:5.13.4"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
    testImplementation("com.velocitypowered:velocity-api:$velocityApiVersion")
}

val gatewayCli = "com.LZAlien.lASVCPlugin.delivery.GatewayConfigCli"
val gatewayTemplate = layout.projectDirectory.file("config/gateway.properties.example")
val stockInstructions = layout.projectDirectory.file("config/安装与更新.md")
val limboReference = layout.projectDirectory.file("ref/limboapi-1.1.27-SNAPSHOT.jar")
val limboSha256 = "1011bd362a6e9c3de5e6a2d7f8e59065f2c6ee7c99d09318f8dd713e89e01a18"

fun sha256(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    DigestInputStream(file.inputStream(), digest).use { it.transferTo(OutputStream.nullOutputStream()) }
    return HexFormat.of().formatHex(digest.digest())
}
val mainOutput = sourceSets.main.get().output
val stockProvider = sourceSets.create("stockProvider") {
    compileClasspath += mainOutput + sourceSets.main.get().compileClasspath +
        configurations.runtimeClasspath.get() + files(limboReference)
}
val verifyStockProviderInput = tasks.register("verifyStockProviderInput") {
    group = "verification"
    description = "Check the reviewed LimboAPI reference before compiling stock"
    doLast {
        val jar = limboReference.asFile
        check(jar.isFile) { "Missing ${jar.name} in ref/; see docs/zh-CN/development/build.md" }
        check(sha256(jar) == limboSha256) { "Changed LimboAPI stock reference: $jar" }
    }
}
tasks.named("compileStockProviderKotlin") { dependsOn(verifyStockProviderInput, tasks.named("classes")) }
val stockProviderJar = tasks.register<com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar>("stockProviderJar") {
    group = "build"
    description = "Build LASVCPlugin for official Velocity and the pinned LimboAPI"
    archiveClassifier.set("stock-all")
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
    from(mainOutput, stockProvider.output)
    from(gatewayTemplate)
    manifest.attributes("Main-Class" to gatewayCli)
    configurations = listOf(project.configurations.runtimeClasspath.get())
    relocate("com.google.gson", "com.LZAlien.lASVCPlugin.libs.gson")
    mergeServiceFiles()
}
val stockArchive = stockProviderJar.flatMap { it.archiveFile }
val verifyStockProviderJar = tasks.register("verifyStockProviderJar") {
    group = "verification"
    description = "Build and verify the stock deployment archive without starting Velocity"
    val pluginVersion = project.version.toString()
    val stockClasses = files(mainOutput.classesDirs, stockProvider.output.classesDirs)
    inputs.file(stockArchive)
    inputs.file(gatewayTemplate)
    inputs.files(stockClasses)
    inputs.property("version", pluginVersion)
    doLast {
        val pluginClass = "com.LZAlien.lASVCPlugin.LASVCPlugin"
        val providerClass = "com.LZAlien.lASVCPlugin.provider.stock.StockVelocityProvider"
        val providerService = "META-INF/services/com.LZAlien.lASVCPlugin.gateway.runtime.GatewayNativeProvider"
        val projectClasses = stockClasses.asFileTree.matching { include("**/*.class") }
        val allowedClasses = mutableSetOf<String>()
        projectClasses.visit { if (!isDirectory) allowedClasses.add(relativePath.pathString) }
        val libraryPackages = listOf(
            "kotlin/",
            "com/LZAlien/lASVCPlugin/libs/gson/",
            "com/google/errorprone/annotations/",
            "org/intellij/lang/annotations/",
            "org/jetbrains/annotations/",
        )
        JarFile(stockArchive.get().asFile).use { jar ->
            check(jar.manifest?.mainAttributes?.getValue("Main-Class") == gatewayCli) {
                "Stock archive must expose the offline gateway configuration CLI"
            }
            val files = jar.entries().asSequence().filterNot { it.isDirectory }.map { it.name }.toList()
            val entries = files.toSet()
            check(entries.size == files.size) { "Stock archive contains duplicate entries" }
            val template = jar.getEntry(gatewayTemplate.asFile.name)
            check(template != null && jar.getInputStream(template).use { it.readAllBytes() }
                .contentEquals(gatewayTemplate.asFile.readBytes())) { "Stock archive has no matching gateway config template" }
            check(files.filter { it.startsWith("META-INF/services/") } == listOf(providerService)) {
                "Stock archive must declare only the GatewayNativeProvider service"
            }
            val providers = jar.getInputStream(jar.getEntry(providerService)).bufferedReader().useLines { lines ->
                lines.map { it.substringBefore('#').trim() }.filter { it.isNotEmpty() }.toList()
            }
            check(providers == listOf(providerClass)) { "Expected exactly one stock gateway provider; found $providers" }
            for (className in listOf(pluginClass, providerClass, gatewayCli)) {
                check("${className.replace('.', '/')}.class" in entries) { "Missing stock class: $className" }
            }
            check("velocity-plugin.json" in entries) { "Missing Velocity plugin descriptor" }
            val descriptor = jar.getInputStream(jar.getEntry("velocity-plugin.json")).bufferedReader().use {
                JsonSlurper().parse(it) as Map<*, *>
            }
            check(descriptor["id"] == "lasvcplugin" && descriptor["main"] == pluginClass) {
                "Invalid Velocity plugin entry point"
            }
            check(descriptor["version"] == pluginVersion) { "Invalid Velocity plugin version: ${descriptor["version"]}" }
            check(descriptor["dependencies"] == listOf(mapOf("id" to "limboapi", "optional" to true))) {
                "Stock must use an external, optional runtime LimboAPI"
            }
            val foreignDescriptors = setOf("paper-plugin.yml", "plugin.yml")
            check(entries.none { it.substringAfterLast('/') in foreignDescriptors }) {
                "Stock archive must not contain another platform's plugin descriptor"
            }
            check(entries.none { it.endsWith(".jar", ignoreCase = true) }) {
                "Stock archive must not contain nested JARs"
            }
            val unexpected = files.filter { entry ->
                entry.endsWith(".class") && entry !in allowedClasses &&
                    entry != "META-INF/versions/9/module-info.class" && libraryPackages.none { entry.startsWith(it) }
            }
            check(unexpected.isEmpty()) { "Unexpected classes in stock archive: ${unexpected.take(10)}" }
        }
    }
}

val stockMetadata = tasks.register("stockMetadata") {
    val pluginVersion = project.version.toString()
    val metadata = layout.buildDirectory.dir("generated/stock-delivery")
    inputs.file(stockArchive)
    inputs.property("pluginVersion", pluginVersion)
    inputs.property("velocityVersion", velocityApiVersion)
    inputs.property("limboSha256", limboSha256)
    outputs.dir(metadata)
    doLast {
        val jar = stockArchive.get().asFile
        val digest = sha256(jar)
        val output = metadata.get().asFile
        output.mkdirs()
        output.resolve("${jar.name}.sha256").writeText("$digest  ${jar.name}\n")
        val version = mapOf(
            "schemaVersion" to 1,
            "pluginVersion" to pluginVersion,
            "minimumJava" to 25,
            "gatewayConfigFormat" to 1,
            "laslogCandidateVersion" to "0.1.0-rc.2",
            "artifact" to mapOf("filename" to jar.name, "sha256" to digest),
            "velocity" to mapOf("version" to velocityApiVersion, "build" to 22,
                "sha256" to "bff15036c6a43f0db66600ee405407aa71e95fbf05d692e35e8ab364c7c9083d"),
            "limboapi" to mapOf("filename" to limboReference.asFile.name, "modrinthVersionId" to "aVJOZwdS",
                "sha256" to limboSha256, "requiredForDefaultWaiting" to true),
        )
        output.resolve("version.json").writeText(JsonOutput.prettyPrint(JsonOutput.toJson(version)) + "\n")
    }
}

tasks.register<Sync>("stockDelivery") {
    group = "build"
    description = "Prepare the verified stock JAR, config template, checksum, metadata and operator instructions"
    dependsOn(verifyStockProviderJar)
    from(stockArchive, gatewayTemplate, stockInstructions, stockMetadata)
    into(layout.buildDirectory.dir("stock-delivery"))
}

// The stock-flow observer is a standalone Paper plugin, not part of either Velocity JAR.
val paperApi = layout.buildDirectory.file("stock-flow/paper-api/paper-api-26.2.build.92-stable.jar")
val viaVersion = layout.projectDirectory.file("ref/ViaVersion-5.11.1-SNAPSHOT.jar")
val paperObserver = sourceSets.create("paperObserver") {
    java.setSrcDirs(listOf("tools/stock-flow/paper-observer/java"))
    resources.setSrcDirs(listOf("tools/stock-flow/paper-observer/resources"))
    compileClasspath += sourceSets.main.get().compileClasspath + files(paperApi, viaVersion)
}
val verifyPaperObserverInputs = tasks.register("verifyPaperObserverInputs") {
    doLast {
        for ((path, expected) in listOf(
            paperApi.get().asFile to "31103ce20aec0e375e13c3b461ecd15e8fe0ce6b975986efc71064642453b241",
            viaVersion.asFile to "c40e43397d83de8a715e5763556cad7377b9efd94a1b2ea8ffce0fb46de4e15a"
        )) {
            check(path.isFile) { "Missing Paper observer input: $path (see docs/zh-CN/verification/laslog-integration.md)" }
            check(sha256(path) == expected) { "Changed Paper observer input: $path" }
        }
    }
}
tasks.named(paperObserver.compileJavaTaskName) { dependsOn(verifyPaperObserverInputs) }
tasks.named<ProcessResources>(paperObserver.processResourcesTaskName) {
    val pluginVersion = project.version.toString()
    inputs.property("version", pluginVersion)
    filesMatching("paper-plugin.yml") { expand("version" to pluginVersion) }
}
tasks.register<Jar>("paperObserverJar") {
    description = "Build the isolated stock-flow Paper join observer"
    group = "verification"
    archiveClassifier.set("paper-observer")
    from(paperObserver.output)
}

tasks {
    test {
        useJUnitPlatform()
    }
    shadowJar {
        relocate("com.google.gson", "com.LZAlien.lASVCPlugin.libs.gson")
    }
    runVelocity {
        // Configure the Velocity version for our task.
        // This is the only required configuration besides applying the plugin.
        // Your plugin's jar (or shadowJar if present) will be used automatically.
        velocityVersion(velocityApiVersion)
        javaLauncher.set(project.extensions.getByType<org.gradle.jvm.toolchain.JavaToolchainService>().launcherFor {
            languageVersion.set(JavaLanguageVersion.of(25))
        })
    }
}

val targetJavaVersion = 25
java {
    toolchain.languageVersion.set(JavaLanguageVersion.of(targetJavaVersion))
}
kotlin {
    jvmToolchain(targetJavaVersion)
}

val templateSource = file("src/main/templates")
val templateDest = layout.buildDirectory.dir("generated/sources/templates")
val generateTemplates = tasks.register<Copy>("generateTemplates") {
    val props = mapOf("version" to project.version)
    inputs.properties(props)

    from(templateSource)
    into(templateDest)
    expand(props)
}

sourceSets.main.configure { java.srcDir(generateTemplates.map { it.outputs }) }

project.idea.project.settings.taskTriggers.afterSync(generateTemplates)
project.eclipse.synchronizationTasks(generateTemplates)
