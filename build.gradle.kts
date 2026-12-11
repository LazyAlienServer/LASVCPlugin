import org.jetbrains.gradle.ext.settings
import org.jetbrains.gradle.ext.taskTriggers
import java.io.OutputStream
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.HexFormat

plugins {
    kotlin("jvm") version "2.4.20"
    kotlin("kapt") version "2.4.20"
    id("com.gradleup.shadow") version "9.4.3"
    id("eclipse")
    id("org.jetbrains.gradle.plugin.idea-ext") version "1.4.1"
    id("xyz.jpenilla.run-velocity") version "3.0.2"
}

group = "com.LZAlien"
version = "1.0.0-activity.1"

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

val limboReference = layout.projectDirectory.file("ref/limboapi-1.1.27-SNAPSHOT.jar")
val stockProvider = sourceSets.create("stockProvider") {
    compileClasspath += sourceSets.main.get().output + sourceSets.main.get().compileClasspath +
        configurations.runtimeClasspath.get() + files(limboReference)
}
val verifyStockProviderInput = tasks.register("verifyStockProviderInput") {
    doLast {
        val jar = limboReference.asFile
        check(jar.isFile && HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(jar.readBytes())) ==
            "1011bd362a6e9c3de5e6a2d7f8e59065f2c6ee7c99d09318f8dd713e89e01a18") { "Missing or changed LimboAPI stock reference" }
    }
}
tasks.named("compileStockProviderKotlin") { dependsOn(verifyStockProviderInput, tasks.named("classes")) }
tasks.register<com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar>("stockProviderJar") {
    group = "build"
    description = "Build LASVCPlugin for official Velocity and the pinned LimboAPI"
    archiveClassifier.set("stock-all")
    from(sourceSets.main.get().output, stockProvider.output)
    configurations = listOf(project.configurations.runtimeClasspath.get())
    relocate("com.google.gson", "com.LZAlien.lASVCPlugin.libs.gson")
    mergeServiceFiles()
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
            val digest = MessageDigest.getInstance("SHA-256")
            DigestInputStream(path.inputStream(), digest).use { it.transferTo(OutputStream.nullOutputStream()) }
            check(HexFormat.of().formatHex(digest.digest()) == expected) { "Changed Paper observer input: $path" }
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
