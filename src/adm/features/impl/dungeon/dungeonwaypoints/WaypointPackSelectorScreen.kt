package com.adm.features.impl.dungeon.dungeonwaypoints

import androidx.compose.runtime.*
import com.adm.AdmMod
import com.adm.AdmMod.mc
import com.adm.clickgui.*
import com.adm.clickgui.ui.*
import com.adm.config.*
import com.adm.utils.modMessage
import com.adm.utils.render.*
import com.adm.utils.ui.animations.Easing
import com.adm.utils.ui.compose.*
import com.mojang.blaze3d.platform.InputConstants
import kotlinx.coroutines.launch
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.screens.Screen
import net.minecraft.network.chat.Component

private const val WIDTH = 340
private const val ROW_W = WIDTH - 16
private const val ROW_H = 24
private val panelCorners = Corners(GuiTheme.RADIUS)

@Composable
private fun ModalPanel(width: Int, height: () -> Int, content: @Composable () -> Unit): UiNode {
    val grow = remember { Animatable(0f) }; SideEffect { grow.animateTo(1f, 150, Easing.EASE_IN_OUT) }
    return Box(content).width(width).height { height() }
        .offset({ (mc.window.guiScaledWidth - width) / 2 }, { (mc.window.guiScaledHeight - height()) / 2 })
        .scale { 0.92f + 0.08f * grow.value }
        .drawBehind { g -> g.roundedShadow(x, y, right, bottom, GuiTheme.shadow.rgba, GuiTheme.PANEL_BLUR, panelCorners); g.roundedRect(x, y, right, bottom, GuiTheme.background.rgba, panelCorners) }
}

private fun UiNode.centerIn(width: Int, y: Int) = offset({ (width - this.width) / 2 }, { y })

@Composable
private fun NamePrompt(title: String, onDone: (String) -> Unit, onCancel: () -> Unit, dim: Boolean = true) {
    var typed by remember { mutableStateOf("") }; val field = remember { FocusRequester() }; val host = LocalHost.current
    DisposableEffect(host) { host.focus(field); onDispose {} }
    if (dim) Canvas(size = { mc.window.guiScaledWidth to mc.window.guiScaledHeight }) { g -> g.fill(x, y, right, bottom, 0x80000000.toInt()) }
    ModalPanel(240, { 80 }) {
        Text({ "§l$title" }).centerIn(240, 8)
        TextBox(typed, { typed = it }, placeholder = "Enter text", maxLength = 32, focusRequester = field).size(224, 20).at(8, 24)
        Button("Done", 100, 20) { onDone(typed) }.at(16, 52); Button("Cancel", 100, 20, onCancel).at(124, 52)
    }.onKey { e -> when (e.key) { InputConstants.KEY_RETURN, InputConstants.KEY_NUMPADENTER -> onDone(typed); InputConstants.KEY_ESCAPE -> onCancel(); else -> return@onKey false }; true }
}

internal class TextPromptScreen(heading: String, onDone: (String) -> Unit) : AdmScreen(Component.literal(heading)) {
    override val ui = UiHost { NamePrompt(heading, onDone, { mc.gui.setScreen(null) }, dim = false) }
    override fun extractRenderState(g: GuiGraphicsExtractor, mx: Int, my: Int, pt: Float) { super.extractRenderState(g, mx, my, pt); ui.render(g, width, height, mx, my) }
    override fun removed() { super.removed(); ui.dispose() }
}

class WaypointPackSelectorScreen(private val parent: Screen?) : AdmScreen(Component.literal("Waypoint Pack Manager")) {
    private class Ask(val title: String, val then: (String) -> Unit)
    private var epoch by mutableIntStateOf(0); private var names by mutableStateOf(WaypointPackFileUtils.packNames())
    private var busy by mutableStateOf(false); private var asking by mutableStateOf<Ask?>(null)
    private val countLabels = HashMap<String, String>(); private var countsAt = -1

    override val ui = UiHost { Manager(); asking?.let { ask -> key(ask) { NamePrompt(ask.title, { t -> asking = null; ask.then(t) }, { asking = null }) } } }
    override fun extractRenderState(g: GuiGraphicsExtractor, mx: Int, my: Int, pt: Float) { super.extractRenderState(g, mx, my, pt); ui.render(g, width, height, mx, my) }
    override fun removed() { super.removed(); ui.dispose() }
    private fun listViewport() = (mc.window.guiScaledHeight - 108).coerceIn(48, 224)
    private fun countLabel(pack: String): String {
        val at = WaypointStore.revision; if (at != countsAt) { countsAt = at; countLabels.clear() }
        return countLabels.getOrPut(pack) { WaypointStore.waypointCount(pack).let { if (it >= 0) "§a$it §7wp" else "§7? wp" } }
    }

