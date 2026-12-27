package com.engineerclient.skyblock

import adm.ec.settings.impl.BooleanSetting
import adm.ec.settings.impl.NumberSetting
import adm.ec.events.LevelEvent
import adm.ec.events.MessageEvent
import adm.ec.events.RenderExtractEvent
import adm.ec.events.core.on
import adm.ec.features.Category
import adm.ec.features.Module
import adm.ec.utils.modMessage
import com.engineerclient.EngineerClient
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.client.gui.screens.inventory.ContainerScreen
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.network.chat.Component
import net.minecraft.network.protocol.game.ClientboundContainerSetContentPacket
import net.minecraft.network.protocol.game.ClientboundContainerSetSlotPacket
import net.minecraft.network.protocol.game.ClientboundOpenScreenPacket
import net.minecraft.network.protocol.game.ServerboundContainerClosePacket
import java.util.concurrent.ThreadLocalRandom
import net.minecraft.world.SimpleContainer
import net.minecraft.world.entity.player.Inventory
import net.minecraft.world.inventory.ChestMenu
import net.minecraft.world.inventory.ContainerInput
import net.minecraft.world.inventory.MenuType
import net.minecraft.world.inventory.Slot
import net.minecraft.world.item.ItemStack

object PingMenus : Module(
    name = "50 Ping Menus",
    category = Category.SKYBLOCK,
    description = "Wardrobe, loadouts, pets and stats open visually in 0ms; clicks always wait for real server load plus a natural reaction delay.",
) {
    private val wardrobeOn by BooleanSetting("Wardrobe", true, desc = "/wardrobe, /armor and /equipment.")
    private val loadoutsOn by BooleanSetting("Loadouts", true, desc = "/loadouts and /loadout.")
    private val petsOn by BooleanSetting("Pets", true, desc = "/pets.")
    private val statsOn by BooleanSetting("Stats", true, desc = "/stats.")
    private val menuOn by BooleanSetting("SkyBlock Menu Buttons", true, desc = "The SkyBlock Menu's Pets, Loadouts and Stats buttons too.")
    private val highlight by BooleanSetting("Show Queued", true, desc = "Marks the slots of clicks still waiting.")
    private val queueClose by BooleanSetting(
        "Queue Close Until Clicks Finish",
        false,
        desc = "Off: closing the menu drops unsent queued clicks immediately. On: pressing Esc/Close keeps the menu open until queued clicks finish, then closes cleanly.",
    )
    private val timeout by NumberSetting("Timeout", 4000, 500..10000, 100, unit = "ms", desc = "Gives up on a menu that hasn't finished opening by then.")

    private const val FIRST_CLICK_DELAY_MS = 65L
    private const val FIRST_CLICK_JITTER_MS = 45L
    private const val NEXT_CLICK_DELAY_MS = 110L
    private const val NEXT_CLICK_JITTER_MS = 50L
    private const val STATS_CLICK_DELAY_MS = 350L
    private const val STATS_CLICK_JITTER_MS = 60L
    private const val PER_SLOT_QUIET_MS = 100L
    private const val ABANDONED_CLOSE_DELAY_MS = 65L
    private const val ABANDONED_CLOSE_JITTER_MS = 35L
    private const val THROTTLE_BACKOFF_MS = 500L
    private const val NO_OP_RESPONSE_MIN_MS = 250L
    private const val NO_OP_RESPONSE_MAX_MS = 1000L
    const val FAKE_ID = 1_000_050

    internal enum class Kind(val commands: Set<String>, val button: String?, val match: Regex) {
        WARDROBE(setOf("wardrobe", "armor"), null, Regex("""(\(\d+/\d+\) )?Armor Sets""")),
        EQUIPMENT(setOf("equipment"), null, Regex("""(\(\d+/\d+\) )?Equipment Sets""")),
        LOADOUTS(setOf("loadouts", "loadout"), "Loadouts", Regex("""(\(\d+/\d+\) )?Loadouts""")),
        PETS(setOf("pets"), "Pets", Regex("""(\(\d+/\d+\) )?Pets""")),
        STATS(setOf("stats"), "Stats & Equipment", Regex("""(\(\d+/\d+\) )?(Stats & Equipment|Your (Equipment and Stats|Stats Breakdown))""")),
    }

    private val NAV = setOf("Next Page", "Previous Page", "Go Back")
    private val PAGED = Regex("""^\((\d+)/(\d+)\) (.*)$""")

    private class Snapshot(val title: Component, val type: MenuType<ChestMenu>, val rows: Int, val items: List<ItemStack>)
    private val cache = object : LinkedHashMap<String, Snapshot>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Snapshot>?) = size > 48
    }
    private val firstTitle = HashMap<Kind, String>()

    private class Click(val slot: Int, val button: Int, val input: ContainerInput, val name: String?, val nav: Boolean, val petClose: Boolean, val page: String)

    private class Pending(val kind: Kind, val coveredId: Int, val sentAt: Long = System.currentTimeMillis()) {
        val clicks = ArrayDeque<Click>()
        var fake: FakeScreen? = null
        var closeAfterDrain = false
        var droppedBeforeOpen = false
        var deferredCloseId = -1
        var deferredCloseAt = -1L
        var coveredClosedByServer = false
        var nextJitterMs = rollJitter(FIRST_CLICK_JITTER_MS)
        var frozen = false
        var petsLocked = false
        var awaitingOpen = true
        var firstOpen = true
        var contentReady = false
        var expectedChestSlots = 54
        var sawInitSlot = false
        var lastInitSlotAt = -1L
        var realId = -1
        var since = sentAt
        var openRttMs = 100L
        var realPageArrivedAt = -1L
        var lastReopenArrivedAt = -1L
        var pendingScreenSwap = false
        var staleDisplayId = -1
        var openedEarly = false
        var clickCount = 0
        var prevClickSentAt = -1L
        var lastClickSentAt = -1L
        var awaitingClickResponse = false
        var clickResponseArrivedAt = -1L
        var throttleUntil = -1L
    }

    private var pending: Pending? = null
    private var replaying = false
    private var openerKind: Kind? = null
    private var openerId = -1
    private var curId = -1
    private var curTitle: Component? = null

    private fun rollJitter(maxMs: Long): Long =
        if (maxMs <= 0L) 0L else ThreadLocalRandom.current().nextLong(maxMs + 1L)

    private fun on(kind: Kind) = enabled && when (kind) {
        Kind.WARDROBE, Kind.EQUIPMENT -> wardrobeOn
        Kind.LOADOUTS -> loadoutsOn
        Kind.PETS -> petsOn
        Kind.STATS -> statsOn
    }

    internal enum class CloseAction { CLOSE_NOW_DROP_QUEUE, HOLD_OPEN_UNTIL_DRAINED }

    internal fun decideCloseAction(
        queueCloseEnabled: Boolean,
        hasQueuedClicks: Boolean,
        alreadyHoldingClose: Boolean,
    ): CloseAction =
        if (queueCloseEnabled && hasQueuedClicks && !alreadyHoldingClose) CloseAction.HOLD_OPEN_UNTIL_DRAINED
        else CloseAction.CLOSE_NOW_DROP_QUEUE

    internal fun nextContainerId(lastId: Int): Int = if (lastId in 1..100) (lastId % 100) + 1 else 1

    internal fun isPetGridSlot(slot: Int, rows: Int): Boolean = rows >= 6 && slot in 10..43 && (slot % 9) in 1..7

    internal fun computeFirstClickDispatchAt(
        realGuiArrivedAt: Long,
        firstClickDelayMs: Long = FIRST_CLICK_DELAY_MS,
        jitterMs: Long = 0L,
    ): Long {
        if (realGuiArrivedAt < 0L) return Long.MAX_VALUE
        return realGuiArrivedAt + firstClickDelayMs + jitterMs
    }

    internal fun nextClickDelayMs(kind: Kind): Long =
        if (kind == Kind.STATS) STATS_CLICK_DELAY_MS else NEXT_CLICK_DELAY_MS

    internal fun isTrackedSlot(kind: Kind, slot: Int, rows: Int): Boolean {
        val chestSlots = rows * 9
        return if (kind == Kind.STATS) slot in 0 until (chestSlots + 36) else slot in 0 until chestSlots
    }

    internal fun isPerSlotSyncComplete(slot: Int, expectedChestSlots: Int): Boolean =
        slot >= expectedChestSlots - 1

    internal fun computeNoOpResponseCeilingMs(clickDelayMs: Long, openRttMs: Long): Long =
        maxOf(clickDelayMs, openRttMs + 100L, NO_OP_RESPONSE_MIN_MS).coerceAtMost(NO_OP_RESPONSE_MAX_MS)

    private val CONTROL_CODES = Regex("""§.""")

    internal fun isThrottleMessage(message: String): Boolean {
        val clean = CONTROL_CODES.replace(message, "").trim()
        return clean.equals("Whow! Slow down there!", ignoreCase = true) ||
            clean.equals("Woah! Slow down there!", ignoreCase = true) ||
            clean.equals("Woah slow down, you're doing that too fast!", ignoreCase = true) ||
            clean.equals("This menu has been throttled! Please slow down...", ignoreCase = true)
    }

    internal fun isMenuResponseChat(kind: Kind, message: String): Boolean {
        val clean = CONTROL_CODES.replace(message, "").trim()
        return when (kind) {
            Kind.LOADOUTS -> clean.startsWith("You equipped ") || clean.endsWith(" is already equipped!")
            Kind.PETS -> clean.startsWith("You summoned your ") || clean.startsWith("You despawned your ")
            else -> false
        }
    }

    private fun chestSlotCount(type: MenuType<*>): Int = when (type) {
        MenuType.GENERIC_9x1 -> 9
        MenuType.GENERIC_9x2 -> 18
        MenuType.GENERIC_9x3 -> 27
        MenuType.GENERIC_9x4 -> 36
        MenuType.GENERIC_9x5 -> 45
        MenuType.GENERIC_9x6 -> 54
        else -> 54
    }

    internal fun computeStatsReopenFloor(lastReopenArrivedAt: Long): Long =
        if (lastReopenArrivedAt < 0L) -1L else lastReopenArrivedAt + STATS_CLICK_DELAY_MS - 75L

    private fun effectiveThrottleUntil(p: Pending): Long {
        val statsFloor = if (p.kind == Kind.STATS) computeStatsReopenFloor(p.lastReopenArrivedAt) else -1L
        return maxOf(p.throttleUntil, statsFloor)
    }

    internal fun computeNextClickDispatchAt(
        prevClickSentAt: Long,
        lastResponseArrivedAt: Long,
        nextClickDelayMs: Long = NEXT_CLICK_DELAY_MS,
        throttleUntil: Long = -1L,
        jitterMs: Long = 0L,
    ): Long {
        if (lastResponseArrivedAt < 0L) return Long.MAX_VALUE
        val floor = maxOf(prevClickSentAt + nextClickDelayMs + jitterMs, throttleUntil)
        return maxOf(floor, lastResponseArrivedAt + (jitterMs / 2L))
    }

    private fun isPetClosingClick(kind: Kind, slot: Int, rows: Int, item: ItemStack?, nav: Boolean, input: ContainerInput): Boolean {
        if (kind != Kind.PETS || nav || input != ContainerInput.PICKUP) return false
        if (!isPetGridSlot(slot, rows)) return false
        if (item == null || item.isEmpty) return false
        val path = BuiltInRegistries.ITEM.getKey(item.item).path
        return !path.endsWith("stained_glass_pane")
    }

    init {
        on<RenderExtractEvent> {
            guard("show") {
                tryShow()
                pending?.let(::drainReady)
            }
        }
        on<MessageEvent.Chat> {
            if (!mc.isSameThread) return@on
            guard("chat") {
                val p = pending ?: return@guard
                val now = System.currentTimeMillis()
                if (isThrottleMessage(text)) {
                    val delay = nextClickDelayMs(p.kind)
                    val delta = if (p.prevClickSentAt > 0L && p.lastClickSentAt > 0L) p.lastClickSentAt - p.prevClickSentAt else -1L
                    EngineerClient.logger.info(
                        "[ec] 50 ping menus throttled: kind={} clickDeltaMs={} configuredDelayMs={} queuedRemaining={}",
                        p.kind, delta, delay, p.clicks.size,
                    )
                    p.throttleUntil = maxOf(p.throttleUntil, now + maxOf(delay, THROTTLE_BACKOFF_MS))
                    if (p.awaitingClickResponse && !p.petsLocked) {
                        p.awaitingClickResponse = false
                        p.clickResponseArrivedAt = now
                    }
                    p.since = now
                } else if (p.awaitingClickResponse && !p.petsLocked && isMenuResponseChat(p.kind, text)) {
                    p.awaitingClickResponse = false
                    p.clickResponseArrivedAt = now
                    p.since = now
                    drainReady(p)
                }
            }
        }
    }

    @JvmStatic
    fun onCommand(command: String) = guard("command") {
        val c = command.trim()
        if (c.contains(' ')) return@guard
        val kind = Kind.entries.firstOrNull { c.lowercase() in it.commands } ?: return@guard
        begin(kind, -1)
    }

    @JvmStatic
    fun onClick(containerId: Int, slot: Int, button: Int, input: ContainerInput): Boolean {
        if (replaying) return false
        if (containerId == FAKE_ID) {
            guard("queue") { queue(slot, button, input) }
            return true
        }
        val active = pending
        val matchesRealOrStale = active != null && !active.awaitingOpen &&
            (containerId == active.realId || (active.staleDisplayId >= 0 && containerId == active.staleDisplayId))
        if (matchesRealOrStale) {
            var handled = false
            guard("real-queue") {
                if (active.petsLocked || active.closeAfterDrain) {
                    handled = true
                    return@guard
                }
                val isStale = active.staleDisplayId >= 0 && containerId == active.staleDisplayId
                val screenMenu = if (isStale) (mc.gui.screen() as? AbstractContainerScreen<*>)?.menu else mc.player?.containerMenu
                val rows = (screenMenu as? ChestMenu)?.rowCount ?: 6
                if (!isTrackedSlot(active.kind, slot, rows)) return@guard
                val item = if (screenMenu != null && screenMenu.containerId == containerId) screenMenu.slots.getOrNull(slot)?.item else null
                val name = item?.hoverName?.string
                if (name == "Close" && input == ContainerInput.PICKUP) {
                    when (decideCloseAction(queueClose, active.clicks.isNotEmpty(), active.closeAfterDrain)) {
                        CloseAction.HOLD_OPEN_UNTIL_DRAINED -> {
                            active.closeAfterDrain = true
                            active.frozen = true
                            handled = true
                        }
                        CloseAction.CLOSE_NOW_DROP_QUEUE -> {
                            active.clicks.clear()
                            if (isStale) {
                                closeHeadless(active.realId)
                                mc.gui.setScreen(null)
                                handled = true
                            }
                            pending = null
                        }
                    }
                    return@guard
                }
                val nav = name in NAV
                val petClose = isPetClosingClick(active.kind, slot, rows, item, nav, input)
                val now = System.currentTimeMillis()
                finalizePerSlotInitIfQuiet(active, now)
                releaseStaleClickResponse(active, now)
                val throttle = effectiveThrottleUntil(active)
                val realReady = active.contentReady
                val dispatchAt = if (active.clickCount == 0) {
                    maxOf(
                        computeFirstClickDispatchAt(if (realReady) active.realPageArrivedAt else -1L, FIRST_CLICK_DELAY_MS, active.nextJitterMs),
                        throttle,
                    )
                } else {
                    val respAt = if (realReady && !active.awaitingClickResponse) active.clickResponseArrivedAt else -1L
                    computeNextClickDispatchAt(active.lastClickSentAt, respAt, nextClickDelayMs(active.kind), throttle, active.nextJitterMs)
                }
                if (active.clicks.isEmpty() && realReady && now >= dispatchAt && !petClose) {
                    active.clickCount++
                    active.prevClickSentAt = active.lastClickSentAt
                    active.lastClickSentAt = now
                    active.since = now
                    active.nextJitterMs = rollJitter(if (active.kind == Kind.STATS) STATS_CLICK_JITTER_MS else NEXT_CLICK_JITTER_MS)
                    active.awaitingClickResponse = true
                    active.clickResponseArrivedAt = -1L
                    if (nav) {
                        active.awaitingOpen = true
                        active.contentReady = false
                        active.sawInitSlot = false
                        active.lastInitSlotAt = -1L
                        active.realPageArrivedAt = -1L
                    }
                    // real menu replaced the clicked one
                    if (containerId != active.realId) {
                        val p = mc.player
                        val gm = mc.gameMode
                        if (p != null && gm != null && p.containerMenu.containerId == active.realId && slot in p.containerMenu.slots.indices) {
                            replaying = true
                            try { gm.handleContainerInput(active.realId, slot, button, input, p) } finally { replaying = false }
                            handled = true
                        }
                    }
                    return@guard
                }
                active.clicks.addLast(Click(slot, button, input, name, nav, petClose, curTitle?.string ?: ""))
                if (petClose) active.petsLocked = true
                drainReady(active)
                handled = true
            }
            if (handled) return true
        }
        guard("opener") {
            openerKind = null
            if (!enabled || !menuOn || pending != null) return@guard
            val screen = mc.gui.screen() as? AbstractContainerScreen<*> ?: return@guard
            if (screen.title.string != "SkyBlock Menu" || input != ContainerInput.PICKUP) return@guard
            val name = screen.menu.slots.getOrNull(slot)?.item?.hoverName?.string ?: return@guard
            openerKind = Kind.entries.firstOrNull { it.button == name }
            openerId = containerId
        }
        return false
    }

    @JvmStatic
    fun afterClick() {
        val kind = openerKind ?: return
        openerKind = null
        guard("opener") { begin(kind, openerId) }
    }

    private fun begin(kind: Kind, coveredId: Int) {
        if (!on(kind) || pending != null) return
        pending = Pending(kind, coveredId)
        tryShow()
    }

    private fun tryShow() {
        val p = pending ?: return
        if (p.fake != null || p.droppedBeforeOpen || p.closeAfterDrain || !p.awaitingOpen || !p.firstOpen) return
        val title = firstTitle[p.kind] ?: return
        val snap = cache[title] ?: return
        val screen = mc.gui.screen()
        val free = if (p.coveredId < 0) screen == null
            else screen is AbstractContainerScreen<*> && screen.menu.containerId == p.coveredId
        if (free) show(p, title, snap)
    }

    private fun show(p: Pending, title: String, snap: Snapshot) {
        val player = mc.player ?: return
        val menu = ChestMenu(snap.type, FAKE_ID, player.inventory, SimpleContainer(snap.rows * 9), snap.rows)
        for (i in 0 until snap.rows * 9) menu.slots[i].set(snap.items[i].copy())
        val screen = FakeScreen(menu, player.inventory, snap.title, title)
        p.fake = screen
        p.openedEarly = true
        player.containerMenu = menu
        mc.gui.setScreen(screen)
    }

    private class FakeScreen(menu: ChestMenu, inventory: Inventory, title: Component, val key: String) : ContainerScreen(menu, inventory, title) {
        val rows = menu.rowCount

        override fun onClose() = guard("close") { closedByPlayer(this) }

        override fun extractSlot(g: GuiGraphicsExtractor, slot: Slot, mouseX: Int, mouseY: Int) {
            super.extractSlot(g, slot, mouseX, mouseY)
            val p = pending ?: return
            if (highlight && p.fake === this && p.clicks.any { it.slot == slot.index && it.page == key })
                g.fill(slot.x, slot.y, slot.x + 16, slot.y + 16, 0x8055FF55.toInt())
        }
    }

    private fun queue(slot: Int, button: Int, input: ContainerInput) {
        val p = pending ?: return
        val fake = p.fake ?: return
        if (p.frozen || p.petsLocked || p.closeAfterDrain) return
        if (!isTrackedSlot(p.kind, slot, fake.rows)) return
        val item = fake.menu.slots[slot].item
        val name = item.hoverName.string
        if (name == "Close" && input == ContainerInput.PICKUP) { closedByPlayer(fake); return }
        val nav = name in NAV
        val petClose = isPetClosingClick(p.kind, slot, fake.rows, item, nav, input)
        p.clicks.addLast(Click(slot, button, input, name, nav, petClose, fake.key))
        if (petClose) {
            p.petsLocked = true
            drainReady(p)
            return
        }
        if (nav) {
            val target = turn(fake.key, name)
            val snap = target?.let(cache::get)
            if (snap != null) show(p, target, snap) else p.frozen = true
        }
        drainReady(p)
    }

    private fun turn(title: String, arrow: String): String? {
        val m = PAGED.matchEntire(title) ?: return null
        val page = m.groupValues[1].toInt()
        val pages = m.groupValues[2].toInt()
        val to = when (arrow) { "Next Page" -> page + 1; "Previous Page" -> page - 1; else -> return null }
        if (to !in 1..pages) return null
        return "($to/$pages) ${m.groupValues[3]}"
    }

    private fun closedByPlayer(screen: FakeScreen) {
        val p = pending
        if (p != null && p.fake === screen &&
            decideCloseAction(queueClose, p.clicks.isNotEmpty(), p.closeAfterDrain) == CloseAction.HOLD_OPEN_UNTIL_DRAINED
        ) {
            p.closeAfterDrain = true
            p.frozen = true
            return
        }
        val player = mc.player
        if (p == null || p.fake !== screen) {
            if (player != null && player.containerMenu === screen.menu) player.containerMenu = player.inventoryMenu
            if (mc.gui.screen() === screen) mc.gui.setScreen(null)
            return
        }
        p.clicks.clear()
        p.closeAfterDrain = false
        p.fake = null
        if (!p.awaitingOpen && p.realId >= 0) {
            // server window already open behind FakeScreen (multi-page chain): close on wire too
            pending = null
            closeHeadless(p.realId)
            if (mc.gui.screen() === screen) mc.gui.setScreen(null)
            return
        }
        if (player != null && player.containerMenu === screen.menu) player.containerMenu = player.inventoryMenu
        if (mc.gui.screen() === screen) mc.gui.setScreen(null)
        p.droppedBeforeOpen = true
    }

    @JvmStatic
    fun onOpen(packet: ClientboundOpenScreenPacket): Boolean {
        var cancel = false
        guard("open") {
            snapshotCurrent()
            val now = System.currentTimeMillis()
            curId = packet.containerId
            curTitle = packet.title
            val title = packet.title.string
            val p = pending ?: run {
                if (!enabled) return@guard
                val matched = Kind.entries.firstOrNull { it.match.matches(title) }?.takeIf(::on) ?: return@guard
                Pending(matched, -1, now).also {
                    it.firstOpen = false
                    pending = it
                }
            }
            if (p.deferredCloseId >= 0) {
                // Previous abandoned menu was waiting to close; the new OpenScreen replaces it on the server.
                p.deferredCloseId = -1
                pending = null
                return@guard
            }
            if (!p.kind.match.matches(title)) { abort(p); return@guard }
            if (p.droppedBeforeOpen) {
                // fake menu already closed + queued clicks dropped: close server window immediately so the client
                // never sends movement/use packets while the server still believes a container is open.
                mc.connection?.send(ServerboundContainerClosePacket(packet.containerId))
                p.deferredCloseId = -1
                p.awaitingOpen = false
                pending = null
                cancel = true
                return@guard
            }
            if (p.firstOpen || p.realId < 0) {
                firstTitle.putIfAbsent(p.kind, title)
                if (p.firstOpen) p.openRttMs = (now - p.sentAt).coerceIn(20L, 400L)
            } else {
                p.lastReopenArrivedAt = now
                if (p.awaitingClickResponse) {
                    p.awaitingClickResponse = false
                    p.clickResponseArrivedAt = now
                }
            }
            p.firstOpen = false
            p.awaitingOpen = false
            p.contentReady = false
            p.sawInitSlot = false
            p.lastInitSlotAt = -1L
            p.expectedChestSlots = chestSlotCount(packet.type)
            p.realId = packet.containerId
            p.since = now
            val player = mc.player ?: return@guard
            val curScreen = mc.gui.screen()
            if (p.fake != null) {
                // keep FakeScreen until real contents arrive (avoids ~220 ms empty-chest flash)
                p.pendingScreenSwap = true
                p.staleDisplayId = -1
                player.containerMenu = packet.type.create(packet.containerId, player.inventory)
                cancel = true
            } else if (curScreen is ContainerScreen && curScreen.menu.containerId != packet.containerId) {
                // same-kind refresh (/stats, /loadouts reopen after click): keep filled screen, swap atomically on contentReady
                p.pendingScreenSwap = true
                p.staleDisplayId = curScreen.menu.containerId
                player.containerMenu = packet.type.create(packet.containerId, player.inventory)
                cancel = true
            } else {
                p.pendingScreenSwap = false
                p.staleDisplayId = -1
            }
        }
        return cancel
    }

    @JvmStatic
    fun onContent(packet: ClientboundContainerSetContentPacket) = guard("content") {
        if (packet.containerId() == curId) snapshotCurrent()
        val p = pending ?: return@guard
        if (p.awaitingOpen) return@guard
        val now = System.currentTimeMillis()
        if (packet.containerId() == p.realId) {
            if (mc.player?.containerMenu?.containerId != p.realId) return@guard
            if (!p.contentReady) {
                p.contentReady = true
                p.realPageArrivedAt = now
                promoteDisplayToReal(p)
            }
            if (p.awaitingClickResponse) {
                p.awaitingClickResponse = false
                p.clickResponseArrivedAt = now
                if (p.petsLocked && p.clicks.isEmpty()) p.petsLocked = false
            }
            p.since = now
            drainReady(p)
        } else if (p.contentReady && p.awaitingClickResponse && packet.containerId() == 0) {
            p.awaitingClickResponse = false
            p.clickResponseArrivedAt = now
            if (p.petsLocked && p.clicks.isEmpty()) p.petsLocked = false
            p.since = now
            drainReady(p)
        }
    }

    @JvmStatic
    fun onSlotUpdate(packet: ClientboundContainerSetSlotPacket) = guard("slot") {
        val p = pending
        val now = System.currentTimeMillis()
        if (p != null && !p.awaitingOpen && !p.contentReady && packet.containerId == p.realId) {
            if (mc.player?.containerMenu?.containerId != p.realId) return@guard
            p.sawInitSlot = true
            p.lastInitSlotAt = now
            p.since = now
            if (isPerSlotSyncComplete(packet.slot, p.expectedChestSlots)) {
                p.contentReady = true
                p.realPageArrivedAt = now
                snapshotCurrent()
                promoteDisplayToReal(p)
                drainReady(p)
            }
            return@guard
        }
        if (packet.containerId == curId) {
            if (p == null) {
                val chestSlots = ((mc.player?.containerMenu as? ChestMenu)?.rowCount ?: 6) * 9
                if (packet.slot >= chestSlots - 1 || cache.containsKey(curTitle?.string)) snapshotCurrent()
            } else if (p.contentReady) {
                snapshotCurrent()
            }
        }
        if (p == null || p.awaitingOpen || !p.contentReady || !p.awaitingClickResponse) return@guard
        if (packet.containerId != p.realId && packet.containerId != -1 && packet.containerId != 0) return@guard
        p.awaitingClickResponse = false
        p.clickResponseArrivedAt = now
        if (p.petsLocked && p.clicks.isEmpty()) p.petsLocked = false
        p.since = now
        drainReady(p)
    }

    private fun finalizePerSlotInitIfQuiet(p: Pending, now: Long) {
        if (!p.awaitingOpen && !p.contentReady && p.sawInitSlot && p.lastInitSlotAt > 0L &&
            now - p.lastInitSlotAt >= PER_SLOT_QUIET_MS && mc.player?.containerMenu?.containerId == p.realId
        ) {
            p.contentReady = true
            p.realPageArrivedAt = p.lastInitSlotAt
            p.since = now
            snapshotCurrent()
            promoteDisplayToReal(p)
        }
    }

    private fun promoteDisplayToReal(p: Pending) {
        if (!p.pendingScreenSwap || p.awaitingOpen || !p.contentReady) return
        if (p.fake != null && p.clicks.any { it.nav }) return
        val player = mc.player ?: return
        val realMenu = player.containerMenu as? ChestMenu ?: return
        if (realMenu.containerId != p.realId) return
        val screen = mc.gui.screen()
        val expectedDisplay = (p.fake != null && screen === p.fake) ||
            (p.staleDisplayId >= 0 && screen is ContainerScreen && screen.menu.containerId == p.staleDisplayId)
        p.pendingScreenSwap = false
        p.staleDisplayId = -1
        p.fake = null
        if (expectedDisplay) {
            val title = curTitle ?: screen?.title ?: return
            mc.gui.setScreen(ContainerScreen(realMenu, player.inventory, title))
        }
    }

    private fun releaseStaleClickResponse(p: Pending, now: Long) {
        if (!p.awaitingOpen && p.contentReady && p.awaitingClickResponse && !p.petsLocked && p.lastClickSentAt > 0L) {
            val ceiling = computeNoOpResponseCeilingMs(nextClickDelayMs(p.kind), p.openRttMs)
            if (now - p.lastClickSentAt >= ceiling) {
                p.awaitingClickResponse = false
                p.clickResponseArrivedAt = now
            }
        }
    }

    @JvmStatic
    fun onServerClose(): Boolean {
        var cancel = false
        guard("server close") {
            snapshotCurrent()
            val p = pending ?: return@guard
            // Only ignore close packets for the previous covered menu before our real menu opens.
            if (p.fake != null && mc.gui.screen() === p.fake && p.awaitingOpen && p.realId < 0) {
                p.coveredClosedByServer = true
                cancel = true
                return@guard
            }
            if (p.fake != null) abort(p)
            else if (p.realId >= 0) pending = null
        }
        return cancel
    }

    @JvmStatic
    fun shouldHideEmptyRender(screen: AbstractContainerScreen<*>): Boolean {
        if (screen is FakeScreen) return false
        val p = pending ?: return false
        return shouldHideInitialEmptyScreen(
            awaitingOpen = p.awaitingOpen,
            contentReady = p.contentReady,
            hasFakeScreen = p.fake != null,
            staleDisplayId = p.staleDisplayId,
            realId = p.realId,
            screenContainerId = screen.menu.containerId,
        )
    }

    internal fun shouldHideInitialEmptyScreen(
        awaitingOpen: Boolean,
        contentReady: Boolean,
        hasFakeScreen: Boolean,
        staleDisplayId: Int,
        realId: Int,
        screenContainerId: Int,
    ): Boolean = !awaitingOpen && !contentReady && !hasFakeScreen && staleDisplayId < 0 && realId >= 0 && screenContainerId == realId

    @JvmStatic
    fun shouldHoldScreenClose(screen: AbstractContainerScreen<*>): Boolean {
        if (screen is FakeScreen) return false
        var hold = false
        guard("screen close") {
            val p = pending ?: return@guard
            val matchesReal = screen.menu.containerId == p.realId
            val matchesStale = p.staleDisplayId >= 0 && screen.menu.containerId == p.staleDisplayId
            if (!p.awaitingOpen && p.realId >= 0 && (matchesReal || matchesStale)) {
                when (decideCloseAction(queueClose, p.clicks.isNotEmpty(), p.closeAfterDrain)) {
                    CloseAction.HOLD_OPEN_UNTIL_DRAINED -> {
                        p.closeAfterDrain = true
                        p.frozen = true
                        hold = true
                    }
                    CloseAction.CLOSE_NOW_DROP_QUEUE -> {
                        p.clicks.clear()
                        p.closeAfterDrain = false
                        // Only send headless close if vanilla's LocalPlayer.closeContainer() will NOT close p.realId itself.
                        if (matchesStale && mc.player?.containerMenu?.containerId != p.realId) {
                            closeHeadless(p.realId)
                        }
                        pending = null
                    }
                }
            }
        }
        return hold
    }

    @JvmStatic
    fun onLocalClose() = guard("local close") {
        snapshotCurrent()
        val p = pending ?: return@guard
        if (!p.awaitingOpen && p.realId >= 0 && !p.closeAfterDrain &&
            (mc.player?.containerMenu?.containerId == p.realId || p.staleDisplayId >= 0)
        ) {
            p.clicks.clear()
            if (p.staleDisplayId >= 0 && mc.player?.containerMenu?.containerId != p.realId) closeHeadless(p.realId)
            pending = null
        }
    }

    @JvmStatic
    // Queued-click highlight planned per slot (SlotPlan): epoch = everything the old per-slot draw read besides the slot.
    val slotPlanProvider = object : com.engineerclient.gui.SlotPlan.Provider {
        override val name = "Ping Menus queued clicks"
        override fun epoch(screen: AbstractContainerScreen<*>): Long {
            if (!highlight) return 0L
            val p = pending ?: return 1L
            var e = System.identityHashCode(p).toLong()
            e = e * 31 + (if (p.fake != null) 1 else 0)
            e = e * 31 + p.realId
            e = e * 31 + p.staleDisplayId
            e = e * 31 + screen.menu.containerId
            val clicks = p.clicks
            e = e * 31 + clicks.size
            for (i in 0 until clicks.size) e = e * 31 + clicks[i].slot
            return e
        }

        override fun decorate(screen: AbstractContainerScreen<*>, slot: Slot, stack: net.minecraft.world.item.ItemStack, out: com.engineerclient.gui.SlotPlan.Deco) {
            if (!highlight) return
            val p = pending ?: return
            if (p.fake != null || p.clicks.isEmpty()) return
            if (screen.menu.containerId != p.realId && (p.staleDisplayId < 0 || screen.menu.containerId != p.staleDisplayId)) return
            if (p.clicks.any { it.slot == slot.index }) out.fillOver(0, 0, 16, 16, 0x8055FF55.toInt())
        }
    }.also { com.engineerclient.gui.SlotPlan.register(it) }

    private fun drainReady(p: Pending) {
        val player = mc.player ?: return
        val gm = mc.gameMode ?: return
        val menu = player.containerMenu
        if (p.deferredCloseId >= 0) {
            if (System.currentTimeMillis() >= p.deferredCloseAt) {
                mc.connection?.send(ServerboundContainerClosePacket(p.deferredCloseId))
                p.deferredCloseId = -1
                pending = null
            }
            return
        }
        while (p.clicks.isNotEmpty()) {
            val now = System.currentTimeMillis()
            finalizePerSlotInitIfQuiet(p, now)
            releaseStaleClickResponse(p, now)
            val realReady = !p.awaitingOpen && p.contentReady && p.realId >= 0 &&
                menu.containerId == p.realId && mc.gui.screen() is AbstractContainerScreen<*>
            if (!realReady) return
            val throttle = effectiveThrottleUntil(p)
            val dispatchAt = if (p.clickCount == 0) {
                maxOf(
                    computeFirstClickDispatchAt(p.realPageArrivedAt, FIRST_CLICK_DELAY_MS, p.nextJitterMs),
                    throttle,
                )
            } else {
                val respAt = if (!p.awaitingClickResponse) p.clickResponseArrivedAt else -1L
                computeNextClickDispatchAt(p.lastClickSentAt, respAt, nextClickDelayMs(p.kind), throttle, p.nextJitterMs)
            }
            if (now < dispatchAt) return
            val c = p.clicks.removeFirst()
            if (c.slot !in menu.slots.indices) {
                if (c.petClose) p.petsLocked = false
                if (c.nav) p.clicks.clear()
                continue
            }
            if (c.name != null) {
                val itemNow = menu.slots.getOrNull(c.slot)?.item?.hoverName?.string
                if (itemNow != c.name) {
                    modMessage("§cSlot ${c.slot} changed (${c.name} → ${itemNow ?: "nothing"}), click dropped.")
                    if (c.petClose) p.petsLocked = false
                    if (c.nav) p.clicks.clear()
                    continue
                }
            }
            replaying = true
            try { gm.handleContainerInput(p.realId, c.slot, c.button, c.input, player) } finally { replaying = false }
            p.clickCount++
            p.prevClickSentAt = p.lastClickSentAt
            p.lastClickSentAt = now
            p.since = now
            p.nextJitterMs = rollJitter(if (p.kind == Kind.STATS) STATS_CLICK_JITTER_MS else NEXT_CLICK_JITTER_MS)
            if (c.petClose) {
                // wait for Hypixel ClientboundContainerClosePacket: no moving while server thinks /pets open; petsLocked blocks repeat clicks
                p.awaitingClickResponse = true
                p.clickResponseArrivedAt = -1L
                return
            }
            if (c.nav) {
                p.awaitingOpen = true
                p.contentReady = false
                p.sawInitSlot = false
                p.lastInitSlotAt = -1L
                p.realPageArrivedAt = -1L
                p.awaitingClickResponse = true
                p.clickResponseArrivedAt = -1L
                p.nextJitterMs = rollJitter(FIRST_CLICK_JITTER_MS)
                return
            }
            p.awaitingClickResponse = true
            p.clickResponseArrivedAt = -1L
            return
        }
        if (p.pendingScreenSwap && p.contentReady && (p.fake == null || p.clicks.none { it.nav })) {
            promoteDisplayToReal(p)
        }
        if (p.closeAfterDrain && !p.awaitingOpen && p.contentReady && p.realId >= 0) {
            p.closeAfterDrain = false
            pending = null
            val screen = mc.gui.screen()
            if (screen is AbstractContainerScreen<*> && screen.menu.containerId == p.realId) {
                screen.onClose()
            } else {
                player.closeContainer()
            }
        }
    }

    private fun closeHeadless(id: Int) {
        val player = mc.player ?: return
        if (id < 0) return
        mc.connection?.send(ServerboundContainerClosePacket(id))
        if (player.containerMenu.containerId == id) {
            snapshotCurrent()
            player.containerMenu = player.inventoryMenu
        }
        if (curId == id) curId = -1
    }

    private fun abort(p: Pending) {
        val player = mc.player
        val fake = p.fake
        p.pendingScreenSwap = false
        p.staleDisplayId = -1
        if (fake != null) {
            if (player != null && player.containerMenu === fake.menu) player.containerMenu = player.inventoryMenu
            if (mc.gui.screen() === fake) mc.gui.setScreen(null)
        }
        if (pending === p) pending = null
    }

    private fun tick() {
        val p = pending ?: return
        drainReady(p)
        if (pending !== p) return
        val waitingForWindow = p.awaitingOpen || !p.contentReady
        if (!waitingForWindow) return
        if (System.currentTimeMillis() - p.since < timeout) return
        val fake = p.fake
        abort(p)
        if (p.realId < 0 && p.coveredId >= 0 && !p.coveredClosedByServer && fake != null) mc.connection?.send(ServerboundContainerClosePacket(p.coveredId))
        if (p.closeAfterDrain && p.realId >= 0) {
            val player = mc.player
            val screen = mc.gui.screen()
            if (screen is AbstractContainerScreen<*> && screen.menu.containerId == p.realId) screen.onClose()
            else player?.closeContainer()
        }
        val reason = if (p.realId < 0) "didn't open" else "timed out loading"
        if (fake != null || p.clicks.isNotEmpty()) modMessage("§c${p.kind.name.lowercase()} $reason${if (p.clicks.isEmpty()) "." else ", ${p.clicks.size} click(s) dropped."}")
    }

    internal fun canSnapshotMenu(
        pendingMatchesCurrent: Boolean,
        contentReady: Boolean,
        allChestSlotsEmpty: Boolean,
    ): Boolean {
        if (pendingMatchesCurrent && !contentReady) return false
        if (allChestSlotsEmpty) return false
        return true
    }

    private fun snapshotCurrent() {
        val player = mc.player ?: return
        val menu = player.containerMenu as? ChestMenu ?: return
        val title = curTitle ?: return
        if (menu.containerId != curId || curId == FAKE_ID) return
        // clicked item on cursor until server returns it
        if (!menu.carried.isEmpty) return
        val key = title.string
        if (Kind.entries.none { it.match.matches(key) }) return
        @Suppress("UNCHECKED_CAST")
        val type = menu.type as MenuType<ChestMenu>
        val n = menu.rowCount * 9
        val p = pending
        val pendingMatchesCurrent = p != null && p.realId == curId
        val allEmpty = (0 until n).all { menu.slots[it].item.isEmpty }
        if (!canSnapshotMenu(pendingMatchesCurrent, p?.contentReady == true, allEmpty)) return
        cache[key] = Snapshot(title, type, menu.rowCount, (0 until n).map { menu.slots[it].item.copy() })
    }

    private fun reset() {
        pending?.let(::abort)
        pending = null
        curId = -1
        curTitle = null
        openerKind = null
    }

    fun install() {
        ClientTickEvents.END_CLIENT_TICK.register { guard("tick") { tick() } }
        on<LevelEvent.Load> { guard("world") { reset() } }
        ClientPlayConnectionEvents.DISCONNECT.register { _, _ -> mc.execute { guard("reset") { reset(); cache.clear(); firstTitle.clear() } } }
        ClientPlayConnectionEvents.JOIN.register { _, _, _ -> mc.execute { guard("reset") { reset() } } }
    }

    private fun guard(what: String, block: () -> Unit) = EngineerClient.safely("50 ping menus $what", block)
}
