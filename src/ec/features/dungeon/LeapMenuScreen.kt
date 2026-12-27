package adm.ec.features.dungeon

import adm.ec.AdmMod.mc
import adm.ec.skyblock.DungeonPlayer
import com.mojang.blaze3d.platform.InputConstants
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.PlayerFaceExtractor
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.client.input.KeyEvent
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.network.chat.Component

class LeapMenuScreen(private val backing: AbstractContainerScreen<*>) : Screen(Component.literal("Spirit Leap")) {
    private var entries: List<Pair<DungeonPlayer, Int>> = emptyList()

    override fun init() {
        entries = LeapMenu.sortedTeammates(backing)
    }

    private data class Rect(val x1: Int, val y1: Int, val x2: Int, val y2: Int) {
        fun contains(mx: Int, my: Int): Boolean = mx in x1 until x2 && my in y1 until y2
    }

    private fun cardRects(): List<Rect> {
        val scale = LeapMenu.renderScale.value.coerceIn(0.5f, 2.0f)
        val cardW = (150 * scale).toInt()
        val cardH = (76 * scale).toInt()
        val gap = (12 * scale).toInt()
        val totalW = cardW * 2 + gap
        val totalH = cardH * 2 + gap
        val startX = (width - totalW) / 2
        val startY = (height - totalH) / 2
        return listOf(
            Rect(startX, startY, startX + cardW, startY + cardH),
            Rect(startX + cardW + gap, startY, startX + cardW * 2 + gap, startY + cardH),
            Rect(startX, startY + cardH + gap, startX + cardW, startY + cardH * 2 + gap),
            Rect(startX + cardW + gap, startY + cardH + gap, startX + cardW * 2 + gap, startY + cardH * 2 + gap),
        )
    }

    override fun extractRenderState(graphics: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, a: Float) {
        entries = LeapMenu.sortedTeammates(backing)
        if (LeapMenu.leapVignette.value) {
            graphics.fill(0, 0, width, height, LeapMenu.leapVignetteColor.value.rgba)
        }

        val rects = cardRects()
        val titleY = (rects.first().y1 - 22).coerceAtLeast(8)
        graphics.centeredText(font, "§lSpirit Leap", width / 2, titleY, 0xFFFFFFFF.toInt())

        for (i in 0 until 4) {
            val r = rects[i]
            val pair = entries.getOrNull(i)
            val hovered = r.contains(mouseX, mouseY)

            if (pair == null) {
                graphics.fill(r.x1, r.y1, r.x2, r.y2, 0x6616161C)
                drawBorder(graphics, r, 0x66444455)
                graphics.centeredText(font, "§8Empty", (r.x1 + r.x2) / 2, (r.y1 + r.y2) / 2 - 4, 0xFF888888.toInt())
                continue
            }

            val player = pair.first
            val baseCol = LeapMenu.cardColor(player).rgba
            val fillCol = if (hovered) brighten(baseCol) else baseCol
            graphics.fill(r.x1, r.y1, r.x2, r.y2, fillCol)
            drawBorder(graphics, r, if (hovered) 0xFFFFFFFF.toInt() else ClassColors.colorFor(player.clazz).rgba)

            val scale = LeapMenu.renderScale.value.coerceIn(0.5f, 2.0f)
            val cy = (r.y1 + r.y2) / 2
            val faceSize = (34 * scale).toInt().coerceIn(18, (r.y2 - r.y1) - 14)
            val faceX = r.x1 + (10 * scale).toInt()
            val faceY = cy - faceSize / 2
            graphics.fill(faceX - 1, faceY - 1, faceX + faceSize + 1, faceY + faceSize + 1, ClassColors.colorFor(player.clazz).rgba)
            val skinTex = LeapMenu.resolveSkinTexture(player)
            PlayerFaceExtractor.extractRenderState(graphics, skinTex, faceX, faceY, faceSize, true, false, -1)

            val keyLabel = cornerKeyHint(i)
            if (keyLabel.isNotEmpty()) {
                val badge = "§7[$keyLabel]"
                graphics.text(font, badge, r.x2 - font.width(badge) - 5, r.y1 + 4, 0xFFCCCCCC.toInt(), true)
            }
            val textX = faceX + faceSize + (10 * scale).toInt()
            val maxTextW = (r.x2 - textX - 6).coerceAtLeast(24)
            val classLabel = player.clazz.name.lowercase().replaceFirstChar(Char::uppercase)
            val mainText = LeapMenu.fitText(font, if (LeapMenu.onlyClasses.value) classLabel else player.name, maxTextW)
            val subText = if (LeapMenu.onlyClasses.value) "" else classLabel

            graphics.text(font, mainText, textX, cy - (if (subText.isEmpty()) 4 else 9), 0xFFFFFFFF.toInt(), true)
            if (subText.isNotEmpty()) {
                graphics.text(font, subText, textX, cy + 3, 0xFFDDDDDD.toInt(), true)
            }
        }

        super.extractRenderState(graphics, mouseX, mouseY, a)
    }