    @Composable
    private fun Manager() {
        val doneY = { 60 + listViewport() }
        ModalPanel(WIDTH, { doneY() + 28 }) {
            Text({ "§lWaypoint Pack Manager" }).centerIn(WIDTH, 8)
            Button("Create Pack", 100, 20) { asking = Ask("Create Pack") { n -> if (n.isNotBlank()) busyWhile { WaypointStore.createPack(n) } } }.at(76, 24)
            Button("Import", 80, 20) { asking = Ask("Import as New Pack") { name -> val clip = mc.keyboardHandler.clipboard; busyWhile {
                val dec = DungeonWaypointConfig.decodeWaypoints(null, clip)
                if (dec == null) modMessage("§cFailed to decode waypoints from clipboard.") else if (WaypointStore.importPack(name, dec)) modMessage("§aImported waypoints as pack '$name'!")
            } } }.at(184, 24)
            if (busy) Text({ "§7Loading..." }).centerIn(WIDTH, 48 + listViewport() / 2) else Packs()
            Button("Done", 80, 20) { if (parent != null) mc.setScreenAndShow(parent) else mc.gui.setScreen(null) }.offset({ (WIDTH - 80) / 2 }, doneY)
        }
    }

    @Composable
    private fun Packs() {
        val chosen = remember(epoch) { DungeonWaypoints.selectedPackIds.toList() }; val editing = remember(epoch) { DungeonWaypoints.editPackId }; val scroll = remember { ScrollState() }
        Box { Column(4) { for (name in names) key(name) { PackRow(name, name in chosen, name == editing, names.size > 1) } }.offset(y = { scroll.offset }) }
            .width(ROW_W).height { val vp = listViewport(); scroll.maxScroll = height - vp; vp }.clip().at(8, 52).onScroll { scroll.by(it); true }
    }

    @Composable
    private fun PackRow(name: String, on: Boolean, editing: Boolean, deletable: Boolean) {
        val hover = remember { InteractionSource() }
        Box {
            Switch(on) { toggle(name) }.at(GuiTheme.PADDING, (ROW_H - SWITCH_HEIGHT) / 2)
            Box { Text({ (if (editing) "§e★ " else if (hover.hovered) "§f" else "§7") + name }).at(0, (ROW_H - 8) / 2) }.size(150, ROW_H).clip().hoverable(hover).clickable(onClick = { makeEditPack(name) }).at(36, 0)
            Text({ countLabel(name) }).at(190, (ROW_H - 8) / 2)
            Button("§7✎", 26, 18) { asking = Ask("Rename Pack") { to -> if (to.isNotBlank() && to != name) busyWhile { WaypointStore.renamePack(name, to) } } }.at(260, 3)
            Button(if (deletable) "§cX" else "§8X", 26, 18) { if (deletable) busyWhile { WaypointStore.deletePack(name) } }.at(292, 3)
        }.size(ROW_W, ROW_H).drawBehind { g ->
            if (editing) g.roundedRectOutlined(x, y, right, bottom, GuiTheme.surface.rgba, GuiTheme.accent.rgba, 1f, GuiTheme.RADIUS) else g.roundedRect(x, y, right, bottom, GuiTheme.surface.rgba, GuiTheme.RADIUS)
        }
    }

    private fun toggle(name: String) {
        val chosen = DungeonWaypoints.selectedPackIds
        if (name in chosen) { if (chosen.size == 1) return; if (name == DungeonWaypoints.editPackId) DungeonWaypoints.editPackId = chosen.first { it != name }; chosen.remove(name) } else chosen.add(name)
        commitSelection()
    }
    private fun makeEditPack(name: String) { if (name !in DungeonWaypoints.selectedPackIds) DungeonWaypoints.selectedPackIds.add(name); DungeonWaypoints.editPackId = name; commitSelection() }
    private fun commitSelection() { epoch++; val c = DungeonWaypoints.selectedPackIds.toList(); val e = DungeonWaypoints.editPackId; AdmMod.scope.launch { WaypointStore.selectPacks(c, e) } }
    private fun busyWhile(work: suspend () -> Unit) { busy = true; AdmMod.scope.launch { try { work() } finally { names = WaypointPackFileUtils.packNames(); epoch++; busy = false } } }
}
