package adm

import com.google.gson.JsonParser
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CleanRoomLicenseTest {
    private val alwaysForbidden = listOf(
        "com.odtheking",
        "OdinMod",
        "odtheking.com",
    )

    private val codeForbidden = listOf(
        "odtheking",
        "rice.who",
        "dtmap",
    )

    private fun isAttributionComment(line: String): Boolean {
        val trimmed = line.trimStart()
        return trimmed.startsWith("// Visual style credit:") || trimmed.startsWith("// Credit:")
    }

    @Test
    fun noThirdPartyReferencesRemainInCodeOrResources() {
        val hits = ArrayList<String>()
        for (dirName in listOf("src", "res")) {
            val root = Path.of(dirName)
            if (!Files.isDirectory(root)) continue
            Files.walk(root).use { stream ->
                stream.filter { Files.isRegularFile(it) }.forEach { file ->
                    val name = file.fileName.toString()
                    if (!name.endsWith(".kt") && !name.endsWith(".java") && !name.endsWith(".json") && !name.endsWith(".txt")) return@forEach
                    val text = Files.readString(file)
                    for (bad in alwaysForbidden) {
                        if (text.contains(bad, ignoreCase = true)) hits += "$file contains '$bad'"
                    }
                    val allowCreditLines = dirName == "src" && (name.endsWith(".kt") || name.endsWith(".java"))
                    if (allowCreditLines) {
                        text.lineSequence().forEachIndexed { idx, line ->
                            if (isAttributionComment(line)) return@forEachIndexed
                            for (bad in codeForbidden) {
                                if (line.contains(bad, ignoreCase = true)) hits += "$file:${idx + 1} contains '$bad'"
                            }
                        }
                    } else {
                        for (bad in codeForbidden) {
                            if (text.contains(bad, ignoreCase = true)) hits += "$file contains '$bad'"
                        }
                    }
                }
            }
        }
        assertTrue(hits.isEmpty(), "Clean-room license violation(s):\n" + hits.joinToString("\n"))
    }

    @Test
    fun fabricModJsonAndAllFeatureEntriesAreValidAndWired() {
        val json = JsonParser.parseString(Files.readString(Path.of("res/fabric.mod.json"))).asJsonObject
        assertEquals("engineerclient", json.get("id").asString)
        assertEquals("All-Rights-Reserved", json.get("license").asString)

        val lines = Files.readAllLines(Path.of("res/features.txt"))
        val missing = ArrayList<String>()
        val ids = ArrayList<String>()
        val idRe = Regex("""\[(\w+)]""")
        for (raw in lines) {
            if (raw.isBlank() || raw.trimStart().startsWith("#")) continue
            if (!raw[0].isWhitespace()) continue // Tab header
            val m = idRe.find(raw)
            if (m == null) missing += raw.trim() else ids += m.groupValues[1]
        }
        assertTrue(missing.isEmpty(), "Unwired feature entries in features.txt: $missing")
        assertEquals(ids.size, ids.toSet().size, "Duplicate feature IDs in features.txt: $ids")
        assertEquals(40, ids.size, "Expected all 40 feature slots to be wired, got ${ids.size}")
    }

    @Test
    fun allMixinJsonsAndReferencedClassesExistAndAccessWidenerIsPresent() {
        val modJson = JsonParser.parseString(Files.readString(Path.of("res/fabric.mod.json"))).asJsonObject
        val awName = modJson.get("accessWidener")?.asString
        assertEquals("adm.accesswidener", awName)
        assertTrue(Files.isRegularFile(Path.of("res/adm.accesswidener")), "Missing res/adm.accesswidener")

        val rootSrcAdm = Path.of("src/adm")
        assertTrue(!Files.exists(rootSrcAdm), "Legacy src/adm/ directory must not exist in repo root: $rootSrcAdm")

        val declaredClasses = HashSet<String>()
        val srcRoot = Path.of("src")
        Files.walk(srcRoot).use { stream ->
            stream.filter { Files.isRegularFile(it) }.forEach { file ->
                val name = file.fileName.toString()
                if (!name.endsWith(".java") && !name.endsWith(".kt")) return@forEach
                val pkg = Files.readAllLines(file)
                    .firstOrNull { it.startsWith("package ") }
                    ?.removePrefix("package ")
                    ?.trim()
                    ?.removeSuffix(";")
                    ?: ""
                val stem = name.substringBeforeLast('.')
                declaredClasses += if (pkg.isNotEmpty()) "$pkg.$stem" else stem
            }
        }

        val mixinsArr = modJson.getAsJsonArray("mixins")
        assertTrue(mixinsArr != null && mixinsArr.size() > 0, "Expected mixins listed in fabric.mod.json")
        val missingFiles = ArrayList<String>()
        val missingClasses = ArrayList<String>()
        for (elem in mixinsArr) {
            val fileName = elem.asString
            val mixinPath = Path.of("res").resolve(fileName)
            if (!Files.isRegularFile(mixinPath)) {
                missingFiles += fileName
                continue
            }
            val mixinObj = JsonParser.parseString(Files.readString(mixinPath)).asJsonObject
            val pkg = mixinObj.get("package")?.asString ?: ""
            for (section in listOf("mixins", "client", "server")) {
                val arr = mixinObj.getAsJsonArray(section) ?: continue
                for (clsElem in arr) {
                    val fqn = if (pkg.isNotEmpty()) "$pkg.${clsElem.asString}" else clsElem.asString
                    if (fqn !in declaredClasses) missingClasses += "$fileName -> $fqn"
                }
            }
        }
        assertTrue(missingFiles.isEmpty(), "Missing mixin JSON file(s) in res/: $missingFiles")
        assertTrue(missingClasses.isEmpty(), "Missing mixin class(es) referenced in mixin JSONs:\n" + missingClasses.joinToString("\n"))
    }
}
