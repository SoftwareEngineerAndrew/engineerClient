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
