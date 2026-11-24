import org.jetbrains.gradle.ext.settings
import org.jetbrains.gradle.ext.taskTriggers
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
version = "1.0-SNAPSHOT"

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

// Optional exact-provider distribution. The stock main build never compiles against proxy internals.
val nativeProxy = providers.gradleProperty("lasNativeProxyJar")
val nativeProviderP = sourceSets.create("nativeProviderP") {
    java.srcDir("src/w08LoginAdapter/java")
    compileClasspath = files(nativeProxy.orNull ?: "build/missing-native-provider.jar",
        "ref/limboapi-1.1.27-SNAPSHOT.jar", sourceSets.main.get().output, configurations.runtimeClasspath)
}
val verifyNativeProviderInputs = tasks.register("verifyNativeProviderInputs") {
    doLast {
        check(nativeProxy.isPresent) { "Supply -PlasNativeProxyJar=<reviewed-native-cutover-proxy.jar>" }
        for ((path, expected) in listOf(file(nativeProxy.get()) to "07240726db4cd6bc4b84b8588fda9aa437e5bf7c2bf38f0f7c2d3dbbfd58208e",
            file("ref/limboapi-1.1.27-SNAPSHOT.jar") to "1011bd362a6e9c3de5e6a2d7f8e59065f2c6ee7c99d09318f8dd713e89e01a18")) {
            check(path.isFile && HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(path.readBytes())) == expected) { "Native provider input mismatch" }
        }
    }
}
tasks.named(nativeProviderP.compileJavaTaskName) { dependsOn(verifyNativeProviderInputs, tasks.named("classes")) }
tasks.register<com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar>("nativeProviderPJar") {
    group = "build"
    description = "Build configurable LASLOG entry for the native cutover candidate"
    dependsOn(verifyNativeProviderInputs)
    archiveClassifier.set("native-cutover-all")
    from(sourceSets.main.get().output, nativeProviderP.output)
    configurations = listOf(project.configurations.runtimeClasspath.get())
    relocate("com.google.gson", "com.LZAlien.lASVCPlugin.libs.gson")
    mergeServiceFiles()
}

// Throwaway W08 evidence plugin: never included in either production plugin JAR.
val w08Probe = sourceSets.create("w08Probe") {
    compileClasspath += sourceSets.main.get().compileClasspath
}
sourceSets.test {
    compileClasspath += w08Probe.output
    runtimeClasspath += w08Probe.output
}
val w08ProbeJar = tasks.register<com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar>("w08ProbeJar") {
    description = "Build the isolated, synthetic-only W08 observation plugin"
    group = "verification"
    archiveClassifier.set("w08-probe")
    from(w08Probe.output)
    configurations = listOf(project.configurations.runtimeClasspath.get())
    relocate("com.google.gson", "com.LZAlien.lASVCPlugin.w08.libs.gson")
}

// Explicit bytecode-level verification of user-provided references; outside normal test/runtime.
val w08RefTest = sourceSets.create("w08RefTest")
configurations[w08RefTest.implementationConfigurationName].extendsFrom(configurations.testImplementation.get())
configurations[w08RefTest.runtimeOnlyConfigurationName].extendsFrom(configurations.testRuntimeOnly.get())
tasks.register<Test>("verifyW08RefArtifacts") {
    description = "Verify the fixed Rememberme reference JAR against disposable event fixtures"
    group = "verification"
    testClassesDirs = w08RefTest.output.classesDirs
    classpath = w08RefTest.runtimeClasspath
    inputs.file(layout.projectDirectory.file("ref/Rememberme-1.1.jar"))
    systemProperty("las.w08.ref.dir", layout.projectDirectory.dir("ref").asFile.absolutePath)
    useJUnitPlatform()
}

val w08LimboProbe = sourceSets.create("w08LimboProbe") {
    compileClasspath += sourceSets.main.get().compileClasspath + w08Probe.output + files("ref/limboapi-1.1.27-SNAPSHOT.jar")
}
tasks.register<Jar>("w08LimboProbeJar") {
    description = "Build a separate synthetic Limbo enter/release observer using the supplied API"
    group = "verification"
    archiveClassifier.set("w08-limbo-probe")
    from(w08LimboProbe.output)
    doFirst {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(file("ref/limboapi-1.1.27-SNAPSHOT.jar").readBytes())
        check(HexFormat.of().formatHex(digest) == "1011bd362a6e9c3de5e6a2d7f8e59065f2c6ee7c99d09318f8dd713e89e01a18") {
            "Unexpected LimboAPI reference artifact"
        }
    }
}

val w08PaperProbe = sourceSets.create("w08PaperProbe") {
    compileClasspath += sourceSets.main.get().compileClasspath
    compileClasspath += files("ref/ViaVersion-5.11.1-SNAPSHOT.jar")
    compileClasspath += fileTree(layout.projectDirectory.dir("build/w08-probe/paper-api")) { include("*.jar") }
}
tasks.register<Jar>("w08PaperProbeJar") {
    description = "Build a disposable Paper ViaProtocol observation plugin"
    group = "verification"
    archiveClassifier.set("w08-paper-probe")
    from(w08PaperProbe.output)
    doFirst {
        val actual = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
            .digest(file("ref/ViaVersion-5.11.1-SNAPSHOT.jar").readBytes()))
        check(actual == "c40e43397d83de8a715e5763556cad7377b9efd94a1b2ea8ffce0fb46de4e15a")
        val api = file("build/w08-probe/paper-api/paper-api-26.2.build.92-stable.jar")
        check(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(api.readBytes())) ==
            "31103ce20aec0e375e13c3b461ecd15e8fe0ce6b975986efc71064642453b241")
    }
}

val w08PaperGatewayProbe = sourceSets.create("w08PaperGatewayProbe") {
    compileClasspath += sourceSets.main.get().compileClasspath
}
tasks.register<Jar>("w08PaperGatewayProbeJar") {
    description = "Build the isolated Paper-path gateway fixture; not LASLOG admission"
    group = "verification"
    archiveClassifier.set("w08-paper-gateway-probe")
    from(w08PaperGatewayProbe.output)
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
