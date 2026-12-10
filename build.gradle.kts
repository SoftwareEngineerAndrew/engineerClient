import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.util.zip.ZipFile
import java.io.DataInputStream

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

val genLinesDir = layout.buildDirectory.dir("generated/lines")
val generateLines = tasks.register("generateLines") {
    val src = layout.projectDirectory.file("catalogue/lines.txt")
    val outDir = genLinesDir
    inputs.file(src)
    outputs.dir(outDir)
    doLast {
        val forms = src.asFile.readLines().map { it.trim() }.filter { it.isNotEmpty() }.mapIndexed { id, line ->
            val w = line.split(Regex("\\s+"))
            val name = w[0]
            val cls = name.split('.').joinToString("") { it.replaceFirstChar(Char::uppercase) }
            val blanks = w.drop(1).map { b ->
                val p = b.split(':')
                p[0] to p.last().uppercase()
            }
            Triple(id, name, cls to blanks)
        }
        fun ktype(t: String) = when (t) {
            "TEXT" -> "String?"
            "BYTES", "UINTS", "FRAMES", "FRAMESD" -> "IntArray"
            "BLOB" -> "ByteArray"
            "INT", "UINT", "BYTE", "CELL", "EDGE", "TURN", "TILE", "ROOM", "STAMP" -> "Int"
            "ULONG" -> "Long"
            "FLOAT" -> "Float"
            "DOUBLE" -> "Double"
            "UUID" -> "java.util.UUID"
            "VEC3" -> "DoubleArray"
            "DATAS" -> "Datas"
            "ATTRS" -> "Attrs"
            "GEAR" -> "GearList"
            "PSPAWN" -> "ProjSpawnData"
            "MSPAWN" -> "MobSpawnData"
            "MREFRESH" -> "MobRefreshData"
            "MOBMV" -> "MobMoveData"
            "SSPAWN" -> "StandSpawnData"
            "SYNCRES" -> "SyncRes"
            "YOURES" -> "YouRes"
            "BITEM" -> "BinItem"
            "BCONT" -> "MenuContDiff"
            "SBURST" -> "MenuSlotBurst"
            "MCLICK" -> "MenuClickData"
            else -> error("unknown line type $t")
        }
        fun limit(t: String) = when (t) {
            "BYTE" -> "256"
            "CELL" -> "36"
            "EDGE" -> "72"
            "TURN" -> "4"
            "TILE" -> "16"
            "ROOM" -> "Catalogue.kinds.size"
            "STAMP" -> "Catalogue.doorKind.size"
            else -> null
        }
        fun writeExpr(n: String, t: String, label: String) = when (t) {
            "TEXT" -> "o.str($n)"
            "BYTES" -> "o.bytes($n)"
            "UINTS" -> "o.uints($n)"
            "BLOB" -> "o.blob($n)"
            "INT" -> "o.zz($n)"
            "UINT" -> "o.uint($n, \"$label\")"
            "ULONG" -> "o.varlong($n)"
            "FLOAT" -> "o.f32($n)"
            "DOUBLE" -> "o.f64($n)"
            "FRAMES" -> "o.frames($n)"
            "FRAMESD" -> "o.framesd($n)"
            "UUID" -> "o.uuid($n)"
            "VEC3" -> "o.vec3($n)"
            "DATAS" -> "o.datas($n)"
            "ATTRS" -> "o.attrs($n)"
            "GEAR" -> "o.gear($n)"
            "PSPAWN" -> "o.pspawn($n)"
            "MSPAWN" -> "o.mspawn($n)"
            "MREFRESH" -> "o.mrefresh($n)"
            "MOBMV" -> "o.mobmv($n)"
            "SSPAWN" -> "o.sspawn($n)"
            "SYNCRES" -> "o.syncres($n)"
            "YOURES" -> "o.youres($n)"
            "BITEM" -> "o.bitem($n)"
            "BCONT" -> "o.bcont($n)"
            "SBURST" -> "o.sburst($n)"
            "MCLICK" -> "o.mclick($n)"
            else -> "o.bounded($n, ${limit(t)!!}, \"$label\")"
        }
        fun readExpr(t: String, label: String) = when (t) {
            "TEXT" -> "r.str()"
            "BYTES" -> "r.bytes()"
            "UINTS" -> "r.uints()"
            "BLOB" -> "r.blob()"
            "INT" -> "r.zz()"
            "UINT" -> "r.varint()"
            "ULONG" -> "r.varlong()"
            "FLOAT" -> "r.f32()"
            "DOUBLE" -> "r.f64()"
            "FRAMES" -> "r.frames()"
            "FRAMESD" -> "r.framesd()"
            "UUID" -> "r.uuid()"
            "VEC3" -> "r.vec3()"
            "DATAS" -> "r.datas()"
            "ATTRS" -> "r.attrs()"
            "GEAR" -> "r.gear()"
            "PSPAWN" -> "r.pspawn()"
            "MSPAWN" -> "r.mspawn()"
            "MREFRESH" -> "r.mrefresh()"
            "MOBMV" -> "r.mobmv()"
            "SSPAWN" -> "r.sspawn()"
            "SYNCRES" -> "r.syncres()"
            "YOURES" -> "r.youres()"
            "BITEM" -> "r.bitem()"
            "BCONT" -> "r.bcont()"
            "SBURST" -> "r.sburst()"
            "MCLICK" -> "r.mclick()"
            else -> "r.bounded(${limit(t)!!}, \"$label\")"
        }
        fun fmtExpr(n: String, t: String) = when (t) {
            "TEXT" -> "($n ?: \"-\")"
            "BYTES", "UINTS", "FRAMES", "FRAMESD" -> "$n.joinToString(\",\")"
            "BLOB" -> "\"bytes[\" + $n.size + \"]\""
            "VEC3" -> "$n.joinToString(\",\")"
            "ROOM" -> "Catalogue.kinds[$n].name.replace(' ', '_')"
            else -> n
        }
        fun eqExpr(n: String, t: String) = when (t) {
            "FLOAT" -> "$n.toRawBits() == o.$n.toRawBits()"
            "DOUBLE" -> "java.lang.Double.doubleToRawLongBits($n) == java.lang.Double.doubleToRawLongBits(o.$n)"
            "BYTES", "UINTS", "FRAMES", "FRAMESD", "BLOB" -> "$n.contentEquals(o.$n)"
            "VEC3" -> "java.lang.Double.doubleToRawLongBits($n[0]) == java.lang.Double.doubleToRawLongBits(o.$n[0]) && java.lang.Double.doubleToRawLongBits($n[1]) == java.lang.Double.doubleToRawLongBits(o.$n[1]) && java.lang.Double.doubleToRawLongBits($n[2]) == java.lang.Double.doubleToRawLongBits(o.$n[2])"
            "DATAS", "ATTRS", "GEAR", "PSPAWN", "MSPAWN", "MREFRESH", "MOBMV", "SSPAWN", "SYNCRES", "YOURES", "BITEM", "BCONT", "SBURST", "MCLICK" -> "$n.same(o.$n)"
            else -> "$n == o.$n"
        }
        val sb = StringBuilder()
        sb.appendLine("// Generated from catalogue/lines.txt — do not edit by hand.")
        sb.appendLine("package adm.line")
        sb.appendLine()
        sb.appendLine("sealed interface Line : Event {")
        sb.appendLine("    val formId: Int")
        sb.appendLine("    val formName: String")
        sb.appendLine("    fun writeTo(o: LogOut)")
        sb.appendLine("    fun same(o: Line): Boolean")
        sb.appendLine("}")
        sb.appendLine()
        for ((id, name, pair) in forms) {
            val (cls, blanks) = pair
            if (blanks.isEmpty()) {
                sb.appendLine("data object $cls : Line {")
                sb.appendLine("    override val formId get() = $id")
                sb.appendLine("    override val formName get() = \"$name\"")
                sb.appendLine("    override fun writeTo(o: LogOut) {}")
                sb.appendLine("    override fun same(o: Line) = o === this")
                sb.appendLine("    override fun toString() = \"$name\"")
                sb.appendLine("}")
            } else {
                val ctor = blanks.joinToString(", ") { (n, t) -> "val $n: ${ktype(t)}" }
                sb.appendLine("class $cls($ctor) : Line {")
                sb.appendLine("    override val formId get() = $id")
                sb.appendLine("    override val formName get() = \"$name\"")
                sb.appendLine("    override fun writeTo(o: LogOut) {")
                for ((n, t) in blanks) sb.appendLine("        ${writeExpr(n, t, "$name $n")}")
                sb.appendLine("    }")
                val eq = blanks.joinToString(" && ") { (n, t) -> eqExpr(n, t) }
                sb.appendLine("    override fun same(o: Line) = o is $cls && $eq")
                val fmt = blanks.joinToString(" ") { (n, t) -> "\${${fmtExpr(n, t)}}" }
                sb.appendLine("    override fun toString() = \"$name $fmt\"")
                sb.appendLine("}")
            }
        }
        sb.appendLine()
        sb.appendLine("object Lines {")
        sb.appendLine("    const val COUNT = ${forms.size}")
        sb.appendLine("    internal fun read(r: LogReader, formId: Int): Line = when (formId) {")
        for ((id, name, pair) in forms) {
            val (cls, blanks) = pair
            if (blanks.isEmpty()) {
                sb.appendLine("        $id -> $cls")
            } else {
                val args = blanks.joinToString(", ") { (n, t) -> readExpr(t, "$name $n") }
                sb.appendLine("        $id -> $cls($args)")
            }
        }
        sb.appendLine("        else -> error(\"log line of a form this catalogue doesn't have: \$formId\")")
        sb.appendLine("    }")
        sb.appendLine("}")
        val outFile = outDir.get().file("adm/line/LogLines.kt").asFile
        outFile.parentFile.mkdirs()
        outFile.writeText(sb.toString())
    }
}

