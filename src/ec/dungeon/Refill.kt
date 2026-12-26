package com.engineerclient.dungeon

import com.engineerclient.EngineerClient
import com.mojang.brigadier.arguments.IntegerArgumentType
import adm.ec.settings.RenderableSetting.Companion.withDependency
import adm.ec.settings.impl.BooleanSetting
import adm.ec.settings.impl.NumberSetting
import adm.ec.features.Category
import adm.ec.features.Module
import adm.ec.utils.itemId
import adm.ec.utils.sendCommand
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback
import net.minecraft.ChatFormatting
import net.fabricmc.fabric.api.client.command.v2.ClientCommands.argument
import net.fabricmc.fabric.api.client.command.v2.ClientCommands.literal
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents

object Refill : Module(
    name = "Refill",
    category = Category.DUNGEON,
    description = "/adm refill tops up the items picked here from your sacks; /adm ep, sl, sb, ij, dd, tap, twap one at a time.",
    key = null,
) {
    private class Item(val command: String, val name: String, val id: String, val sack: String, val max: Int, on: Boolean) {
        val enabled = BooleanSetting("Refill $name", on, desc = "/adm refill tops up your $name.")
        val amount = NumberSetting("$name Amount", max, 1..max, 1, desc = "How many $name to have.").withDependency { enabled.value }
    }

    private val items = listOf(
        Item("ep", "Ender Pearls", "ENDER_PEARL", "ender_pearl", 16, true),
        Item("sl", "Spirit Leaps", "SPIRIT_LEAP", "spirit_leap", 16, true),
        Item("sb", "Superboom TNT", "SUPERBOOM_TNT", "superboom_tnt", 64, true),
        Item("ij", "Inflatable Jerrys", "INFLATABLE_JERRY", "inflatable_jerry", 64, false),
        Item("dd", "Decoys", "DUNGEON_DECOY", "dungeon_decoy", 64, false),
        Item("tap", "Toxic Arrow Poison", "TOXIC_ARROW_POISON", "toxic_arrow_poison", 64, false),
        Item("twap", "Twilight Arrow Poison", "TWILIGHT_ARROW_POISON", "twilight_arrow_poison", 64, false),
    )

    // Hypixel drops /gfs sent too soon after another -> one at a time, next after last answered.
    private const val GAP = 10
    private const val TIMEOUT = 40
    private class Pending(val item: Item, val amount: Int, var tries: Int = 0)
    private val queue = ArrayDeque<Pending>()
    private var sent: Pending? = null
    private var wait = 0
    private val movedRegex = Regex("Moved \\d+.+ from your Sacks to your inventory")
    private val emptyRegex = Regex("^You have no (.+) in your Sacks!$")

    init {
        for (i in items) { registerSetting(i.enabled); registerSetting(i.amount) }

        ClientTickEvents.END_CLIENT_TICK.register { if (enabled) EngineerClient.safely("refill tick") { tick() } }
        ClientPlayConnectionEvents.DISCONNECT.register { _, _ -> clearQueue() }
        ClientPlayConnectionEvents.JOIN.register { _, _, _ -> clearQueue() }
        ClientReceiveMessageEvents.GAME.register { message, overlay ->
            val p = sent
            if (!enabled || overlay || p == null) return@register
            val text = ChatFormatting.stripFormatting(message.string) ?: ""
            if (movedRegex.containsMatchIn(text)) { sent = null; wait = GAP; return@register }
            val none = emptyRegex.matchEntire(text)?.groupValues?.get(1) ?: return@register
            if (!p.item.name.startsWith(none)) return@register
            sent = null
            wait = GAP
            queue.removeAll { it.item === p.item }
            EngineerClient.msg("§cNo ${p.item.name} left in your sacks.")
        }

        ClientCommandRegistrationCallback.EVENT.register { dispatcher, _ ->
            for (name in EngineerClient.COMMANDS) {
                var root = literal(name).then(literal("refill").executes { EngineerClient.mc.schedule { refillAll() }; 1 })
                for (i in items) root = root.then(literal(i.command)
                    .executes { EngineerClient.mc.schedule { refill(i, i.amount.value, true) }; 1 }
                    .then(argument("amount", IntegerArgumentType.integer(1, i.max)).executes { ctx ->
                        val n = IntegerArgumentType.getInteger(ctx, "amount")
                        EngineerClient.mc.schedule { refill(i, n, true) }; 1
                    }))
                dispatcher.register(root)
            }
        }
        // EngineerClient.HELP not present on adm.ec.core EngineerClient bridge
    }

    override fun onDisable() {
        super.onDisable()
        clearQueue()
    }

    private fun clearQueue() {
        queue.clear()
        sent = null
        wait = 0
    }

    private fun off(): Boolean {
        if (!enabled) EngineerClient.msg("§7Refill is off.")
        return !enabled
    }

    private fun refillAll() {
        if (off()) return
        val picked = items.filter { it.enabled.value }
        if (picked.isEmpty()) return EngineerClient.msg("§7Nothing picked in Refill.")
        if (picked.map { refill(it, it.amount.value, false) }.none { it }) EngineerClient.msg("§7Everything is already full.")
    }

    private fun tick() {
        if (wait > 0) { wait--; return }
        // no answer: resend once (missing recounted)
        sent?.let { if (it.tries < 2) queue.addFirst(it); sent = null }
        while (true) {
            val p = queue.removeFirstOrNull() ?: return
            val missing = p.amount - have(p.item)
            if (missing <= 0) continue
            sendCommand("gfs ${p.item.sack} $missing")
            p.tries++; sent = p; wait = TIMEOUT
            return
        }
    }

    private fun have(item: Item): Int {
        val inv = EngineerClient.mc.player?.inventory ?: return Int.MAX_VALUE
        var have = 0
        for (i in 0 until inv.containerSize) inv.getItem(i).takeIf { it.itemId == item.id }?.let { have += it.count }
        return have
    }

    private fun refill(item: Item, amount: Int, say: Boolean): Boolean {
        if (say && off()) return false
        val have = have(item)
        if (have >= amount) { if (say) EngineerClient.msg("§7Already have $have ${item.name}."); return false }
        queue.removeAll { it.item === item }
        if (sent?.item !== item) queue += Pending(item, amount)
        return true
    }
}
