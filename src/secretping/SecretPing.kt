package com.engineerclient.secretping

import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency
import com.adm.clickgui.settings.impl.BooleanSetting
import com.adm.events.*
import com.adm.events.core.*
import com.adm.features.*
import com.adm.features.impl.dungeon.map.DungeonScan
import com.adm.features.impl.dungeon.map.tile.DungeonRoom
import com.adm.utils.*
import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.engineerclient.EngineerClient
import com.engineerclient.EngineerClient.mc
import com.engineerclient.dungeon.SecretWaypoints
import com.engineerclient.dungeonpack.pack.secrets.*
import com.engineerclient.early.*
import com.engineerclient.misc.Zpew
import com.engineerclient.visual.*
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.renderer.blockentity.SkullBlockRenderer
import net.minecraft.client.renderer.blockentity.state.*
import net.minecraft.core.*
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.network.protocol.game.*
import net.minecraft.sounds.*
import net.minecraft.util.*
import net.minecraft.world.InteractionHand
import net.minecraft.world.level.EmptyBlockGetter
import net.minecraft.world.level.block.*
import net.minecraft.world.level.block.entity.*
import net.minecraft.world.level.block.state.properties.ChestType
import net.minecraft.world.phys.shapes.*
import java.lang.invoke.*
import java.util.*
import kotlin.math.*
import kotlin.random.Random

