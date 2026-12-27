package com.engineerclient.skyblock

import adm.ec.AdmMod
import adm.ec.events.ContainerContentsEvent
import adm.ec.events.GuiEvent
import adm.ec.events.ScreenCloseEvent
import adm.ec.events.SetSlotEvent
import adm.ec.events.core.on
import adm.ec.features.Category
import adm.ec.features.Module
import adm.ec.settings.impl.ActionSetting
import adm.ec.settings.impl.BooleanSetting
import adm.ec.utils.loreString
import adm.ec.utils.modMessage
import adm.ec.utils.noControlCodes
import com.engineerclient.mixin.ContainerScreenAccessor
import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.mojang.blaze3d.platform.InputConstants
import com.mojang.serialization.JsonOps
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.core.RegistryAccess
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.item.ItemStack
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Clean-room Storage Menu preview cache.
 * Snapshots Ender Chest pages and Backpacks when opened, persists them to
 * `config/adm/storage-cache.json`, and renders a crisp 9-column item preview grid
 * when hovering storage icons in `/storage` without clicking into them.
 */
object StoragePreview : Module(
    name = "Storage Previews",
    category = Category.SKYBLOCK,
    description = "Shows cached 9-column item previews when hovering Ender Chest pages and Backpacks in /storage.",
    key = null,
    toggled = true,
) {
    private val holdShiftForVanilla by BooleanSetting(
        "Hold Shift For Vanilla Tooltip",
        true,
        desc = "Shows the normal item tooltip while holding Shift over a Storage icon.",
    )
    private val showEmptyHint by BooleanSetting(
        "Show Uncached Hint",
        true,
        desc = "Shows a small hint on storage pages that have not been opened yet.",
    )
    private val clearCache by ActionSetting("Clear Storage Cache", desc = "Clears all cached Ender Chest and Backpack previews.") {
        memoryCache.clear()
        rawJsonCache.clear()
        saveAsync()
        modMessage("§aCleared Storage preview cache.")
    }

    private data class Snapshot(val label: String, val rows: Int, val items: Array<ItemStack>)

    private val memoryCache = ConcurrentHashMap<String, Snapshot>()
    private val rawJsonCache = ConcurrentHashMap<String, JsonObject>()
    private val gson = GsonBuilder().create()
    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "ec-storage-cache").apply { isDaemon = true } }
    private val cacheFile: Path by lazy { AdmMod.configDir.resolve("storage-cache.json") }
    @Volatile private var loadedDisk = false
    @Volatile private var lastLoadedRegistryId = 0

    private val EC_CONTAINER_RE = Regex("""^Ender Chest\s*\(Page\s*(\d+)/\d+\)""", RegexOption.IGNORE_CASE)
    private val BP_CONTAINER_RE = Regex("""\(Slot\s*#(\d+)\)\s*$""", RegexOption.IGNORE_CASE)
    private val EC_ICON_RE = Regex("""^Ender Chest Page\s*(\d+)""", RegexOption.IGNORE_CASE)
    private val BP_ICON_RE = Regex("""Backpack\s*Slot\s*(\d+)""", RegexOption.IGNORE_CASE)

    /** Parses an open container title into a storage cache key (`ec:<n>` or `bp:<n>`) and display label. */
    internal fun parseContainerKey(rawTitle: String): Pair<String, String>? {
        val clean = rawTitle.noControlCodes.trim()
        EC_CONTAINER_RE.find(clean)?.let { m ->
            val page = m.groupValues[1].toIntOrNull() ?: return null
            if (page in 1..18) return "ec:$page" to "Ender Chest #$page"
        }
        if (clean.contains("Backpack", ignoreCase = true)) {
            BP_CONTAINER_RE.find(clean)?.let { m ->
                val slot = m.groupValues[1].toIntOrNull() ?: return null
                if (slot in 1..36) return "bp:$slot" to "Backpack #$slot"
            }
        }
        return null
    }

    /** Parses a hovered `/storage` icon name into a storage cache key (`ec:<n>` or `bp:<n>`) and display label. */
    internal fun parseStorageIconKey(rawName: String, loreLines: List<String> = emptyList()): Pair<String, String>? {
        val clean = rawName.noControlCodes.trim()
        EC_ICON_RE.find(clean)?.let { m ->
            val page = m.groupValues[1].toIntOrNull() ?: return null
            if (page in 1..18) return "ec:$page" to "Ender Chest #$page"
        }
        BP_ICON_RE.find(clean)?.let { m ->
            val slot = m.groupValues[1].toIntOrNull() ?: return null
            if (slot in 1..36) return "bp:$slot" to "Backpack #$slot"
        }
        for (line in loreLines) {
            val l = line.noControlCodes.trim()
            BP_ICON_RE.find(l)?.let { m ->
                val slot = m.groupValues[1].toIntOrNull() ?: return null
                if (slot in 1..36) return "bp:$slot" to "Backpack #$slot"
            }
        }
        return null
    }

    /** Serializes a lightweight string map snapshot (used by unit tests & disk metadata). */
    internal fun encodeRawSnapshot(label: String, rows: Int, items: List<JsonElement>): JsonObject =
        JsonObject().apply {
            addProperty("label", label)
            addProperty("rows", rows)
            val arr = JsonArray()
            for (el in items) arr.add(el)
            add("items", arr)
        }

    internal fun decodeRawSnapshotHeader(obj: JsonObject): Pair<String, Int>? {
        val label = obj.get("label")?.takeIf { it.isJsonPrimitive }?.asString ?: return null
        val rows = obj.get("rows")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asInt ?: return null
        return label to rows.coerceIn(1, 6)
    }

    init {
        on<ContainerContentsEvent> {
            captureFromOpenScreen(menu)
        }
        on<SetSlotEvent> {
            val m = menu ?: return@on
            if (m.containerId == containerId) {
                captureFromOpenScreen(m)
            }
        }
        on<ScreenCloseEvent> {
            val cs = screen as? AbstractContainerScreen<*> ?: return@on
            captureScreen(cs, persist = true)
        }
        on<GuiEvent.DrawTooltip> {
            if (!enabled) return@on
            val cs = screen as? AbstractContainerScreen<*> ?: return@on
            if (renderHoverPreview(cs, guiGraphics, mouseX, mouseY)) {
                cancel()
            }
        }
    }

    private fun captureFromOpenScreen(menu: AbstractContainerMenu) {
        val screen = mc.gui.screen() as? AbstractContainerScreen<*> ?: return
        if (screen.menu !== menu) return
        captureScreen(screen, persist = false)
    }

    private fun captureScreen(screen: AbstractContainerScreen<*>, persist: Boolean) {
        if (!enabled) return
        val (key, label) = parseContainerKey(screen.title.string) ?: return
        val menu = screen.menu ?: return
        val invSize = mc.player?.inventory?.containerSize ?: 36
        val chestSlots = (menu.slots.size - invSize).coerceAtLeast(0)
        // Skip the top 9-slot SkyBlock navigation bar inside Ender Chest / Backpack screens.
        val bodyCount = (chestSlots - 9).coerceAtLeast(0)
        if (bodyCount < 9) return
        val rows = ((bodyCount + 8) / 9).coerceIn(1, 6)
        val total = rows * 9
        val items = Array(total) { ItemStack.EMPTY }
        for (i in 0 until minOf(total, bodyCount)) {
            val st = menu.getSlot(9 + i).item
            items[i] = if (st.isEmpty) ItemStack.EMPTY else st.copy()
        }
        memoryCache[key] = Snapshot(label, rows, items)
        val level = mc.level
        if (level != null) {
            encodeSnapshot(label, rows, items, level.registryAccess())?.let { encoded ->
                rawJsonCache[key] = encoded
            }
        }
        if (persist) saveAsync()
    }

    private fun ensureDiskLoaded(registryAccess: RegistryAccess?) {
        if (!loadedDisk) {
            loadedDisk = true
            runCatching {
                if (Files.isRegularFile(cacheFile)) {
                    val root = JsonParser.parseString(Files.readString(cacheFile))
                    if (root.isJsonObject) {
                        for ((k, v) in root.asJsonObject.entrySet()) {
                            if (v.isJsonObject) rawJsonCache[k] = v.asJsonObject
                        }
                    }
                }
            }
        }
        if (registryAccess == null) return
        val regId = System.identityHashCode(registryAccess)
        if (regId == lastLoadedRegistryId && memoryCache.size >= rawJsonCache.size) return
        lastLoadedRegistryId = regId
        val ops = registryAccess.createSerializationContext(JsonOps.INSTANCE)
        for ((k, obj) in rawJsonCache) {
            if (memoryCache.containsKey(k)) continue
            val (label, rows) = decodeRawSnapshotHeader(obj) ?: continue
            val arr = obj.getAsJsonArray("items") ?: continue
            val total = rows * 9
            val items = Array(total) { ItemStack.EMPTY }
            for (i in 0 until minOf(total, arr.size())) {
                val el = arr.get(i)
                if (el == null || el.isJsonNull) continue
                ItemStack.CODEC.parse(ops, el).result().ifPresent { parsed ->
                    items[i] = parsed
                }
            }
            memoryCache[k] = Snapshot(label, rows, items)
        }
    }

    private fun encodeSnapshot(label: String, rows: Int, items: Array<ItemStack>, registryAccess: RegistryAccess): JsonObject? {
        return runCatching {
            val ops = registryAccess.createSerializationContext(JsonOps.INSTANCE)
            val encoded = ArrayList<JsonElement>(items.size)
            for (st in items) {
                if (st.isEmpty) {
                    encoded.add(com.google.gson.JsonNull.INSTANCE)
                } else {
                    val res = ItemStack.CODEC.encodeStart(ops, st).result().orElse(null)
                    encoded.add(res ?: com.google.gson.JsonNull.INSTANCE)
                }
            }
            encodeRawSnapshot(label, rows, encoded)
        }.getOrNull()
    }

    private fun saveAsync() {
        val snapshot = JsonObject()
        for ((k, v) in rawJsonCache) snapshot.add(k, v.deepCopy())
        io.execute {
            runCatching {
                Files.createDirectories(cacheFile.parent)
                val tmp = cacheFile.resolveSibling("${cacheFile.fileName}.tmp")
                Files.writeString(tmp, gson.toJson(snapshot))
                Files.move(tmp, cacheFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            }
        }
    }

    private fun renderHoverPreview(
        screen: AbstractContainerScreen<*>,
        graphics: GuiGraphicsExtractor,
        mouseX: Int,
        mouseY: Int,
    ): Boolean {
        val title = screen.title.string.noControlCodes.trim()
        if (!title.equals("Storage", ignoreCase = true)) return false
        if (holdShiftForVanilla && (InputConstants.isKeyDown(InputConstants.KEY_LSHIFT) || InputConstants.isKeyDown(InputConstants.KEY_RSHIFT))) {
            return false
        }
        val slot = (screen as? ContainerScreenAccessor)?.ecHoveredSlot() ?: return false
        if (!slot.hasItem()) return false
        val stack = slot.item
        val (key, fallbackLabel) = parseStorageIconKey(
            stack.hoverName.string,
            runCatching { stack.loreString }.getOrDefault(emptyList()),
        ) ?: return false

        ensureDiskLoaded(mc.level?.registryAccess())
        val snap = memoryCache[key]
        val font = mc.font
        if (snap == null) {
            if (!showEmptyHint) return false
            val line1 = "§d$fallbackLabel"
            val line2 = "§7Open once to cache preview"
            val w = maxOf(font.width(line1), font.width(line2)) + 10
            val h = 24
            val x = (mouseX + 12).coerceIn(4, (screen.width - w - 4).coerceAtLeast(4))
            val y = (mouseY - h / 2).coerceIn(4, (screen.height - h - 4).coerceAtLeast(4))
            graphics.fill(x, y, x + w, y + h, 0xEC14141C.toInt())
            drawBorder(graphics, x, y, x + w, y + h, 0xFF6B5B95.toInt())
            graphics.text(font, line1, x + 5, y + 4, 0xFFFFFFFF.toInt(), true)
            graphics.text(font, line2, x + 5, y + 13, 0xFFBBBBBB.toInt(), true)
            return true
        }

        val used = snap.items.count { !it.isEmpty }
        val total = snap.items.size
        val header = "§d${snap.label} §7($used/$total)"
        val cell = 18
        val pad = 5
        val headerH = 12
        val gridW = 9 * cell
        val gridH = snap.rows * cell
        val panelW = maxOf(gridW + pad * 2, font.width(header) + pad * 2)
        val panelH = headerH + gridH + pad * 2

        var px = mouseX + 12
        if (px + panelW + 4 > screen.width) px = (mouseX - panelW - 10).coerceAtLeast(4)
        var py = mouseY - panelH / 2
        if (py + panelH + 4 > screen.height) py = (screen.height - panelH - 4).coerceAtLeast(4)
        if (py < 4) py = 4

        graphics.fill(px, py, px + panelW, py + panelH, 0xF012121A.toInt())
        drawBorder(graphics, px, py, px + panelW, py + panelH, 0xFF8B5CF6.toInt())
        graphics.text(font, header, px + pad, py + 4, 0xFFFFFFFF.toInt(), true)

        val gx0 = px + (panelW - gridW) / 2
        val gy0 = py + headerH + 2
        for (idx in 0 until total) {
            val col = idx % 9
            val row = idx / 9
            val sx = gx0 + col * cell
            val sy = gy0 + row * cell
            graphics.fill(sx + 1, sy + 1, sx + cell - 1, sy + cell - 1, 0xAA1F1F2A.toInt())
            val item = snap.items[idx]
            if (!item.isEmpty) {
                graphics.item(item, sx + 1, sy + 1)
                graphics.itemDecorations(font, item, sx + 1, sy + 1)
            }
        }
        return true
    }

    private fun drawBorder(g: GuiGraphicsExtractor, x1: Int, y1: Int, x2: Int, y2: Int, argb: Int) {
        g.fill(x1, y1, x2, y1 + 1, argb)
        g.fill(x1, y2 - 1, x2, y2, argb)
        g.fill(x1, y1 + 1, x1 + 1, y2 - 1, argb)
        g.fill(x2 - 1, y1 + 1, x2, y2 - 1, argb)
    }
}
