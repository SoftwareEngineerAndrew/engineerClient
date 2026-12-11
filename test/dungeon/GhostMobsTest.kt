package com.engineerclient.dungeon

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.objectweb.asm.ClassReader
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.FieldInsnNode

class GhostMobsTest {
    private fun node(name: String) = ClassNode().also { n ->
        javaClass.classLoader.getResourceAsStream("$name.class")!!.use { ClassReader(it.readBytes()).accept(n, 0) }
    }

    @Test
    fun bothCrosshairPicksReadCanBePicked() {
        // GhostMobPickMixin targets every CAN_BE_PICKED read in LocalPlayer: pick() and the attack-range hit
        val reads = node("net/minecraft/client/player/LocalPlayer").methods.flatMap { m ->
            m.instructions.toArray().filterIsInstance<FieldInsnNode>().filter { it.name == "CAN_BE_PICKED" }.map { m.name }
        }
        assertEquals(2, reads.size, reads.toString())
    }

    @Test
    fun everyEntityPacketHandlerIsStamped() {
        val src = Files.readString(Path.of("src/mixin/GhostMobPacketsMixin.java"))
        for (h in listOf("handleAddEntity", "handleMoveEntity", "handleRotateMob", "handleEntityEvent", "handleSetEntityData", "handleEntityPositionSync",
            "handleTeleportEntity", "handleSetEntityMotion", "handleSetEquipment", "handleUpdateAttributes", "handleHurtAnimation", "handleDamageEvent",
            "handleAnimate", "handleRemoveEntities")) {
            assertTrue("method = \"$h\", at = @At(\"RETURN\")" in src, h)
        }
    }

    // 2,516-run validation: dormant objects get only add / data / motion / equipment; everything else means the server runs the mob
    @Test
    fun speakingKindsMatchTheValidation() {
        val quiet = setOf(GhostMobs.KIND_ADD, GhostMobs.KIND_DATA, GhostMobs.KIND_MOTION, GhostMobs.KIND_EQUIPMENT)
        for (k in GhostMobs.KIND_NAMES.indices) {
            assertEquals(k !in quiet, (1 shl k) and GhostMobs.SPEAK_MASK != 0, GhostMobs.KIND_NAMES[k])
        }
        assertEquals(GhostMobs.KIND_PROJECTILE + 1, GhostMobs.KIND_NAMES.size)
    }

    // rule 1 is per entity id: survives repeat AddEntity, cleared only by RemoveEntities
    @Test
    fun activationMemoryIsPerIdUntilRemoved() {
        GhostMobs.heard(null, 123456, GhostMobs.KIND_ATTRIBUTES)
        assertTrue(GhostMobs.wasActivated(123456))
        GhostMobs.heard(null, 123456, GhostMobs.KIND_ADD)
        assertTrue(GhostMobs.wasActivated(123456), "a repeat add keeps the memory")
        GhostMobs.removed(it.unimi.dsi.fastutil.ints.IntArrayList.of(123456))
        assertFalse(GhostMobs.wasActivated(123456))
    }

    @Test
    fun dwellNumbersAreSettingsAndOnTheOverlay() {
        val module = Files.readString(Path.of("src/performance/AeternaModule.kt"))
        for (n in listOf("DEF_GHOST_DWELL_BLOCKS", "DEF_GHOST_DWELL_TICKS")) assertTrue(n in module, n)
        assertTrue("Tunables.describeGhostMobs()" in module)
        assertTrue("Tunables.ghostDwellBlocks = " in module && "Tunables.ghostDwellTicks = " in module)
    }

    @Test
    fun tagPairingMatchesHighlightLook() {
        val ghost = Files.readString(Path.of("src/dungeon/GhostMobs.kt"))
        val look = Files.readString(Path.of("src/misc/HighlightLook.kt"))
        assertTrue("stand.id - 1" in ghost && "stand.id - 3" in ghost)
        assertTrue("== Kind.TANK" in look && " 3 else 1" in look)
    }
}