object SecretPing : Module(
    name = "Secret Ping",
    category = Category.DUNGEON,
    description = "Secrets show up and answer your clicks before your ping lets them.",
    key = null,
) {
    private val earlySpawns by BooleanSetting("Early Secret Spawns", true, desc = "An ender chest or a skeleton skull where a chest or essence is about to come. You can't click it until the real one is there.")
    private val earlyClicks by BooleanSetting("§cClick Spawns Early", false, desc = "§cBan risk: a click on an early chest or essence is held and lands as it spawns.").withDependency { earlySpawns }
    private val earlyPickup by BooleanSetting("Early Item Pickup", true, desc = "Secret items fly to you as Hypixel takes them, not a ping later.")
    private val interact by BooleanSetting("50 Ping Interact", true, desc = "Chests, levers and essence look and sound clicked after 50 ms, whatever your ping.")
    private val boomSound by BooleanSetting("0 Ping Superboom Sound", true, desc = "Superboom TNT booms as you click. Silent if Sounds mutes it.")

    private class Spawn(val room: DungeonRoom, val pos: BlockPos, val watch: SpawnWatch, val look: BlockEntityRenderState, val reach: Int?, val shape: VoxelShape)
    private class Target(val kind: ClickEcho.Kind, val locked: Boolean, val lever: BlockPos?)

    private const val FIRST_NOTE = 50f / 63f
    private const val PLING = 255f / 63f
    private const val LEVER_ON = 37f / 63f
    private val known: MutableSet<DungeonRoom> = Collections.newSetFromMap(IdentityHashMap())
    private val spawns = ArrayList<Spawn>()
    private val targets = HashMap<BlockPos, Target>()
    private val echo = ClickEcho()
    private val booms = BoomEcho()
    private var lastRoom: DungeonRoom? = null
    private var started = false
    private var anyComing = false
    private var tick = 0
    val earlyPickupOn get() = enabled && earlyPickup
    private val CHEST_SHAPE: VoxelShape by lazy { Blocks.CHEST.defaultBlockState().getShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO) }

    init {
        EarlyClick.add(object : EarlyClick.Spots {
            override fun spots(out: MutableMap<BlockPos, VoxelShape>) {
                if (!SecretPing.enabled || !earlySpawns || !earlyClicks || !DungeonUtils.inClear) return
                val level = mc.level ?: return
                for (s in spawns) if (s.reach != null && s.watch.coming && empty(level, s.pos)) out[s.pos] = s.shape
            }
            override fun sendAt(pos: BlockPos): Long? {
                val level = mc.level ?: return null
                val s = spawns.firstOrNull { it.pos == pos }
                if (s == null || !empty(level, pos)) return 0L
                return Sent.arrived(pos.x, pos.y, pos.z, s.reach ?: return null)?.plus(50_000_000L)
            }
        })
        on<LevelEvent.Load> { reset() }
        on<TickEvent.End> {
            tick++
            while (true) show(echo.due(tick) ?: break, level)
            while (true) { val c = echo.over(tick) ?: break; if (echo.unanswered(c)) takeBack(c, level) }
            anyComing = false
            if (!DungeonUtils.inClear) return@on
            val room = DungeonUtils.currentRoom
            if (room !== lastRoom || tick % 10 == 0) EngineerClient.safely("secret ping") { findSecrets() }
            lastRoom = room
            if (earlySpawns && (started || DungeonUtils.clockRunning.also { started = it })) watchSpawns(level, room)
        }
        on<RenderExtractEvent> {
            if (!anyComing) return@on
            val level = mc.level ?: return@on
            val cam = context.levelState().cameraRenderState; val pose = context.poseStack()
            for (s in spawns) {
                if (!s.watch.coming || !empty(level, s.pos)) continue
                s.look.lightCoords = LightCoordsUtil.getLightCoords(level, s.pos)
                pose.pushPose(); pose.translate(s.pos.x - cam.pos.x, s.pos.y - cam.pos.y, s.pos.z - cam.pos.z)
                mc.blockEntityRenderDispatcher.submit(s.look, pose, context.submitNodeCollector(), cam); pose.popPose()
            }
        }
        onSend<ServerboundUseItemOnPacket>(EventPriority.LOW, ignoreCancelled = true) {
            if (interact && hand == InteractionHand.MAIN_HAND && DungeonUtils.inClear) clicked(hitResult.blockPos)
            if (hand == InteractionHand.MAIN_HAND && !takesClick(hitResult.blockPos)) boom(hitResult.blockPos, hitResult.direction)
        }
        onSend<ServerboundPlayerActionPacket>(EventPriority.LOW, ignoreCancelled = true) {
            if (action == ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK) boom(pos, direction)
        }
        onReceive<ClientboundSoundPacket> {
            val heard = when (sound.value()) {
                SoundEvents.CHEST_OPEN -> echo.heard(ClickEcho.Kind.CHEST, Mth.floor(x), Mth.floor(y), Mth.floor(z))
                SoundEvents.LEVER_CLICK -> echo.heard(ClickEcho.Kind.LEVER, Mth.floor(x), Mth.floor(y), Mth.floor(z))
                SoundEvents.NOTE_BLOCK_HARP.value() -> abs(pitch - FIRST_NOTE) < 0.001f && echo.heard(ClickEcho.Kind.ESSENCE, Mth.floor(x), Mth.floor(y), Mth.floor(z))
                SoundEvents.NOTE_BLOCK_PLING.value() -> volume == 8f && echo.heard(ClickEcho.Kind.ESSENCE)
                SoundEvents.GENERIC_EXPLODE.value() -> superboom(x, y, z, volume, pitch) && booms.heard(Mth.floor(x), Mth.floor(y), Mth.floor(z))
                else -> false
            }
            if (heard) it.cancel()
        }
        onReceive<ClientboundBlockEventPacket> {
            if (block === Blocks.CHEST && b0 == 1 && b1 > 0) echo.heard(ClickEcho.Kind.CHEST, pos.x, pos.y, pos.z)
        }
        on<MessageEvent.Chat> {
            if (message == "[NPC] Mort: Here, I found this map when I first entered the dungeon.") started = true
            else if (message == "That chest is locked!") echo.refused(ClickEcho.Kind.CHEST)?.let { c -> mc.level?.let { takeBack(c, it) } }
        }
    }

    override fun onDisable() { super.onDisable(); reset() }
    private fun reset() { known.clear(); spawns.clear(); targets.clear(); echo.clear(); booms.clear(); lastRoom = null; started = false; anyComing = false }

    private fun findSecrets() {
        for (room in DungeonScan.rooms) {
            if (room in known) continue
            val at = SecretWaypoints.located(room) ?: continue
            known += room
            for (site in at.sites) {
                val kind = when (site.type) {
                    SecretType.CHEST, SecretType.LOCKED_CHEST -> ClickEcho.Kind.CHEST
                    SecretType.ESSENCE -> ClickEcho.Kind.ESSENCE
                    else -> continue
                }
                val pos = at.world(site.pos)
                targets[pos] = Target(kind, site.type == SecretType.LOCKED_CHEST, site.lever?.let(at::world))
                if (site.spawn != SecretSpawn.APPROACH && site.spawn != SecretSpawn.DISCOVERY) continue
                val reach = if (site.spawn == SecretSpawn.APPROACH) site.radius?.toInt() ?: continue else null
                spawns += Spawn(room, pos, SpawnWatch(pos.x, pos.y, pos.z, reach), look(site, at.rot.ordinal, pos) ?: continue, reach,
                    if (kind == ClickEcho.Kind.CHEST) CHEST_SHAPE else Shapes.block())
            }
            for (lever in at.levers) targets[at.world(lever.pos)] = Target(ClickEcho.Kind.LEVER, false, null)
        }
    }

    private fun look(site: SecretSite, rot: Int, pos: BlockPos): BlockEntityRenderState? {
        val state = if (site.type == SecretType.CHEST) ChestRenderState().apply {
            type = ChestType.SINGLE; facing = Direction.byName(site.facings?.get(rot) ?: return null) ?: return null
            material = ChestRenderState.ChestMaterialType.ENDER_CHEST; blockEntityType = BlockEntityTypes.ENDER_CHEST
        } else SkullBlockRenderState().apply {
            transformation = SkullBlockRenderer.TRANSFORMATIONS.freeTransformations(site.turns?.get(rot) ?: return null)
            skullType = SkullBlock.Types.SKELETON; renderType = SkullBlockRenderer.getSkullRenderType(SkullBlock.Types.SKELETON, null)
            blockEntityType = BlockEntityTypes.SKULL
        }
        state.blockPos = pos; ObeCompat.attachDummy(state, site.type == SecretType.CHEST); return state
    }

    private object ObeCompat {
        private val setBlockEntity: MethodHandle?
        private val dummyChest: EnderChestBlockEntity?
        private val dummySkull: SkullBlockEntity?
        init {
            var bind: MethodHandle? = null; var chest: EnderChestBlockEntity? = null; var skull: SkullBlockEntity? = null
            runCatching {
                val lookup = MethodHandles.publicLookup()
                bind = lookup.findVirtual(Class.forName("fr.madu59.obe.client.renderer.blockentity.ext.BlockEntityRenderStateExt"), "blockEntity", MethodType.methodType(Void.TYPE, BlockEntity::class.java))
                val force = lookup.findVirtual(Class.forName("fr.madu59.obe.client.renderer.entity.ext.EntityExt"), "obe\$forceEntity", MethodType.methodType(Void.TYPE, Boolean::class.javaPrimitiveType))
                chest = EnderChestBlockEntity(BlockPos.ZERO, Blocks.ENDER_CHEST.defaultBlockState()).also { force.invoke(it, true) }
                skull = SkullBlockEntity(BlockPos.ZERO, Blocks.SKELETON_SKULL.defaultBlockState()).also { force.invoke(it, true) }
            }
            setBlockEntity = bind; dummyChest = chest; dummySkull = skull
        }
        fun attachDummy(state: BlockEntityRenderState, isChest: Boolean) {
            val h = setBlockEntity ?: return; val d = (if (isChest) dummyChest else dummySkull) ?: return
            runCatching { h.invoke(state, d) }
        }
    }

    private fun empty(level: ClientLevel, pos: BlockPos) = level.getBlockState(pos).let { it.isAir || it.block === Blocks.IRON_BARS }
    private fun watchSpawns(level: ClientLevel, room: DungeonRoom?) {
        val p = mc.player ?: return
        for (i in spawns.indices.reversed()) {
            val s = spawns[i]; if (!empty(level, s.pos)) { spawns.removeAt(i); continue }
            s.watch.step(p.x, p.y, p.z, s.room === room, tick); if (s.watch.coming) anyComing = true
        }
    }

    private fun clicked(pos: BlockPos) {
        val target = targets[pos] ?: return; val level = mc.level ?: return; val state = level.getBlockState(pos)
        val counts = when (target.kind) {
            ClickEcho.Kind.CHEST -> state.block === Blocks.CHEST && (level.getBlockEntity(pos) as? ChestBlockEntity)?.getOpenNess(1f) == 0f &&
                (!target.locked || target.lever?.let { level.getBlockState(it).let { s -> s.block === Blocks.LEVER && s.getValue(LeverBlock.POWERED) } } == true)
            ClickEcho.Kind.LEVER -> state.block === Blocks.LEVER && !state.getValue(LeverBlock.POWERED) && handPullsLever()
            ClickEcho.Kind.ESSENCE -> state.block is AbstractSkullBlock
        }
        if (counts) echo.click(target.kind, pos.x, pos.y, pos.z, tick)
    }

    private fun handPullsLever(): Boolean {
        val p = mc.player ?: return false
        return !(p.isShiftKeyDown && !(p.mainHandItem.isEmpty && p.offhandItem.isEmpty)) && p.mainHandItem.loreString.none { "Shortbow" in it }
    }

    private fun takesClick(pos: BlockPos) = mc.level?.getBlockState(pos)?.block?.let { Zpew.ACTS.containsMatchIn(BuiltInRegistries.BLOCK.getKey(it).path) } ?: false

    private fun boom(clicked: BlockPos, face: Direction) {
        if (!boomSound || !DungeonUtils.inDungeons) return
        val id = mc.player?.mainHandItem?.itemId; if (id != "SUPERBOOM_TNT" && id != "INFINITE_SUPERBOOM_TNT") return
        val level = mc.level ?: return; val at = clicked.relative(face)
        if (!booms.click(at.x, at.y, at.z, tick) || Sounds.mutesSuperboom()) return
        val pitch = floor(63f * (0.8f + 0.2f * Random.nextFloat())) / 63f
        Sounds.asServer { level.playLocalSound(at.x + 0.5, at.y + 0.5, at.z + 0.5, SoundEvents.GENERIC_EXPLODE.value(), SoundSource.MASTER, 1f, pitch, false) }
    }

    private fun show(c: ClickEcho.Click, level: ClientLevel) {
        val pos = BlockPos(c.x, c.y, c.z)
        when (c.kind) {
            ClickEcho.Kind.CHEST -> { level.blockEvent(pos, Blocks.CHEST, 1, 1); play(level, pos, SoundEvents.CHEST_OPEN, 0.5f, 0.95f) }
            ClickEcho.Kind.LEVER -> {
                level.getBlockState(pos).takeIf { it.block === Blocks.LEVER }?.let { level.setBlock(pos, it.setValue(LeverBlock.POWERED, true), Block.UPDATE_CLIENTS or Block.UPDATE_KNOWN_SHAPE) }
                play(level, pos, SoundEvents.LEVER_CLICK, 0.3f, LEVER_ON)
            }
            ClickEcho.Kind.ESSENCE -> {
                mc.player?.let { level.playLocalSound(it.x, it.y, it.z, SoundEvents.NOTE_BLOCK_PLING.value(), SoundSource.MASTER, 8f, PLING, false) }
                if (!Sounds.mutesJingle()) play(level, pos, SoundEvents.NOTE_BLOCK_HARP.value(), 1f, FIRST_NOTE)
            }
        }
    }

    private fun play(level: ClientLevel, pos: BlockPos, sound: SoundEvent, volume: Float, pitch: Float) =
        level.playLocalSound(pos.x + 0.5, pos.y + 0.5, pos.z + 0.5, sound, SoundSource.BLOCKS, volume, pitch, false)

    private fun takeBack(c: ClickEcho.Click, level: ClientLevel) {
        if (c.kind == ClickEcho.Kind.CHEST) level.blockEvent(BlockPos(c.x, c.y, c.z), Blocks.CHEST, 1, 0)
    }
}
