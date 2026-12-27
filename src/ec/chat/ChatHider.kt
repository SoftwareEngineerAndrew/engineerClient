package com.engineerclient.chat

import com.engineerclient.EngineerClient
import com.engineerclient.debug.EcLog
import net.minecraft.client.multiplayer.chat.GuiMessage
import net.minecraft.network.chat.Component
import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.nio.file.Files

// Clean Chat: Block-rule lines dropped at last step, when chat GUI adds line (ChatComponentMixin) -> mods, parsers,
// Fabric events, latest.log still see it; cancelling event/packet would silence other mods too.
// rules: jar chat/hidden.json; config/engineerclient/chat-hider.json (same shape) = player rules only, applied first
object ChatHider {
    fun reload() = load(announce = true)

    fun addRule(regex: String) {
        try { java.util.regex.Pattern.compile(regex) } catch (e: java.util.regex.PatternSyntaxException) {
            return EngineerClient.msg("§cInvalid regex: ${e.description}")
        }
        try {
            val root = if (Files.exists(userFile)) JsonParser.parseString(Files.readString(userFile)).asJsonObject else JsonObject()
            val custom = root.getAsJsonArray("custom") ?: JsonArray().also { root.add("custom", it) }
            custom.add(JsonObject().apply { addProperty("regex", regex); addProperty("action", "block") })
            write(root)
        } catch (t: Throwable) {
            EngineerClient.logger.warn("[ec] chat hider rule not saved", t)
            return EngineerClient.msg("§cCould not save the rule to ${userFile.fileName}.")
        }
        EngineerClient.msg("§7clean chat: added §f$regex")
        reload()
    }

    fun listRules() {
        val own = try { ownEntries() } catch (t: Throwable) { return EngineerClient.msg("§cCould not read ${userFile.fileName}.") }
        if (own.isEmpty()) return EngineerClient.msg("§7clean chat: you have no rules of your own.")
        EngineerClient.msg("§7clean chat: your rules")
        own.forEachIndexed { i, (_, entry) ->
            val action = entry.get("action")?.takeIf { it.isJsonPrimitive }?.asString ?: "block"
            EngineerClient.msg("§7${i + 1}. §f${entry.get("regex")?.asString} §8($action)")
        }
    }

    fun removeRule(index: Int) {
        try {
            val root = if (Files.exists(userFile)) JsonParser.parseString(Files.readString(userFile)).asJsonObject else JsonObject()
            val own = ownEntries(root)
            val (array, entry) = own.getOrNull(index - 1) ?: return EngineerClient.msg("§cNo rule #$index; /adm chathide list shows them.")
            array.remove(entry)
            write(root)
            EngineerClient.msg("§7clean chat: removed §f${entry.get("regex")?.asString}")
        } catch (t: Throwable) {
            EngineerClient.logger.warn("[ec] chat hider rule not removed", t)
            return EngineerClient.msg("§cCould not save ${userFile.fileName}.")
        }
        reload()
    }

    private fun ownEntries(root: JsonObject = if (Files.exists(userFile)) JsonParser.parseString(Files.readString(userFile)).asJsonObject else JsonObject()) =
        listOf("custom", "block").flatMap { key ->
            val array = root.getAsJsonArray(key) ?: return@flatMap emptyList()
            array.mapNotNull { e -> (e as? JsonObject)?.takeIf { it.get("regex")?.isJsonPrimitive == true }?.let { array to it } }
        }

    @Volatile
    private var rules: ChatRules = ChatRules(emptyList(), emptyList())
    private var loaded = false

    private val userFile = adm.ec.AdmMod.mc.gameDirectory.toPath().resolve("config").resolve("engineerclient").resolve("chat-hider.json")

    private fun write(root: JsonObject) {
        Files.createDirectories(userFile.parent)
        Files.writeString(userFile, GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create().toJson(root))
    }

