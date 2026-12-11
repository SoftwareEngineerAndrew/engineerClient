package io.github.aeterna.gui

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.objectweb.asm.ClassReader
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.MethodInsnNode

// Q17 partial HUD recapture (HudUnitRegions, RetainedHudCache.planPartial / capturePartial)
class HudPartialRedrawTest {
    private fun node(name: String) = ClassNode().also { n ->
        javaClass.classLoader.getResourceAsStream("$name.class")!!.use { ClassReader(it.readBytes()).accept(n, 0) }
    }

    private val mixin = Files.readString(Path.of("src/aeterna/mixin/HudRetainedCacheMixin.java"))
    private val cache = Files.readString(Path.of("src/aeterna/gui/RetainedHudCache.java"))

    // every unit boundary wrap targets a call vanilla 26.3 makes inside extractHotbarAndDecorations
    @Test
    fun hotbarSubUnitCallsExistInVanilla() {
        val m = node("net/minecraft/client/gui/Hud").methods.single { it.name == "extractHotbarAndDecorations" }
        val calls = m.instructions.toArray().filterIsInstance<MethodInsnNode>().map { "L${it.owner};${it.name}${it.desc}" }.toSet()
        val targets = Regex("method = \"extractHotbarAndDecorations\", at = @At\\(value = \"INVOKE\", target = \"([^\"]+)\"\\)").findAll(mixin).map { it.groupValues[1] }.toList()
        assertEquals(9, targets.size, targets.toString())
        for (t in targets) assertTrue(t in calls, t)
    }

    // all 11 units have a boundary, so no element of a vanilla layer is attributed by accident
    @Test
    fun everyUnitIsEntered() {
        for (u in listOf("U_HOTBAR", "U_STATUS", "U_VEHICLE", "U_CONTEXT", "U_ITEM_NAME", "U_EFFECTS", "U_BOSS", "U_SCOREBOARD", "U_ACTIONBAR", "U_TITLE", "U_CHAT")) {
            assertTrue(mixin.contains("HudUnitRegions.enter(io.github.aeterna.gui.HudUnits.$u)"), u)
        }
        // a skipped unit returns before beginPass, so a live pass is never left open
        assertFalse(Regex("beginPass\\([^)]*\\);\\n         \\}\\n         if \\(!io\\.github\\.aeterna\\.gui\\.HudUnitRegions\\.enter").containsMatchIn(mixin))
    }

    // the GUI colour shader discards alpha 0, so the clear is opaque with ZERO/ZERO blending (writes exactly 0)
    @Test
    fun tileClearWritesZero() {
        val p = Files.readString(Path.of("src/aeterna/gui/HudPipelines.java"))
        assertTrue(p.contains("RenderPipelines.GUI_SNIPPET") && p.contains("new BlendFunction(BlendFactor.ZERO, BlendFactor.ZERO)"))
        val fsh = javaClass.classLoader.getResourceAsStream("assets/minecraft/shaders/core/gui.fsh")!!.use { String(it.readAllBytes()) }
        assertTrue(fsh.contains("if (color.a == 0.0)") && fsh.contains("discard"))
        assertTrue(cache.contains("graphics.fill(HudPipelines.TILE_CLEAR,") && cache.contains("0xFF000000);"))
        // clears go in before the units, unhashed, in the units' stratum (no nextStratum: unit hashes include the stratum)
        val cp = cache.substring(cache.indexOf("private static int capturePartial("))
        assertTrue(cp.indexOf("aeterna\$setContentHashing(false)") < cp.indexOf("HudPipelines.TILE_CLEAR"))
        assertTrue(cp.indexOf("HudPipelines.TILE_CLEAR") < cp.indexOf("HudUnitRegions.begin(layerId, true, set)"))
        assertFalse(cp.substring(0, cp.indexOf("HudUnitRegions.begin(layerId, true, set)")).contains("nextStratum"))
    }

    // GuiRenderState places each element above the highest node it intersects: the ordering the clears rely on
    @Test
    fun elementsStackAboveIntersectingNodes() {
        val m = node("net/minecraft/client/renderer/state/gui/GuiRenderState").methods.single { it.name == "findAppropriateNode" }
        assertTrue(m.instructions.toArray().any { it is MethodInsnNode && it.name == "navigateToAboveHighestElementWithIntersectingBounds" })
    }

