package com.engineerclient.render

import net.minecraft.util.ARGB
import net.minecraft.core.component.DataComponents
import com.engineerclient.mixin.HudItemNameAccessor
import com.engineerclient.EngineerClient
import com.engineerclient.chat.ChatHider
import com.engineerclient.misc.ScoreboardLines
import com.engineerclient.mixin.ChatCopyAccessor
import com.engineerclient.terminals.TerminalUtils
import com.engineerclient.terminals.sim.TermSimGUI
import com.mojang.blaze3d.platform.InputConstants
import adm.ec.settings.RenderableSetting.Companion.withDependency
import adm.ec.settings.RenderableSetting.Companion.red
import adm.ec.settings.impl.ActionSetting
import adm.ec.settings.impl.BooleanSetting
import adm.ec.settings.impl.KeybindSetting
import adm.ec.settings.impl.ColorSetting
import adm.ec.settings.impl.DropdownSetting
import adm.ec.settings.impl.NumberSetting
import adm.ec.settings.impl.SelectorSetting
import adm.ec.settings.impl.StringSetting
import adm.ec.events.EntityEvent
import adm.ec.events.LevelEvent
import adm.ec.events.MessageEvent
import adm.ec.events.ParticleEvent
import adm.ec.events.TickEvent
import adm.ec.events.core.SubscribeWhile
import adm.ec.events.core.on
import adm.ec.features.Category
import adm.ec.features.Module
import adm.ec.utils.Color
import adm.ec.skyblock.DungeonListener
import adm.ec.skyblock.DungeonUtils
import adm.ec.utils.noControlCodes
import adm.ec.utils.texture
import adm.ec.utils.itemId
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents
import net.fabricmc.fabric.api.client.screen.v1.Screens
import net.minecraft.ChatFormatting
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.components.FriendsButton
import net.minecraft.client.gui.components.PlainTextButton
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.gui.screens.TitleScreen
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.client.particle.Particle
import net.minecraft.client.particle.SmokeParticle
import net.minecraft.client.particle.TerrainParticle
import net.minecraft.core.particles.ParticleTypes
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.client.multiplayer.chat.GuiMessage
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.Style
import net.minecraft.client.gui.font.glyphs.BakedGlyph
import com.mojang.blaze3d.font.GlyphInfo
import net.minecraft.network.chat.contents.TranslatableContents
import net.minecraft.resources.Identifier
import net.minecraft.util.FormattedCharSequence
import net.minecraft.util.Mth
import net.minecraft.world.effect.MobEffects
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.EntityTypes
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.entity.item.ItemEntity
import net.minecraft.world.entity.player.Player
import net.minecraft.world.inventory.InventoryMenu
import net.minecraft.world.inventory.Slot
import net.minecraft.world.item.ItemDisplayContext
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.item.component.ItemLore
import net.minecraft.world.level.material.FogType
import java.time.LocalTime

