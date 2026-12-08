package com.adm.utils

import com.adm.AdmMod.mc
import com.adm.features.impl.render.ClickGUIModule
import net.minecraft.client.gui.components.ChatComponent
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.MutableComponent
import net.minecraft.network.chat.Style

fun sendChatMessage(message: Any) { mc.execute { mc.player?.connection?.sendChat(message.toString()) } }
fun sendCommand(command: String) { mc.execute { mc.player?.connection?.sendCommand(command) } }

fun modMessage(message: Any?, prefix: String = "§3ADM §8»§r ", chatStyle: Style? = null) =
    mc.schedule { mc.gui.hud.chat.addClientSystemMessage(hexText("$prefix$message").also { t -> chatStyle?.let(t::setStyle) }) }

fun modMessage(message: Component, prefix: String = "§3ADM §8»§r ", chatStyle: Style? = null) =
    mc.schedule { mc.gui.hud.chat.addClientSystemMessage(Component.literal(prefix).append(message).also { t -> chatStyle?.let(t::setStyle) }) }

private val HEX_CODE = Regex("§x(?:§[0-9a-fA-F]){6}")

fun hexText(text: String): MutableComponent {
    if (!text.contains("§x")) return Component.literal(text)
    val out = Component.empty(); var color = -1; var at = 0
    for (m in HEX_CODE.findAll(text)) {
        if (m.range.first > at) out.append(Component.literal(text.substring(at, m.range.first)).also { if (color >= 0) it.withColor(color) })
        color = buildString { for (i in 3 until m.value.length step 2) append(m.value[i]) }.toInt(16); at = m.range.last + 1
    }
    if (at < text.length) out.append(Component.literal(text.substring(at)).also { if (color >= 0) it.withColor(color) })
    return out
}

fun devMessage(message: Any?) { if (!ClickGUIModule.devMessage) return println(message); modMessage(message, "§3ADM§bDev §8»§r ") }

fun getCenteredText(text: String): String {
    val stripped = text.noControlCodes; if (stripped.isEmpty()) return text
    val tw = mc.font.width(stripped); val cw = ChatComponent.getWidth(mc.options.chatWidth().get())
    return if (tw >= cw) text else " ".repeat(((cw - tw) / 2 / 4).coerceAtLeast(0)) + text
}

fun getChatBreak() = "§9§m" + "-".repeat(ChatComponent.getWidth(mc.options.chatWidth().get()) / mc.font.width("-"))
