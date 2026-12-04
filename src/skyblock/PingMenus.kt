package com.engineerclient.skyblock

import com.adm.clickgui.settings.impl.BooleanSetting
import com.adm.clickgui.settings.impl.NumberSetting
import com.adm.events.LevelEvent
import com.adm.events.MessageEvent
import com.adm.events.RenderExtractEvent
import com.adm.events.core.on
import com.adm.features.Category
import com.adm.features.Module
import com.adm.utils.modMessage
import com.engineerclient.EngineerClient
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.client.gui.screens.inventory.ContainerScreen
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.network.HashedStack
import net.minecraft.network.chat.Component
import net.minecraft.network.protocol.game.ClientboundContainerSetContentPacket
import net.minecraft.network.protocol.game.ClientboundContainerSetSlotPacket
import net.minecraft.network.protocol.game.ClientboundOpenScreenPacket
import net.minecraft.network.protocol.game.ServerboundContainerClickPacket
import net.minecraft.network.protocol.game.ServerboundContainerClosePacket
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
    description = "Wardrobe, loadouts, pets and stats open visually in 0ms; clicks queue safely for server load and per-menu timing (50ms first, 100ms between clicks, configurable /stats delay).",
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
    private val preSendWarning by BooleanSetting(
        "§cPre-Send Before Load",
        false,
        desc = "§cWARNING: Sends clicks using a predicted window ID before the server menu loads (50ms first click, 100ms between clicks). May carry ban risk — keep OFF for zero-risk mode.",
    )
    private val statsClickDelay by NumberSetting(
        "Stats Click Delay",
        250,
        100..1000,
        25,
        unit = "ms",
        desc = "Minimum delay between queued clicks in /stats (Stats & Equipment); defaults to 250ms — raise this if you see 'Woah! Slow down there!'.",
    )
    private val timeout by NumberSetting("Timeout", 4000, 500..10000, 100, unit = "ms", desc = "Gives up on a menu that hasn't finished opening by then.")

    private const val FIRST_CLICK_DELAY_MS = 50L
    private const val NEXT_CLICK_DELAY_MS = 100L
    private const val PER_SLOT_QUIET_MS = 25L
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

    private class Pending(val kind: Kind, val coveredId: Int, var predictedId: Int, val sentAt: Long = System.currentTimeMillis()) {
        val clicks = ArrayDeque<Click>()
        val skipOpenIds = HashSet<Int>()
        var fake: FakeScreen? = null
        var closeAfterDrain = false
        var droppedBeforeOpen = false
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
    private var lastServerContainerId = 0
    private val suppressOpenIds = HashMap<Int, Pair<Long, Boolean>>()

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
        menuRequestedAt: Long,
        realGuiArrivedAt: Long,
        preSendWarning: Boolean,
        firstClickDelayMs: Long = FIRST_CLICK_DELAY_MS,
    ): Long {
        val floor = menuRequestedAt + firstClickDelayMs
        if (preSendWarning) return floor
        if (realGuiArrivedAt < 0L) return Long.MAX_VALUE
        return maxOf(floor, realGuiArrivedAt)
    }

    internal fun nextClickDelayMs(kind: Kind, statsDelayMs: Long = statsClickDelay.toLong()): Long =
        if (kind == Kind.STATS) statsDelayMs else NEXT_CLICK_DELAY_MS

    internal fun isTrackedSlot(kind: Kind, slot: Int, rows: Int): Boolean {
        val chestSlots = rows * 9
        return if (kind == Kind.STATS) slot in 0 until (chestSlots + 36) else slot in 0 until chestSlots
    }

    internal fun resolveClickInput(slot: Int, rows: Int, button: Int, input: ContainerInput): Pair<Int, ContainerInput> =
        if (slot in 0 until rows * 9 && input == ContainerInput.PICKUP && button == 0) 2 to ContainerInput.CLONE
        else button to input

    internal fun isPerSlotSyncComplete(slot: Int, expectedChestSlots: Int): Boolean =
        slot >= expectedChestSlots - 1

    internal fun computeNoOpResponseCeilingMs(clickDelayMs: Long, openRttMs: Long): Long =
        maxOf(clickDelayMs, openRttMs + 100L, NO_OP_RESPONSE_MIN_MS).coerceAtMost(NO_OP_RESPONSE_MAX_MS)

    private val CONTROL_CODES = Regex("""§.""")

    internal fun isThrottleMessage(message: String): Boolean {
        val clean = CONTROL_CODES.replace(message, "").trim()
        return clean.equals("Whow! Slow down there!", ignoreCase = true) ||
            clean.equals("Woah! Slow down there!", ignoreCase = true) ||
            clean.equals("Woah slow down, you're doing that too fast!", ignoreCase = true)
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

    internal fun computeStatsReopenFloor(lastReopenArrivedAt: Long, statsDelayMs: Long): Long =
        if (lastReopenArrivedAt < 0L) -1L else lastReopenArrivedAt + (statsDelayMs - 75L).coerceAtLeast(0L)

    private fun effectiveThrottleUntil(p: Pending): Long {
        val statsFloor = if (p.kind == Kind.STATS) computeStatsReopenFloor(p.lastReopenArrivedAt, statsClickDelay.toLong()) else -1L
        return maxOf(p.throttleUntil, statsFloor)
    }

    internal fun computeNextClickDispatchAt(
        prevClickSentAt: Long,
        lastResponseArrivedAt: Long,
        preSendWarning: Boolean,
        nextClickDelayMs: Long = NEXT_CLICK_DELAY_MS,
        throttleUntil: Long = -1L,
    ): Long {
        val floor = maxOf(prevClickSentAt + nextClickDelayMs, throttleUntil)
        if (preSendWarning) return floor
        if (lastResponseArrivedAt < 0L) return Long.MAX_VALUE
        return maxOf(floor, lastResponseArrivedAt)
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
                if (isThrottleMessage(message)) {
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
                } else if (p.awaitingClickResponse && !p.petsLocked && isMenuResponseChat(p.kind, message)) {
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
                            if (isStale) closeHeadless(active.realId)
                            pending = null
                        }
                    }
                    return@guard
                }
                val nav = name in NAV
                val petClose = isPetClosingClick(active.kind, slot, rows, item, nav, input)
                val (sendButton, sendInput) = resolveClickInput(slot, rows, button, input)
                val now = System.currentTimeMillis()
                finalizePerSlotInitIfQuiet(active, now)
                releaseStaleClickResponse(active, now)
                val throttle = effectiveThrottleUntil(active)
                val realReady = active.contentReady
                val dispatchAt = if (active.clickCount == 0) {
                    maxOf(
                        computeFirstClickDispatchAt(active.sentAt, if (realReady) active.realPageArrivedAt else -1L, preSendWarning),
                        throttle,
                    )
                } else {
                    val respAt = if (realReady && !active.awaitingClickResponse) active.clickResponseArrivedAt else -1L
                    computeNextClickDispatchAt(active.lastClickSentAt, respAt, preSendWarning, nextClickDelayMs(active.kind), throttle)
                }
                if (active.clicks.isEmpty() && realReady && now >= dispatchAt && !petClose) {
                    active.clickCount++
                    active.prevClickSentAt = active.lastClickSentAt
                    active.lastClickSentAt = now
                    active.since = now
                    active.awaitingClickResponse = true
                    active.clickResponseArrivedAt = -1L
                    if (nav) {
                        active.awaitingOpen = true
                        active.contentReady = false
                        active.sawInitSlot = false
                        active.lastInitSlotAt = -1L
                        active.realPageArrivedAt = -1L
                    }
                    if (sendButton != button || sendInput != input) {
                        val p = mc.player
                        val gm = mc.gameMode
                        if (p != null && gm != null) {
                            replaying = true
                            try { gm.handleContainerInput(active.realId, slot, sendButton, sendInput, p) } finally { replaying = false }
                            handled = true
                        }
                    }
                    return@guard
                }
                active.clicks.addLast(Click(slot, sendButton, sendInput, name, nav, petClose, curTitle?.string ?: ""))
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
        val predicted = nextContainerId(lastServerContainerId)
        pending = Pending(kind, coveredId, predicted)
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
        val (sendButton, sendInput) = resolveClickInput(slot, fake.rows, button, input)
        p.clicks.addLast(Click(slot, sendButton, sendInput, name, nav, petClose, fake.key))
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
            // Real server window already opened behind FakeScreen (multi-page chain): close it on the wire too.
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
            if (packet.containerId in 1..100) lastServerContainerId = packet.containerId
            val now = System.currentTimeMillis()
            suppressOpenIds.entries.removeIf { it.value.first < now }
            suppressOpenIds.remove(packet.containerId)?.let { (_, sendClose) ->
                if (sendClose) mc.connection?.send(ServerboundContainerClosePacket(packet.containerId))
                cancel = true
                return@guard
            }
            curId = packet.containerId
            curTitle = packet.title
            val title = packet.title.string
            val p = pending ?: run {
                if (!enabled) return@guard
                val matched = Kind.entries.firstOrNull { it.match.matches(title) }?.takeIf(::on) ?: return@guard
                Pending(matched, -1, nextContainerId(lastServerContainerId), now).also {
                    it.firstOpen = false
                    pending = it
                }
            }
            if (p.skipOpenIds.remove(packet.containerId)) {
                cancel = true
                return@guard
            }
            if (!p.kind.match.matches(title)) { abort(p); return@guard }
            if (p.droppedBeforeOpen) {
                // Player already closed the fake menu and dropped queued clicks: close server window cleanly.
                mc.connection?.send(ServerboundContainerClosePacket(packet.containerId))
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
            if (preSendWarning && p.clickCount > 0 && packet.containerId != p.predictedId) {
                modMessage("§cPredicted menu ID mismatch (${p.predictedId} → ${packet.containerId}), resynced.")
                p.predictedId = packet.containerId
                p.skipOpenIds.clear()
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
                // Keep FakeScreen visible until real contents arrive (eliminates the ~220ms empty-chest flash).
                p.pendingScreenSwap = true
                p.staleDisplayId = -1
                player.containerMenu = packet.type.create(packet.containerId, player.inventory)
                cancel = true
            } else if (curScreen is ContainerScreen && curScreen.menu.containerId != packet.containerId) {
                // Same-kind refresh (e.g. /stats or /loadouts re-opening after a click): keep the populated screen
                // visible while the new container fills in the background, then swap atomically on contentReady.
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
            if (p.fake != null && mc.gui.screen() === p.fake) { cancel = true; return@guard }
            if (p.realId >= 0) pending = null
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
                        if (matchesStale) closeHeadless(p.realId)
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
            if (p.staleDisplayId >= 0) closeHeadless(p.realId)
            pending = null
        }
    }

    @JvmStatic
    fun drawQueuedHighlight(g: GuiGraphicsExtractor, screen: AbstractContainerScreen<*>, slot: Slot) {
        if (!highlight) return
        val p = pending ?: return
        if (p.fake != null || p.clicks.isEmpty()) return
        if (screen.menu.containerId != p.realId && (p.staleDisplayId < 0 || screen.menu.containerId != p.staleDisplayId)) return
        if (p.clicks.any { it.slot == slot.index }) {
            g.fill(slot.x, slot.y, slot.x + 16, slot.y + 16, 0x8055FF55.toInt())
        }
    }

    private fun drainReady(p: Pending) {
        val player = mc.player ?: return
        val gm = mc.gameMode ?: return
        val menu = player.containerMenu
        while (p.clicks.isNotEmpty()) {
            val now = System.currentTimeMillis()
            finalizePerSlotInitIfQuiet(p, now)
            releaseStaleClickResponse(p, now)
            val realReady = !p.awaitingOpen && p.contentReady && p.realId >= 0 && menu.containerId == p.realId
            if (!realReady && !preSendWarning) return
            val throttle = effectiveThrottleUntil(p)
            val dispatchAt = if (p.clickCount == 0) {
                maxOf(
                    computeFirstClickDispatchAt(p.sentAt, if (realReady) p.realPageArrivedAt else -1L, preSendWarning),
                    throttle,
                )
            } else {
                val respAt = if (realReady && !p.awaitingClickResponse) p.clickResponseArrivedAt else -1L
                computeNextClickDispatchAt(p.lastClickSentAt, respAt, preSendWarning, nextClickDelayMs(p.kind), throttle)
            }
            if (now < dispatchAt) return
            val c = p.clicks.removeFirst()
            if (realReady) {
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
                if (c.petClose) {
                    // Wait for Hypixel's ClientboundContainerClosePacket so the player can never move while
                    // Hypixel still thinks /pets is open (keep petsLocked = true to block repeat clicks).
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
                    return
                }
                p.awaitingClickResponse = true
                p.clickResponseArrivedAt = -1L
                if (!preSendWarning) return
            } else {
                val cid = p.predictedId
                mc.connection?.send(
                    ServerboundContainerClickPacket(
                        cid,
                        0,
                        c.slot.toShort(),
                        c.button.toByte(),
                        c.input,
                        Int2ObjectOpenHashMap(),
                        HashedStack.EMPTY,
                    )
                )
                p.clickCount++
                p.prevClickSentAt = p.lastClickSentAt
                p.lastClickSentAt = now
                p.since = now
                if (c.petClose) {
                    suppressOpenIds[cid] = (now + timeout) to false
                    val fake = p.fake
                    if (fake != null && player.containerMenu === fake.menu) player.containerMenu = player.inventoryMenu
                    mc.gui.setScreen(null)
                    p.fake = null
                    pending = null
                    return
                }
                if (c.nav) {
                    p.skipOpenIds.add(cid)
                    p.predictedId = nextContainerId(cid)
                }
            }
        }
        if (p.pendingScreenSwap && p.contentReady && (p.fake == null || p.clicks.none { it.nav })) {
            promoteDisplayToReal(p)
        }
        if (p.closeAfterDrain) {
            if (!p.awaitingOpen && p.contentReady && p.realId >= 0) {
                p.closeAfterDrain = false
                pending = null
                val screen = mc.gui.screen()
                if (screen is AbstractContainerScreen<*> && screen.menu.containerId == p.realId) {
                    screen.onClose()
                } else {
                    player.closeContainer()
                }
            } else if (preSendWarning && p.fake != null) {
                suppressOpenIds[p.predictedId] = (System.currentTimeMillis() + timeout) to true
                val fake = p.fake
                if (fake != null && player.containerMenu === fake.menu) player.containerMenu = player.inventoryMenu
                mc.gui.setScreen(null)
                p.fake = null
                p.closeAfterDrain = false
                pending = null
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
        if (p.realId < 0 && p.coveredId >= 0 && fake != null) mc.connection?.send(ServerboundContainerClosePacket(p.coveredId))
        if (p.closeAfterDrain && p.realId >= 0) {
            val player = mc.player
            val screen = mc.gui.screen()
            if (screen is AbstractContainerScreen<*> && screen.menu.containerId == p.realId) screen.onClose()
            else player?.closeContainer()
        }
        val reason = if (p.realId < 0) "didn't open" else "timed out loading"
        if (fake != null || p.clicks.isNotEmpty()) modMessage("§c${p.kind.name.lowercase()} $reason${if (p.clicks.isEmpty()) "." else ", ${p.clicks.size} click(s) dropped."}")
    }

    private fun snapshotCurrent() {
        val player = mc.player ?: return
        val menu = player.containerMenu as? ChestMenu ?: return
        val title = curTitle ?: return
        if (menu.containerId != curId || curId == FAKE_ID) return
        val key = title.string
        if (Kind.entries.none { it.match.matches(key) }) return
        @Suppress("UNCHECKED_CAST")
        val type = menu.type as MenuType<ChestMenu>
        val n = menu.rowCount * 9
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
        on<LevelEvent.Load> { guard("world") { reset(); lastServerContainerId = 0; suppressOpenIds.clear() } }
        ClientPlayConnectionEvents.DISCONNECT.register { _, _ -> mc.execute { guard("reset") { reset(); cache.clear(); firstTitle.clear(); lastServerContainerId = 0; suppressOpenIds.clear() } } }
        ClientPlayConnectionEvents.JOIN.register { _, _, _ -> mc.execute { guard("reset") { reset(); lastServerContainerId = 0; suppressOpenIds.clear() } } }
    }

    private inline fun guard(what: String, block: () -> Unit) = EngineerClient.safely("50 ping menus $what", block)
}
