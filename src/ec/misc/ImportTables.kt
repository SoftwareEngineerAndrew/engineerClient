package com.engineerclient.misc

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import java.nio.file.Files
import java.nio.file.Path

// Read-only mapping tables from other mods' config files to EC equivalents.
// Only invoked on explicit user import requests; never writes or modifies source files.
object ImportTables {
    // "Module" enables module; "Module>Setting" also enables/sets that setting.
    internal class Odin(val to: String, val renames: Map<String, String> = emptyMap())

    // loose: skip if module lacks the setting or the value type does not apply.
    data class Step(val to: String, val value: JsonElement? = null, val loose: Boolean = false)

    // EC module = several Odin modules as switches; ones off in Odin stay off.
    private val PARTS = mapOf("LD WD Pet Keybinds" to listOf("Wardrobe Keybinds", "Loadout Keybinds", "Pet Keybinds"))

    fun odinConfigFile(configDir: Path): Path? =
        listOf(
            configDir.resolve("odin/odin-config.json"),
            configDir.resolve("OdinClient/odin-config.json"),
        ).firstOrNull { Files.isRegularFile(it) }

    fun devonianConfigFile(configDir: Path): Path? =
        configDir.resolve("devonianConfig.json").takeIf { Files.isRegularFile(it) }

    fun bladeConfigFile(configDir: Path): Path? =
        configDir.resolve("blade-addons.json").takeIf { Files.isRegularFile(it) }

    fun planOdin(configDir: Path): List<Step> {
        val file = odinConfigFile(configDir) ?: return emptyList()
        val steps = ArrayList<Step>()
        val odinOn = HashSet<String>()
        (read(file) as? JsonArray)?.forEach { e ->
            val m = e as? JsonObject ?: return@forEach
            val name = (m["name"] as? JsonPrimitive)?.asString ?: return@forEach
            if (!isTrue(m["enabled"])) return@forEach
            odinOn += name
            val odin = ODIN[name] ?: Odin(name)
            steps += Step(odin.to)
            val module = odin.to.substringBefore('>')
            (m["settings"] as? JsonObject)?.entrySet()?.forEach { (key, value) ->
                if (key == "Keybind") return@forEach
                val to = "$module>${odin.renames[key] ?: key}"
                if (isTrue(value) || (value is JsonObject && isTrue(value["enabled"]))) steps += Step(to, loose = true)
                else if (value is JsonPrimitive && value.isString && value.asString.startsWith("key.")) steps += Step(to, value, loose = true)
            }
        }
        for ((module, parts) in PARTS) {
            if (parts.any { it in odinOn }) {
                for (p in parts) if (p !in odinOn) steps += Step("$module>$p", JsonPrimitive(false))
            }
        }
        return steps
    }

    fun planDevonian(configDir: Path): List<Step> {
        val file = devonianConfigFile(configDir) ?: return emptyList()
        val steps = ArrayList<Step>()
        ((read(file) as? JsonObject)?.get("config") as? JsonObject)?.let { c ->
            DEVONIAN.forEach { (k, to) -> if (isTrue(c[k])) steps += Step(to) }
        }
        return steps
    }

    fun planBlade(configDir: Path): List<Step> {
        val file = bladeConfigFile(configDir) ?: return emptyList()
        val steps = ArrayList<Step>()
        (read(file) as? JsonObject)?.let { c ->
            BLADE.forEach { (k, to) -> if (isTrue(c[k])) steps += Step(to) }
            if (isTrue(c["inDeathTicks"])) {
                steps += Step("Tick Timers>Goldor Count", JsonPrimitive(if (isTrue(c["makeGoldorTickUp"])) "UP" else "DOWN"))
            }
        }
        return steps
    }

    private fun isTrue(v: JsonElement?) = v is JsonPrimitive && v.isBoolean && v.asBoolean

    private fun read(file: Path): JsonElement? =
        try { if (Files.isRegularFile(file)) JsonParser.parseString(Files.readString(file)) else null }
        catch (_: Throwable) { null }

