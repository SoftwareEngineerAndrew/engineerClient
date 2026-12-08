package com.engineerclient.chat

import com.engineerclient.EngineerClient
import com.engineerclient.debug.EcLog
import com.engineerclient.render.Visibility
import com.google.gson.*
import net.minecraft.client.multiplayer.chat.GuiMessage
import net.minecraft.network.chat.Component
import java.nio.file.Files
import java.util.regex.*

object ChatHider {
    private val userFile = EngineerClient.mc.gameDirectory.toPath().resolve("config/engineerclient/chat-hider.json")
    @Volatile private var rules: ChatRules = ChatRules(emptyList(), emptyList())
    @Volatile private var loaded = false
    private var afterHidden = false
    private var inSection = false
    private val BLANK = Regex("§.|[\\s\u00A0\u200B-\u200D\u2800\uFEFF]")

    fun reload() = load(announce = true)
    fun preload() { if (!loaded) com.engineerclient.misc.DiskWrites.write { if (!loaded) load(announce = false) } }

    fun addRule(regex: String) {
        try { Pattern.compile(regex) } catch (e: PatternSyntaxException) { return EngineerClient.msg("§cInvalid regex: ${e.description}") }
        runCatching {
            val root = readUser()
            val custom = root.getAsJsonArray("custom") ?: JsonArray().also { root.add("custom", it) }
            custom.add(JsonObject().apply { addProperty("regex", regex); addProperty("action", "block") })
            write(root)
        }.onFailure {
            EngineerClient.logger.warn("[ec] chat hider rule not saved", it)
            return EngineerClient.msg("§cCould not save the rule to ${userFile.fileName}.")
        }
        EngineerClient.msg("§7clean chat: added §f$regex"); reload()
    }

    fun listRules() {
        val own = runCatching { ownEntries() }.getOrElse { return EngineerClient.msg("§cCould not read ${userFile.fileName}.") }
        if (own.isEmpty()) return EngineerClient.msg("§7clean chat: you have no rules of your own.")
        EngineerClient.msg("§7clean chat: your rules")
        own.forEachIndexed { i, (_, e) -> EngineerClient.msg("§7${i + 1}. §f${e.get("regex")?.asString} §8(${e.get("action")?.takeIf { it.isJsonPrimitive }?.asString ?: "block"})") }
    }

    fun removeRule(index: Int) {
        runCatching {
            val root = readUser()
            val (array, entry) = ownEntries(root).getOrNull(index - 1) ?: return EngineerClient.msg("§cNo rule #$index; /adm chathide list shows them.")
            array.remove(entry); write(root)
            EngineerClient.msg("§7clean chat: removed §f${entry.get("regex")?.asString}")
        }.onFailure {
            EngineerClient.logger.warn("[ec] chat hider rule not removed", it)
            return EngineerClient.msg("§cCould not save ${userFile.fileName}.")
        }
        reload()
    }

    private fun readUser() = if (Files.exists(userFile)) JsonParser.parseString(Files.readString(userFile)).asJsonObject else JsonObject()
    private fun ownEntries(root: JsonObject = readUser()) = listOf("custom", "block").flatMap { key ->
        val array = root.getAsJsonArray(key) ?: return@flatMap emptyList()
        array.mapNotNull { e -> (e as? JsonObject)?.takeIf { it.get("regex")?.isJsonPrimitive == true }?.let { array to it } }
    }

    private fun write(root: JsonObject) {
        Files.createDirectories(userFile.parent)
        Files.writeString(userFile, GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create().toJson(root))
    }

    private fun ownRules(text: String, bundled: ChatRules): ChatRules {
        val root = JsonParser.parseString(text).asJsonObject
        var dropped = false
        for ((key, builtIn) in listOf("custom" to bundled.custom.mapTo(HashSet()) { it.regex }, "block" to bundled.block.mapTo(HashSet()) { it.regex })) {
            val entries = root.getAsJsonArray(key)?.iterator() ?: continue
            while (entries.hasNext()) {
                val regex = (entries.next() as? JsonObject)?.get("regex")?.takeIf { it.isJsonPrimitive }?.asString ?: continue
                if (regex in builtIn) { entries.remove(); dropped = true }
            }
        }
        if (dropped) {
            listOf("version", "updatedAt", "source").forEach(root::remove)
            val copy = root.deepCopy()
            com.engineerclient.misc.DiskWrites.write { write(copy) }
        }
        return ChatRules.parse(root.toString())
    }

    private fun load(announce: Boolean) {
        loaded = true
        val bundled = ChatRules.bundled()
        val (set, from) = runCatching {
            if (Files.exists(userFile)) {
                val own = ownRules(Files.readString(userFile), bundled)
                ChatRules.merged(own, bundled) to "built-in + ${own.custom.size + own.block.size} of yours"
            } else bundled to "built-in"
        }.onFailure { EngineerClient.logger.warn("[ec] chat hider rules failed to load", it) }
            .getOrElse { bundled to "built-in (${userFile.fileName} failed to load)" }
        rules = set
        EngineerClient.logger.info("[ec] chat hider: ${set.size} rules from $from" + if (set.invalid.isNotEmpty()) ", ${set.invalid.size} invalid" else "")
        if (announce) EngineerClient.msg("§7clean chat: §f${set.size}§7 rules from §f$from" + if (set.invalid.isNotEmpty()) " §c(${set.invalid.size} invalid regex)" else "")
    }

    private fun blank(c: Component) = BLANK.replace(c.string, "").isEmpty()
    private fun indented(c: Component): Boolean {
        val s = c.string; var i = 0
        while (i + 1 < s.length && s[i] == '§') i += 2
        return i < s.length && s[i].isWhitespace()
    }

    fun hides(message: Component, all: MutableList<GuiMessage>, lines: MutableList<GuiMessage.Line>): Boolean {
        if (inSection && Visibility.cleansChat()) {
            if (blank(message)) { inSection = false; afterHidden = true; return true }
            if (indented(message)) return true
            inSection = false
        }
        if (shouldHide(message)) {
            val last = all.firstOrNull()
            if (last != null && last.addedTime() == EngineerClient.mc.gui.hud.guiTicks && blank(last.content())) {
                all.removeAt(0); lines.removeIf { it.parent() === last }
            }
            afterHidden = true; return true
        }
        if (afterHidden && blank(message)) return true
        afterHidden = false; return false
    }

    private fun shouldHide(message: Component): Boolean {
        if (!Visibility.cleansChat()) return false
        if (!loaded) load(announce = false)
        val text = ChatRules.strip(message.string)
        val rule = rules.match(text) ?: return false
        inSection = rule.untilBlank
        if (Visibility.logsHiddenChat()) EcLog.log("CHAT-HIDE", "${rule.label} ⇐ ${text.replace("\n", "\\n")}")
        return true
    }
}
