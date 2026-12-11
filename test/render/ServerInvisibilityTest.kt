package com.engineerclient.render

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.objectweb.asm.ClassReader
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.MethodInsnNode
import java.io.File

// AGENTS.md "Server Invisibility": performance and visual features never take an entity out of the client level (crosshair
// picks and collision pushes read it, so the attack / interact / movement packets would change). Scans every compiled class
// of those packages for the calls that remove a client entity.
class ServerInvisibilityTest {
    private val scoped = listOf(
        "com/engineerclient/render/", "com/engineerclient/culling/", "com/engineerclient/performance/", "io/github/aeterna/",
        "com/engineerclient/visual/",
    )
    private val removers = setOf(
        "remove(Lnet/minecraft/world/entity/Entity\$RemovalReason;)V", "discard()V", "kill(Lnet/minecraft/server/level/ServerLevel;)V",
        "setRemoved(Lnet/minecraft/world/entity/Entity\$RemovalReason;)V", "onClientRemoval()V", "removeEntity(ILnet/minecraft/world/entity/Entity\$RemovalReason;)V",
    )

    private fun classes(): List<Pair<String, ClassNode>> = listOf("build/classes/kotlin/main", "build/classes/java/main").flatMap { root ->
        val base = File(root)
        if (!base.isDirectory) emptyList() else base.walkTopDown().filter { it.extension == "class" }.mapNotNull { f ->
            val rel = f.relativeTo(base).invariantSeparatorsPath
            if (scoped.none { rel.startsWith(it) }) null
            else rel to ClassNode().also { ClassReader(f.readBytes()).accept(it, ClassReader.SKIP_FRAMES) }
        }.toList()
    }

    @Test
    fun noScopedCodeRemovesClientEntities() {
        val all = classes()
        assertTrue(all.any { it.first == "com/engineerclient/render/Visibility.class" }, "scan found no classes: ${all.size}")
        val hits = all.flatMap { (rel, n) ->
            n.methods.flatMap { m ->
                m.instructions.toArray().filterIsInstance<MethodInsnNode>()
                    .filter { (it.name + it.desc) in removers && (it.owner.startsWith("net/minecraft/world/entity") || it.owner.startsWith("net/minecraft/client/multiplayer")) }
                    .map { "$rel ${m.name} -> ${it.owner}.${it.name}" }
            }
        }
        assertEquals(emptyList<String>(), hits)
    }

    // Red toggles are the only sanctioned exception (owner, 2026-12-10): default off, red name, shown only under the feature they modify.
    @Test
    fun redTogglesAreDefaultOffAndUnderTheirParent() {
        val src = File("src/render/Visibility.kt").readText()
        val red = Regex("""(?:private|internal) val (\w+) by BooleanSetting\("([^"]+)", (true|false), desc = "Changes what Hypixel sees [^"]*"\)\.withDependency \{ ([^}]*) \}\.red\(\)""")
            .findAll(src).map { it.groupValues }.toList()
        val byName = red.associate { it[2] to (it[3] to it[4]) }
        val expected = mapOf(
            "Click Through Falling Blocks" to "hideFallingBlocks", "Click Through Healer Fairy" to "hideFairy",
            "Click Through Soul Weaver" to "hideWeaver", "Click Through Tentacle Head" to "hideTentacle",
            "Click Through Skeleton Helmet Bones" to "hideBoneShield", "Click Through Ghost Mobs" to "hideGhostMobs",
            "Allow Early Movement" to "skipLoadingScreen",
        )
        assertEquals(expected.keys, byName.keys, "red toggles")
        for ((name, parent) in expected) {
            val (default, dep) = byName.getValue(name)
            assertEquals("false", default, "$name must default off")
            assertTrue(dep.contains(parent), "$name must only show under $parent: $dep")
        }
        assertTrue(!src.contains("Ghost Mobs Unclickable"), "old key would load saved 'true' values")
        // red is the name's colour (RenderableSetting.red -> SettingRow label in MINECRAFT_RED), never a "Red:" text prefix (owner 2026-12-11)
        val prefixed = File("src").walkTopDown().filter { it.extension == "kt" || it.extension == "java" }.filter { it.readText().contains("desc = \"Red:") }.toList()
        assertEquals(emptyList<File>(), prefixed, "description starts with 'Red:'")
        // both setting renderers colour the name: the live GUI (src/gui, AdmClickGui) once drew every label white (owner screenshot 2026-12-11)
        assertTrue(File("src/gui/SettingViews.kt").readText().contains("color: Int = if (setting.red) Theme.red else Theme.WHITE"), "src/gui label ignores red")
        assertTrue(File("src/adm/clickgui/ui/Components.kt").readText().contains("if (red) Colors.MINECRAFT_RED.rgba"), "adm clickgui label ignores red")
    }

    @Test
    fun visibilityHidesGoThroughTheDrawTimeBridge() {
        val src = File("src/render/Visibility.kt").readText()
        for (reason in listOf("ORB", "FALLING_BLOCK", "LIGHTNING", "TALISMAN_COIN", "ARCHER_BONE_MEAL", "BONE_SHIELD", "SOUL_WEAVER", "TENTACLE", "HEALER_FAIRY")) {
            assertTrue(src.contains("VisHide.mark(entity, VisHide.$reason)") || src.contains("VisHide.$reason else"), "no mark for $reason")
            assertTrue(src.contains("m = m or VisHide.$reason"), "no live setting for $reason")
        }
        val bridge = File("src/culling/EntityVisibilityBridge.kt").readText()
        assertTrue(bridge.contains("visHideMaskCached = Visibility.entityHideMask()") && bridge.contains("vh = 31 * vh + visHideMaskCached"))
    }
}
