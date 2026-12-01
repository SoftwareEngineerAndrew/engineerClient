import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.util.zip.ZipFile

// Fabric Loom is only on Fabric's maven, so it is loaded here rather than through a settings file.
buildscript {
    repositories { maven("https://maven.fabricmc.net/"); mavenCentral(); gradlePluginPortal() }
    dependencies { classpath("net.fabricmc:fabric-loom:1.16-SNAPSHOT") }
}

plugins {
    kotlin("jvm") version "2.4.20"
    kotlin("plugin.compose") version "2.4.20"
}

apply(plugin = "net.fabricmc.fabric-loom")

group = "com.engineerclient"
// The release workflow sets EC_VERSION (2026.10.8+abc1234); local builds (ec-build) use GITHUB_REF_NAME.
version = providers.environmentVariable("EC_VERSION").orElse(providers.environmentVariable("GITHUB_REF_NAME").map { it.removePrefix("v") }).getOrElse("dev")

base {
    archivesName.set("engineerclient")
}

// Code in src/ (package folders without the com/engineerclient root), resources in src/resources/.
sourceSets.main {
    java.setSrcDirs(listOf("src"))
    kotlin.setSrcDirs(listOf("src"))
    resources.setSrcDirs(listOf("src/resources"))
}

// A few headless tests in test/ (same flat layout as src/): the wire formats other players' games read, the config
// migration and the update check. Run only by CI (release.yml), never as part of a local build.
sourceSets.test {
    java.setSrcDirs(listOf("test"))
    kotlin.setSrcDirs(listOf("test"))
    resources.setSrcDirs(listOf("test/resources"))
}

repositories {
    mavenCentral()
    google()
    maven("https://jitpack.io") { content { includeGroup("com.github.stivais") } }
    maven("https://maven.terraformersmc.com/") { content { includeGroup("com.terraformersmc") } }
    maven("https://api.modrinth.com/maven") { content { includeGroup("maven.modrinth") } }
    maven("https://repo.hypixel.net/repository/Hypixel/") { content { includeGroup("net.hypixel") } }
}

val bundled: Configuration by configurations.creating
configurations.implementation { extendsFrom(bundled) }

dependencies {
    "minecraft"("com.mojang:minecraft:26.3")
    implementation("net.fabricmc:fabric-loader:0.19.5")
    implementation("net.fabricmc:fabric-language-kotlin:1.14.1+kotlin.2.4.20")
    implementation("net.fabricmc.fabric-api:fabric-api:0.162.0+26.3")

    // xz (LZMA2) for ADR recordings: about half the size of gzip. Pure Java, shipped inside
    // the mod jar.
    implementation("org.tukaani:xz:1.10")
    "include"("org.tukaani:xz:1.10")

    // Hypixel Mod API (MIT): the Fabric mod ships inside the jar and nests net.hypixel:mod-api itself.
    implementation("net.hypixel:mod-api:1.0.2")
    implementation("maven.modrinth:hypixel-mod-api:1.0.2+build.1+mc26.1")
    "include"("maven.modrinth:hypixel-mod-api:1.0.2+build.1+mc26.1")

    // Odin's code lives in src/odin (BSD 3-Clause); these are its own dependencies.
    implementation("com.github.stivais:Commodore:1.0.1")
    "include"("com.github.stivais:Commodore:1.0.1")
    bundled("androidx.compose.runtime:runtime-desktop:1.10.0") {
        exclude("org.jetbrains.kotlin")
        exclude("org.jetbrains.kotlinx", "kotlinx-coroutines-core")
        exclude("org.jetbrains.kotlinx", "kotlinx-coroutines-core-jvm")
    }
    compileOnly("com.terraformersmc:modmenu:21.0.0-beta.1")
    compileOnly("maven.modrinth:iris:1.11.5+26.3-fabric")

    testImplementation(kotlin("test"))
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

configurations.named("include") {
    dependencies.addAllLater(provider {
        bundled.resolvedConfiguration.resolvedArtifacts.map { project.dependencies.create(it.moduleVersion.id.toString()) }
    })
}

extensions.configure<net.fabricmc.loom.api.LoomGradleExtensionAPI>("loom") {
    accessWidenerPath.set(file("src/resources/adm.accesswidener"))
}

// The same jar without the Devgineer Client (com.devgineerclient): what players who don't develop the mod download.
val noDevModJson = layout.buildDirectory.file("nodev/fabric.mod.json")
val noDevMeta by tasks.registering {
    // From the built jar: Loom only adds the nested jars ("jars") to its fabric.mod.json there.
    val full = tasks.named<Jar>("jar")
    dependsOn(full)
    val src = full.flatMap { it.archiveFile }
    inputs.file(src)
    outputs.file(noDevModJson)
    doLast {
        val text = ZipFile(src.get().asFile).use { z -> z.getInputStream(z.getEntry("fabric.mod.json")).reader().readText() }
        @Suppress("UNCHECKED_CAST")
        val json = groovy.json.JsonSlurper().parseText(text) as MutableMap<String, Any?>
        json["mixins"] = (json["mixins"] as List<*>).filterNot { it.toString().startsWith("devgineerclient") }
        @Suppress("UNCHECKED_CAST")
        val entry = json["entrypoints"] as MutableMap<String, Any?>
        entry["client"] = (entry["client"] as List<*>).filterNot { (it as Map<*, *>)["value"].toString().startsWith("com.devgineerclient") }
        noDevModJson.get().asFile.apply { parentFile.mkdirs(); writeText(groovy.json.JsonOutput.prettyPrint(groovy.json.JsonOutput.toJson(json))) }
    }
}
val noDevJar by tasks.registering(Jar::class) {
    val full = tasks.named<Jar>("jar")
    dependsOn(full, noDevMeta)
    archiveClassifier.set("nodev")
    from(full.flatMap { it.archiveFile }.map { zipTree(it) }) {
        exclude("com/devgineerclient/**", "devgineerclient.mixins.json", "devgineerclient.core.mixins.json", "fabric.mod.json")
    }
    from(noDevModJson)
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
}
tasks.named("assemble") { dependsOn(noDevJar) }

tasks {
    processResources {
        // The version is expanded into fabric.mod.json: without it as an input, a version bump alone
        // leaves the processed resources "up to date" and the jar keeps the old version.
        val v = version.toString()
        inputs.property("version", v)
        filesMatching("fabric.mod.json") {
            expand(mapOf("version" to v))
        }
    }

    compileKotlin {
        compilerOptions {
            jvmTarget = JvmTarget.JVM_25
            // Commodore reads command lambdas as classes.
            freeCompilerArgs.add("-Xlambdas=class")
        }
    }

    // `build` never runs (or compiles) the tests: CI asks for `gradle test` on its own.
    named("build") { setDependsOn(listOf("assemble", "validateAccessWidener")) }

    test {
        useJUnitPlatform()
        testLogging { events("failed"); exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
    }

    compileJava {
        options.release = 25
        options.encoding = "UTF-8"
    }
}
