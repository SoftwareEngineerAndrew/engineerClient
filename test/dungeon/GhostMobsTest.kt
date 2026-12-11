package com.engineerclient.dungeon

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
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
            "handleTeleportEntity", "handleSetEntityMotion", "handleSetEquipment", "handleUpdateAttributes", "handleHurtAnimation", "handleDamageEvent", "handleAnimate")) {
            assertTrue("method = \"$h\", at = @At(\"RETURN\")" in src, h)
        }
        // the resume packet the 522-capture scan saw every time
        assertTrue("handleRotateMob" in src)
    }

    @Test
    fun guessedNumbersAreSettingsAndOnTheOverlay() {
        val module = Files.readString(Path.of("src/performance/AeternaModule.kt"))
        for (n in listOf("DEF_GHOST_FAR_BLOCKS", "DEF_GHOST_NEAR_BLOCKS", "DEF_GHOST_GRACE_TICKS")) assertTrue(n in module, n)
        assertTrue("Tunables.describeGhostMobs()" in module)
    }

    @Test
    fun tagPairingMatchesHighlightLook() {
        val ghost = Files.readString(Path.of("src/dungeon/GhostMobs.kt"))
        val look = Files.readString(Path.of("src/misc/HighlightLook.kt"))
        assertTrue("stand.id - 1" in ghost && "stand.id - 3" in ghost)
        assertTrue("== Kind.TANK" in look && " 3 else 1" in look)
    }
}