    internal val ODIN = mapOf(
        "Simon Says" to Odin("Devices>Enable Simon Says"),
        "Arrow Align" to Odin("Devices>Enable Arrow Align", mapOf("Block Wrong Clicks" to "Align Block Wrong Clicks")),
        "Arrows Device" to Odin("Devices>Enable Arrows Device", mapOf("Depth check" to "Depth Check", "Device complete alert" to "Device Complete Alert")),
        "Terminal Solver" to Odin("Terminal GUIs>Enable Solver"),
        "Terminal Times" to Odin("Terminal Section>Enable Times", mapOf("Terminal Splits" to "Section Splits", "Use Real Time" to "Real Time")),
        "Terminal Sounds" to Odin("Terminal GUIs>Enable Sounds"),
        "Terminal Titles" to Odin("Terminal Section>Enable Titles"),
        "Terminals Status" to Odin("Terminal Section>Enable Status", mapOf("Through Walls" to "Waypoints Through Walls", "Hide Default" to "Hide Default Names")),
        "King Relic" to Odin("Relics"),
        "Breaker Display" to Odin("Dungeonbreaker>Breaker Display"),
        "Quiver Display" to Odin("Arrows>Quiver Display"),
        "No Cursor Reset" to Odin("Random Stuff>No Cursor Reset"),
        "Auto Sprint" to Odin("Random Stuff>Auto Sprint"),
        "Temporary Waypoints" to Odin("Waypoints>Party Waypoints"),
        "Dungeon Waypoints" to Odin("Waypoints"),
        "Hide Players" to Odin("Visibility>Hide Players", mapOf("Only in Dungeons" to "Hide Players Only In Dungeons", "Hide all" to "Hide All Players")),
        "Render Optimizer" to Odin("Visibility", mapOf("Hide Armor Stands" to "Hide Dying Armor Stands")),
        "Secrets Counter" to Odin("Secrets>Show Counter"),
        "Secret Clicked" to Odin("Secrets"),
        "Puzzle HUD" to Odin("Puzzles>Puzzle Overlay"),
        "Puzzle Solvers" to Odin("Puzzles"),
        "Highlight" to Odin("Highlights", mapOf("Highlight Starred Mobs" to "Mob Highlight", "Teammate Class Glow" to "Teammate Highlight", "Hide Invisible" to "Don't Highlight Invisible")),
        "Map Info" to Odin("Clear Info>Enable Map Info"),
        "Extra Stats" to Odin("Clear Info>Enable Extra Stats"),
        "Performance HUD" to Odin("Performance"),
        "Wardrobe Keybinds" to Odin("LD WD Pet Keybinds>Wardrobe Keybinds", mapOf("Disable Unequip" to "Wardrobe Disable Unequip",
            "Next Page" to "Wardrobe Next Page", "Previous Page" to "Wardrobe Previous Page", "Unequip" to "Wardrobe Unequip")),
        "Loadout Keybinds" to Odin("LD WD Pet Keybinds>Loadout Keybinds", mapOf("Next Page" to "Loadout Next Page", "Previous Page" to "Loadout Previous Page")),
        "Pet Keybinds" to Odin("LD WD Pet Keybinds>Pet Keybinds", mapOf("Disable Unequip" to "Pet Disable Unequip", "Next Page" to "Pet Next Page",
            "Previous Page" to "Pet Previous Page", "Unequip" to "Pet Unequip", "Close If Already Equipped" to "Close If Equipped")),
    )