sourceSets.main {
    java.setSrcDirs(listOf("src"))
    kotlin.setSrcDirs(listOf("src", genLinesDir))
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
val bench: SourceSet = sourceSets.create("bench") {
    java.setSrcDirs(listOf("bench"))
    kotlin.setSrcDirs(listOf("bench"))
    resources.setSrcDirs(emptyList<String>())
    compileClasspath += sourceSets.main.get().output + sourceSets.main.get().compileClasspath
    runtimeClasspath += sourceSets.main.get().output + sourceSets.main.get().runtimeClasspath
}

val bundled: Configuration = configurations.create("bundled")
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
val noDevMeta = tasks.register("noDevMeta") {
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
val noDevJar = tasks.register<Jar>("noDevJar") {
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

// this_class of a class file, straight from the constant pool (no ASM needed on the build classpath)
fun classNameOf(f: File): String = DataInputStream(f.inputStream().buffered()).use { d ->
    d.readInt(); d.readUnsignedShort(); d.readUnsignedShort()
    val n = d.readUnsignedShort()
    val utf8 = arrayOfNulls<String>(n)
    val classIdx = IntArray(n)
    var i = 1
    while (i < n) {
        when (val tag = d.readUnsignedByte()) {
            1 -> utf8[i] = d.readUTF()
            7 -> classIdx[i] = d.readUnsignedShort()
            8, 16, 19, 20 -> d.readUnsignedShort()
            3, 4, 9, 10, 11, 12, 17, 18 -> d.readInt()
            5, 6 -> { d.readLong(); i++ }
            15 -> { d.readUnsignedByte(); d.readUnsignedShort() }
            else -> throw GradleException("${f.path}: unknown constant pool tag $tag")
        }
        i++
    }
    d.readUnsignedShort()
    utf8[classIdx[d.readUnsignedShort()]] ?: throw GradleException("${f.path}: no this_class")
}

// Two classes whose names differ only by letter case can't coexist on Windows' case-insensitive disk: one .class overwrites the
// other and every jar built there silently ships without either working (adm.line.LogIn vs Login, c40b777c). Fails the build on
// any OS: Linux sees two paths equal ignoring case, Windows sees a file holding a different class than its name says.
val verifyClassNames = tasks.register("verifyClassNames") {
    val dirs = sourceSets.main.get().output.classesDirs
    dependsOn(tasks.named("classes"))
    inputs.files(dirs)
    val report = layout.buildDirectory.file("verifyClassNames.txt")
    outputs.file(report)
    doLast {
        val problems = ArrayList<String>()
        val byLower = HashMap<String, String>()
        var scanned = 0
        for (dir in dirs.files) {
            if (!dir.isDirectory) continue
            dir.walkTopDown().filter { it.isFile && it.name.endsWith(".class") }.forEach { f ->
                scanned++
                val path = f.relativeTo(dir).invariantSeparatorsPath.removeSuffix(".class")
                val held = classNameOf(f)
                if (held != path) problems += "$path.class holds $held: a class differing only by case overwrote it on this disk"
                val prev = byLower.put(path.lowercase(), path)
                if (prev != null && prev != path) problems += "case-only clash: $prev vs $path"
            }
        }
        val line = "[BUILD][CLASSNAMES] scanned=$scanned problems=${problems.size}"
        report.get().asFile.writeText(line + "\n" + problems.joinToString("\n") + "\n")
        if (problems.isNotEmpty()) throw GradleException(line + "\n  " + problems.joinToString("\n  "))
        logger.lifecycle(line)
    }
}
tasks.named("jar") { dependsOn(verifyClassNames) }

tasks {
    processResources {
        from("catalogue") { into("catalogue") }
        // Version expanded into fabric.mod.json; without it as input a version bump alone leaves resources up-to-date -> stale version.
        val v = version.toString()
        inputs.property("version", v)
        filesMatching("fabric.mod.json") {
            expand(mapOf("version" to v))
        }
    }

    compileKotlin {
        dependsOn(generateLines)
        compilerOptions {
            jvmTarget = JvmTarget.JVM_25
            // Commodore reads command lambdas as classes.
            freeCompilerArgs.add("-Xlambdas=class")
            // default indy typeSwitch spins a class at each `when (x) { is ... }` site's first run (ms on the game thread mid-run)
            freeCompilerArgs.add("-Xwhen-expressions=inline")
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