    override fun mouseClicked(event: MouseButtonEvent, doubleClick: Boolean): Boolean {
        if (event.button() == InputConstants.MOUSE_BUTTON_LEFT) {
            val mx = event.x().toInt()
            val my = event.y().toInt()
            val rects = cardRects()
            for (i in 0 until 4) {
                val pair = entries.getOrNull(i) ?: continue
                if (rects[i].contains(mx, my)) {
                    LeapMenu.executeLeap(backing, pair.second, pair.first)
                    return true
                }
            }
        }
        return super.mouseClicked(event, doubleClick)
    }

    override fun keyPressed(event: KeyEvent): Boolean {
        if (!LeapMenu.onKeyRelease.value && handleLeapKey(event.key())) return true
        if (event.key() == InputConstants.KEY_ESCAPE) {
            onClose()
            return true
        }
        return super.keyPressed(event)
    }

    override fun keyReleased(event: KeyEvent): Boolean {
        if (LeapMenu.onKeyRelease.value && handleLeapKey(event.key())) return true
        return super.keyReleased(event)
    }

    private fun handleLeapKey(keyCode: Int): Boolean {
        if (keyCode == InputConstants.UNKNOWN.value) return false
        when (LeapMenu.keybindMode.value) {
            LeapMenu.KeybindMode.CORNER -> {
                val idx = when (keyCode) {
                    LeapMenu.topLeftKey.value.value -> 0
                    LeapMenu.topRightKey.value.value -> 1
                    LeapMenu.bottomLeftKey.value.value -> 2
                    LeapMenu.bottomRightKey.value.value -> 3
                    else -> -1
                }
                if (idx >= 0) {
                    val pair = entries.getOrNull(idx) ?: return false
                    LeapMenu.executeLeap(backing, pair.second, pair.first)
                    return true
                }
            }
            LeapMenu.KeybindMode.CLASS -> {
                val targetClass = when (keyCode) {
                    LeapMenu.archerKey.value.value -> adm.ec.skyblock.DungeonClass.ARCHER
                    LeapMenu.berserkerKey.value.value -> adm.ec.skyblock.DungeonClass.BERSERK
                    LeapMenu.healerKey.value.value -> adm.ec.skyblock.DungeonClass.HEALER
                    LeapMenu.mageKey.value.value -> adm.ec.skyblock.DungeonClass.MAGE
                    LeapMenu.tankKey.value.value -> adm.ec.skyblock.DungeonClass.TANK
                    else -> return false
                }
                val pair = entries.firstOrNull { it.first.clazz == targetClass } ?: return false
                LeapMenu.executeLeap(backing, pair.second, pair.first)
                return true
            }
        }
        return false
    }

    private fun cornerKeyHint(index: Int): String = when (LeapMenu.keybindMode.value) {
        LeapMenu.KeybindMode.CORNER -> when (index) {
            0 -> LeapMenu.topLeftKey.value.displayName.string
            1 -> LeapMenu.topRightKey.value.displayName.string
            2 -> LeapMenu.bottomLeftKey.value.displayName.string
            3 -> LeapMenu.bottomRightKey.value.displayName.string
            else -> ""
        }
        LeapMenu.KeybindMode.CLASS -> ""
    }

    private fun drawBorder(g: GuiGraphicsExtractor, r: Rect, color: Int) {
        g.fill(r.x1, r.y1, r.x2, r.y1 + 1, color)
        g.fill(r.x1, r.y2 - 1, r.x2, r.y2, color)
        g.fill(r.x1, r.y1 + 1, r.x1 + 1, r.y2 - 1, color)
        g.fill(r.x2 - 1, r.y1 + 1, r.x2, r.y2 - 1, color)
    }

    private fun brighten(argb: Int): Int {
        val a = (argb ushr 24) and 0xFF
        val r = (((argb ushr 16) and 0xFF) + 28).coerceAtMost(255)
        val g = (((argb ushr 8) and 0xFF) + 28).coerceAtMost(255)
        val b = ((argb and 0xFF) + 28).coerceAtMost(255)
        return (a shl 24) or (r shl 16) or (g shl 8) or b
    }

    override fun isPauseScreen(): Boolean = false

    override fun onClose() {
        mc.player?.closeContainer()
        mc.gui.setScreen(null)
    }
}
