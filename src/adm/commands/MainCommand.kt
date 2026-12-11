package com.adm.commands

import com.github.stivais.commodore.Commodore
import com.github.stivais.commodore.nodes.LiteralNode
import com.github.stivais.commodore.parsers.CommandParsable
import com.github.stivais.commodore.parsers.CommandParser
import com.github.stivais.commodore.utils.GreedyString
import com.github.stivais.commodore.utils.SyntaxException
import com.adm.AdmMod.mc
import com.adm.clickgui.HudManager
import com.adm.config.Profiles
import com.adm.features.ModuleManager
import com.adm.features.impl.render.ClickGUIModule
import com.adm.utils.*
import com.adm.utils.skyblock.PartyUtils
import com.adm.utils.skyblock.dungeon.DungeonUtils

val mainCommand = Commodore("adm") {
    literal("edithud").runs {
        mc.schedule { mc.setScreenAndShow(HudManager) }
    }

    literal("tps").runs {
        modMessage(ServerUtils.getTpsString())
    }

    literal("ping").runs {
        modMessage("§aPing: §f${ServerUtils.averagePing}ms")
    }

    literal("ep").runs { amount: Int? ->
        fillItemFromSack(amount?: 16, "ENDER_PEARL", "ender_pearl", true)
    }

    literal("ij").runs { amount: Int? ->
        fillItemFromSack(amount?: 64, "INFLATABLE_JERRY", "inflatable_jerry", true)
    }

    literal("sl").runs { amount: Int? ->
        fillItemFromSack(amount?: 16, "SPIRIT_LEAP", "spirit_leap", true)
    }

    literal("sb").runs { amount: Int? ->
        fillItemFromSack(amount?: 64, "SUPERBOOM_TNT", "superboom_tnt", true)
    }

    literal("dd").runs { amount: Int? ->
        fillItemFromSack(amount?: 64, "DUNGEON_DECOY", "dungeon_decoy", true)
    }

    literal("tap").runs { amount: Int? ->
        fillItemFromSack(amount?: 64, "TOXIC_ARROW_POISON", "toxic_arrow_poison", true)
    }

    literal("twap").runs { amount: Int? ->
        fillItemFromSack(amount?: 64, "TWILIGHT_ARROW_POISON", "twilight_arrow_poison", true)
    }

    literal("chathide") {
        literal("add").runs { regex: GreedyString -> com.engineerclient.chat.ChatHider.addRule(regex.string) }
        literal("list").runs { com.engineerclient.chat.ChatHider.listRules() }
        literal("remove").runs { index: Int -> com.engineerclient.chat.ChatHider.removeRule(index) }
        val chathide = this
        executable {
            param("regex") { customParser = TextAfterLiterals(chathide) }
            runs { regex: GreedyString -> com.engineerclient.chat.ChatHider.addRule(regex.string) }
        }
    }

    literal("sendcoords").runs { message: GreedyString? ->
        sendChatMessage(getPositionString() + if (message == null) "" else " ${message.string}")
    }

    literal("leaporder").executable {
        param("member1").suggests { PartyUtils.members.map { it.lowercase() } }
        param("member2").suggests { PartyUtils.members.map { it.lowercase() } }
        param("member3").suggests { PartyUtils.members.map { it.lowercase() } }
        param("member4").suggests { PartyUtils.members.map { it.lowercase() } }

        runs { member1: String?, member2: String?, member3: String?, member4: String? ->
            val players = listOf(member1, member2, member3, member4).mapNotNull { it?.lowercase() }
            DungeonUtils.customLeapOrder = players
            modMessage("§aCustom leap order set to: §f${member1}, ${member2}, ${member3}, $member4")
        }
    }

    literal("paul") {
        literal("auto").runs {
            DungeonUtils.paulOverride = null
            modMessage("§aPaul bonus set to §fauto§a.")
        }
        literal("on").runs {
            DungeonUtils.paulOverride = true
            modMessage("§aPaul bonus forced §fon§a.")
        }
        literal("off").runs {
            DungeonUtils.paulOverride = false
            modMessage("§aPaul bonus forced §foff§a.")
        }
    }

    literal("toggle") {
        literal("module").executable {
            param("moduleName") {
                suggests { ModuleManager.modules.keys.map { it.replace(" ", "_") } }
            }

            runs { moduleName: String ->
                val module = ModuleManager.modules[moduleName.replace("_", " ")] ?: throw SyntaxException("Module not found.")
                module.toggle()
                modMessage("§aModule §f${module.name} §ahas been ${if (module.enabled) "enabled" else "disabled"}.")
            }
        }
    }

    literal("convertpack").executable {
        param("name") { suggests { com.engineerclient.render.CustomTextures.packs() } }
        runs { name: GreedyString -> com.engineerclient.render.CustomTextures.convert(name.string.trim()) }
    }

    literal("profile") {
        literal("list").runs {
            val names = Profiles.list()
            modMessage(if (names.isEmpty()) "§7No saved profiles." else "§aProfiles: §f${names.joinToString(", ")}")
        }
        literal("save").runs { name: String ->
            if (!Profiles.valid(name)) throw SyntaxException("Use letters, digits, _ or -.")
            Profiles.save(name)
            modMessage("§aSaved profile §f$name§a.")
        }
        literal("load").executable {
            param("name") { suggests { Profiles.list() } }
            runs { name: String ->
                if (!Profiles.valid(name) || !Profiles.load(name)) throw SyntaxException("Profile not found.")
                modMessage("§aLoaded profile §f$name§a.")
            }
        }
        literal("delete").executable {
            param("name") { suggests { Profiles.list() } }
            runs { name: String ->
                if (!Profiles.valid(name) || !Profiles.delete(name)) throw SyntaxException("Profile not found.")
                modMessage("§aDeleted profile §f$name§a.")
            }
        }
    }

    literal("reset") {
        literal("module").executable {
            param("moduleName") {
                suggests { ModuleManager.modules.keys.map { it.replace(" ", "_") } }
            }

            runs { moduleName: String ->
                val module = ModuleManager.modules[moduleName.replace("_", " ")]
                    ?: throw SyntaxException("Module not found.")

                module.settings.forEach { (_, setting) -> setting.reset() }
                modMessage("§aSettings for module §f${module.name} §ahas been reset to default values.")
            }
        }

        literal("clickgui").runs {
            ClickGUIModule.resetPositions()
            modMessage("Reset click gui positions.")
        }
        literal("hud").runs {
            HudManager.resetHUDS()
            modMessage("Reset HUD positions.")
        }
    }

    runs { tier: KuudraTier -> sendCommand("joininstance ${tier.instance()}") }
}

@CommandParsable
private enum class KuudraTier(private val test: String) {
    T1("normal"), T2("hot"), T3("burning"), T4("fiery"), T5("infernal");

    fun instance() = "kuudra_${test}"
}

// Greedy text whose first word is never one of the node's literal subcommands. Brigadier always routes such input to the literal
// (literal-first), so rejecting it here changes no parse; it only stops the literal and the text argument from both accepting
// "list"/"remove", which Brigadier's findAmbiguities reported on every command registration.
internal class TextAfterLiterals(private val node: LiteralNode) : CommandParser<GreedyString> {
    override fun parse(reader: com.mojang.brigadier.StringReader): GreedyString {
        val rest = reader.remaining
        val word = rest.substringBefore(' ')
        if (node.children.any { it is LiteralNode && (it.name == word || word in it.aliases) }) {
            throw SyntaxException("\"$word\" is a ${node.name} subcommand")
        }
        reader.cursor = reader.totalLength
        return GreedyString(rest)
    }
}