object Visibility : Module(
    name = "Visibility",
    category = Category.RENDER,
    description = "Screen effects, clutter, menus, sidebar, chat and tab list tweaks.",
    key = null,
    toggled = true,
) {
    private val screenDropdown by DropdownSetting("Screen", desc = "Overlays, fog, light, dark mode, sky and items.")
    private val noVignette by BooleanSetting("No Vignette", false, desc = "No dark screen edges.").withDependency { screenDropdown }
    private val noWaterOverlay by BooleanSetting("No Water Overlay", false, desc = "No underwater screen texture.").withDependency { screenDropdown }
    private val noSuffocationOverlay by BooleanSetting("No Suffocation Overlay", false, desc = "No block texture when your head is inside a block.").withDependency { screenDropdown }
    private val hidePotionHud by BooleanSetting("Hide Potion Effect HUD", true, desc = "Hides the effect icons at the top right and effect swirl particles.").withDependency { screenDropdown }
    private val hideInventoryEffects by BooleanSetting("Hide Inventory Effects", false, desc = "Hides the potion effects in your inventory screen.").withDependency { screenDropdown }
    private val noFog by BooleanSetting("No Fog", false, desc = "No world fog; water, blindness and darkness fog stay.").withDependency { screenDropdown }
    private val noLavaFog by BooleanSetting("No Lava Fog", true, desc = "Removes the orange fog wash when your camera dips into lava (e.g. Goldor).").withDependency { screenDropdown }
    private val fullbright by BooleanSetting("Fullbright", true, desc = "Everything fully lit.").withDependency { screenDropdown }
    private val noTextShadow by BooleanSetting("No Text Shadow", false, desc = "Text is drawn without its shadow.").withDependency { screenDropdown }
    private val fixObfuscated by BooleanSetting("Fix Obfuscated Text", false, desc = "Scrambled text keeps its width instead of jittering.").withDependency { screenDropdown }
    private val noPaneHighlight by BooleanSetting("No Glass Pane Highlight", false, desc = "No hover highlight on unnamed glass panes in menus.").withDependency { screenDropdown }
    private val hideOffhandBackground by BooleanSetting("Hide Offhand Slot Background", false, desc = "No shield outline in the empty offhand slot.").withDependency { screenDropdown }
    private val darkMode by BooleanSetting("Dark Mode", false, desc = "Darkens the screen.").withDependency { screenDropdown }
    private val darkOpacity by NumberSetting("Dark Mode Opacity", 25, 1..80, 1, desc = "Strength of the dark tint.", unit = "%").withDependency { screenDropdown && darkMode }
    private val darkTintHud by BooleanSetting("Dark Mode Tint HUD", false, desc = "The tint covers the HUD too.").withDependency { screenDropdown && darkMode }

    private enum class Time(val ticks: Long) { DAY(1000), NOON(6000), SUNSET(12000), NIGHT(13000), MIDNIGHT(18000), SUNRISE(23000), REAL_TIME(-1), CUSTOM(-1) }

    private val timeChanger by BooleanSetting("Time Changer", false, desc = "Changes the time of day the sky shows.").withDependency { screenDropdown }
    private val timeMode by SelectorSetting("Time", Time.NOON, desc = "Time of day to show.").withDependency { screenDropdown && timeChanger }
    private val customTime by NumberSetting("Custom Time", 6000, 0..23999, 100, desc = "World time in ticks.").withDependency { screenDropdown && timeChanger && timeMode == Time.CUSTOM }
    private val blackSky by BooleanSetting("Black Sky", true, desc = "Black sky and distant fog instead of blue.").withDependency { screenDropdown }
    private val noGlint by BooleanSetting("No Enchant Glint", false, desc = "No enchantment glint on items, except in terminals. Also improves performance: glinting items no longer need redrawing every frame.").withDependency { screenDropdown }
    private enum class RarityShape { SQUARE, CIRCLE }
    private val rarityBackground by BooleanSetting("Rarity Background", false, desc = "Colors the slot behind SkyBlock items by their rarity.").withDependency { screenDropdown }
    private val rarityShape by SelectorSetting("Rarity Shape", RarityShape.SQUARE, desc = "A full square or a circle behind the item.").withDependency { screenDropdown && rarityBackground }
    private val rarityOpacity by NumberSetting("Rarity Opacity", 50, 10..100, 5, desc = "Opacity of the rarity background.", unit = "%").withDependency { screenDropdown && rarityBackground }
    private val rarityHotbar by BooleanSetting("Rarity In Hotbar", true, desc = "Also draws it behind hotbar items.").withDependency { screenDropdown && rarityBackground }
    private val highlightJunk by BooleanSetting("Highlight Junk", false, desc = "Colors the slot behind cheap items in your inventory, stash and storage.").withDependency { screenDropdown }
    private val junkBelow by NumberSetting("Junk Below", 100, 1..10000, 10, desc = "Items worth less than this are junk.", unit = "k").withDependency { screenDropdown && highlightJunk }
    private val junkColor by ColorSetting("Junk Color", Color(255, 40, 40, 0.5f), true, desc = "The junk highlight color.").withDependency { screenDropdown && highlightJunk }
    private val junkIgnore by StringSetting("Junk Ignore", JUNK_IGNORE, 256, desc = "Item ids never marked as junk, comma separated.", placeholder = "").withDependency { screenDropdown && highlightJunk }
    private val bookPreview by BooleanSetting("Book Enchant Preview", false, desc = "Shows a book's enchant and level on its icon.").withDependency { screenDropdown }
    private val hideItemNames by BooleanSetting("Hide Item Names", false, desc = "No item name above the hotbar when you switch items.").withDependency { screenDropdown }
    private val itemNameHud by HUD("Item Name HUD", "Moves the name shown when you switch items. Off: it stays above the hotbar.", true, 380, 400, 1f) { example ->
        drawItemName(this, example)
    }.withStateHash {
        if (hideItemNames) return@withStateHash 0L
        val hudAcc = mc.gui.hud as io.github.aeterna.mixin.HudStateAccessor
        val timer = hudAcc.`aeterna$toolHighlightTimer`()
        if (timer <= 0) 0L else com.engineerclient.hud.EngineerHudCache.mix(timer.toLong(), System.identityHashCode(hudAcc.`aeterna$lastToolHighlight`()))
    }.withActiveWhen { !hideItemNames }.withDependency { screenDropdown && !hideItemNames }
    private val hideActionBar by BooleanSetting("Hide Action Bar", false, desc = "Hides the whole action bar above the hotbar.").withDependency { screenDropdown }
    private val noDropAnimation by BooleanSetting("No Drop Animation", false, desc = "In dungeons, a rejected drop leaves the held item raised.").withDependency { screenDropdown }
    private val lavaAsWater by BooleanSetting("Lava As Water", false, desc = "Lava looks like water.").withDependency { screenDropdown }
    private val hidePortalOverlay by BooleanSetting("Hide Portal Overlay", false, desc = "No purple overlay inside a nether portal.").withDependency { screenDropdown }
    private val noBlindness by BooleanSetting("Disable Blindness", false, desc = "No blindness fog or blacked out sky.").withDependency { screenDropdown }
    private val noNausea by BooleanSetting("Disable Nausea", false, desc = "No nausea screen warp or overlay.").withDependency { screenDropdown }

    private val cleanupDropdown by DropdownSetting("Cleanup", desc = "Particles, entities and players that clutter the screen.")
    private val hideAllParticles by BooleanSetting("Hide All Particles", false, desc = "No particles at all.").withDependency { cleanupDropdown }
    private val hideBlockBreak by BooleanSetting("Hide Block Break Particles", true, desc = "No block crack and break particles.").withDependency { cleanupDropdown }
    private val hideSmoke by BooleanSetting("Hide Smoke Particles", true, desc = "No smoke particles.").withDependency { cleanupDropdown }
    private val disableExplosion by BooleanSetting("Hide Explosion Particles", true, desc = "No explosion particles.").withDependency { cleanupDropdown }
    private val hypeOnly by BooleanSetting("Only Hyperion Explosions", false, desc = "Only Hyperion's Implosion is hidden.").withDependency { cleanupDropdown && disableExplosion }
    private val hideEntityFire by BooleanSetting("Hide Entity Fire", true, desc = "No fire drawn on burning entities.").withDependency { cleanupDropdown }
    private val hideHurt by BooleanSetting("Hide Hurt Flash", false, desc = "Mobs don't flash red when hit.").withDependency { cleanupDropdown }
    private val disableFireOverlay by BooleanSetting("Hide Fire Overlay", true, desc = "No fire on your screen while burning.").withDependency { cleanupDropdown }
    private val disableGlowing by BooleanSetting("Disable Glowing", true, desc = "No glowing outline on entities.").withDependency { cleanupDropdown }
    private val hideFallingBlocks by BooleanSetting("Hide Falling Blocks", true, desc = "No falling blocks.").withDependency { cleanupDropdown }
    private val clickThroughFallingBlocks by BooleanSetting("Click Through Falling Blocks", false, desc = "Changes what Hypixel sees (which entity your clicks hit). Your crosshair passes through hidden falling blocks, so clicks land on what is behind them.").withDependency { cleanupDropdown && hideFallingBlocks }.red()
    private val hideLightning by BooleanSetting("Hide Lightning", false, desc = "No lightning bolts; their thunder still plays.").withDependency { cleanupDropdown }
    private val hideExperienceOrbs by BooleanSetting("Hide Experience Orbs", true, desc = "No experience orbs.").withDependency { cleanupDropdown }
    private val hideTalismanCoins by BooleanSetting("Hide Talisman Coins", true, desc = "No coins from a Talisman of Coins.").withDependency { cleanupDropdown }
    private val hideHealerOrbs by BooleanSetting("Hide Healer Orbs", true, desc = "No Healer orbs, their timers or their dust.").withDependency { cleanupDropdown }
    private val hideZeroHpTags by BooleanSetting("Hide 0 HP Name Tags", true, desc = "No name tags of mobs at 0 health.").withDependency { cleanupDropdown }
    private val hideDeathAnimation by BooleanSetting("Hide Death Animation", true, desc = "Hides mobs that are dying.").withDependency { cleanupDropdown }
    internal val hideGhostMobs by BooleanSetting("Hide Ghost Mobs", true, desc = "Dungeon mobs the server never woke up although you stand next to them (no stats, no movement, no name tag: dead or glitched leftovers) are hidden after you stay within 10 blocks for 5 s. Checked on 2,516 runs: 0 live mobs hidden. Any sign of life shows the mob again. Tuning: Render Engine > Tuning.").withDependency { cleanupDropdown }
    private val dumpEntities by KeybindSetting("Dump Entities", com.mojang.blaze3d.platform.InputConstants.UNKNOWN, desc = "Debug: writes everything known about every loaded entity to config/engineerclient/entity-dumps (for telling ghost mobs from live ones).").onPress { com.engineerclient.dungeon.EntityDump.dump() }.withDependency { cleanupDropdown }
    internal val clickThroughGhostMobs by BooleanSetting("Click Through Ghost Mobs", false, desc = "Changes what Hypixel sees (which entity your clicks hit). Your crosshair passes through hidden ghost mobs, so clicks land on what is really there.").withDependency { cleanupDropdown && hideGhostMobs }.red()
    private val hideDyingMobsArmorStand by BooleanSetting("Hide Dying Armor Stands", true, desc = "Hides armor stands of mobs that are dying.").withDependency { cleanupDropdown && hideDeathAnimation }
    private val hideArcherBoneMeal by BooleanSetting("Hide Archer Passive", true, desc = "Hides the archer passive's floating bone meal.").withDependency { cleanupDropdown }
    private val hideFairy by BooleanSetting("Hide Healer Fairy", true, desc = "Hides the healer fairy held by some mobs.").withDependency { cleanupDropdown }
    private val clickThroughFairy by BooleanSetting("Click Through Healer Fairy", false, desc = "Changes what Hypixel sees (which entity your clicks hit). Your crosshair passes through hidden healer fairies.").withDependency { cleanupDropdown && hideFairy }.red()
    private val hideWeaver by BooleanSetting("Hide Soul Weaver", true, desc = "Hides the soul weaver helmet worn by some mobs.").withDependency { cleanupDropdown }
    private val clickThroughWeaver by BooleanSetting("Click Through Soul Weaver", false, desc = "Changes what Hypixel sees (which entity your clicks hit). Your crosshair passes through hidden soul weavers.").withDependency { cleanupDropdown && hideWeaver }.red()
    private val hideTentacle by BooleanSetting("Hide Tentacle Head", true, desc = "Hides the tentacle head worn by some mobs.").withDependency { cleanupDropdown }
    private val clickThroughTentacle by BooleanSetting("Click Through Tentacle Head", false, desc = "Changes what Hypixel sees (which entity your clicks hit). Your crosshair passes through hidden tentacle heads.").withDependency { cleanupDropdown && hideTentacle }.red()
    private val hideBoneShield by BooleanSetting("Hide Skeleton Helmet Bones", true, desc = "Hides the bones circling a Skeleton's Helmet wearer.").withDependency { cleanupDropdown }
    private val clickThroughBoneShield by BooleanSetting("Click Through Skeleton Helmet Bones", false, desc = "Changes what Hypixel sees (which entity your clicks hit). Your crosshair passes through the hidden circling bones.").withDependency { cleanupDropdown && hideBoneShield }.red()
    private var hidePlayers by BooleanSetting("Hide Players", false, desc = "Hides players near you.").withDependency { cleanupDropdown }
    private val playersOnlyInDungeons by BooleanSetting("Hide Players Only In Dungeons", false, desc = "Players are only hidden in dungeons.").withDependency { cleanupDropdown && hidePlayers }
    private val hideAllPlayers by BooleanSetting("Hide All Players", false, desc = "Hides players at any distance.").withDependency { cleanupDropdown && hidePlayers }
    private val playerDistance by NumberSetting("Hide Players Distance", 3f, 0..32, .5, "Players this close are hidden.", unit = " blocks").withDependency { cleanupDropdown && hidePlayers && !hideAllPlayers }
    private val playersAfterLeap by BooleanSetting("Hide Players Only After Leap", false, desc = "Players are only hidden just after you leap.").withDependency { cleanupDropdown && hidePlayers }
    private val playersLeapTime by NumberSetting("Hide Players For", 3.5, 0.5..10.0, 0.1, desc = "How long players stay hidden after a leap.", unit = "s").withDependency { cleanupDropdown && hidePlayers && playersAfterLeap }
    private val hideDamageNumbers by BooleanSetting("Hide Damage Numbers", false, desc = "Hides the damage numbers that pop out of mobs.").withDependency { cleanupDropdown }
    private enum class DamageHide { ALL, CRITS, NON_CRITS }
    private val hideDamageWhich by SelectorSetting("Hide Which Damage", DamageHide.ALL, desc = "Every damage number, only crits or only non-crits.").withDependency { cleanupDropdown && hideDamageNumbers }
    private enum class DamageWhere { EVERYWHERE, CLEAR_ONLY, BOSS_ONLY }
    private val hideDamageWhere by SelectorSetting("Hide Damage Where", DamageWhere.EVERYWHERE, desc = "Hides damage numbers everywhere, only in the dungeon clear or only in boss.").withDependency { cleanupDropdown && hideDamageNumbers }
    private fun hidesDamageHere() = when (hideDamageWhere) {
        DamageWhere.EVERYWHERE -> true
        DamageWhere.CLEAR_ONLY -> DungeonUtils.inClear
        DamageWhere.BOSS_ONLY -> DungeonUtils.inBoss
    }
    private val compactDamage by BooleanSetting("Compact Damage", false, desc = "Damage numbers in short form, like 1.2M.").withDependency { cleanupDropdown }
    private val hideSheep by BooleanSetting("Hide Dungeon Sheep", true, desc = "Sheep are not drawn in dungeons.").withDependency { cleanupDropdown }
    enum class ArmorHide(private val label: String) {
        OFF("Off"), YOU("You"), OTHERS("Other Players"), ALL("Everyone");
        override fun toString() = label
    }
    private val hideArmor by SelectorSetting("Hide Armor", ArmorHide.OFF, desc = "Armor and helmets not drawn on you, other players or both.").withDependency { cleanupDropdown }

    private val menusDropdown by DropdownSetting("Menus", desc = "Title, Esc, loading and container screens.")
    private val cleanMenus by BooleanSetting("Clean Menus", true, desc = "Fewer buttons on the title and Esc screens, and a Mods button.").withDependency { menusDropdown }
    private val skipLoadingScreen by BooleanSetting("Clean Loading Screen", true, desc = "Hides the \"Loading terrain\" screen visually so the world shows as it loads, while keeping vanilla movement and packet timing.").withDependency { menusDropdown }
    private val earlyMoveLoading by BooleanSetting("Allow Early Movement", false, desc = "Changes what Hypixel sees (your loaded signal and first movement arrive sooner than vanilla). Closes the loading screen early so you can move before vanilla finishes loading.").withDependency { menusDropdown && skipLoadingScreen }.red()
    private val hideRecipeBook by BooleanSetting("Hide Recipe Book", false, desc = "No recipe book in the inventory and crafting screens.").withDependency { menusDropdown }
    private val noContainerBackground by BooleanSetting("Remove Container Background", false, desc = "No dark tint behind open containers.").withDependency { menusDropdown }
    private val hideCraftingText by BooleanSetting("Hide Crafting Text", false, desc = "No \"Crafting\" label in your inventory.").withDependency { menusDropdown }
    private val blurInGui by BooleanSetting("Blur In GUI", false, desc = "Blurs the world behind any open GUI; the HUD stays sharp.").withDependency { menusDropdown }
    private val blurStrength by NumberSetting("Blur Strength", 4, 1..10, 1, desc = "Blur radius in pixels.").withDependency { menusDropdown && blurInGui }

    private val scoreboardDropdown by DropdownSetting("Scoreboard", desc = "Position, colors, lines and server id.")
    internal val scoreboardHud by HUD("Scoreboard HUD", "Moves and scales the scoreboard. Off: it stays where the game puts it.", true, 400, 100, 1f) { example ->
        ScoreboardNametags.hud(this, example)
    }.withStateHash {
        var h = 0x517CC1B727220A95L
        h = com.engineerclient.hud.EngineerHudCache.mix(h, io.github.aeterna.gui.HudVersions.scoreboard)
        h = com.engineerclient.hud.EngineerHudCache.mix(h, com.engineerclient.misc.ScoreboardLines.settingsMask())
        h = com.engineerclient.hud.EngineerHudCache.mix(h, if (com.engineerclient.misc.ScoreboardLines.hideAll) 1 else 0)
        h = com.engineerclient.hud.EngineerHudCache.mix(h, if (ScoreboardNametags.moving) 1 else 0)
        h = com.engineerclient.hud.EngineerHudCache.mix(h, sidebarBack(0, false))
        h = com.engineerclient.hud.EngineerHudCache.mix(h, sidebarBack(0, true))
        h = com.engineerclient.hud.EngineerHudCache.mix(h, if (sidebarShadow(false)) 1 else 0)
        h = com.engineerclient.hud.EngineerHudCache.mix(h, ScoreboardNametags.sidebarFill(0))
        h = com.engineerclient.hud.EngineerHudCache.mix(h, System.identityHashCode(ScoreboardNametags.resolveObjective()))
        h
    }.withDependency { scoreboardDropdown }
    internal val customOpacity by BooleanSetting("Custom Opacity", false, desc = "Uses your own scoreboard background opacity.").withDependency { scoreboardDropdown }
    internal val opacity by NumberSetting("Background Opacity", 30, 0..100, 5, desc = "Opacity of the scoreboard background.", unit = "%").withDependency { scoreboardDropdown && customOpacity }
    private val sidebarColors by BooleanSetting("Sidebar Colors", false, desc = "Custom scoreboard background colors.").withDependency { scoreboardDropdown }
    private val sidebarTitleColor by ColorSetting("Sidebar Title Color", Color(0, 0, 0, 0.4f), true, desc = "Behind the scoreboard title.").withDependency { scoreboardDropdown && sidebarColors }
    private val sidebarBodyColor by ColorSetting("Sidebar Body Color", Color(0, 0, 0, 0.3f), true, desc = "Behind the scoreboard lines.").withDependency { scoreboardDropdown && sidebarColors }
    private val sidebarShadow by BooleanSetting("Scoreboard Text Shadow", false, desc = "Draws the sidebar text with a shadow.").withDependency { scoreboardDropdown }
    private val hideSidebar by BooleanSetting("Hide Scoreboard", false, desc = "Hides the whole sidebar.").withDependency { scoreboardDropdown }
    private val hideSbLines by BooleanSetting("Clean Scoreboard", false, desc = "Hides the noisy sidebar lines; Purse, Bits and teammates stay.").withDependency { scoreboardDropdown }
    private val hideSbCatacombs by BooleanSetting("Scoreboard: Hide Catacombs Location", true, desc = "Hides The Catacombs location line in dungeons.").withDependency { scoreboardDropdown && hideSbLines }
    private val hideSbElapsed by BooleanSetting("Scoreboard: Hide Time Elapsed", false, desc = "Hides the dungeon's Time Elapsed line.").withDependency { scoreboardDropdown && hideSbLines }
    private val hideSbCleared by BooleanSetting("Scoreboard: Hide Cleared %", false, desc = "Hides the dungeon's Cleared % line.").withDependency { scoreboardDropdown && hideSbLines }
    internal val serverIdHider by BooleanSetting("Server ID Hider", false, desc = "Hides the server id and lobby address on the sidebar.").withDependency { scoreboardDropdown }
    internal val serverReplacement by StringSetting("Server Text", "m1A", 16, desc = "Shown instead of the server id.", placeholder = "").withDependency { scoreboardDropdown && serverIdHider }
    internal val ipReplacement by StringSetting("Address Text", "", 32, desc = "Shown instead of the lobby address; empty hides it.", placeholder = "").withDependency { scoreboardDropdown && serverIdHider }
    internal val hideIp by BooleanSetting("Hide Address", true, desc = "Also replace www.hypixel.net.").withDependency { scoreboardDropdown && serverIdHider }

    private val nametagsDropdown by DropdownSetting("Nametags", desc = "Nametags, and a fake name for yours.")
    internal val showOwn by BooleanSetting("Show Own Nametag", false, desc = "Draws your own nametag above your head.").withDependency { nametagsDropdown }
    internal val noBackground by BooleanSetting("Hide Nametag Background", false, desc = "Removes the black box behind nametags.").withDependency { nametagsDropdown }
    internal val shadow by BooleanSetting("Shadowed Nametag", false, desc = "Draws nametag text with a shadow.").withDependency { nametagsDropdown }
    internal val hideDinnerbone by BooleanSetting("Hide Dinnerbone Nametag", false, desc = "Hides the nametag of anything named Dinnerbone.").withDependency { nametagsDropdown }
    internal val hideMobDialogue by BooleanSetting("Hide Mob Dialogue", true, desc = "Hides what mobs and bosses say over their heads in dungeons.").withDependency { nametagsDropdown }
    internal val nameChanger by BooleanSetting("Name Changer", false, desc = "Shows a fake name instead of yours everywhere text is drawn.").withDependency { nametagsDropdown }
    internal val fakeName by StringSetting("Fake Name", "Player", 16, desc = "The name shown instead of yours.", placeholder = "").withDependency { nametagsDropdown && nameChanger }

    private val chatDropdown by DropdownSetting("Chat", desc = "Chat history, stacking, copying and hiding.")
    private val removeLimit by BooleanSetting("Remove Chat Limit", false, desc = "Keeps more than vanilla's 100 chat lines.").withDependency { chatDropdown }
    private val maxMessages by NumberSetting("Max Messages", 10000, 100..10000, 100, desc = "How many lines the chat keeps; high values slow chat resizing.").withDependency { chatDropdown && removeLimit }
    private val compactChat by BooleanSetting("Compact Chat", true, desc = "A message repeated within the last 100 replaces its older copy, with a count.").withDependency { chatDropdown }
    private val hideEmpty by BooleanSetting("Hide Empty Messages", false, desc = "Drops chat lines with nothing but spaces.").withDependency { chatDropdown }
    private val compactHoppity by BooleanSetting("Compact Hoppity Messages", true, desc = "Joins the two lines of a Hoppity rabbit find into one.").withDependency { chatDropdown }
    private val copyChat by BooleanSetting("Copy On Right Click", true, desc = "Right click a chat message to copy it, shift for one line.").withDependency { chatDropdown }
    private val copyLineOnly by BooleanSetting("Copy Line Only", false, desc = "Always copies just the clicked line.").withDependency { chatDropdown && copyChat }
    private val cleanChat by BooleanSetting("Clean Chat", true, desc = "Hides cluttered chat lines using the category toggles below (plus config/engineerclient/chat-hider.json).").withDependency { chatDropdown }
    private val hideCountdown by BooleanSetting("Hide Dungeon Countdown", false, desc = "Hides \"Starting in 5/4/3/2/1 seconds.\", ready lines, and queue attempts.").withDependency { chatDropdown && cleanChat }
    private val hideBossChat by BooleanSetting("Hide Boss Chat", true, desc = "Hides [BOSS], Mort, Oruo, Skull, Thorn crowd, and boss phase dialogue without affecting dungeon timers or solvers.").withDependency { chatDropdown }
    private val hideAbilities by BooleanSetting("Hide Abilities & Cooldowns", true, desc = "Hides ability ready/used, cooldown, Creeper Veil, Bone Plating, Wish, and usage errors.").withDependency { chatDropdown && cleanChat }
    private val hideCombat by BooleanSetting("Hide Combat & Damage", true, desc = "Hides incoming/outgoing mob hit damage lines and Charm messages.").withDependency { chatDropdown && cleanChat }
    private val hideBlessings by BooleanSetting("Hide Blessings & Milestones", true, desc = "Hides dungeon blessings, buffs, class milestones, essence, and XP/GEXP.").withDependency { chatDropdown && cleanChat }
    private val hideDoorsAndTerms by BooleanSetting("Hide Doors & Terminals", true, desc = "Hides door/key/chest/lever/terminal status, puzzle solved, bat/prince, and Extra Stats.").withDependency { chatDropdown && cleanChat }
    private val hideLootAndSacks by BooleanSetting("Hide Loot & Sacks", true, desc = "Hides Rare Drops, chest rewards, Sacks, item stash, Bazaar instant, and potion trades.").withDependency { chatDropdown && cleanChat }
    private val hideLobbySpam by BooleanSetting("Hide Lobby & Server Spam", true, desc = "Hides join/warp/profile/lobby messages, Watchdog banners, seasonal tips, and dividers.").withDependency { chatDropdown && cleanChat }
    private val hideModAndParty by BooleanSetting("Hide Mod & Party Spam", true, desc = "Hides teammate mod callouts, leap/revive/potion notices, and party refresh spam.").withDependency { chatDropdown && cleanChat }
    private val hideCustomChat by BooleanSetting("Hide Custom Rules", true, desc = "Applies your own rules from config/engineerclient/chat-hider.json (/adm chathide).").withDependency { chatDropdown && cleanChat }
    private val logHidden by BooleanSetting("Log Hidden Lines", false, desc = "Logs each hidden line and its rule to the session log.").withDependency { chatDropdown && cleanChat }
    private val reloadChatRules by ActionSetting("Reload Rules", desc = "Re-reads the chat rules.") { ChatHider.reload() }.withDependency { chatDropdown && cleanChat }

    private val tabDropdown by DropdownSetting("Tab", desc = "Tab list cleanup.")
    private val removePing by BooleanSetting("Remove Tab Ping", false, desc = "Hides the ping bars next to each name.").withDependency { tabDropdown }
    private val removeHeads by BooleanSetting("Remove Useless Tab Heads", false, desc = "Hides the gray heads Hypixel puts on its info lines.").withDependency { tabDropdown }

    // Time sky/fog drawn at; -1 outside that or Time Changer off.
    @JvmField var skyTime = -1L

    private const val TENTACLE_TEXTURE = "ewogICJ0aW1lc3RhbXAiIDogMTcxOTg1NzI3NzI0OSwKICAicHJvZmlsZUlkIiA6ICIxODA1Y2E2MmM0ZDI0M2NiOWQxYmY4YmM5N2E1YjgyNCIsCiAgInByb2ZpbGVOYW1lIiA6ICJSdWxsZWQiLAogICJzaWduYXR1cmVSZXF1aXJlZCIgOiB0cnVlLAogICJ0ZXh0dXJlcyIgOiB7CiAgICAiU0tJTiIgOiB7CiAgICAgICJ1cmwiIDogImh0dHA6Ly90ZXh0dXJlcy5taW5lY3JhZnQubmV0L3RleHR1cmUvMzdkODM2NzQ5MjZiODk3MTRlNmI1YTU1NDcwNTAxYzA0YjA2NmRkODdiZjZjMzM1Y2RkYzZlNjBhMWExYTVmNSIKICAgIH0KICB9Cn0="
    private const val HEALER_FAIRY_TEXTURE = "ewogICJ0aW1lc3RhbXAiIDogMTcxOTQ2MzA5MTA0NywKICAicHJvZmlsZUlkIiA6ICIyNjRkYzBlYjVlZGI0ZmI3OTgxNWIyZGY1NGY0OTgyNCIsCiAgInByb2ZpbGVOYW1lIiA6ICJxdWludHVwbGV0IiwKICAic2lnbmF0dXJlUmVxdWlyZWQiIDogdHJ1ZSwKICAidGV4dHVyZXMiIDogewogICAgIlNLSU4iIDogewogICAgICAidXJsIiA6ICJodHRwOi8vdGV4dHVyZXMubWluZWNyYWZ0Lm5ldC90ZXh0dXJlLzJlZWRjZmZjNmExMWEzODM0YTI4ODQ5Y2MzMTZhZjdhMjc1MmEzNzZkNTM2Y2Y4NDAzOWNmNzkxMDhiMTY3YWUiCiAgICB9CiAgfQp9"
    private val COIN_TEXTURES = setOf(
        "ewogICJ0aW1lc3RhbXAiIDogMTcxOTYwMDMwOTQ4MywKICAicHJvZmlsZUlkIiA6ICI1OTgyOWY1ZGY3MmM0ZmFlOTBmOGVhYmM0MjFjMzJkYiIsCiAgInByb2ZpbGVOYW1lIiA6ICJQZXBwZXJEcmlua2VyIiwKICAic2lnbmF0dXJlUmVxdWlyZWQiIDogdHJ1ZSwKICAidGV4dHVyZXMiIDogewogICAgIlNLSU4iIDogewogICAgICAidXJsIiA6ICJodHRwOi8vdGV4dHVyZXMubWluZWNyYWZ0Lm5ldC90ZXh0dXJlLzE2YjkwZjRmYTNlYzEwNmJmZWYyMWYzYjc1ZjU0MWExOGU0NzU3Njc0ZjdkNTgyNTBmYTdlNzQ5NTJmMDg3ZGMiLAogICAgICAibWV0YWRhdGEiIDogewogICAgICAgICJtb2RlbCIgOiAic2xpbSIKICAgICAgfQogICAgfQogIH0KfQ==",
        "eyJ0aW1lc3RhbXAiOjE1NjAwMzYyODI5MTcsInByb2ZpbGVJZCI6ImU3NmYwZDlhZjc4MjQyYzM5NDY2ZDY3MjE3MzBmNDUzIiwicHJvZmlsZU5hbWUiOiJLbGxscmFoIiwic2lnbmF0dXJlUmVxdWlyZWQiOnRydWUsInRleHR1cmVzIjp7IlNLSU4iOnsidXJsIjoiaHR0cDovL3RleHR1cmVzLm1pbmVjcmFmdC5uZXQvdGV4dHVyZS9jZGVlNjIxZWI4MmIwZGFiNDE2NjMzMGQxZGEwMjdiYTJhYzEzMjQ2YTRjMWU3ZDUxNzRmNjA1ZmRkZjEwYTEwIn19fQ==",
        "ewogICJ0aW1lc3RhbXAiIDogMTcxOTg2ODk5MTUyNCwKICAicHJvZmlsZUlkIiA6ICIxMTM1Njg1ZTk3ZGE0ZjYyYTliNDQ3MzA0NGFiZjQ0MSIsCiAgInByb2ZpbGVOYW1lIiA6ICJNYXJpb1dsZXMiLAogICJzaWduYXR1cmVSZXF1aXJlZCIgOiB0cnVlLAogICJ0ZXh0dXJlcyIgOiB7CiAgICAiU0tJTiIgOiB7CiAgICAgICJ1cmwiIDogImh0dHA6Ly90ZXh0dXJlcy5taW5lY3JhZnQubmV0L3RleHR1cmUvY2NiY2NlMjJhZjU1OWVkNmJhNjAzODg0NWRiMzhjY2JjYTJlNjJiNzdiODdhMjZhMDY2NTcxMDljZTBlZmJhNiIsCiAgICAgICJtZXRhZGF0YSIgOiB7CiAgICAgICAgIm1vZGVsIiA6ICJzbGltIgogICAgICB9CiAgICB9CiAgfQp9",
        "ewogICJ0aW1lc3RhbXAiIDogMTU5ODg0NzA4MjYxMywKICAicHJvZmlsZUlkIiA6ICI0MWQzYWJjMmQ3NDk0MDBjOTA5MGQ1NDM0ZDAzODMxYiIsCiAgInByb2ZpbGVOYW1lIiA6ICJNZWdha2xvb24iLAogICJzaWduYXR1cmVSZXF1aXJlZCIgOiB0cnVlLAogICJ0ZXh0dXJlcyIgOiB7CiAgICAiU0tJTiIgOiB7CiAgICAgICJ1cmwiIDogImh0dHA6Ly90ZXh0dXJlcy5taW5lY3JhZnQubmV0L3RleHR1cmUvNzQwZDZlMzYyYmM3ZWVlNGY5MTFkYmQwNDQ2MzA3ZTc0NThkMTA1MGQwOWFlZTUzOGViY2IwMjczY2Y3NTc0MiIKICAgIH0KICB9Cn0=",
    )
    private const val SOUL_WEAVER_TEXTURE = "eyJ0aW1lc3RhbXAiOjE1NTk1ODAzNjI1NTMsInByb2ZpbGVJZCI6ImU3NmYwZDlhZjc4MjQyYzM5NDY2ZDY3MjE3MzBmNDUzIiwicHJvZmlsZU5hbWUiOiJLbGxscmFoIiwic2lnbmF0dXJlUmVxdWlyZWQiOnRydWUsInRleHR1cmVzIjp7IlNLSU4iOnsidXJsIjoiaHR0cDovL3RleHR1cmVzLm1pbmVjcmFmdC5uZXQvdGV4dHVyZS8yZjI0ZWQ2ODc1MzA0ZmE0YTFmMGM3ODViMmNiNmE2YTcyNTYzZTlmM2UyNGVhNTVlMTgxNzg0NTIxMTlhYTY2In19fQ=="

    // Hypixel tab info lines use a real downloaded skin (plain gray), not vanilla default -> identified only by texture path.
    private const val FILLER_FACE = "skins/f712b3a0a04da402d569cc02f3fcbc9228b2303a"

    private const val STACK_RANGE = 100
    private val stacks = LinkedHashMap<String, Pair<Component, Int>>()

    private val hoppityFind = Regex("""^HOPPITY'S HUNT You found (.+) \((.+)\)!$""", RegexOption.IGNORE_CASE)
    private val hoppityResult = Regex("""^(DUPLICATE|NEW) RABBIT! (.+)$""", RegexOption.IGNORE_CASE)
    private var pendingRabbit = ""

    // Plain text check first so other chat lines never build styled text.
    private fun joinHoppity(plain: String, component: Component): Boolean {
        val trimmed = plain.trim()
        val find = trimmed.startsWith("HOPPITY'S HUNT", ignoreCase = true)
        if (!find && !trimmed.contains("RABBIT! ", ignoreCase = true)) return false
        if (trimmed.equals("HOPPITY'S HUNT You found a Hitman Egg!", ignoreCase = true)) return true
        if (find) hoppityFind.find(trimmed)?.let {
            pendingRabbit = it.groupValues[1]
            return true
        }
        val result = hoppityResult.find(trimmed) ?: return false
        val status = result.groupValues[1].uppercase()
        val chocolate = result.groupValues[2]
        val style = if (status == "NEW") "§a§l" else "§c§l"
        val joined = Component.literal("$style$status §f$pendingRabbit §6$chocolate")
        mc.execute { mc.gui.hud.chat.addClientSystemMessage(joined) }
        pendingRabbit = ""
        return true
    }

    init {
        on<TickEvent.End> {
            ScoreboardLines.hideLines = enabled && hideSbLines
            ScoreboardLines.hideAll = enabled && hideSidebar
            ScoreboardLines.hideCatacombsLocation = hideSbCatacombs
            ScoreboardLines.hideTimeElapsed = hideSbElapsed
            ScoreboardLines.hideCleared = hideSbCleared
            ScoreboardNametags.moving = enabled && scoreboardHud.enabled
            if (lavaAsWater() != lavaShown) { lavaShown = lavaAsWater(); mc.level?.let { mc.levelRenderer.invalidateCompiledGeometry(it, mc.options, mc.gameRenderer.mainCamera(), mc.blockColors) } }
        }
        on<LevelEvent.Unload> { ScoreboardLines.hideLines = false }
        on<LevelEvent.Load> { tagKinds.clear(); ScoreboardNametags.clearMemos(); clearOrbs() }
        on<EntityEvent.Remove> { if (orbIds.remove(entity.id)) { orbs.remove(entity); orbTags.remove(entity) } }
        // timers found when named, not when drawn: an orb's head is hidden even while its timer is off view or room-culled
        on<EntityEvent.SetData> { (entity as? ArmorStand)?.let(::checkOrbTag) }

        // Hide Action Bar: routed in HudRetainedCacheMixin (hidesActionBar(), static layer key), hidden at draw only;
        // action bar readers (secrets, mana) still get it. No HudElementRegistry.replaceElement wrappers (AGENTS.md).

        ScreenEvents.AFTER_INIT.register { _, screen, _, _ ->
            if (screen is TitleScreen && cleansMenus()) cleanTitleScreen(screen)
        }

        ParticleHides.on<ParticleEvent> {
            if (hidePotionHud && particle?.type == ParticleTypes.ENTITY_EFFECT) cancel()
        }

        on<EntityEvent.Add> {
            when (entity.type) {
                // hidden at draw time only (VisHide): the entity stays in the level as vanilla has it (AGENTS.md "Server Invisibility")
                EntityTypes.EXPERIENCE_ORB if hideExperienceOrbs -> VisHide.mark(entity, VisHide.ORB)
                EntityTypes.FALLING_BLOCK if hideFallingBlocks -> VisHide.mark(entity, VisHide.FALLING_BLOCK)
                // the bolt still ticks: its own thunder plays, LightningFlashMixin drops its sky flash
                EntityTypes.LIGHTNING_BOLT if hideLightning -> VisHide.mark(entity, VisHide.LIGHTNING)
            }
        }

        on<EntityEvent.SetData> {
            val boneMeal = hideArcherBoneMeal && DungeonUtils.inDungeons
            val coins = hideTalismanCoins && entity is ItemEntity
            if (!boneMeal && !coins) return@on
            val item = synchedDataValues.find { it.id == 8 }?.value as? ItemStack ?: return@on
            if (item.isEmpty) return@on
            if (boneMeal && item.item == Items.BONE_MEAL) VisHide.mark(entity, VisHide.ARCHER_BONE_MEAL)
            else if (coins && item.item == Items.PLAYER_HEAD && item.texture in COIN_TEXTURES) VisHide.mark(entity, VisHide.TALISMAN_COIN)
        }

        ParticleHides.on<ParticleEvent> {
            if (orbs.isEmpty() || !hideHealerOrbs || particle?.type != ParticleTypes.DUST) return@on
            for (i in orbs.indices) {
                val o = orbs[i]
                val dx = o.x - x; val dy = o.y - y; val dz = o.z - z
                if (dx * dx + dy * dy + dz * dz < 4.0) { cancel(); return@on }
            }
        }

        // Implosion = only Hypixel explosion w/ both overrideLimiter + alwaysShow set.
        ParticleHides.on<ParticleEvent> {
            if (!disableExplosion || (particle != ParticleTypes.EXPLOSION && particle != ParticleTypes.EXPLOSION_EMITTER)) return@on
            if (!hypeOnly || particle == ParticleTypes.EXPLOSION && overrideLimiter && alwaysShowParticles) cancel()
        }
        // particle hides on the bus only while one is on: no ParticleEvent is built per particle otherwise
        SubscribeWhile.add(ParticleHides) { enabled && (hidePotionHud || hideHealerOrbs || disableExplosion) }

        on<EntityEvent.SetItemSlot> {
            if (orbTags.isNotEmpty() && hideHealerOrbs && slot == EquipmentSlot.HEAD && entity is ArmorStand && stack.item == Items.PLAYER_HEAD &&
                orbTags.any { nearOrbTag(entity, it) }) addOrb(entity)
            if (hideBoneShield && stack.item == Items.BONE && entity is net.minecraft.world.entity.decoration.ArmorStand && DungeonUtils.inDungeons) {
                VisHide.mark(entity, VisHide.BONE_SHIELD)
                return@on
            }
            val head = slot == EquipmentSlot.HEAD
            val wanted = if (head) hideWeaver || hideTentacle else slot == EquipmentSlot.MAINHAND && hideFairy
            if (!wanted || !DungeonUtils.inDungeons || stack.item != Items.PLAYER_HEAD) return@on
            val texture = stack.texture ?: return@on
            val reason = if (head) {
                if (hideWeaver && texture == SOUL_WEAVER_TEXTURE) VisHide.SOUL_WEAVER else if (hideTentacle && texture == TENTACLE_TEXTURE) VisHide.TENTACLE else 0
            } else if (texture == HEALER_FAIRY_TEXTURE) VisHide.HEALER_FAIRY else 0
            if (reason != 0) VisHide.mark(entity, reason)
        }

        on<MessageEvent.Chat> {
            if (compactHoppity && joinHoppity(text, component)) cancel()
        }
    }

    // subscriber for the three ParticleEvent hides (own object: subscribed only while one of them is on)
    private object ParticleHides

    @JvmStatic fun drawsVignette() = !on(VIGNETTE)
    @JvmStatic fun hidesPortalOverlay() = on(PORTAL)

    // Damage tags: "1,234", "✧1,234✧", crits "✯1,234✯", w/ Hypixel separators/icons.
    private val DAMAGE = Regex("""^[^\p{L}]*\d[\d,.]*[kKmMbB]?[^\p{L}]*$""")

    private val ZERO_HP = Regex("""\s0(?:/\S+)?❤$""")
    private val ORB_TAG = Regex("""^(?:DAMAGE|DEFENSE|ABILITY DAMAGE) \d+s$""")
    private const val TAG_DAMAGE_CRIT = 1
    private const val TAG_DAMAGE_NON_CRIT = 2
    private const val TAG_DAMAGE = TAG_DAMAGE_CRIT or TAG_DAMAGE_NON_CRIT
    private const val TAG_ZERO_HP = 4
    private const val TAG_ORB = 8

    private val tagKinds = adm.ec.utils.NameMemo { name ->
        val raw = name.string
        if ('❤' !in raw && DAMAGE.matches(raw)) {
            return@NameMemo if ('✧' in raw) TAG_DAMAGE_CRIT else TAG_DAMAGE_NON_CRIT
        }
        val text = ChatFormatting.stripFormatting(raw) ?: ""
        when {
            ZERO_HP.containsMatchIn(text) -> TAG_ZERO_HP
            ORB_TAG.matches(text) -> TAG_ORB
            else -> 0
        }
    }

    // Healer orb = head on one stand + timer on another; identified by timer name.
    private val orbIds = it.unimi.dsi.fastutil.ints.IntOpenHashSet()
    private val orbs = ArrayList<Entity>()
    private val orbTags = ArrayList<Entity>()

    private fun clearOrbs() { orbIds.clear(); orbs.clear(); orbTags.clear() }

    private fun addOrb(entity: Entity) { if (orbIds.add(entity.id)) orbs += entity }

    private fun nearOrbTag(stand: Entity, tag: Entity): Boolean {
        val dx = stand.x - tag.x; val dz = stand.z - tag.z
        return dx * dx + dz * dz < 1.0 && kotlin.math.abs(stand.y - tag.y) < 3.0
    }

    private fun checkOrbTag(tag: ArmorStand) {
        if (!on(HIDE_HEALER_ORBS) || !tag.isInvisible) return
        val name = tag.customName ?: return
        if (tagKinds[tag, name] == TAG_ORB) noteOrbTag(tag)
    }

    private var orbsWatched = false

    // turned on (or module enabled): timers already named are found now, stale ones from while it was off dropped
    private fun watchOrbs() {
        val on = on(HIDE_HEALER_ORBS)
        if (on && !orbsWatched) {
            clearOrbs()
            mc.level?.entitiesForRendering()?.forEach { (it as? ArmorStand)?.let(::checkOrbTag) }
        }
        orbsWatched = on
    }

    private fun noteOrbTag(tag: ArmorStand) {
        if (orbIds.contains(tag.id)) return
        addOrb(tag)
        orbTags += tag
        for (stand in tag.level().getEntitiesOfClass(ArmorStand::class.java, tag.boundingBox.inflate(1.0, 3.0, 1.0)))
            if (stand !== tag && stand.getItemBySlot(EquipmentSlot.HEAD).item == Items.PLAYER_HEAD && nearOrbTag(stand, tag)) addOrb(stand)
    }

    private class DamageName(val name: Component, val plain: String, val crit: Boolean) {
        val compact: Component by lazy(LazyThreadSafetyMode.NONE) { compactDamage(this) }
    }

    private val damageNames = adm.ec.utils.NameMemo { name ->
        name.string.takeIf { '❤' !in it && DAMAGE.matches(it) }?.let { DamageName(name, it, '✧' in it) }
    }

    @JvmStatic fun hidesDamageNumber(entity: Entity): Boolean {
        if ((flags and TAG_HIDE_ANY) == 0 && !(on(HIDE_HEALER_ORBS) && orbs.isNotEmpty())) return false
        if (entity !is ArmorStand) return false
        if (on(HIDE_HEALER_ORBS) && orbs.isNotEmpty() && orbIds.contains(entity.id)) return true
        var mask = (if (on(HIDE_ZERO_HP)) TAG_ZERO_HP else 0) or (if (on(HIDE_HEALER_ORBS)) TAG_ORB else 0)
        if (on(HIDE_DAMAGE_NUMS) && hidesDamageHereCached()) {
            mask = mask or when (damageWhichCached) {
                DamageHide.ALL -> TAG_DAMAGE
                DamageHide.CRITS -> TAG_DAMAGE_CRIT
                DamageHide.NON_CRITS -> TAG_DAMAGE_NON_CRIT
            }
        }
        if (mask == 0 || !entity.isInvisible) return false
        val name = entity.customName ?: return false
        return (tagKinds[entity, name] and mask) != 0
    }

    private fun hidesDamageHereCached() = when (damageWhereCached) {
        DamageWhere.EVERYWHERE -> true
        DamageWhere.CLEAR_ONLY -> DungeonUtils.inClear
        DamageWhere.BOSS_ONLY -> DungeonUtils.inBoss
    }

    @JvmStatic fun damageName(entity: Entity, shown: Component): Component {
        if ((extraFlags and COMPACT_DAMAGE) == 0 || entity !is net.minecraft.world.entity.decoration.ArmorStand || !entity.isInvisible) return shown
        val name = entity.customName ?: return shown
        return damageNames[entity, name]?.compact ?: shown
    }

    private val CRIT_COLORS = arrayOf(ChatFormatting.WHITE, ChatFormatting.WHITE, ChatFormatting.YELLOW, ChatFormatting.GOLD, ChatFormatting.RED, ChatFormatting.RED)

    private fun compactDamage(d: DamageName): Component {
        val raw = d.plain
        val text = raw.noControlCodes
        val first = text.indexOfFirst { it.isDigit() }
        if (first < 0) return d.name
        var last = first
        var value = 0L
        for (i in first until text.length) {
            val c = text[i]
            if (c.isDigit()) { value = value * 10 + (c - '0'); last = i; if (value > 1_000_000_000_000L) return d.name }
            else if (c != ',') break
        }
        // Already short or not a plain whole number.
        if (value < 1000 || last + 1 < text.length && text[last + 1].let { it == '.' || it.isLetter() }) return d.name
        val (unit, suffix) = when {
            value >= 1_000_000_000L -> 1_000_000_000L to "B"
            value >= 1_000_000L -> 1_000_000L to "M"
            else -> 1_000L to "k"
        }
        val tenths = value * 10 / unit
        val short = buildString {
            append(text, 0, first)
            append(tenths / 10)
            if (tenths % 10 != 0L) append('.').append(tenths % 10)
            append(suffix)
            append(text, last + 1, text.length)
        }
        if (d.crit) {
            val out = Component.empty()
            for (i in short.indices) out.append(Component.literal(short[i].toString()).withStyle(CRIT_COLORS[i % CRIT_COLORS.size]))
            return out
        }
        val style = d.name.visit({ style, part -> if (part.any { it.isDigit() }) java.util.Optional.of(style) else java.util.Optional.empty() }, Style.EMPTY).orElse(Style.EMPTY)
        // Legacy-text name keeps its colour code.
        var code = ""
        var at = 0
        while (at < raw.length && !raw[at].isDigit()) {
            if (raw[at] == '§' && at + 1 < raw.length) { code = raw.substring(at, at + 2); at += 2 } else at++
        }
        return Component.literal(code + short).setStyle(style)
    }
    @JvmStatic fun lavaAsWater() = on(LAVA)
    @JvmStatic fun hidesLavaFog() = extraFlags and EXTRA_NO_LAVA_FOG != 0 && !on(LAVA)
    @JvmStatic fun resolveLavaFogType(type: FogType): FogType {
        if (type != FogType.LAVA) return type
        if (lavaAsWater()) return FogType.WATER
        if (hidesLavaFog()) return FogType.ATMOSPHERIC
        return type
    }
    private var lavaShown = false
    @JvmStatic fun drawsWaterOverlay() = !on(WATER)
    @JvmStatic fun drawsInWallOverlay() = !on(IN_WALL)
    @JvmStatic fun drawsEffectHud() = !on(EFFECT_HUD)
    fun hideInventoryEffects() = on(INVENTORY_EFFECTS)
    fun noFog(): Boolean {
        if (!on(FOG)) return false
        val player = mc.player ?: return true
        return mc.gameRenderer.mainCamera().fluidInCamera == FogType.NONE &&
            (on(BLINDNESS) || !player.hasEffect(MobEffects.BLINDNESS)) && !player.hasEffect(MobEffects.DARKNESS)
    }
    @JvmStatic fun hidesBlindness() = on(BLINDNESS)
    @JvmStatic fun hidesNausea() = on(NAUSEA)
    fun fullbright() = on(FULLBRIGHT)
    fun noTextShadow() = on(TEXT_SHADOW)

    private class KeptAdvance(val glyph: BakedGlyph, val width: GlyphInfo) : BakedGlyph {
        override fun info() = width
        override fun createGlyph(x: Float, y: Float, color: Int, shadowColor: Int, style: Style, boldOffset: Float, shadowOffset: Float) =
            glyph.createGlyph(x, y, color, shadowColor, style, boldOffset, shadowOffset)
    }
    private val keptAdvance = java.util.concurrent.ConcurrentHashMap<BakedGlyph, java.util.concurrent.ConcurrentHashMap<GlyphInfo, BakedGlyph>>()

    // Vanilla obfuscation picks same-rounded-width glyph -> fractional/missing width makes line jitter.
    @JvmStatic fun obfuscatedGlyph(random: BakedGlyph, original: BakedGlyph): BakedGlyph {
        if (!enabled || !fixObfuscated) return random
        val info = original.info()
        if (random.info().getAdvance(false) == info.getAdvance(false)) return random
        if (keptAdvance.size > 4096) keptAdvance.clear()
        val byInfo = keptAdvance[random] ?: java.util.concurrent.ConcurrentHashMap<GlyphInfo, BakedGlyph>().also { keptAdvance[random] = it }
        return byInfo[info] ?: KeptAdvance(random, info).also { byInfo[info] = it }
    }

    private val RARITY_CIRCLE = Identifier.fromNamespaceAndPath("engineerclient", "textures/rarity_circle.png")

    // Keyed by lore Component identity: Hypixel sends changed item as new stack -> same lore ref = same answer.
    private val rarityColors = java.util.IdentityHashMap<ItemLore, Int>()

    private fun rarityColor(stack: ItemStack): Int {
        val lore = stack.get(DataComponents.LORE) ?: return 0
        rarityColors[lore]?.let { return it }
        if (rarityColors.size >= 2048) rarityColors.clear()
        val rarity = adm.ec.utils.getSkyblockRarity(lore.lines().map { it.string })
        val rgb = rarity?.color?.rgba?.and(0xFFFFFF) ?: 0
        rarityColors[lore] = rgb
        return rgb
    }

    @JvmStatic fun drawRarity(g: GuiGraphicsExtractor, stack: ItemStack, x: Int, y: Int, hotbar: Boolean) {
        if (!on(RARITY) || stack.isEmpty || hotbar && !rarityHotbar) return
        val rgb = rarityColor(stack)
        if (rgb == 0) return
        val color = (rarityOpacity * 255 / 100) shl 24 or rgb
        if (rarityShape == RarityShape.CIRCLE) g.blit(net.minecraft.client.renderer.RenderPipelines.GUI_TEXTURED, RARITY_CIRCLE, x, y, 0f, 0f, 16, 16, 16, 16, color)
        else g.fill(x, y, x + 16, y + 16, color)
    }

    private var ignoreText = ""
    private var ignored = emptySet<String>()
    private var lastScreen: Any? = null
    private var storageScreen = false

    private fun storage(screen: Screen): Boolean {
        if (screen !== lastScreen) {
            lastScreen = screen
            val title = screen.title.string
            storageScreen = "Stash" in title || "Chest" in title || "Backpack" in title || "Storage" in title
        }
        return storageScreen
    }

    private fun isJunk(screen: Screen, slot: Slot, stack: ItemStack): Boolean {
        if (!on(JUNK) || stack.isEmpty || slot.container !is net.minecraft.world.entity.player.Inventory && !storage(screen)) return false
        val id = stack.itemId.ifEmpty { return false }
        val text = junkIgnore
        if (text !== ignoreText) { ignoreText = text; ignored = text.split(',').map { it.trim().uppercase() }.filter { it.isNotEmpty() }.toSet() }
        if (id in ignored) return false
        val worth = com.engineerclient.skyblock.ItemWorth.estimate(stack) ?: return false
        return worth < junkBelow * 1000.0
    }

    // Container slots: rarity background, junk fill, book label planned per slot (SlotPlan) instead of a per-slot draw hook
    // wrapped around vanilla's item call. Hotbar rarity stays on drawRarity (hotbar = true).
    val slotPlanProvider = object : com.engineerclient.gui.SlotPlan.Provider {
        override val name = "Visibility (rarity/junk/books)"
        override fun epoch(screen: net.minecraft.client.gui.screens.inventory.AbstractContainerScreen<*>): Long {
            val f = flags and (RARITY or JUNK or BOOKS)
            if (f == 0) return 0L
            var e = f.toLong()
            e = e * 31 + rarityOpacity
            e = e * 31 + rarityShape.ordinal
            e = e * 31 + junkBelow
            e = e * 31 + junkColor.rgba
            e = e * 31 + System.identityHashCode(junkIgnore)
            e = e * 31 + com.engineerclient.skyblock.ItemWorth.priceEpoch()
            return e
        }

        override fun decorate(screen: net.minecraft.client.gui.screens.inventory.AbstractContainerScreen<*>, slot: Slot, stack: ItemStack, out: com.engineerclient.gui.SlotPlan.Deco) {
            if (stack.isEmpty) return
            if (on(RARITY)) {
                val rgb = rarityColor(stack)
                if (rgb != 0) {
                    val color = (rarityOpacity * 255 / 100) shl 24 or rgb
                    if (rarityShape == RarityShape.CIRCLE) out.blit(RARITY_CIRCLE, color) else out.fill(0, 0, 16, 16, color)
                }
            }
            if (isJunk(screen, slot, stack)) out.fill(0, 0, 16, 16, junkColor.rgba)
            if (on(BOOKS) && stack.item === Items.ENCHANTED_BOOK) {
                val label = bookLabel(stack) ?: return
                out.textOver(label.name, 0f, 0f, 2f / 3f, -1)
                out.textOver(label.level, (17 - mc.font.width(label.level)).toFloat(), 9f, 1f, -1)
            }
        }
    }.also { com.engineerclient.gui.SlotPlan.register(it) }

    private class BookLabel(val name: String, val level: String)
    private val NO_LABEL = BookLabel("", "")
    private val bookLabels = java.util.IdentityHashMap<net.minecraft.world.item.component.CustomData, BookLabel>()

    private fun bookLabel(stack: ItemStack): BookLabel? {
        val data = stack.get(DataComponents.CUSTOM_DATA) ?: return null
        bookLabels[data]?.let { return it.takeIf { it !== NO_LABEL } }
        if (bookLabels.size >= 1024) bookLabels.clear()
        val tag = data.tag
        val enchants = tag.getCompoundOrEmpty("enchantments")
        val name = enchants.keySet().firstOrNull()
        val label = if (tag.getString("id").orElse("") != "ENCHANTED_BOOK" || name == null) NO_LABEL else {
            val ultimate = name.startsWith("ultimate_")
            val words = name.removePrefix("ultimate_").split('_').filter { it.isNotEmpty() }
            val short = if (words.size > 1) words.joinToString("") { it.take(1) }.uppercase().take(4)
                else words.firstOrNull().orEmpty().take(4).replaceFirstChar { it.uppercase() }
            BookLabel((if (ultimate) "§d" else "§f") + short, enchants.getInt(name).orElse(0).toString())
        }
        bookLabels[data] = label
        return label.takeIf { it !== NO_LABEL }
    }

    @JvmStatic fun highlightsSlot(slot: Slot): Boolean = !enabled || !noPaneHighlight || !isFillerPane(slot.item)

    // Menu fillers = glass panes named empty.
    private fun isFillerPane(stack: ItemStack): Boolean =
        BuiltInRegistries.ITEM.getKey(stack.item).path.endsWith("glass_pane") && stack.hoverName.string.isBlank()

    @JvmStatic fun emptySlotIcon(icon: Identifier?): Identifier? =
        if (icon != null && enabled && hideOffhandBackground && icon == InventoryMenu.EMPTY_ARMOR_SLOT_SHIELD) null else icon

    fun drawDarkMode(graphics: GuiGraphicsExtractor, afterHud: Boolean) {
        if (!enabled || !darkMode || darkTintHud != afterHud) return
        val alpha = (darkOpacity * 255 / 100) shl 24
        graphics.fill(0, 0, mc.window.guiScaledWidth, mc.window.guiScaledHeight, alpha)
    }

    @JvmStatic
    fun shownTime(): Long {
        if (!on(TIME)) return -1L
        val mode = timeMode
        if (mode == Time.CUSTOM) return customTime.toLong()
        if (mode != Time.REAL_TIME) return mode.ticks
        // Midnight = 18000 -> hour h = (h-6)*1000.
        val now = LocalTime.now()
        return Math.floorMod(now.hour * 1000L + now.minute * 1000L / 60 - 6000, 24000L)
    }

    @JvmStatic fun sidebarShadow(vanilla: Boolean): Boolean = vanilla || (enabled && sidebarShadow)

    @JvmStatic fun sidebarBack(vanilla: Int, title: Boolean): Int = when {
        !enabled || !sidebarColors -> vanilla
        title -> sidebarTitleColor.rgba
        else -> sidebarBodyColor.rgba
    }

    fun hidesParticle(particle: Particle): Boolean =
        ((flags and PARTICLE_HIDE_ANY) != 0 &&
            (on(ALL_PARTICLES) || on(BLOCK_BREAK_PARTICLES) && particle is TerrainParticle || on(SMOKE_PARTICLES) && particle is SmokeParticle))

    @JvmStatic
    fun hidesExplosion(options: net.minecraft.core.particles.ParticleOptions): Boolean {
        if (!enabled || !disableExplosion) return false
        val type = options.type
        if (type !== ParticleTypes.EXPLOSION && type !== ParticleTypes.EXPLOSION_EMITTER) return false
        return !hypeOnly
    }

    @JvmStatic
    fun hidesParticleOptions(options: net.minecraft.core.particles.ParticleOptions): Boolean {
        if ((flags and PARTICLE_HIDE_ANY) == 0 && (extraFlags and EXTRA_EXPLOSION_PARTICLES) == 0) return false
        if (on(ALL_PARTICLES)) return true
        val type = options.type
        if ((extraFlags and EXTRA_EXPLOSION_PARTICLES) != 0 &&
            (type === ParticleTypes.EXPLOSION || type === ParticleTypes.EXPLOSION_EMITTER)
        ) return true
        if (on(BLOCK_BREAK_PARTICLES) && (type === ParticleTypes.BLOCK || type === ParticleTypes.BLOCK_CRUMBLE)) return true
        if (on(SMOKE_PARTICLES) && (type === ParticleTypes.SMOKE || type === ParticleTypes.LARGE_SMOKE ||
                type === ParticleTypes.CAMPFIRE_COSY_SMOKE || type === ParticleTypes.CAMPFIRE_SIGNAL_SMOKE || type === ParticleTypes.WHITE_SMOKE)
        ) return true
        return false
    }

    fun hidesEntityFire() = on(ENTITY_FIRE)

    fun hidesHurt() = on(HURT)

    fun disablesGlowing() = on(GLOWING)

    @JvmStatic fun hidesFireOverlay() = on(FIRE_OVERLAY)

    fun hidesDeathAnimation() = on(DEATH_ANIMATION)

    fun hidesDyingArmorStands() = on(HIDE_DYING_STANDS)

    fun hidesPlayers() = on(HIDE_PLAYERS) &&
        (leapHideMsCached == 0L || System.currentTimeMillis() - DungeonListener.leapedAt < leapHideMsCached)

    // P3 Sim button: module off -> hides bots alone, without enabling other tweaks.
    private var simHidePlayers = false

    fun hidesSimPlayers() = on(HIDE_PLAYERS) || simHidePlayers

    fun toggleHidePlayers() {
        if (hidesSimPlayers()) {
            simHidePlayers = false
            if (enabled) hidePlayers = false
        } else if (enabled) hidePlayers = true
        else simHidePlayers = true
    }

    fun withinHideRange(entity: Entity): Boolean {
        if (hideAllPlayersCached) return true
        val r = playerDistance * playerDistance
        if (entity.distanceToSqr(mc.player ?: return false) <= r) return true
        // View can be away from player (Legit Zpew, leap in flight, 3rd person): near view counts too.
        return entity.eyePosition.distanceToSqr(mc.gameRenderer.mainCamera().position()) <= r
    }

    fun shouldRenderPlayer(entity: Entity): Boolean =
        !hidesPlayers() || entity !is Player || entity.uuid.version() != 4 || entity === mc.player ||
            playersOnlyDungeonsCached && !DungeonUtils.inDungeons || !withinHideRange(entity)

    fun chatLimit(vanilla: Int): Int = if (enabled && removeLimit) maxMessages else vanilla

    fun hides(contents: Component): Boolean = enabled && hideEmpty && blank(contents.string)

    private val INVISIBLE = Regex("§.|[\\s\u00A0\u200B-\u200D\u2800\uFEFF]")
    private fun blank(s: String) = INVISIBLE.replace(s, "").isEmpty()

    // Wrapped lines minus blank gaps in Hypixel multi-line messages.
    @JvmStatic
    fun dropBlankLines(lines: List<FormattedCharSequence>): List<FormattedCharSequence> {
        if (!enabled || !hideEmpty || lines.size < 2) return lines
        val kept = lines.filter { l -> val sb = StringBuilder(); appendPlain(sb, l); !blank(sb.toString()) }
        return kept.ifEmpty { lines }
    }

    fun compactOn(): Boolean = enabled && compactChat

    private val STACK_SUFFIX = Regex("""\s+\((\d+)\)$""")
    private val MULTI_SPACE = Regex("""\s+""")

    internal fun normalizeStackKey(raw: String): String {
        val stripped = ChatFormatting.stripFormatting(raw) ?: raw
        val cleaned = INVISIBLE.replace(stripped, " ").replace(MULTI_SPACE, " ").trim()
        return STACK_SUFFIX.replace(cleaned, "").trim()
    }

    // Repeat within STACK_RANGE msgs: older copy removed, this one shows count.
    fun compact(contents: Component, all: MutableList<GuiMessage>, lines: MutableList<GuiMessage.Line>): Component {
        val key = normalizeStackKey(contents.string)
        if (key.isEmpty()) return contents
        val prev = stacks.remove(key)
        var count = 1
        var removedIndex = -1
        if (prev != null) {
            val prevText = prev.first.string
            removedIndex = (0 until minOf(STACK_RANGE, all.size)).firstOrNull {
                val c = all[it].content()
                c === prev.first || c.string == prevText || normalizeStackKey(c.string) == key
            } ?: -1
            if (removedIndex >= 0) {
                count = prev.second + 1
            }
        }
        if (removedIndex < 0) {
            val fallbackIdx = (0 until minOf(STACK_RANGE, all.size)).firstOrNull {
                normalizeStackKey(all[it].content().string) == key
            }
            if (fallbackIdx != null) {
                removedIndex = fallbackIdx
                val oldPlain = ChatFormatting.stripFormatting(all[fallbackIdx].content().string)?.trim() ?: ""
                val oldCount = STACK_SUFFIX.find(oldPlain)?.groupValues?.get(1)?.toIntOrNull() ?: 1
                count = oldCount + 1
            }
        }
        if (removedIndex >= 0) {
            val old = all.removeAt(removedIndex)
            lines.removeIf { it.parent() === old }
        }
        // Wrapped so counter doesn't inherit line style (Hypixel separators are strikethrough).
        val out = if (count > 1) Component.empty().append(contents).append(Component.literal(" ($count)").withStyle(ChatFormatting.GRAY)) else contents
        stacks[key] = out to count
        if (stacks.size > STACK_RANGE) stacks.remove(stacks.keys.first())
        return out
    }

    fun copyChat(event: MouseButtonEvent): Boolean {
        if (!enabled || !copyChat || event.button() != InputConstants.MOUSE_BUTTON_RIGHT) return false
        val chat = mc.gui.hud.chat as ChatCopyAccessor
        val scale = chat.`ec$scale`()
        val maxX = maxOf(chat.`ec$width`(), (chat.`ec$width`() * scale).toInt()) + 12
        if (event.x() < 0 || event.x() > maxX) return false
        val lineHeight = 9.0 * (mc.options.chatLineSpacing().get() + 1.0) * scale
        if (lineHeight <= 0.0) return false
        val index = Mth.floor((mc.window.guiScaledHeight - 40.0 - event.y()) / lineHeight) + chat.`ec$scroll`()
        val lines = chat.`ec$lines`()
        if (index !in lines.indices) return false

        val clicked = lines[index]
        val copied = if (copyLineOnly || event.hasShiftDown()) {
            val sb = StringBuilder()
            appendPlain(sb, clicked.content())
            sb.toString()
        } else {
            clicked.parent().content().string
        }
        val clean = (ChatFormatting.stripFormatting(copied) ?: copied).replace(Regex("§."), "").trim()
        if (clean.isEmpty()) return false
        mc.keyboardHandler.clipboard = clean
        EngineerClient.msg("§7Copied chat message.")
        return true
    }

    private fun appendPlain(sb: StringBuilder, text: FormattedCharSequence) {
        text.accept { _, _, codePoint -> sb.appendCodePoint(codePoint); true }
    }

    @JvmStatic fun drawsTabPing(): Boolean = !enabled || !removePing

    @JvmStatic fun drawsTabFace(skin: Identifier): Boolean = !enabled || !removeHeads || skin.path != FILLER_FACE

    // retained tab list layer key: every setting the two tab hooks above read
    @JvmStatic fun tabSettingsHash(): Int = (if (enabled) 1 else 0) or (if (removePing) 2 else 0) or (if (removeHeads) 4 else 0)

    @JvmStatic fun hidesLoadingScreenVisuals(): Boolean = enabled && skipLoadingScreen && !earlyMoveLoading

    @JvmStatic fun closesLoadingScreenEarly(): Boolean = enabled && skipLoadingScreen && earlyMoveLoading

    // VisHide reasons whose hide AND red click-through are on: ClickThrough skips them in the crosshair pick
    @JvmStatic fun clickThroughMask(): Int {
        var m = 0
        if (clickThroughFallingBlocks) m = m or VisHide.FALLING_BLOCK
        if (clickThroughBoneShield) m = m or VisHide.BONE_SHIELD
        if (clickThroughWeaver) m = m or VisHide.SOUL_WEAVER
        if (clickThroughTentacle) m = m or VisHide.TENTACLE
        if (clickThroughFairy) m = m or VisHide.HEALER_FAIRY
        return m and entityHideMask()
    }

    // VisHide reasons hidden right now (EntityVisibilityBridge reads it once per settings epoch; part of its visual config hash)
    @JvmStatic fun entityHideMask(): Int {
        if (!enabled) return 0
        var m = 0
        if (hideExperienceOrbs) m = m or VisHide.ORB
        if (hideFallingBlocks) m = m or VisHide.FALLING_BLOCK
        if (hideLightning) m = m or VisHide.LIGHTNING
        if (hideTalismanCoins) m = m or VisHide.TALISMAN_COIN
        if (hideArcherBoneMeal) m = m or VisHide.ARCHER_BONE_MEAL
        if (hideBoneShield) m = m or VisHide.BONE_SHIELD
        if (hideWeaver) m = m or VisHide.SOUL_WEAVER
        if (hideTentacle) m = m or VisHide.TENTACLE
        if (hideFairy) m = m or VisHide.HEALER_FAIRY
        return m
    }

    fun cleansMenus(): Boolean = enabled && cleanMenus

    fun cleansChat(): Boolean = enabled && cleanChat
    @JvmStatic fun hidesBossChat(): Boolean = enabled && hideBossChat

    fun isChatCategoryEnabled(category: com.engineerclient.chat.ChatCategory): Boolean = when (category) {
        com.engineerclient.chat.ChatCategory.COUNTDOWN -> hideCountdown
        com.engineerclient.chat.ChatCategory.BOSS_DIALOGUE -> hideBossChat
        com.engineerclient.chat.ChatCategory.ABILITIES -> hideAbilities
        com.engineerclient.chat.ChatCategory.COMBAT -> hideCombat
        com.engineerclient.chat.ChatCategory.BLESSINGS -> hideBlessings
        com.engineerclient.chat.ChatCategory.DOORS_AND_TERMS -> hideDoorsAndTerms
        com.engineerclient.chat.ChatCategory.LOOT_AND_SACKS -> hideLootAndSacks
        com.engineerclient.chat.ChatCategory.LOBBY_SPAM -> hideLobbySpam
        com.engineerclient.chat.ChatCategory.MOD_AND_PARTY -> hideModAndParty
        com.engineerclient.chat.ChatCategory.CUSTOM -> hideCustomChat
    }

    fun logsHiddenChat(): Boolean = logHidden

    fun blackSkyActive(): Boolean = on(BLACK_SKY)

    fun hidesItemNames(): Boolean = enabled && (hideItemNames || itemNameHud.enabled)

    private const val ITEM_NAME_WIDTH = 200
    private var nameFor: ItemStack? = null
    private var nameStars = false
    private var heldName: Component = Component.empty()
    private var heldNameW = 0
    private val EXAMPLE_NAME: Component = Component.literal("Item Name")

    private fun heldName(stack: ItemStack): Component {
        val stars = com.engineerclient.skyblock.ItemTweaks.redStarsOn()
        if (stack === nameFor && stars == nameStars) return heldName
        heldName = Component.empty().append(stack.hoverName).withStyle(stack.rarity.color())
            .let { if (stack.has(DataComponents.CUSTOM_NAME)) it.withStyle(ChatFormatting.ITALIC) else it }
        heldNameW = mc.font.width(heldName)
        nameFor = stack
        nameStars = stars
        return heldName
    }

    private fun drawItemName(g: GuiGraphicsExtractor, example: Boolean): Pair<Int, Int> {
        val hud = mc.gui.hud as HudItemNameAccessor
        val stack = hud.`ec$lastToolHighlight`()
        val timer = hud.`ec$toolHighlightTimer`()
        val shown = !hideItemNames && timer > 0 && stack != null && !stack.isEmpty
        val name: Component = when {
            shown -> heldName(stack)
            example -> EXAMPLE_NAME
            else -> return ITEM_NAME_WIDTH to 12
        }
        val alpha = if (shown) minOf(timer * 256 / 10, 255) else 255
        if (alpha > 0) {
            val w = if (shown) heldNameW else mc.font.width(name)
            g.textWithBackdrop(mc.font, name, (ITEM_NAME_WIDTH - w) / 2, 2, w, ARGB.white(alpha))
        }
        return ITEM_NAME_WIDTH to 12
    }

    @JvmStatic fun recipeBookHidden(): Boolean = enabled && hideRecipeBook

    @JvmStatic fun hidesContainerBackground(): Boolean = enabled && noContainerBackground

    @JvmStatic fun hidesCraftingText(): Boolean = enabled && hideCraftingText

    @JvmStatic fun hidesActionBar(): Boolean = (extraFlags and EXTRA_ACTION_BAR) != 0

    @JvmStatic fun hidesPotionHud(): Boolean = on(EFFECT_HUD)

    // Hypixel mobs/NPCs are players w/ v2 UUIDs; only real players (v4) lose armor.
    @JvmStatic fun hidesArmor(entity: Entity): Boolean {
        val mode = armorHideModeCached
        if (mode == ArmorHide.OFF) return false
        if (entity === mc.player) return mode == ArmorHide.YOU || mode == ArmorHide.ALL
        return (mode == ArmorHide.OTHERS || mode == ArmorHide.ALL) && entity is net.minecraft.world.entity.player.Player && entity.uuid.version() == 4
    }

    @JvmStatic fun hasAnyTagHideActive(): Boolean = (flags and TAG_HIDE_ANY) != 0
    @JvmStatic fun compactsDamage(): Boolean = (extraFlags and COMPACT_DAMAGE) != 0
    @JvmStatic fun armorHideOrdinal(): Int = armorHideModeCached.ordinal
    @JvmStatic fun hidesSheep(): Boolean = on(HIDE_SHEEP) && DungeonUtils.inDungeons

    fun hidesDropAnimation(): Boolean = enabled && noDropAnimation

    // In terminals glint shows clicked state; solvers read component, not render.
    fun hidesGlint(context: ItemDisplayContext): Boolean =
        on(GLINT) && !(context == ItemDisplayContext.GUI && (TerminalUtils.currentTerm != null || mc.gui.screen() is TermSimGUI))

    fun hidesArmorGlint(): Boolean = on(GLINT)

    // Read by 3 mixins in same extract pass so they agree; game throws if a frame blurs twice.
    fun blursGui(): Boolean = enabled && blurInGui && mc.gui.screen() != null && mc.level != null

    // Set by GuiBlurMixin while frame GUI built; render thread only.
    var buildingGui = false

    fun blursAfterReset(): Boolean = buildingGui && blursGui()

    fun blurRadius(): Int = blurStrength.toInt()

    // Mod Menu list over parent; null w/o Mod Menu (Esc menu Options stays full width).
    fun modsScreen(parent: Screen): Screen? = runCatching {
        Class.forName("com.terraformersmc.modmenu.gui.ModsScreen").getConstructor(Screen::class.java).newInstance(parent) as Screen
    }.getOrNull()

    private val titleIconKeys = setOf("options.language", "options.accessibility", "accessibility.onboarding.accessibility.button")

    private fun cleanTitleScreen(screen: TitleScreen) {
        val widgets = Screens.getWidgets(screen)
        val icons = widgets.filter { it is FriendsButton || (it is Button && (it.message.contents as? TranslatableContents)?.key in titleIconKeys) }
        val row = icons.firstOrNull()?.y ?: return
        widgets.removeAll(icons)
        widgets.filter { it.y > row && it !is PlainTextButton }.forEach { it.y -= 24 }
    }

    // When off, the tick writing hider flag stops -> sidebar returned whole here.
    override fun onDisable() {
        super.onDisable()
        ScoreboardLines.hideLines = false
        ScoreboardLines.hideAll = false
        ScoreboardNametags.moving = false
    }

    // Read by mixins per frame/item/glyph/entity: one int vs module + setting delegates each time.
    private const val VIGNETTE = 1
    private const val PORTAL = 1 shl 1
    private const val LAVA = 1 shl 2
    private const val WATER = 1 shl 3
    private const val IN_WALL = 1 shl 4
    private const val EFFECT_HUD = 1 shl 5
    private const val INVENTORY_EFFECTS = 1 shl 6
    private const val FOG = 1 shl 7
    private const val BLINDNESS = 1 shl 8
    private const val NAUSEA = 1 shl 9
    private const val FULLBRIGHT = 1 shl 10
    private const val TEXT_SHADOW = 1 shl 11
    private const val TIME = 1 shl 12
    private const val ENTITY_FIRE = 1 shl 13
    private const val GLOWING = 1 shl 14
    private const val FIRE_OVERLAY = 1 shl 15
    private const val DEATH_ANIMATION = 1 shl 16
    private const val BLACK_SKY = 1 shl 17
    private const val GLINT = 1 shl 18
    private const val RARITY = 1 shl 19
    private const val JUNK = 1 shl 20
    private const val BOOKS = 1 shl 21
    private const val HURT = 1 shl 22
    private const val ALL_PARTICLES = 1 shl 23
    private const val BLOCK_BREAK_PARTICLES = 1 shl 24
    private const val SMOKE_PARTICLES = 1 shl 25
    private const val HIDE_PLAYERS = 1 shl 26
    private const val HIDE_DYING_STANDS = 1 shl 27
    private const val HIDE_SHEEP = 1 shl 28
    private const val HIDE_DAMAGE_NUMS = 1 shl 29
    private const val HIDE_ZERO_HP = 1 shl 30
    private const val HIDE_HEALER_ORBS = 1 shl 31
    private const val PARTICLE_HIDE_ANY = ALL_PARTICLES or BLOCK_BREAK_PARTICLES or SMOKE_PARTICLES
    private const val TAG_HIDE_ANY = HIDE_DAMAGE_NUMS or HIDE_ZERO_HP or HIDE_HEALER_ORBS
    private const val JUNK_IGNORE = "ENDER_PEARL,SUPERBOOM_TNT,INFINITE_SUPERBOOM_TNT,SPIRIT_LEAP,INFINITE_SPIRIT_LEAP,DECOY,INFLATABLE_JERRY,DUNGEON_TRAP,ARROW_SWAPPER"

    private const val COMPACT_DAMAGE = 1 shl 0
    private const val EXTRA_ACTION_BAR = 1 shl 1
    private const val EXTRA_EXPLOSION_PARTICLES = 1 shl 2
    private const val EXTRA_NO_LAVA_FOG = 1 shl 3

    private var flags = 0
    private var extraFlags = 0
    private var lastTextShadow = false
    private var armorHideModeCached = ArmorHide.OFF
    private var damageWhichCached = DamageHide.ALL
    private var damageWhereCached = DamageWhere.EVERYWHERE
    private var playersOnlyDungeonsCached = false
    private var hideAllPlayersCached = false
    private var leapHideMsCached = 0L

    private fun on(flag: Int) = flags and flag != 0

    private fun flag(set: Boolean, flag: Int) = if (set) flag else 0

    init {
        SubscribeWhile.watch {
            if (!enabled) {
                flags = 0
                extraFlags = 0
                armorHideModeCached = ArmorHide.OFF
                playersOnlyDungeonsCached = false
                hideAllPlayersCached = false
                leapHideMsCached = 0L
            } else {
                flags =
                    flag(noVignette, VIGNETTE) or flag(hidePortalOverlay, PORTAL) or flag(lavaAsWater, LAVA) or
                    flag(noWaterOverlay, WATER) or flag(noSuffocationOverlay, IN_WALL) or flag(hidePotionHud, EFFECT_HUD) or
                    flag(hideInventoryEffects, INVENTORY_EFFECTS) or flag(noFog, FOG) or flag(noBlindness, BLINDNESS) or
                    flag(noNausea, NAUSEA) or flag(fullbright, FULLBRIGHT) or flag(noTextShadow, TEXT_SHADOW) or
                    flag(timeChanger, TIME) or flag(hideEntityFire, ENTITY_FIRE) or flag(disableGlowing, GLOWING) or
                    flag(disableFireOverlay, FIRE_OVERLAY) or flag(hideDeathAnimation, DEATH_ANIMATION) or
                    flag(blackSky, BLACK_SKY) or flag(noGlint, GLINT) or flag(rarityBackground, RARITY) or
                    flag(highlightJunk, JUNK) or flag(bookPreview, BOOKS) or flag(hideHurt, HURT) or
                    flag(hideAllParticles, ALL_PARTICLES) or flag(hideBlockBreak, BLOCK_BREAK_PARTICLES) or
                    flag(hideSmoke, SMOKE_PARTICLES) or flag(hidePlayers, HIDE_PLAYERS) or
                    flag(hideDyingMobsArmorStand, HIDE_DYING_STANDS) or flag(hideSheep, HIDE_SHEEP) or
                    flag(hideDamageNumbers, HIDE_DAMAGE_NUMS) or flag(hideZeroHpTags, HIDE_ZERO_HP) or
                    flag(hideHealerOrbs, HIDE_HEALER_ORBS)
                extraFlags = flag(compactDamage, COMPACT_DAMAGE) or flag(hideActionBar, EXTRA_ACTION_BAR) or
                    flag(disableExplosion && !hypeOnly, EXTRA_EXPLOSION_PARTICLES) or flag(noLavaFog, EXTRA_NO_LAVA_FOG)
                armorHideModeCached = hideArmor
                damageWhichCached = hideDamageWhich
                damageWhereCached = hideDamageWhere
                playersOnlyDungeonsCached = playersOnlyInDungeons
                hideAllPlayersCached = hideAllPlayers
                leapHideMsCached = if (playersAfterLeap) (playersLeapTime * 1000).toLong() else 0L
            }
            val nowNoShadow = on(TEXT_SHADOW)
            if (nowNoShadow != lastTextShadow) {
                lastTextShadow = nowNoShadow
                runCatching { io.github.aeterna.gui.GuiTextCache.clear() }
                runCatching { io.github.aeterna.TextLayoutCache.clear() }
                runCatching { io.github.aeterna.gui.HudVersions.settingsChanged() }
                runCatching { adm.kit.HudEngine.invalidateAll() }
            }
            watchOrbs()
        }
    }
}
