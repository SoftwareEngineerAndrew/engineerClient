package com.engineerclient.dungeon

import com.adm.AdmMod.mc as admMc
import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency
import com.adm.clickgui.settings.impl.*
import com.adm.events.*
import com.adm.events.core.*
import com.adm.features.*
import com.adm.features.impl.dungeon.InvincibilityTimer
import com.adm.features.impl.skyblock.PetDisplay
import com.adm.utils.*
import com.adm.utils.render.*
import com.adm.utils.skyblock.*
import com.adm.utils.skyblock.dungeon.*
import com.engineerclient.EngineerClient
import com.engineerclient.adr.ADR
import com.engineerclient.hud.*
import com.engineerclient.misc.Witherborn
import com.engineerclient.mixin.CarriedSlotAccessor
import com.engineerclient.party.PartyChat
import it.unimi.dsi.fastutil.ints.IntOpenHashSet
import net.fabricmc.fabric.api.event.player.AttackEntityCallback
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.*
import net.minecraft.core.component.DataComponents
import net.minecraft.network.chat.Component
import net.minecraft.network.protocol.game.*
import net.minecraft.sounds.SoundEvents
import net.minecraft.tags.*
import net.minecraft.util.Mth
import net.minecraft.world.InteractionResult
import net.minecraft.world.entity.*
import net.minecraft.world.entity.boss.wither.WitherBoss
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.entity.item.ItemEntity
import net.minecraft.world.entity.player.*
import net.minecraft.world.item.*
import net.minecraft.world.item.component.CustomData
import net.minecraft.world.level.*
import net.minecraft.world.level.block.*
import net.minecraft.world.level.block.entity.SkullBlockEntity
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.block.state.properties.AttachFace
import net.minecraft.world.phys.*
import net.minecraft.world.scores.DisplaySlot
import java.text.DecimalFormat
import java.util.*
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.math.*