    internal val DEVONIAN = mapOf(
        "noCursorReset" to "Random Stuff>No Cursor Reset",
        "autoSprint" to "Random Stuff>Auto Sprint",
        "signEnterKey" to "Random Stuff>Enter Confirms Sign",
        "boxStarMob" to "Highlights>Mob Highlight",
        "hideNoStarTag" to "Highlights>Hide non-starred names",
        "highlightTeammates" to "Highlights>Teammate Highlight",
        "removeBlockBreakParticle" to "Visibility>Hide Block Break Particles",
        "removeExplosionParticle" to "Visibility>Hide Explosion Particles",
        "removeSmokeParticle" to "Visibility>Hide Smoke Particles",
        "removeFallingBlocks" to "Visibility>Hide Falling Blocks",
        "removeFireOverlay" to "Visibility>Hide Fire Overlay",
        "removeLightning" to "Visibility>Hide Lightning",
        "hideInventoryEffects" to "Visibility>Hide Inventory Effects",
        "hidePotionEffectOverlay" to "Visibility>Hide Potion Effect HUD",
        "noDeathAnimation" to "Visibility>Hide Death Animation",
        "removeChatLimit" to "Visibility>Remove Chat Limit",
        "copyChat" to "Visibility>Copy On Right Click",
        "compactChat" to "Visibility>Compact Chat",
        "hideEmptyMessages" to "Visibility>Hide Empty Messages",
        "removeTabPing" to "Visibility>Remove Tab Ping",
        "removeTabUselessHeads" to "Visibility>Remove Useless Tab Heads",
        "removeDamageTag" to "Visibility>Hide Damage Numbers",
        "disableVignette" to "Visibility>No Vignette",
        "disableWaterOverlay" to "Visibility>No Water Overlay",
        "disableSuffocatingOverlay" to "Visibility>No Suffocation Overlay",
        "disableFog" to "Visibility>No Fog",
        "fullbright" to "Visibility>Fullbright",
        "disableTextShadow" to "Visibility>No Text Shadow",
        "disableGlassPaneHighlight" to "Visibility>No Glass Pane Highlight",
        "hideOffhandSlotBackground" to "Visibility>Hide Offhand Slot Background",
        "hideEntityFire" to "Visibility>Hide Entity Fire",
        "removeGlowEffect" to "Visibility>Disable Glowing",
        "removeRecipeBook" to "Visibility>Hide Recipe Book",
        "disableWorldLoadingScreen" to "Visibility>Clean Loading Screen",
        "hideFairy" to "Visibility>Hide Healer Fairy",
        "hideSoulweaverSkulls" to "Visibility>Hide Soul Weaver",
        "hideArcherPassive" to "Visibility>Hide Archer Passive",
        "hidePlayers" to "Visibility>Hide Players",
        "hideSheeps" to "Visibility>Hide Dungeon Sheep",
        "ownNameTag" to "Visibility>Show Own Nametag",
        "disableNametagBackground" to "Visibility>Hide Nametag Background",
        "nametagShadow" to "Visibility>Shadowed Nametag",
        "customSideBarColor" to "Visibility>Sidebar Colors",
        "noHurtCamera" to "Camera>No Hurt Camera",
        "removeFrontView" to "Camera>No Front Camera",
        "fixRidingCamera" to "Camera>Fix Riding Camera",
        "protectItem" to "Item Protection",
        "protectStarredItems" to "Item Protection>Protect Starred Items",
        "blockOverlay" to "Block Overlay",
        "etherwarpOverlay" to "Etherwarp",
        "etherwarpSound" to "Etherwarp>Custom Sounds",
        "autoRequeueDungeons" to "Dungeon Queue>Auto Requeue",
        "warpCooldown" to "Dungeon Queue>Warp Cooldown",
        "showExtraStats" to "Clear Info>Enable Extra Stats",
        "dungeonScoreDisplay" to "Clear Info>Enable Map Info",
        "scoreAlert" to "Clear Info>300 Score Alert",
        "scoreTime" to "Clear Info>Enable Score Time",
        "mimicKilled" to "Mimic>Send Mimic Message",
        "boxMimicChest" to "Mimic>Mimic Chest Highlight",
        "dungeonBreakerDisplay" to "Dungeonbreaker>Breaker Display",
        "secretsClickedBox" to "Secrets>Secret Boxes",
        "secretsSound" to "Secrets>Secret Chime",
        "secretsHud" to "Secrets>Secret Counter",
        "closeChestOnKey" to "Secrets>Close Chest On Key",
        "lividSolver" to "Livid Solver",
        "lividInvulnerable" to "Livid Solver>Invulnerability Timer",
        "runSplits" to "Splits",
        "bossSplits" to "Splits",
        "dungeonMap" to "Dungeon Map",
        "dungeonMapRoomPrediction" to "Dungeon Map",
        "boxDoors" to "Door Highlight",
        "boulderSolver" to "Puzzles>Boulder Solver",
        "threeWeirdosSolver" to "Puzzles>Weirdos Solver",
        "blazeSolver" to "Puzzles>Blaze Solver",
        "creeperBeamsSolver" to "Puzzles>Creeper Beams Solver",
        "creeperBeamsDing" to "Puzzles>Creeper Beams Ding",
        "triviaSolver" to "Puzzles>Quiz Solver",
        "ticTacToeSolver" to "Puzzles>Tic Tac Toe Solver",
        "waterBoardSolver" to "Puzzles>Water Board Solver",
        "iceFillSolver" to "Puzzles>Ice Fill Solver",
        "puzzleTimers" to "Puzzles>Puzzle Timers",
        "pingDisplay" to "Performance>Show Ping",
        "tpsDisplay" to "Performance>Show TPS",
        "fpsDisplay" to "Performance>Show FPS",
        "lagDisplay" to "Lag Warning",
        "simonSaysSolver" to "Devices>Enable Simon Says",
        "arrowAlignSolver" to "Devices>Enable Arrow Align",
        "terminalSolvers" to "Terminal GUIs>Enable Solver",
        "terminalBreakdown" to "Terminal Section>Enable Times",
        "terminalDisplay" to "Terminal Section>Terminal Progress",
        "simonSaysProgressDisplay" to "Terminal Section>Simon Says Progress",
        "terminalHitboxes" to "Terminal Section>Enable Hitboxes",
        "relicTimer" to "Relics>All Relic Times",
        "quiverDisplay" to "Arrows>Quiver Display",
        "hideGroundedArrows" to "Arrows>Hide Grounded Arrows",
        "slotBinding" to "Slot Binds",
        "dungeonWaypoints" to "Waypoints",
        "customDungeonWaypoints" to "Waypoints",
        "noAbilityCdSound" to "Sounds>Mute Cooldown Sound",
        "golemStage5Sound" to "Sounds>Golem Stage 5 Sound",
        "noBonzoStaffSound" to "Sounds>Mute Bonzo Staff Sound",
        "lastBreathPullSound" to "Sounds>Last Breath Pull Sound",
        "muteWitherbornSound" to "Sounds>Mute Witherborn Sound",
        "disableEnderPearlCooldown" to "Item Tweaks>Disable Ender Pearl Cooldown",
        "removeGearScore" to "Item Tweaks>Remove Gear Score",
        "disableHotbarScrolling" to "Item Tweaks>Disable Hotbar Scroll",
        "purplePadTimer" to "Tick Timers>Purple Pad",
        "fireFreezeTimer" to "Tick Timers>Fire Freeze Hud",
        "tacticalInsertionTimer" to "Tick Timers>Tac Insertion",
        "bonzoMaskTimer" to "Invincibility Timer>Show Bonzo Mask",
        "spiritMaskTimer" to "Invincibility Timer>Show Spirit Mask",
        "phoenixTimer" to "Invincibility Timer>Show Phoenix Pet",
        "customMageBeam" to "Mage Beam",
        "croesusProfit" to "Croesus>Highlight Profitable",
        "chestProfit" to "Croesus>Highlight Profitable",
        "croesusHighlightUnopened" to "Croesus>Highlight State",
        "itemAnimations" to "Item Animations",
        "scrollableTooltip" to "Scrollable Tooltip",
        "customLeapGui" to "Leap Menu",
        "leapCounter" to "EE Highlight>Leap Count",
        "dragonBoxes" to "Wither Dragons>Dragon Boxes",
        "dragonSpawnTimer" to "Wither Dragons>Dragon Timer",
        "dragonSpawnAlert" to "Wither Dragons>Dragon Title",
        "dragonHealth" to "Wither Dragons>Dragon Health",
        "positionMessages" to "Positional Messages>Positional Messages",
        "campHelper" to "Blood Camp>Blood Camp Assist",
        "watcherBossBar" to "Boss Bar>Watcher Bar",
        "spiritBearTimer" to "Spirit Bear",
        "blessingsDisplay" to "Blessing Display",
        "chatEmotes" to "Chat Commands>Chat Emotes",
        "partyCommands" to "Chat Commands>Party Commands",
        "searchbar" to "Search Bar",
        "melodyMessage" to "Melody Message",
        "terracottaTimer" to "Terracotta Timer",
        "springBootsProgress" to "Spring Boots",
        "playerScale" to "Player Size",
        "instaClearAlert" to "Block Instaclear>Alert",
        "speedDisplay" to "Player Display>Speed HUD",
        "customHealthHud" to "Player Display>Health HUD",
        "customManaHud" to "Player Display>Mana HUD",
        "customDefenseHud" to "Player Display>Defense HUD",
        "customVitalityHud" to "Player Display>Vitality HUD",
        "hideHealthActionbar" to "Player Display>Hide Health",
        "hideManaActionbar" to "Player Display>Hide Mana",
        "hideDefenseActionbar" to "Player Display>Hide Defense",
        "hideVitalityActionbar" to "Player Display>Hide Vitality",
        "disableHungerBar" to "Player Display>Hide Food",
        "hideHearts" to "Player Display>Hide Hearts",
        "hideExperience" to "Player Display>Hide XP Level",
        "disableVanillaArmor" to "Player Display>Hide Armor",
        "partyFinderStats" to "Better Party Finder>Stats display",
        "autoKick" to "Better Party Finder>Auto Kick",
        "runsLogger" to "ADR>Runs Logger",
    )

