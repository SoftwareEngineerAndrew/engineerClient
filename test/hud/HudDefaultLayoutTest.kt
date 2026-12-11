package com.engineerclient.hud

import com.adm.clickgui.settings.impl.HudElement
import com.engineerclient.hud.HudDefaultLayout.Entry
import io.github.aeterna.Tunables
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

// D53 (player report: HUDs start off screen, hard to find). Defaults are positions in the 960x540 layout they were drawn in.
class HudDefaultLayoutTest {
    private fun run(es: List<Entry>, w: Int, h: Int) = HudDefaultLayout.layout(es, w, h, 960, 540, 2)

    @Test
    fun designSizeIsExactAndSmallerGuisScaleIntoTheScreen() {
        val e = Entry(900, 520, 50, 10, false)
        run(listOf(e), 960, 540)
        assertEquals(900 to 520, e.x to e.y, "unchanged at the design size: nobody's layout moves at GUI scale 2 on 1080p")
        run(listOf(e), 480, 270)
        assertEquals(430 to 260, e.x to e.y, "proportional (450,260), then the box kept on screen")
        assertTrue(e.x + e.width <= 480 && e.y + e.height <= 270)
    }

    @Test
    fun hudsSharingADefaultStackAndWrapIntoColumns() {
        val es = List(4) { Entry(10, 10, 40 + it, 100, true) } + Entry(10, 10, 30, 100, false)
        run(es, 480, 270)
        assertEquals(listOf(5 to 5, 5 to 107, 48 to 5, 48 to 107), es.take(4).map { it.x to it.y },
            "stacked downward 100+2 apart, a new column (widest 41 + gap 2) when the next would leave the screen")
        assertEquals(5 to 5, es[4].x to es[4].y, "a disabled or placed one does not take a slot")
    }

    @Test
    fun unmeasuredHudsTakeNoRoomAndNoWindowKeepsTheDesign() {
        val es = listOf(Entry(10, 10, 0, 0, true), Entry(10, 10, 20, 9, true))
        run(es, 480, 270)
        assertEquals(5 to 5, es[1].x to es[1].y)
        run(es, 0, 0)
        assertEquals(10 to 10, es[1].x to es[1].y)
    }

    @Test
    fun oldConfigsTellADefaultFromAPlacedHud() {
        // the old code saved share = default / GUI width (and height) at first use
        assertTrue(HudElement.savedDefault(400, 280, 200, 140, 400.0 / 480, 280.0 / 270))
        assertTrue(HudElement.savedDefault(10, 10, 10, 10, 10.0 / 640, 10.0 / 360))
        assertTrue(HudElement.savedDefault(0, 10, 0, 10, 0.0, 10.0 / 270))
        // dragged somewhere: default / share is not a whole GUI size on both axes
        assertFalse(HudElement.savedDefault(400, 280, 123, 77, 123.0 / 480, 77.0 / 270))
        assertFalse(HudElement.savedDefault(10, 10, 37, 10, 37.0 / 480, 10.0 / 270))
        // no fraction saved (window had no size): only the exact default pixels count
        assertTrue(HudElement.savedDefault(10, 10, 10, 10, Double.NaN, Double.NaN))
        assertFalse(HudElement.savedDefault(10, 10, 11, 10, Double.NaN, Double.NaN))
    }

    @Test
    fun guessedNumbersAreTunables() {
        assertEquals(960, Tunables.DEF_HUD_DESIGN_W)
        assertEquals(540, Tunables.DEF_HUD_DESIGN_H)
        assertEquals(2, Tunables.DEF_HUD_DEFAULT_GAP)
        assertTrue(Tunables.describeHud().contains("hud defaults 960x540 gap 2"))
    }

    // cp20 crashed at startup: HudDefaultLayout ran during mod init (CoreHuds.made read hud.x) and `val window = mc.window`
    // carried a Kotlin not-null check on a getter that is null before the window exists. Neither may come back.
    @Test
    fun nothingDuringModInitNeedsAWindow() {
        val n = org.objectweb.asm.tree.ClassNode()
        javaClass.classLoader.getResourceAsStream("com/engineerclient/hud/HudDefaultLayout.class")!!
            .use { org.objectweb.asm.ClassReader(it.readBytes()).accept(n, 0) }
        val ensure = n.methods.single { it.name == "ensure" }
        // a not-null intrinsic names the checked expression in the LDC before it: none may guard the window
        val insns = ensure.instructions.toArray()
        val guarded = insns.indices.filter { i ->
            val c = insns[i]
            c is org.objectweb.asm.tree.MethodInsnNode && c.owner == "kotlin/jvm/internal/Intrinsics" && c.name.startsWith("checkNotNull")
        }.mapNotNull { i -> (insns[i - 1] as? org.objectweb.asm.tree.LdcInsnNode)?.cst as? String }
        assertTrue(guarded.none { "indow" in it }, "no not-null check on the window in ensure(): $guarded")
        assertTrue(insns.any { it is org.objectweb.asm.tree.MethodInsnNode && it.name == "getWindow" }, "still reads the window")
        val made = java.nio.file.Files.readString(java.nio.file.Path.of("src/CoreHuds.kt")).substringAfter("fun made(").substringBefore("\n    }")
        assertFalse("value.x" in made || "value.y" in made, "made() runs at mod init: design position only")
    }
}
