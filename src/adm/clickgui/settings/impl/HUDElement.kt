package com.adm.clickgui.settings.impl

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.engineerclient.hud.HudPhaseRules
import com.engineerclient.hud.HudPhases
import com.adm.clickgui.settings.SettingState
import com.adm.AdmMod.mc
import net.minecraft.client.gui.GuiGraphicsExtractor

open class HudElement(
    x: Int,
    y: Int,
    var scale: Float,
    enabled: Boolean = true,
) {
    // the module's default, in the layout the defaults were drawn in (HudDefaultLayout, D53)
    val designX = x
    val designY = y
    // false until the player puts it somewhere (drag, keys, link, a saved placed position): an unplaced HUD follows
    // HudDefaultLayout at the current GUI size, so it starts on screen at every GUI scale and never on top of another
    var placed = false
        private set
    // HudDefaultLayout's answer for this HUD while unplaced
    var laidX = x
    var laidY = y

    // placed: screen fraction -> stable across window/GUI scale changes; px until window has a size
    private var shareX = Double.NaN
    private var shareY = Double.NaN
    private var pixelX = x
    private var pixelY = y

    var id = ""

    var phases = HudPhaseRules.ALWAYS
        set(v) { if (field != v) { field = v; HudPhases.changed() } }

    var link: String? = null
        private set
    private var linkDx = 0
    private var linkDy = 0
    private var anchor: HudElement? = null
    private var anchorId: String? = null
    private var walking = false

    fun parent(): HudElement? {
        val target = link ?: return null
        if (walking) return null
        if (anchorId != target) {
            val found = resolve(target) ?: return null
            anchor = found
            anchorId = target
        }
        return anchor
    }

    private inline fun <T> walk(block: () -> T): T {
        walking = true
        try {
            return block()
        } finally {
            walking = false
        }
    }

    fun linkTo(other: HudElement): Boolean {
        var step: HudElement? = other
        var depth = 0
        while (step != null && depth++ < 64) {
            if (step === this) return false
            step = step.parent()
        }
        val ownX = x
        val ownY = y
        link = other.id
        linkDx = ownX - other.x
        linkDy = ownY - other.y
        return true
    }

    fun unlink() {
        val ownX = x
        val ownY = y
        link = null
        x = ownX
        y = ownY
    }

    // freeze the default position as the placed one, before the first player edit of either axis
    private fun place() {
        if (placed) return
        val cx = com.engineerclient.hud.HudDefaultLayout.x(this)
        val cy = com.engineerclient.hud.HudDefaultLayout.y(this)
        placed = true
        layoutSizeEpoch++
        pixelX = cx; pixelY = cy
        val w = liveWidth()
        val h = liveHeight()
        shareX = if (w == 0) Double.NaN else cx.toDouble() / w
        shareY = if (h == 0) Double.NaN else cy.toDouble() / h
    }

    // back to the module default (editor reset, /adm reset): follows the default layout again
    fun resetPlacement() {
        if (link != null) unlink()
        placed = false
        layoutSizeEpoch++
        shareX = Double.NaN; shareY = Double.NaN
        pixelX = designX; pixelY = designY
    }

    var x: Int
        get() {
            val p = parent()
            if (p != null) return walk { p.x } + linkDx
            if (!placed) return com.engineerclient.hud.HudDefaultLayout.x(this)
            val w = liveWidth()
            if (w == 0) return pixelX
            if (shareX.isNaN()) shareX = pixelX.toDouble() / w
            return Math.round(shareX * w).toInt()
        }
        set(value) {
            val p = parent()
            if (p != null) {
                linkDx = value - walk { p.x }
                return
            }
            place()
            pixelX = value
            val w = liveWidth()
            shareX = if (w == 0) Double.NaN else value.toDouble() / w
        }

    var y: Int
        get() {
            val p = parent()
            if (p != null) return walk { p.y } + linkDy
            if (!placed) return com.engineerclient.hud.HudDefaultLayout.y(this)
            val h = liveHeight()
            if (h == 0) return pixelY
            if (shareY.isNaN()) shareY = pixelY.toDouble() / h
            return Math.round(shareY * h).toInt()
        }
        set(value) {
            val p = parent()
            if (p != null) {
                linkDy = value - walk { p.y }
                return
            }
            place()
            pixelY = value
            val h = liveHeight()
            shareY = if (h == 0) Double.NaN else value.toDouble() / h
        }

    // a show/hide toggle is a settings change: gates, watchers (the engines' setting syncs) and HudVersions.settings all see it
    var enabled: Boolean by SettingState(enabled) { com.adm.events.core.SubscribeWhile.changed() }

    var width: Int = 0
        private set
    var height: Int = 0
        private set

    val scaledWidth: Int get() = (width * scale).toInt()
    val scaledHeight: Int get() = (height * scale).toInt()

    var contentWidth: Int = 0
        private set
    private var widest = 0
    private var placedWidth = 0
    private val anchorWidth: Int get() = if (placedWidth > 0) placedWidth else widest

    // middle-third HUD centres content on placed box (placedWidth = editor example width, saved). Drawn before measure
    // -> uses last shown width (kept while hidden), the box itself until first shown; a changed offset bumps layoutEpoch
    // so the retained layer redraws next frame. leftAlign: icon+text lists stay left anywhere.
    var leftAlign = false
    val centerOffset: Int get() = centerOffsetAt(x)

    // drawn at `left` (OnScreen's on-screen clamp in play) instead of the saved x
    fun centerOffsetAt(left: Int): Int = if (!leftAlign && inMiddleAt(left)) centered(anchorWidth, contentWidth) else 0

    fun onMeasured(measuredWidth: Int, measuredHeight: Int, example: Boolean = false) {
        val before = centerOffset
        if (measuredWidth > 0) contentWidth = measuredWidth
        widest = if (example) measuredWidth else maxOf(widest, measuredWidth)
        if (example && measuredWidth > 0) placedWidth = measuredWidth
        width = when {
            measuredWidth == 0 -> 0
            inMiddle() -> anchorWidth
            else -> measuredWidth
        }
        if (!placed && (width != lastLaidW || measuredHeight != lastLaidH)) { lastLaidW = width; lastLaidH = measuredHeight; layoutSizeEpoch++ }
        height = measuredHeight
        if (centerOffset != before) layoutEpoch++
    }

    fun inMiddle(): Boolean = inMiddleAt(x)

    fun inMiddleAt(left: Int): Boolean {
        val w = liveWidth()
        if (w == 0) return false
        val middle = left + ((if (width > 0) width else anchorWidth) * scale).toInt() / 2
        return middle > w / 3 && middle < w * 2 / 3
    }

    private var lastLaidW = -1
    private var lastLaidH = -1

    // writes only a real move: an unplaced HUD is already kept on screen by its layout and stays unplaced
    fun clampToScreen() {
        val cx = x
        val cy = y
        val nx = cx.coerceIn(0, (mc.window.guiScaledWidth - scaledWidth).coerceAtLeast(0))
        val ny = cy.coerceIn(0, (mc.window.guiScaledHeight - scaledHeight).coerceAtLeast(0))
        if (nx != cx) x = nx
        if (ny != cy) y = ny
    }

    private fun liveWidth(): Int {
        val window = mc.window ?: return 0
        val w = window.guiScaledWidth
        return if (w > 0 && window.guiScaledHeight > 0) w else 0
    }

    private fun liveHeight(): Int {
        val window = mc.window ?: return 0
        val h = window.guiScaledHeight
        return if (h > 0 && window.guiScaledWidth > 0) h else 0
    }

    fun write(): JsonObject {
        val json = JsonObject()
        json.addProperty("x", x)
        json.addProperty("y", y)
        json.addProperty("placed", placed)
        if (!shareX.isNaN()) json.addProperty("fx", shareX)
        if (!shareY.isNaN()) json.addProperty("fy", shareY)
        json.addProperty("scale", scale)
        json.addProperty("enabled", enabled)
        if (placedWidth > 0) json.addProperty("w", placedWidth)
        val target = link
        if (target != null) {
            json.addProperty("link", target)
            json.addProperty("lx", linkDx)
            json.addProperty("ly", linkDy)
        }
        json.add("phases", HudPhaseRules.write(phases) ?: JsonArray())
        return json
    }

    fun read(element: JsonElement, toggleable: Boolean) {
        if (element !is JsonObject) return
        element.get("x")?.asInt?.let { pixelX = it; shareX = Double.NaN }
        element.get("y")?.asInt?.let { pixelY = it; shareY = Double.NaN }
        element.get("fx")?.asDouble?.let { shareX = it }
        element.get("fy")?.asDouble?.let { shareY = it }
        // configs before D53 have no "placed": a HUD left at its default saved exactly default / GUI size at first use
        val wasPlaced = element.get("placed")?.asBoolean
            ?: !savedDefault(designX, designY, pixelX, pixelY, shareX, shareY)
        if (placed != wasPlaced) { placed = wasPlaced; layoutSizeEpoch++ }
        if (!placed) { shareX = Double.NaN; shareY = Double.NaN; pixelX = designX; pixelY = designY }
        scale = element.get("scale")?.asFloat ?: scale
        enabled = !toggleable || element.get("enabled")?.asBoolean ?: enabled
        placedWidth = element.get("w")?.asInt ?: 0
        link = element.get("link")?.asString
        linkDx = element.get("lx")?.asInt ?: 0
        linkDy = element.get("ly")?.asInt ?: 0
        // absent only in configs from before PhaseSetting -> keep its migrated value
        element.get("phases")?.let { phases = HudPhaseRules.read(it) }
    }

    companion object {
        var resolve: (String) -> HudElement? = { null }
        var layoutEpoch = 0
            private set

        fun centered(box: Int, content: Int) = if (content > 0) (box - content) / 2 else 0

        fun layoutMoved() { layoutEpoch++ }

        // bumped when an unplaced HUD's size or any placement changes: HudDefaultLayout relayouts on it
        @JvmStatic var layoutSizeEpoch = 0

        // pre-D53 config: did this HUD only ever hold its default? The old code saved share = default / GUI size on first use,
        // so default / share gives back that GUI size, a whole number on both axes; a dragged position almost never does.
        fun savedDefault(designX: Int, designY: Int, savedX: Int, savedY: Int, fx: Double, fy: Double): Boolean {
            if (fx.isNaN() || fy.isNaN()) return savedX == designX && savedY == designY
            return axisDefault(designX, fx) && axisDefault(designY, fy)
        }

        private fun axisDefault(design: Int, share: Double): Boolean {
            if (design == 0) return share == 0.0
            if (share <= 0.0) return false
            val size = design / share
            return size >= 1.0 && Math.abs(size - Math.rint(size)) < 1e-6
        }
        const val MIN_SCALE = 0.5f
        const val MAX_SCALE = 5f
    }
}

fun GuiGraphicsExtractor.drawAtHud(hud: HudElement, content: GuiGraphicsExtractor.() -> Unit) {
    val pose = pose()
    pose.pushMatrix()
    pose.translate(hud.x.toFloat(), hud.y.toFloat())
    pose.scale(hud.scale)
    content()
    pose.popMatrix()
}
