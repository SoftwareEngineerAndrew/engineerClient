import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.util.zip.ZipFile

// Loom only on Fabric's maven -> loaded here, not via settings file.
buildscript {
    repositories { maven("https://maven.fabricmc.net/"); mavenCentral(); gradlePluginPortal() }
    dependencies { classpath("net.fabricmc:fabric-loom:1.16-SNAPSHOT") }
}

plugins {
    kotlin("jvm") version "2.5.0"
    kotlin("plugin.compose") version "2.5.0"
}

apply(plugin = "net.fabricmc.fabric-loom")

group = "com.engineerclient"
// EC_VERSION from release workflow (2026.10.8+abc1234); local builds (ec-build) use GITHUB_REF_NAME.
version = providers.environmentVariable("EC_VERSION").orElse(providers.environmentVariable("GITHUB_REF_NAME").map { it.removePrefix("v") }).getOrElse("dev")

base {
    archivesName.set("engineerclient")
}

sourceSets.main {
    java.setSrcDirs(listOf("src"))
    kotlin.setSrcDirs(listOf("src"))
    resources.setSrcDirs(listOf("src/resources"))
}

// Headless tests (wire formats other players' games read, config migration, update check); CI only (release.yml), never local build.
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
    // Per-MC jars differ only by classifier: fetch the file, skip Gradle module metadata.
    maven("https://maven.teamresourceful.com/repository/maven-public/") {
        content { includeGroup("me.owdding") }
        metadataSources { artifact() }
    }
}

// Local converter benchmark vs SkyBlockPV's item-data-fixer; never part of build, test or the jar.
val bench: SourceSet by sourceSets.creating {
    java.setSrcDirs(listOf("bench"))
    kotlin.setSrcDirs(listOf("bench"))
    resources.setSrcDirs(emptyList<String>())
    compileClasspath += sourceSets.main.get().output + sourceSets.main.get().compileClasspath
    runtimeClasspath += sourceSets.main.get().output + sourceSets.main.get().runtimeClasspath
}

val bundled: Configuration by configurations.creating
configurations.implementation { extendsFrom(bundled) }

dependencies {
    "minecraft"("com.mojang:minecraft:26.3")
    implementation("net.fabricmc:fabric-loader:0.19.5")
    implementation("net.fabricmc:fabric-language-kotlin:1.14.4+kotlin.2.5.0")
    implementation("net.fabricmc.fabric-api:fabric-api:0.162.0+26.3")

    // xz (LZMA2) for ADR recordings: ~half gzip size; shipped in jar.
    implementation("org.tukaani:xz:1.10")
    "include"("org.tukaani:xz:1.10")

    // Hypixel Mod API (MIT): Fabric mod shipped in jar, nests net.hypixel:mod-api itself.
    implementation("net.hypixel:mod-api:1.0.2")
    implementation("maven.modrinth:hypixel-mod-api:1.0.2+build.1+mc26.1")
    "include"("maven.modrinth:hypixel-mod-api:1.0.2+build.1+mc26.1")

    // Odin code in src/odin (BSD 3-Clause); its own deps.
    implementation("com.github.stivais:Commodore:1.0.1")
    "include"("com.github.stivais:Commodore:1.0.1")
    bundled("androidx.compose.runtime:runtime-desktop:1.10.0") {
        exclude("org.jetbrains.kotlin")
        exclude("org.jetbrains.kotlinx", "kotlinx-coroutines-core")
        exclude("org.jetbrains.kotlinx", "kotlinx-coroutines-core-jvm")
    }
    compileOnly("com.terraformersmc:modmenu:21.0.0-beta.1")
    compileOnly("maven.modrinth:iris:1.11.5+26.3-fabric")
    // Real Sodium types for its mixins (zero-alloc @WrapWithCondition hooks need exact descriptors, not @Coerce).
    compileOnly("maven.modrinth:sodium:mc26.3-0.9.4-fabric")

    testImplementation(kotlin("test"))
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
    // bytecode pins of Sodium mixin targets (SodiumBlockEntityFilterMixin) read the real classes; never shipped
    testRuntimeOnly("maven.modrinth:sodium:mc26.3-0.9.4-fabric")
    // terrain MDI tests build Sodium's pipelines and run its real batch classes (TerrainMdiShaderTest, TerrainMdiTest); never shipped
    testCompileOnly("maven.modrinth:sodium:mc26.3-0.9.4-fabric")

    "benchImplementation"("me.owdding:item-data-fixer:1.0.15:26.3-dev")
}

configurations.named("include") {
    dependencies.addAllLater(provider {
        bundled.resolvedConfiguration.resolvedArtifacts.map { project.dependencies.create(it.moduleVersion.id.toString()) }
    })
}

extensions.configure<net.fabricmc.loom.api.LoomGradleExtensionAPI>("loom") {
    accessWidenerPath.set(file("src/resources/adm.accesswidener"))
}

// Same jar minus Devgineer Client (com.devgineerclient): player download.
val noDevModJson = layout.buildDirectory.file("nodev/fabric.mod.json")
val noDevMeta by tasks.registering {
    // From built jar: Loom adds nested "jars" to fabric.mod.json only there.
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
        // Version expanded into fabric.mod.json; without it as input a version bump alone leaves resources up-to-date -> stale version.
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

    // `build` never runs/compiles tests; CI runs `gradle test` separately.
    named("build") { setDependsOn(listOf("assemble", "validateAccessWidener")) }

    test {
        useJUnitPlatform()
        testLogging { events("failed"); exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
    }

    named<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>("compileBenchKotlin") {
        compilerOptions.jvmTarget = JvmTarget.JVM_25
    }

    register<JavaExec>("pvBench") {
        classpath = bench.runtimeClasspath
        mainClass.set("com.engineerclient.bench.PvBenchKt")
        args(file("test/resources/pv/profile.json.gz").absolutePath)
        jvmArgs("-Xms2g", "-Xmx2g")
    }

    compileJava {
        options.release = 25
        options.encoding = "UTF-8"
    }
}