object Dungeonbreaker : Module("Dungeonbreaker", null, Category.DUNGEON, "Dungeon Breaker torch and secret guards and charges display.") {
    private val torchGuard by BooleanSetting("Torch Guard", true, desc = "Stops the Dungeon Breaker from hitting torches and the blocks they hang on.")
    private val secretGuard by BooleanSetting("Stop Breaking Secrets", true, desc = "Stops the Dungeon Breaker from hitting chests, levers, skulls other than the redstone key, and the blocks levers hang on.")
    private val chargesGuard by BooleanSetting("No Charges Guard", false, desc = "Stops the Dungeon Breaker from hitting blocks when it has no charges left.")
    private val alphaZpdb by BooleanSetting("Alpha ZPDB", false, desc = "Zero ping: blocks break the moment you hit them. Only on alpha.hypixel.net.")
    private val chargesDisplay by BooleanSetting("Charges Display", true, desc = "Shows the charges left in your Dungeon Breaker.")
    private val chargesRegex = Regex("Charges: (\\d+)/(\\d+)⸕")
    private var maxCharges = 0; private var charges = 0; private var lineCharges = -1; private var lineMax = -1; private var line = ""; private var lineSize = 0 to 9
    private val hud by HUD("Breaker Display", "Shows the amount of charges left in your Dungeon Breaker.", false) { ex ->
        if (!chargesDisplay || (!ex && !shown())) return@HUD 0 to 0
        val shown = if (ex) 17 else charges; val max = if (ex) 20 else maxCharges
        if (shown != lineCharges || max != lineMax) { lineCharges = shown; lineMax = max; line = "§e$shown§7/§e$max§c⸕"; lineSize = mc.font.width(line) to mc.font.lineHeight }
        text(mc.font, line, 0, 0, Colors.WHITE.rgba, true); lineSize
    }.withStateHash { if (shown()) EngineerHudCache.mix(maxCharges.toLong(), charges) else 0L }.withDependency { chargesDisplay }
    private val renderFull by BooleanSetting("Render full", false, desc = "Renders the HUD even when the Dungeon Breaker is full.").withDependency { chargesDisplay }
    private fun shown() = chargesDisplay && maxCharges != 0 && DungeonUtils.inDungeons && (renderFull || charges != maxCharges)
    private fun holding() = mc.player?.mainHandItem?.itemId == "DUNGEONBREAKER"
    private fun synced() = (mc.gameMode as? CarriedSlotAccessor)?.carriedIndex() == mc.player?.inventory?.selectedSlot
    init { on<SetSlotEvent> { if (DungeonUtils.inDungeons && itemStack.itemId == "DUNGEONBREAKER") itemStack.lore.firstNotNullOfOrNull { chargesRegex.find(it.string) }?.let { charges = it.groupValues[1].toIntOrNull() ?: 0; maxCharges = it.groupValues[2].toIntOrNull() ?: 0 } } }
    @JvmStatic fun zeroPing() = enabled && alphaZpdb && DungeonUtils.inDungeons && holding() && synced() && onAlpha()
    @JvmStatic fun blocksAttack() = (mc.hitResult as? BlockHitResult)?.let { it.type == HitResult.Type.BLOCK && blocksBreak(it.blockPos) } == true
    @JvmStatic fun blocksBreak(pos: BlockPos): Boolean {
        if (!enabled || !DungeonUtils.inDungeons || !holding()) return false; val level = mc.level ?: return false; val state = level.getBlockState(pos); val b = state.block
        if ((chargesGuard && maxCharges > 0 && charges == 0) || (zeroPing() && !canInstantMine(level, pos, state))) return true
        return (torchGuard && (b is BaseTorchBlock || holdsTorch(level, pos))) || (secretGuard && (b is ChestBlock || (!DungeonUtils.inBoss && (b is LeverBlock || holdsLever(level, pos))) || (b is AbstractSkullBlock && !isRedstoneKey(level, pos))))
    }
    private val UNBREAKABLE = setOf(Blocks.BARRIER, Blocks.COMMAND_BLOCK, Blocks.IRON_BLOCK, Blocks.BEDROCK, Blocks.PISTON, Blocks.PISTON_HEAD, Blocks.MOVING_PISTON, Blocks.STICKY_PISTON, Blocks.TNT, Blocks.END_PORTAL, Blocks.END_PORTAL_FRAME, Blocks.END_GATEWAY, Blocks.NETHER_PORTAL, Blocks.LADDER, Blocks.PLAYER_HEAD, Blocks.CHEST, Blocks.TRAPPED_CHEST, Blocks.LEVER)
    private val P3_LEVERS = setOf(BlockPos(94, 124, 113), BlockPos(106, 124, 113), BlockPos(23, 132, 138), BlockPos(27, 124, 127), BlockPos(2, 122, 55), BlockPos(14, 122, 55), BlockPos(84, 121, 34), BlockPos(86, 128, 46))
    private val REDSTONE_KEY = UUID.fromString("fed95410-aba1-39df-9b95-1d4f361eb66e")
    private fun canInstantMine(level: BlockGetter, pos: BlockPos, state: BlockState): Boolean {
        if (pos in P3_LEVERS || (state.`is`(Blocks.PLAYER_HEAD) && isRedstoneKey(level, pos))) return true; val b = state.block
        return b !in UNBREAKABLE && !state.`is`(BlockTags.BUTTONS) && !state.`is`(BlockTags.COPPER_CHESTS) && b !is RedstoneTorchBlock && b !is BushBlock && b !is CauldronBlock && b !is HopperBlock && b !is BaseEntityBlock && b !is CropBlock && b !is FlowerBlock && b !is TrapDoorBlock
    }
    private fun isRedstoneKey(level: BlockGetter, pos: BlockPos) = (level.getBlockEntity(pos) as? SkullBlockEntity)?.ownerProfile?.partialProfile()?.id == REDSTONE_KEY
    private fun holdsLever(level: BlockGetter, pos: BlockPos) = Direction.entries.any { dir -> val s = level.getBlockState(pos.relative(dir)); s.block is LeverBlock && when (s.getValue(FaceAttachedHorizontalDirectionalBlock.FACE)) { AttachFace.FLOOR -> dir == Direction.UP; AttachFace.CEILING -> dir == Direction.DOWN; else -> s.getValue(HorizontalDirectionalBlock.FACING) == dir } }
    private fun wallFacing(s: BlockState) = when (s.block) { is WallTorchBlock -> s.getValue(WallTorchBlock.FACING); is RedstoneWallTorchBlock -> s.getValue(RedstoneWallTorchBlock.FACING); else -> null }
    private fun holdsTorch(level: BlockGetter, pos: BlockPos) = (level.getBlockState(pos.above()).let { it.block is BaseTorchBlock && wallFacing(it) == null }) || Direction.Plane.HORIZONTAL.any { wallFacing(level.getBlockState(pos.relative(it))) == it }
}
object CritHighlights : Module("Crit Highlights", null, Category.DUNGEON, "Boxes mobs that take extra damage; worked out client side, so lag shifts it.") {
    private val iced by BooleanSetting("Iced Mobs", true, desc = "Mobs frozen by Ice Spray.")
    private val icedOutline by ColorSetting("Iced Outline", Color(-5383962), true, desc = "Iced box outline.").withDependency { iced }
    private val icedFill by ColorSetting("Iced Fill", Color(1353563366), true, desc = "Iced box fill.").withDependency { iced }
    private val blade by BooleanSetting("Adaptive Blade Hits", true, desc = "As Archer, mobs you hit with the Adaptive Blade.")
    private val bladeOutline by ColorSetting("Blade Outline", Color(255, 170, 0, 1f), true, desc = "Blade box outline.").withDependency { blade }
    private val bladeFill by ColorSetting("Blade Fill", Color(255, 170, 0, 0.3f), true, desc = "Blade box fill.").withDependency { blade }
    private val lineWidth by NumberSetting("Line Width", 3f, 0.0..10.0, 0.5f, desc = "Outline width.")
    private val SPRAY_CONE = cos(Math.toRadians(30.0)); private val spawned = ConcurrentLinkedQueue<Int>(); private val waiting = ArrayList<IntArray>()
    private val frozen = LinkedHashMap<LivingEntity, Int>(); private val bladed = LinkedHashMap<LivingEntity, Int>(); @Volatile private var serverTicks = 0; private var heldSprayAt = -100
    private fun isSpray(s: ItemStack) = s.itemId.let { it == "ICE_SPRAY_WAND" || it == "STARRED_ICE_SPRAY_WAND" }
    private fun isBlade(s: ItemStack) = s.itemId.let { it == "STONE_BLADE" || it == "STARRED_STONE_BLADE" }
    private fun clear() { spawned.clear(); waiting.clear(); frozen.clear(); bladed.clear() }
    init {
        AttackEntityCallback.EVENT.register { player, level, _, entity, _ -> if (level.isClientSide && enabled && blade && DungeonUtils.inDungeons && entity is LivingEntity && entity !is Player && DungeonUtils.currentDungeonPlayer.clazz == DungeonClass.ARCHER && isBlade(player.mainHandItem)) bladed[entity] = serverTicks + 100; InteractionResult.PASS }
        onReceive<ClientboundAddEntityPacket> { if (iced && type == EntityTypes.ITEM) spawned.add(id) }; on<TickEvent.Server> { serverTicks++ }; on<LevelEvent.Load> { clear(); heldSprayAt = -100 }
        on<TickEvent.End> {
            val level = mc.level ?: return@on; val me = mc.player ?: return@on; val now = serverTicks
            if (!DungeonUtils.inDungeons) { clear(); return@on }
            frozen.entries.removeIf { now >= it.value || it.key.isRemoved || it.key.isDeadOrDying }; bladed.entries.removeIf { now >= it.value || it.key.isRemoved || it.key.isDeadOrDying }
            if (!iced) { spawned.clear(); waiting.clear(); return@on }; if (isSpray(me.mainHandItem)) heldSprayAt = now
            while (true) waiting += intArrayOf(spawned.poll() ?: break, 5); var ice = false; val it = waiting.iterator()
            while (it.hasNext()) { val w = it.next(); val item = level.getEntity(w[0]) as? ItemEntity; if (item != null) { it.remove(); if (item.item.`is`(Items.ICE)) ice = true } else if (--w[1] < 0) it.remove() }
            if (!ice) return@on
            val sprayers = DungeonUtils.dungeonTeammates.mapNotNull { p -> p.entity?.takeIf { isSpray(it.mainHandItem) } }.toMutableList()
            if (sprayers.isEmpty() && now - heldSprayAt < 5) sprayers += me; for (s in sprayers) freezeInFront(s, now)
        }
        on<RenderExtractEvent> { val pt = mc.deltaTracker.getGameTimeDeltaPartialTick(false).toDouble(); if (blade) for (m in bladed.keys) box(m, pt, 0.1, bladeFill, bladeOutline); if (iced) for (m in frozen.keys) box(m, pt, if (m in bladed) 0.2 else 0.1, icedFill, icedOutline) }
    }
    private fun RenderExtractEvent.box(mob: LivingEntity, pt: Double, grow: Double, fill: Color, outline: Color) { val box = mob.getDimensions(mob.pose).makeBoundingBox(Mth.lerp(pt, mob.xOld, mob.x), Mth.lerp(pt, mob.yOld, mob.y), Mth.lerp(pt, mob.zOld, mob.z)).inflate(grow); drawFilledBox(box, fill, depth = true); drawWireFrameBox(box, outline, lineWidth, true) }
    private fun ptInCone(ex: Double, ey: Double, ez: Double, lx: Double, ly: Double, lz: Double, px: Double, py: Double, pz: Double): Boolean { val dx = px - ex; val dy = py - ey; val dz = pz - ez; val len = sqrt(dx * dx + dy * dy + dz * dz); return len <= 7.0 && (len < 0.01 || (dx * lx + dy * ly + dz * lz) / len >= SPRAY_CONE) }
    private fun freezeInFront(sprayer: Player, now: Int) {
        val level = mc.level ?: return; val eye = sprayer.eyePosition; val look = sprayer.lookAngle; val teammates = DungeonUtils.dungeonTeammates.mapNotNullTo(HashSet()) { it.entity }
        for (entity in level.entitiesForRendering()) {
            if (entity !is LivingEntity || entity is ArmorStand || entity === sprayer || entity === mc.player || entity in teammates) continue
            val b = entity.boundingBox
            if (ptInCone(eye.x, eye.y, eye.z, look.x, look.y, look.z, (b.minX + b.maxX) * 0.5, (b.minY + b.maxY) * 0.5, (b.minZ + b.maxZ) * 0.5) ||
                ptInCone(eye.x, eye.y, eye.z, look.x, look.y, look.z, b.minX, b.minY, b.minZ) || ptInCone(eye.x, eye.y, eye.z, look.x, look.y, look.z, b.maxX, b.minY, b.minZ) ||
                ptInCone(eye.x, eye.y, eye.z, look.x, look.y, look.z, b.minX, b.minY, b.maxZ) || ptInCone(eye.x, eye.y, eye.z, look.x, look.y, look.z, b.maxX, b.minY, b.maxZ) ||
                ptInCone(eye.x, eye.y, eye.z, look.x, look.y, look.z, b.minX, b.maxY, b.minZ) || ptInCone(eye.x, eye.y, eye.z, look.x, look.y, look.z, b.maxX, b.maxY, b.minZ) ||
                ptInCone(eye.x, eye.y, eye.z, look.x, look.y, look.z, b.minX, b.maxY, b.maxZ) || ptInCone(eye.x, eye.y, eye.z, look.x, look.y, look.z, b.maxX, b.maxY, b.maxZ)) frozen[entity] = now + 100
        }
    }
}
object ExplosiveShot : Module("Explosive Shot", null, Category.DUNGEON, "Explosive Shot damage per enemy and its cooldown timer.", toggled = true) {
    private val onlyInBoss by BooleanSetting("Only In Boss", true, desc = "Only says the damage during the boss fight.")
    private val timerLabel by BooleanSetting("Timer Label", true, desc = "Shows \"Explosive Shot:\" before the time.")
    private val timerHud by HUD("Explosive Shot Timer", "Time left on Explosive Shot's cooldown.", true, 420, 82, 1f) { ex ->
        val left = if (ex) 23400L else readyAt - System.currentTimeMillis(); if (left <= 0) return@HUD 0 to 0
        val tenths = (left + 99) / 100; if (tenths != shownTenths || timerLabel != shownLabel) { shownTenths = tenths; shownLabel = timerLabel; shownText = (if (timerLabel) "§6Explosive Shot: §f" else "§f") + "${tenths / 10}.${tenths % 10}s"; shownWidth = mc.font.width(shownText) }
        text(mc.font, shownText, 0, 0, Colors.WHITE.rgba, true); shownWidth to 9
    }.withStateHash { ((readyAt - System.currentTimeMillis() + 99) / 100).coerceAtLeast(0) }
    private val timerOnlyInClear by PhaseSetting("Timer Only In Clear", timerHud, HudPhaseRules.CLEAR, false, desc = "Only shows the cooldown timer before the boss.")
    private val hitLine = Regex("(\\d+) enem(?:y|ies) for ([\\d,.]+) damage\\."); private val cooldownLine = Regex("^Your Regular Ability is currently on cooldown for (\\d+) more seconds?\\.$")
    private val perEnemy = DecimalFormat("###,###,###,###"); private var readyAt = 0L; private var shownTenths = -1L; private var shownLabel = true; private var shownText = ""; private var shownWidth = 0
    init {
        on<LevelEvent.Load> { readyAt = 0L }
        on<MessageEvent.Chat> {
            if (message == "Used Explosive Shot!") { if (DungeonUtils.currentDungeonPlayer.clazz == DungeonClass.ARCHER) readyAt = System.currentTimeMillis() + (40 - 2 * (DungeonUtils.currentDungeonPlayer.clazzLvl.coerceAtLeast(0) / 5)).coerceAtLeast(20) * 1000L; return@on }
            cooldownLine.matchEntire(message)?.let { m -> if (DungeonUtils.currentDungeonPlayer.clazz == DungeonClass.ARCHER) m.groupValues[1].toLongOrNull()?.let { secs -> val left = readyAt - System.currentTimeMillis(); if (left <= (secs - 1) * 1000 || left > secs * 1000) readyAt = System.currentTimeMillis() + secs * 1000 }; return@on }
            if (!message.startsWith("Your Explosive Shot hit ") || !DungeonUtils.inDungeons || (onlyInBoss && !DungeonUtils.inBoss)) return@on
            val (enemies, total) = hitLine.matchEntire(message.substring(24))?.destructured ?: return@on; val count = enemies.toIntOrNull()?.takeIf { it > 0 } ?: return@on
            val damage = total.replace(",", "").toDoubleOrNull() ?: return@on; EngineerClient.msg("§aExplosive Shot did §e${perEnemy.format(damage / count)}§a damage per enemy.")
        }
    }
}
internal fun takesDamage(phase: M7Phases, shield: Boolean, coreOpen: Boolean) = when (phase) { M7Phases.P1, M7Phases.P2 -> !shield; M7Phases.P3 -> coreOpen; M7Phases.P4 -> true; else -> false }
private val ABILITY_HIT = Regex("^Your (.+) hit \\d+ enem(?:y|ies) for ([\\d,.]+) damage\\.$")
internal fun abilityHit(line: String) = line.startsWith("Your ") && ABILITY_HIT.matchEntire(line)?.destructured?.let { (a, d) -> a != "Witherborn" && d.any { it in '1'..'9' } } == true
internal fun aimedAt(eye: Vec3, look: Vec3, box: AABB, range: Double, spread: Double) = box.inflate(eye.distanceTo(box.center) * spread).let { it.contains(eye) || it.clip(eye, eye.add(look.scale(range))).isPresent }
internal fun beamReach(p: LocalPlayer) = p.eyePosition.let { eye -> eye.distanceTo(p.level().clip(ClipContext(eye, eye.add(p.lookAngle.scale(40.0)), ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, p)).location) }
object MaskWarning : Module("Mask Warning", null, Category.DUNGEON, "Warns you when you hit a wither in a DPS phase with a mask or Phoenix on. Not during terminals.") {
    private val masks by BooleanSetting("Masks", true, desc = "Bonzo's Mask and Spirit Mask.")
    private val phoenix by BooleanSetting("Phoenix", true, desc = "The Phoenix pet.")
    private val title by BooleanSetting("Title", true, desc = "A title naming what to take off.")
    private val repeat by NumberSetting("Repeat", 1f, 0.2..5.0, 0.1f, desc = "Shortest time between warnings.", unit = "s")
    private val sound = SoundOption(this, "block.note_block.pling", 0.5f); private var warnedAt = 0L
    init {
        onSend<ServerboundAttackPacket> { val id = entityId; hit { it.id == id } }
        onSend<ServerboundPunchPacket> { val p = mc.player ?: return@onSend; if (DungeonUtils.currentDungeonPlayer.clazz == DungeonClass.MAGE && p.mainHandItem.`is`(ItemTags.SWORDS)) hit { aimedAt(p.eyePosition, p.lookAngle, it.boundingBox, beamReach(p), 0.0) } }
        onReceive<ClientboundSoundPacket> { if (sound.value() == SoundEvents.ARROW_HIT_PLAYER) mc.execute { hit { aimed(it) } } }
        on<MessageEvent.Chat> { if (abilityHit(message)) mc.execute { hit { it.boundingBox.distanceToSqr(mc.player!!.position()) <= 144.0 || aimed(it) } } }
    }
    private fun aimed(w: WitherBoss) = mc.player?.let { aimedAt(it.eyePosition, it.lookAngle, w.boundingBox, 100.0, 0.2) } == true
    private inline fun hit(byYou: (WitherBoss) -> Boolean) {
        val now = System.currentTimeMillis(); if (now - warnedAt < repeat * 1000) return
        val phase = DungeonUtils.getF7Phase(); if (phase == M7Phases.Unknown || mc.player == null) return
        val mask = masks && InvincibilityTimer.wearingMask(); val pet = phoenix && PetDisplay.current?.contains("Phoenix") == true
        if ((!mask && !pet) || mc.level?.entitiesForRendering()?.none { it is WitherBoss && it.isAlive && Witherborn.isBoss(it) && takesDamage(phase, it.isPowered, F7Boss.coreOpen) && byYou(it) } != false) return
        warnedAt = now; if (title) showTitle(if (mask && pet) "&cMask and Phoenix on!" else if (mask) "&cMask on!" else "&cPhoenix on!", 1.0); sound.play()
    }
}
private val MINI_TAG = Regex("(?:Lost Adventurer|Frozen Adventurer|Angry Archaeologist|King Midas) ([\\d,.]+)([kMB]?)❤")
private val NUMBER = Regex("[^\\p{L}\\d]*(\\d[\\d,]*)[^\\p{L}\\d]*")
internal fun miniHealth(tag: String) = MINI_TAG.find(tag)?.destructured?.let { (n, u) -> n.replace(",", "").toDoubleOrNull()?.times(when (u) { "k" -> 1e3; "M" -> 1e6; "B" -> 1e9; else -> 1.0 }) }
internal enum class Damage { HIT, FIRE, VENOM }
internal fun damageNumber(text: String) = NUMBER.matchEntire(text.noControlCodes)?.groupValues?.get(1)?.replace(",", "")?.toDoubleOrNull()?.let { (when { text.startsWith("§6") -> Damage.FIRE; text.startsWith("§2") -> Damage.VENOM; else -> Damage.HIT }) to it }
internal class Burn {
    private var beamAt = 0; private var fire = 0.0; private var fireAt = -40; private var venom = 0.0; private var venomAt = -40
    fun beam(tick: Int, dmg: Double, fa: Int, ven: Boolean) { if (late(fireAt, tick)) fire(tick, dmg * 0.03 * fa); if (late(venomAt, tick)) venom = 0.0; beamAt = tick; venomAt = tick; if (ven) venom += dmg * 0.06 }
    fun fire(tick: Int, dmg: Double) { fire = dmg; fireAt = tick }; fun venom(tick: Int, dmg: Double) { venom = dmg; venomAt = tick }
    fun left(tick: Int) = left(tick, fire, fireAt, 70) + left(tick, venom, venomAt, 100)
    private fun left(tick: Int, dmg: Double, last: Int, lasts: Int) = if (late(last, tick)) 0.0 else dmg * ((beamAt + lasts - last) / 20).coerceAtLeast(0)
    private fun late(last: Int, tick: Int) = tick - last > 25
}
internal fun healthAfter(before: Double, tag: Double, dealt: Double) = if (tag != before) tag else before - dealt
object MiniWarning : Module("LCM Mini Warning", null, Category.DUNGEON, "As Mage in F7: warns when fire and Venomous won't finish the miniboss you beamed.") {
    private val title by BooleanSetting("Title", true, desc = "A title telling you to beam it again.")
    private val sound = SoundOption(this, "block.note_block.pling", 1.5f)
    private class Watch(val tag: ArmorStand, var health: Double) { val burn = Burn(); var clickedAt = 0; var fireAspect = 0; var venomous = false; var beamed = false; var dealt = 0.0 }
    private val healths = NameMemo { miniHealth(it.string) }; private val watched = HashMap<Int, Watch>(); private val counted = IntOpenHashSet(); private var ticks = 0
    init {
        onSend<ServerboundPunchPacket> { clicked() }
        on<EntityEvent.SetData> {
            val stand = entity as? ArmorStand ?: return@on; if (watched.isEmpty() || counted.contains(stand.id)) return@on
            val name = stand.customName ?: return@on; if ('❤' in name.string) return@on
            val w = watched.values.firstOrNull { abs(stand.x - it.tag.x) < 2.0 && abs(stand.z - it.tag.z) < 2.0 && stand.y - it.tag.y in -3.5..1.5 } ?: return@on
            val (kind, dmg) = damageNumber(ADR.legacyText(name)) ?: return@on; counted.add(stand.id); w.dealt += dmg
            when (kind) { Damage.FIRE -> w.burn.fire(ticks, dmg); Damage.VENOM -> w.burn.venom(ticks, dmg); Damage.HIT -> if (dmg >= 100_000.0 && ticks - w.clickedAt <= 15) { w.burn.beam(ticks, dmg, w.fireAspect, w.venomous); w.beamed = true } }
        }
        on<TickEvent.End> { if (watched.isNotEmpty()) { watched.values.removeIf(::done); if (watched.isEmpty()) counted.clear() }; ticks++ }
        on<LevelEvent.Load> { forget() }
    }
    override fun onDisable() { super.onDisable(); forget() }; private fun forget() { watched.clear(); counted.clear() }
    private fun clicked() {
        val p = mc.player ?: return; val level = mc.level ?: return; if (DungeonUtils.floor != Floor.F7 || !DungeonUtils.inClear || DungeonUtils.currentDungeonPlayer.clazz != DungeonClass.MAGE) return
        val held = p.mainHandItem; if (!held.`is`(ItemTags.SWORDS)) return; val reach = beamReach(p); val enchants = held.customData.getCompoundOrEmpty("enchantments")
        for (e in level.entitiesForRendering()) if (e is ArmorStand) {
            val health = healths[e, e.customName ?: continue] ?: continue
            if (aimedAt(p.eyePosition, p.lookAngle, AABB(e.x - 0.6, e.y - 2.4, e.z - 0.6, e.x + 0.6, e.y, e.z + 0.6), reach, 0.0))
                watched.getOrPut(e.id) { Watch(e, health) }.apply { clickedAt = ticks; fireAspect = enchants.getIntOr("fire_aspect", 0); venomous = enchants.contains("venomous") }
        }
    }
    private fun done(w: Watch): Boolean {
        val tag = w.tag; val health = tag.customName?.let { healths[tag, it] } ?: return true; if (tag.isRemoved || health <= 0.0 || ticks - w.clickedAt > 100) return true
        if (w.beamed) { val after = healthAfter(w.health, health, w.dealt); if (after > 0.0 && after > w.burn.left(ticks)) { if (title) showTitle("&cLCM Again!", 1.0); sound.play() } }
        w.health = health; w.beamed = false; w.dealt = 0.0; return false
    }
}
internal fun soloClass(floor: Floor, playing: DungeonClass) = when (floor) { Floor.M7 -> DungeonClass.ARCHER; Floor.F7 -> DungeonClass.MAGE; else -> null }.takeIf { playing != DungeonClass.EMPTY && playing != it }
private val READY_LINE = Regex("^\\[([ABHMT])] (\\w{1,16}) \\[Lv")
internal fun greenRoomClasses(lines: List<String>) = buildMap { for (l in lines) READY_LINE.find(l)?.destructured?.let { (ch, n) -> put(n, DungeonClass.entries.first { it.name.startsWith(ch) }) } }
internal fun duplicates(classes: Map<String, DungeonClass>) = classes.keys.groupBy { classes.getValue(it) }.filterValues { it.size > 1 }
internal class DuplicateReminder {
    private val warned = HashSet<DungeonClass>(); private var counting = false
    fun due(dupes: Map<DungeonClass, List<String>>, countdown: Boolean): Map<DungeonClass, List<String>> { val started = countdown && !counting; counting = countdown; return dupes.filterKeys { warned.add(it) || started } }
    fun reset() { warned.clear(); counting = false }
}
object ClassWarning : Module("Class Warning", null, Category.DUNGEON, "Warns about the wrong class before the run starts.") {
    private val soloM7 by BooleanSetting("Solo M7 Archer", true, desc = "When you're alone in M7 without Archer.")
    private val soloF7 by BooleanSetting("Solo F7 Mage", true, desc = "When you're alone in F7 without Mage.")
    private val duplicate by BooleanSetting("Duplicate Class", true, desc = "When two players have the same class, and again as the countdown starts.")
    private val title by BooleanSetting("Title", true, desc = "A title naming the class.")
    private val chat by BooleanSetting("Chat Line", false, desc = "The same in your chat, with who plays it.")
    private val party by BooleanSetting("Tell Party", false, desc = "Says a duplicate class in party chat.").withDependency { duplicate }
    private val sound = SoundOption(this, "block.note_block.pling", 0.5f)
    private var ticks = 0; private var warnedSolo = DungeonClass.EMPTY; private val reminder = DuplicateReminder()
    init {
        on<LevelEvent.Load> { warnedSolo = DungeonClass.EMPTY; reminder.reset() }
        on<TickEvent.End> {
            if (++ticks % 5 != 0 || !DungeonUtils.inDungeons || DungeonUtils.clockRunning) return@on
            val board = admMc.level?.scoreboard ?: return@on; val obj = board.getDisplayObjective(DisplaySlot.SIDEBAR) ?: return@on
            val lines = board.listPlayerScores(obj).mapNotNull { l -> board.getPlayersTeam(l.owner())?.let { (it.playerPrefix.string + it.playerSuffix.string).noControlCodes } }
            val classes = greenRoomClasses(lines); if (classes.isEmpty()) return@on; val countdown = lines.any { it.startsWith("Starting in") }
            if (duplicate) reminder.due(duplicates(classes), countdown).takeIf { it.isNotEmpty() }?.let { fresh ->
                val t = fresh.entries.joinToString(", ") { (c, n) -> "${label(c)}: ${n.joinToString(" ")}" }
                warn(fresh.keys.joinToString(" ") { "&${it.colorCode}Dupe ${label(it)}" }, "§cDupe class! §f$t"); if (party) PartyChat.say("Dupe class: $t")
            }
            if (PartyUtils.members.size <= 1 || countdown) {
                val playing = classes.values.singleOrNull() ?: return@on; val floor = DungeonUtils.floor ?: return@on; if (playing == warnedSolo) return@on; warnedSolo = playing
                if ((floor == Floor.M7 && !soloM7) || (floor == Floor.F7 && !soloF7)) return@on
                val want = soloClass(floor, playing) ?: return@on; warn("&cNot &${want.colorCode}${label(want)}&c!", "§cYou're not on §${want.colorCode}${label(want)}§c!")
            }
        }
    }
    private fun warn(big: String, line: String) { if (title) showTitle(big, 2.0); if (chat) modMessage(line); sound.play() }
    private fun label(c: DungeonClass) = c.name.lowercase().replaceFirstChar(Char::uppercase)
}
object SalvageOverlay : Module("Salvage Overlay", null, Category.DUNGEON, "Highlights dungeon gear worth salvaging in your inventory and containers.") {
    private val lowColor by ColorSetting("Highlight Color", Color(0, 255, 255, 160 / 255f), true, desc = "Gear under 50% quality.")
    private val maxColor by ColorSetting("50% Stats Color", Color(255, 0, 0, 160 / 255f), true, desc = "Gear at 50% quality.")
    private val junkOn by BooleanSetting("Highlight Junk", false, desc = "Highlights common dungeon junk in the Trades, Booster Cookie and Ophelia menus.")
    private val junkColor by ColorSetting("Junk Color", Color(255, 170, 0, 160 / 255f), true, desc = "Color of junk items.").withDependency { junkOn }
    private val blacklist = setOf("ICE_SPRAY_WAND", "STARRED_ICE_SPRAY_WAND"); private val ARMOR = arrayOf(EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET)
    private val JUNK = setOf("Defuse Kit", "Lever", "Torch", "Stone Button", "Tripwire Hook", "Journal Entry", "Training Weights", "Mimic Fragment", "Healing VIII Splash Potion", "Premium Flesh", "Decoy", "Trap", "Inflatable Jerry")
    private val JUNK_MENUS = setOf("Trades", "Booster Cookie", "Ophelia")
    private class Decision(val data: CustomData?, val name: Component, val boost: Int, val junk: Boolean)
    private val decisions = IdentityHashMap<ItemStack, Decision>(); private var menuScreen: Screen? = null; private var junkMenu = false
    private fun decisionOf(stack: ItemStack): Decision {
        val data = stack.get(DataComponents.CUSTOM_DATA); val name = stack.hoverName; decisions[stack]?.let { if (it.data === data && it.name === name) return it }
        val text = name.string; val boost = stack.customData.getInt("baseStatBoostPercentage").orElse(null)?.takeUnless { stack.itemId in blacklist || '✪' in text } ?: Int.MIN_VALUE
        if (decisions.size >= 1024) decisions.clear()
        val x = text.lastIndexOf(" x"); val jn = if (x >= 0 && x + 2 < text.length && (x + 2 until text.length).all { text[it].isDigit() }) text.substring(0, x) else text
        return Decision(data, name, boost, jn in JUNK).also { decisions[stack] = it }
    }
    init {
        on<GuiEvent.RenderSlot> {
            if (!LocationUtils.isInSkyblock) return@on; val stack = slot.item.takeUnless { it.isEmpty } ?: return@on; val d = decisionOf(stack)
            if (d.junk && junkOn && slot.container is Inventory && (screen === menuScreen || true.also { menuScreen = screen; junkMenu = screen.title.string in JUNK_MENUS }.let { junkMenu }) && junkMenu) { guiGraphics.fill(slot.x, slot.y, slot.x + 16, slot.y + 16, junkColor.rgba); return@on }
            if (d.boost == Int.MIN_VALUE) return@on; val me = mc.player ?: return@on
            if (ARMOR.none { me.getItemBySlot(it) === stack }) guiGraphics.fill(slot.x, slot.y, slot.x + 16, slot.y + 16, (if (d.boost >= 50) maxColor else lowColor).rgba)
        }
    }
}
object LagWarning : Module("Lag Warning", null, Category.RENDER, "Shows how long the server has been frozen once it passes a threshold.") {
    private val color by ColorSetting("Color", Color(245, 73, 39), false, desc = "Text colour.")
    private val threshold by NumberSetting("Threshold", 500, 100..2000, 100, desc = "Shown after this long without a server tick.", unit = "ms")
    private val dungeonsOnly by BooleanSetting("Only in Dungeons", true, desc = "Only shows in dungeons.")
    @Volatile private var lastTick = System.currentTimeMillis()
    private val hud by HUD("Lag Warning", "Time since the last server tick.", false, 400, 200, 2f) { ex -> val since = System.currentTimeMillis() - lastTick; if (!ex && !frozen(since)) 0 to 0 else (if (ex) "567ms" else "${since}ms").let { text(it, 0, 0, color, true); mc.font.width(it) to mc.font.lineHeight } }.withStateHash { EngineerHudCache.tickWhile(frozen(System.currentTimeMillis() - lastTick)) }
    private fun frozen(ms: Long) = ms > threshold && !mc.isLocalServer && (!dungeonsOnly || DungeonUtils.inDungeons)
    init { on<TickEvent.Server> { lastTick = System.currentTimeMillis() }; on<LevelEvent.Load> { lastTick = System.currentTimeMillis() } }
}