    @Test
    fun partialFallsBackWhereItCannotBeExact() {
        val plan = cache.substring(cache.indexOf("private static int planPartial("), cache.indexOf("private static void orInto("))
        assertTrue(plan.contains("movedUnits(layerId, UNIT_KEYS, UNIT_KEYS_AT_CAPTURE)"), "LIVE / hotbar rule: aLiveUnitInTheLayerForcesAFullCapture...")
        assertTrue(plan.contains("HotbarLiveSlots.liveMask() != 0") && plan.contains("layer.targetHasDepth"))
        assertTrue(plan.contains("sl >= HudUnits.UNIT_COUNT || sl == HudUnits.U_HOTBAR"), "overlap with never-redrawn slots")
        val cp = cache.substring(cache.indexOf("private static int capturePartial("))
        assertTrue(cp.contains("HudUnitRegions.stray || stateFlag.aeterna\$blurRequested()"))
        assertTrue(cp.contains("(nm[i] & ~clearRegion[i] & m[i]) != 0L"), "growth into a kept slot")
        assertTrue(cp.contains("layer.contentHashValid = false"))
        // only when the layer is dirty purely because unit keys moved
        assertTrue(cache.contains("partialAllowed = causeSlot >= 0 && HudWaveStats.partialUnits && !firstBuild && !layer.stale && fp[i] != layer.lastFingerprint"))
    }

    @Test
    fun enterSkipsOnlyUnitsOutsideTheRedrawSet() {
        assertTrue(HudUnitRegions.enter(HudUnits.U_CONTEXT), "no capture: always call through")
        GuiTileMask.configure(480, 270, 8)
        HudUnitRegions.begin(RetainedHudCache.LAYER_HOTBAR_BARS, true, 1 shl HudUnits.U_STATUS)
        try {
            assertTrue(HudUnitRegions.enter(HudUnits.U_STATUS))
            assertEquals(HudUnits.U_STATUS, HudUnitRegions.current)
            HudUnitRegions.exit()
            assertEquals(HudUnitRegions.REST_HOTBAR, HudUnitRegions.current)
            assertFalse(HudUnitRegions.enter(HudUnits.U_CONTEXT))
            assertFalse(HudUnitRegions.EXTRACTED[HudUnitRegions.REST_HOTBAR], "rest is never redrawn by a partial")
        } finally {
            HudUnitRegions.end()
        }
        assertTrue(HudUnitRegions.inLayer(HudUnitRegions.REST_STATIC, RetainedHudCache.LAYER_STATIC_PACKETS))
        assertFalse(HudUnitRegions.inLayer(HudUnitRegions.REST_HOTBAR, RetainedHudCache.LAYER_STATIC_PACKETS))
        assertTrue(HudUnitRegions.intersects(longArrayOf(0L, 4L), longArrayOf(0L, 6L), 2))
        assertFalse(HudUnitRegions.intersects(longArrayOf(1L, 0L), longArrayOf(2L, 0L), 2))
        HudUnitRegions.GEOMETRY[RetainedHudCache.LAYER_HOTBAR_BARS] = 123
        HudUnitRegions.invalidateAll()
        assertEquals(-1, HudUnitRegions.GEOMETRY[RetainedHudCache.LAYER_HOTBAR_BARS])
        val inv = cache.substring(cache.indexOf("public static void invalidateAll()"), cache.indexOf("public static void destroy()"))
        assertTrue(inv.contains("HudUnitRegions.invalidateAll()"))
        val free = cache.substring(cache.indexOf("static void freeTargets()"), cache.indexOf("private static void shadowVanillaKeys("))
        assertTrue(free.contains("HudUnitRegions.invalidateAll()"))
    }

    @Test
    fun aLiveUnitInTheLayerForcesAFullCaptureEvenWhenItsKeyIsUnchanged() {
        val layer = HudUnits.LAYER[HudUnits.U_CONTEXT]
        val other = (0 until HudUnits.UNIT_COUNT).first { it != HudUnits.U_CONTEXT && it != HudUnits.U_HOTBAR && HudUnits.LAYER[it] == layer }
        val cap = LongArray(HudUnits.UNIT_COUNT) { 7L }
        val now = cap.copyOf()
        now[other] = 8L
        assertEquals(1 shl other, RetainedHudCache.movedUnits(layer, now, cap), "plain moved unit: partial")
        cap[HudUnits.U_CONTEXT] = HudKeys.LIVE
        now[HudUnits.U_CONTEXT] = HudKeys.LIVE
        assertEquals(-1, RetainedHudCache.movedUnits(layer, now, cap), "LIVE == LIVE: jump/locator bar must redraw, so full capture")
        now[HudUnits.U_CONTEXT] = 9L
        assertEquals(-1, RetainedHudCache.movedUnits(layer, now, cap), "LIVE at capture: kept pixels are stale")
        now.fill(7L); cap.fill(7L)
        assertEquals(0, RetainedHudCache.movedUnits(layer, now, cap))
    }
}