    // older builds copied all built-ins into file; keep only player rules so built-in updates reach them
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
            for (key in listOf("version", "updatedAt", "source")) root.remove(key)
            write(root)
        }
        return ChatRules.parse(root.toString(), ChatCategory.CUSTOM)
    }

    private fun load(announce: Boolean) {
        loaded = true
        val (set, from) = try {
            val bundled = ChatRules.bundled()
            if (Files.exists(userFile)) {
                val own = ownRules(Files.readString(userFile), bundled)
                ChatRules.merged(own, bundled) to "built-in + ${own.custom.size + own.block.size} of yours"
            } else bundled to "built-in"
        } catch (t: Throwable) {
            EngineerClient.logger.warn("[ec] chat hider rules failed to load", t)
            ChatRules.bundled() to "built-in (${userFile.fileName} failed to load)"
        }
        rules = set
        EngineerClient.logger.info("[ec] chat hider: ${set.size} rules from $from" + if (set.invalid.isNotEmpty()) ", ${set.invalid.size} invalid" else "")
        if (announce) EngineerClient.msg("§7clean chat: §f${set.size}§7 rules from §f$from" + if (set.invalid.isNotEmpty()) " §c(${set.invalid.size} invalid regex)" else "")
    }

    private var afterHidden = false
    private var inSection = false
    private val BLANK = Regex("§.|[\\s\u00A0\u200B-\u200D\u2800\uFEFF]")
    private fun blank(c: Component) = BLANK.replace(c.string, "").isEmpty()

    // section lines indented; non-indented line ends section even w/o blank
    private fun indented(c: Component): Boolean {
        val s = c.string
        var i = 0
        while (i + 1 < s.length && s[i] == '§') i += 2
        return i < s.length && s[i].isWhitespace()
    }

    // true = hide. Hypixel frames msgs w/ blank lines: blanks around hidden line hidden too
    fun hides(message: Component, all: MutableList<GuiMessage>, lines: MutableList<GuiMessage.Line>): Boolean {
        if (inSection && com.engineerclient.render.Visibility.cleansChat()) {
            if (blank(message)) { inSection = false; afterHidden = true; return true }
            if (indented(message)) return true
            inSection = false
        }
        if (shouldHide(message)) {
            val last = all.firstOrNull()
            if (last != null && last.addedTime() == adm.ec.AdmMod.mc.gui.hud.guiTicks && blank(last.content())) {
                all.removeAt(0)
                lines.removeIf { it.parent() === last }
            }
            afterHidden = true
            return true
        }
        if (afterHidden && blank(message)) return true
        afterHidden = false
        return false
    }

    fun wouldHide(message: Component): Boolean {
        if (inSection && com.engineerclient.render.Visibility.cleansChat()) return true
        val rawText = ChatRules.strip(message.string)
        if (com.engineerclient.render.Visibility.hidesBossChat() && isBossDialogLine(rawText)) return true
        if (!com.engineerclient.render.Visibility.cleansChat()) return false
        if (!loaded) load(announce = false)
        return rules.match(rawText, com.engineerclient.render.Visibility::isChatCategoryEnabled) != null
    }

    private fun isBossDialogLine(rawText: String): Boolean {
        val trimmed = rawText.trimStart()
        return trimmed.startsWith("[BOSS]") || trimmed.startsWith("[NPC] Mort:") || trimmed.startsWith("[Crowd]")
    }

    private fun shouldHide(message: Component): Boolean {
        val rawText = ChatRules.strip(message.string)
        if (com.engineerclient.render.Visibility.hidesBossChat() && isBossDialogLine(rawText)) {
            return true
        }
        if (!com.engineerclient.render.Visibility.cleansChat()) return false
        if (!loaded) load(announce = false)
        val rule = rules.match(rawText, com.engineerclient.render.Visibility::isChatCategoryEnabled) ?: return false
        inSection = rule.untilBlank
        if (com.engineerclient.render.Visibility.logsHiddenChat()) EcLog.log("CHAT-HIDE", "[${rule.category.id}] ${rule.label} ⇐ ${rawText.replace("\n", "\\n")}")
        return true
    }
}