    internal val BLADE = mapOf(
        "enableSplits" to "Splits",
        "enableTerminalSplits" to "Terminal Section>Section Splits",
        "mobHighlight" to "Highlights>Mob Highlight",
        "dontShowInvisibleMobs" to "Highlights>Don't Highlight Invisible",
        "hideNoneStaredNameTags" to "Highlights>Hide non-starred names",
        "highlightTeammates" to "Highlights>Teammate Highlight",
        "renderClassName" to "Highlights>Teammate Class Name",
        "highlightMimicChests" to "Mimic>Mimic Chest Highlight",
        "hideSheep" to "Visibility>Hide Dungeon Sheep",
        "disableRecipeBook" to "Visibility>Hide Recipe Book",
        "copyChat" to "Visibility>Copy On Right Click",
        "copyLineOnly" to "Visibility>Copy Line Only",
        "disableDropAnimation" to "Visibility>No Drop Animation",
        "hideEntityFire" to "Visibility>Hide Entity Fire",
        "disableGlowing" to "Visibility>Disable Glowing",
        "compactHoppityMsgs" to "Visibility>Compact Hoppity Messages",
        "hidePlayersInRange" to "Visibility>Hide Players",
        "hideDeadEntities" to "Visibility>Hide Death Animation",
        "disableAbilityCooldownSound" to "Sounds>Mute Cooldown Sound",
        "hideCooldown" to "Sounds>Hide Cooldown Message",
        "disableBonzoSound" to "Sounds>Mute Bonzo Staff Sound",
        "useOldRagSound" to "Sounds>Old Ragnarock Sound",
        "oldBonzoSound" to "Sounds>Bonzo Sound",
        "oldTubaSound" to "Sounds>Old Tuba Sound",
        "disableScrollHotbar" to "Item Tweaks>Disable Hotbar Scroll",
        "oldPlayerHead" to "Item Tweaks>Old Player Head Size",
        "itemQuality" to "Item Tweaks>Item Quality",
        "enableKickedTimer" to "Dungeon Queue>Kicked Timer",
        "enableWarpCooldown" to "Dungeon Queue>Warp Cooldown",
        "enableAutoRequeue" to "Dungeon Queue>Auto Requeue",
        "practiceSSAnywhere" to "Devices>Enable SS Practice",
        "displayCurrentArrow" to "Arrows>Quiver Display",
        "arrowSwapNotification" to "Arrows>Arrow Swap Title",
        "hideStuckArrows" to "Arrows>Hide Stuck Arrows",
        "toggleableSearchBar" to "Search Bar",
        "formatMathResult" to "Search Bar>Format Math Results",
        "displayInvincibilityTimer" to "Invincibility Timer",
        "displayChestCount" to "Croesus>Chest Count HUD",
        "enableKeyNotifier" to "Door Highlight>Announce Key Spawn",
        "dontProtectHeldItem" to "Item Protection>Don't Protect Held Item In Run",
        "quizTimer" to "Puzzles>Quiz Timer Hud",
        "enableBloodCampTimer" to "Blood Camp",
        "enableMaxorTickTimer" to "Tick Timers>Maxor Tick Timer",
        "enableCrystalSpawnTime" to "Tick Timers>Crystal Spawn",
        "enableStormTickTimer" to "Tick Timers>Storm Timer",
        "tickDownStormTickTimer" to "Tick Timers>Storm Tick Down",
        "enableStormDeathTime" to "Tick Timers>Storm Death Time",
        "enableGoldorTickTimer" to "Tick Timers>Goldor Timer",
        "enableTermStartTimer" to "Tick Timers>Term Start Timer",
        "combineTickTimers" to "Tick Timers>Combine Timers",
        "enablePositionalMessages" to "Positional Messages>Positional Messages",
        "displayLocationNotification" to "Positional Messages>Location Alerts",
        "showAllRelicTimes" to "Relics>All Relic Times",
        "renderRelicHighlight" to "Relics>Cauldron Highlight",
        "blockIncorrectRelicPlace" to "Relics>Block Wrong Cauldron",
        "dragSpawnTimers" to "Wither Dragons>Dragon Timer",
        "dragonHealth" to "Wither Dragons>Dragon Health",
        "dragonTracer" to "Wither Dragons>Target Tracer",
        "showSectionProgress" to "Terminal Section>Section Progress",
        "showCurrentSection" to "Terminal Section>Current Section",
        "sectionColorProgress" to "Terminal Section>Color Progress",
    )
}
