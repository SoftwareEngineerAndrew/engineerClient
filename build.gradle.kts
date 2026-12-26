import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

buildscript {
    repositories { maven("https://maven.fabricmc.net/"); mavenCentral(); gradlePluginPortal() }
    dependencies { classpath("net.fabricmc:fabric-loom:1.16-SNAPSHOT") }
}

plugins { kotlin("jvm") version "2.4.20" }
apply(plugin = "net.fabricmc.fabric-loom")

val v = providers.environmentVariable("EC_VERSION")
    .orElse(providers.gradleProperty("v"))
    .getOrElse("2.0.0-beta.3")
version = v
base.archivesName = "engineerclient"

repositories {
    mavenCentral()
    maven("https://repo.hypixel.net/repository/Hypixel/")
    maven("https://api.modrinth.com/maven")
    maven("https://maven.terraformersmc.com/") {
        content { includeGroup("com.terraformersmc") }
    }
}

configure<net.fabricmc.loom.api.LoomGradleExtensionAPI> {
    accessWidenerPath.set(file("res/adm.accesswidener"))
}

val genLinesDir = layout.buildDirectory.dir("generated/lines")
val generateLines = tasks.register("generateLines") {
    val src = layout.projectDirectory.file("res/catalogue/lines.txt")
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
        sb.appendLine("// Generated from res/catalogue/lines.txt")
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
    kotlin.setSrcDirs(listOf("src", genLinesDir))
    java.setSrcDirs(listOf("src"))
    resources.setSrcDirs(listOf("res"))
}
sourceSets.test {
    kotlin.setSrcDirs(listOf("test"))
    java.setSrcDirs(listOf("test"))
}
tasks.test {
    useJUnitPlatform()
    testLogging { events("failed"); exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
}
tasks.withType<KotlinCompile>().configureEach { dependsOn(generateLines) }

dependencies {
    "minecraft"("com.mojang:minecraft:26.3")
    implementation("net.fabricmc:fabric-loader:0.19.5")
    implementation("net.fabricmc:fabric-language-kotlin:1.14.1+kotlin.2.4.20")
    implementation("net.fabricmc.fabric-api:fabric-api:0.162.0+26.3")
    implementation("org.tukaani:xz:1.10")
    "include"("org.tukaani:xz:1.10")
    compileOnly("net.hypixel:mod-api:1.0.2")
    "include"("maven.modrinth:hypixel-mod-api:1.0.2+build.1+mc26.1")
    compileOnly("maven.modrinth:sodium:mc26.3-0.9.4-fabric")
    compileOnly("maven.modrinth:iris:1.11.5+26.3-fabric")
    compileOnly("com.terraformersmc:modmenu:21.0.0-beta.1")

    testImplementation(kotlin("test"))
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.processResources {
    val ver = v
    inputs.property("version", ver)
    filesMatching("fabric.mod.json") { expand("version" to ver) }
}
tasks.withType<KotlinCompile>().configureEach { compilerOptions.jvmTarget = JvmTarget.JVM_25 }
tasks.withType<JavaCompile>().configureEach { options.release = 25 }
