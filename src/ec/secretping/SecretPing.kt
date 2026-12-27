package com.engineerclient.secretping

import adm.ec.settings.RenderableSetting.Companion.red
import adm.ec.settings.RenderableSetting.Companion.withDependency
import com.engineerclient.early.EarlyClick
import com.engineerclient.early.Sent
import net.minecraft.world.level.EmptyBlockGetter
import net.minecraft.world.phys.shapes.Shapes
import net.minecraft.world.phys.shapes.VoxelShape
import com.engineerclient.EngineerClient
import com.engineerclient.EngineerClient.mc
import com.engineerclient.dungeon.SecretWaypoints
import com.engineerclient.dungeonpack.pack.secrets.SecretSite
import com.engineerclient.dungeonpack.pack.secrets.SecretSpawn
import com.engineerclient.dungeonpack.pack.secrets.SecretType
import com.engineerclient.misc.Zpew
import com.engineerclient.visual.Sounds
import com.engineerclient.visual.superboom
import adm.ec.settings.impl.BooleanSetting
import adm.ec.events.LevelEvent
import adm.ec.events.MessageEvent
import adm.ec.events.RenderExtractEvent
import adm.ec.events.TickEvent
import adm.ec.events.core.EventPriority
import adm.ec.events.core.on
import adm.ec.events.core.onReceive
import adm.ec.events.core.onSend
import adm.ec.features.Category
import adm.ec.features.Module
import adm.ec.skyblock.DungeonScan
import adm.ec.skyblock.DungeonRoom
import adm.ec.utils.itemId
import adm.ec.utils.loreString
import adm.ec.skyblock.DungeonUtils
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.renderer.blockentity.SkullBlockRenderer
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState
import net.minecraft.client.renderer.blockentity.state.ChestRenderState
import net.minecraft.client.renderer.blockentity.state.SkullBlockRenderState
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.network.protocol.game.ClientboundBlockEventPacket
import net.minecraft.network.protocol.game.ClientboundSoundPacket
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket
import net.minecraft.network.protocol.game.ServerboundUseItemOnPacket
import net.minecraft.sounds.SoundEvent
import net.minecraft.sounds.SoundEvents
import net.minecraft.sounds.SoundSource
import net.minecraft.util.LightCoordsUtil
import net.minecraft.util.Mth
import net.minecraft.world.InteractionHand
import net.minecraft.world.level.block.AbstractSkullBlock
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.LeverBlock
import net.minecraft.world.level.block.SkullBlock
import net.minecraft.world.level.block.entity.BlockEntity
import net.minecraft.world.level.block.entity.BlockEntityTypes
import net.minecraft.world.level.block.entity.ChestBlockEntity
import net.minecraft.world.level.block.entity.EnderChestBlockEntity
import net.minecraft.world.level.block.entity.SkullBlockEntity
import net.minecraft.world.level.block.state.properties.ChestType
import java.lang.invoke.MethodHandle
import java.lang.invoke.MethodHandles
import java.lang.invoke.MethodType
import java.util.Collections
import java.util.IdentityHashMap
import kotlin.math.abs
import kotlin.math.floor
import kotlin.random.Random

object SecretPing : Module(
    name = "Secret Ping",
    category = Category.DUNGEON,
    description = "Secrets show up and answer your clicks before your ping lets them.",
    key = null,
) {
    private val earlySpawns by BooleanSetting("Early Secret Spawns", true, desc = "An ender chest or a skeleton skull where a chest or essence is about to come. You can't click it until the real one is there.")
    private val earlyClicks by BooleanSetting("§cClick Spawns Early", false, desc = "§cBan risk: a click on an early chest or essence is held and lands as it spawns.").red().withDependency { earlySpawns }
    private val earlyPickup by BooleanSetting("Early Item Pickup", true, desc = "Secret items fly to you as Hypixel takes them, not a ping later.")
    private val interact by BooleanSetting("50 Ping Interact", true, desc = "Chests, levers and essence look and sound clicked after 50 ms, whatever your ping.")
    private val boomSound by BooleanSetting("0 Ping Superboom Sound", true, desc = "Superboom TNT booms as you click. Silent if Sounds mutes it.")

    private class Spawn(val room: DungeonRoom, val pos: BlockPos, val watch: SpawnWatch, val look: BlockEntityRenderState, val reach: Int?, val shape: VoxelShape)

    private class Target(val kind: ClickEcho.Kind, val locked: Boolean, val lever: BlockPos?)

    private const val MORT = "[NPC] Mort: Here, I found this map when I first entered the dungeon."
    private const val LOCKED = "That chest is locked!"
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

    // Hypixel places approach secret the tick you're in reach: click sent 1t later lands after it
    private const val TICK_NS = 50_000_000L

    private val early = object : EarlyClick.Spots {
        override fun spots(out: MutableMap<BlockPos, VoxelShape>) {
            if (!SecretPing.enabled || !earlySpawns || !earlyClicks || !DungeonUtils.inClear) return
            val level = mc.level ?: return
            for (s in spawns) if (s.reach != null && s.watch.coming && empty(level, s.pos)) out[s.pos] = s.shape
        }

        override fun sendAt(pos: BlockPos): Long? {
            val level = mc.level ?: return null
            val s = spawns.firstOrNull { it.pos == pos }
            if (s == null || !empty(level, pos)) return 0L
            return Sent.arrived(pos.x, pos.y, pos.z, s.reach ?: return null)?.plus(TICK_NS)
        }
    }

    init {
        EarlyClick.add(early)
        on<LevelEvent.Load> { reset() }

        on<TickEvent.End> {
            tick++
            while (true) show(echo.due(tick) ?: break, level)
            while (true) { val c = echo.over(tick) ?: break; if (echo.unanswered(c)) takeBack(c, level) }
            anyComing = false
            if (!DungeonUtils.inClear) return@on
            val room = DungeonUtils.currentRoom
            if (!Tw.events) {
                if (room !== lastRoom || tick % 10 == 0) EngineerClient.safely("secret ping") { findSecrets() }
            } else if (room !== lastRoom || inputsChanged()) {
                Tw.finds++
                EngineerClient.safely("secret ping") { findSecrets() }
            } else if (Tw.shadow && tick % 10 == 0) {
                // old 10t poll: any room it locates now was missed by the change triggers
                val before = known.size
                EngineerClient.safely("secret ping shadow") { findSecrets() }
                if (known.size != before) {
                    Tw.mismatches++
                    if (Tw.mismatches <= 20) EngineerClient.logger.warn("[TickWave][SecretPingShadow] 10t poll located {} room(s) no trigger fired for", known.size - before)
                }
            }
            lastRoom = room
            if (spawnsStale) {
                spawnsStale = false
                for (i in spawns.indices.reversed()) if (!empty(level, spawns[i].pos)) dropSpawn(spawns[i])
            }
            if (earlySpawns && hasStarted()) watchSpawns(level, room)
        }

        // Spawn spots leave the watch list when their block fills (secret placed) - from block/chunk events, not a
        // getBlockState per spot per tick. A block in a loaded chunk only changes via LevelChunk.setBlockState
        // (BlockUpdateEvent); a chunk arriving with it already there -> ChunkEvent.Load. Same events can complete what
        // located() needs (clay block, room core columns).
        on<adm.ec.events.BlockUpdateEvent>(gate = adm.ec.events.core.GateState.CLEAR) {
            if (!Tw.events) return@on
            if (updated.block === blueClay || old.block === blueClay) worldDirty = true
            val s = spawnAt.get(pos.asLong()) ?: return@on
            if (!emptyState(updated)) dropSpawn(s)
        }
        on<adm.ec.events.ChunkEvent.Load>(gate = adm.ec.events.core.GateState.CLEAR) {
            if (!Tw.events) return@on
            worldDirty = true
            if (spawnAt.isEmpty()) return@on
            val level = mc.level ?: return@on
            val c = chunk ?: return@on
            val cx = c.pos.x; val cz = c.pos.z
            for (i in spawns.indices.reversed()) {
                val s = spawns[i]
                if (s.pos.x shr 4 == cx && s.pos.z shr 4 == cz && !empty(level, s.pos)) dropSpawn(s)
            }
        }

        // block/chunk events above are off outside clear: what changed meanwhile is re-read on return
        adm.ec.events.core.GateState.onOpened { if ((it and adm.ec.events.core.GateState.CLEAR) != 0L) { worldDirty = true; spawnsStale = true } }

        on<RenderExtractEvent> {
            if (!anyComing) return@on
            val level = mc.level ?: return@on
            val camera = context.state.cameraRenderState
            val pose = context.pose
            for (i in spawns.indices) {
                val s = spawns[i]
                if (!s.watch.coming || !empty(level, s.pos)) continue
                s.look.lightCoords = LightCoordsUtil.getLightCoords(level, s.pos)
                pose.pushPose()
                pose.translate(s.pos.x - camera.pos.x, s.pos.y - camera.pos.y, s.pos.z - camera.pos.z)
                mc.blockEntityRenderDispatcher.submit(s.look, pose, context.collector, camera)
                pose.popPose()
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

        on<MessageEvent.Chat>(chat = adm.ec.events.core.ChatKeys.exact(MORT, LOCKED)) {
            if (text == MORT) started = true
            else if (text == LOCKED) echo.refused(ClickEcho.Kind.CHEST)?.let { c -> mc.level?.let { takeBack(c, it) } }
        }
    }

    override fun onDisable() {
        super.onDisable()
        reset()
    }

    private fun reset() {
        known.clear(); spawns.clear(); spawnAt.clear(); targets.clear(); echo.clear(); booms.clear()
        lastRoom = null
        started = false
        anyComing = false
        seenRooms = -1; seenPack = null; worldDirty = true
    }

    // Tick wave: room locating + spawn watch on change events instead of polls (A/B: events off = old 10t / per-tick polls).
    object Tw {
        @JvmField @Volatile var events = true
        // also run the old polls and count what they find that the events missed
        @JvmField @Volatile var shadow = false
        @JvmField var finds = 0L
        @JvmField var mismatches = 0L
        @JvmField var spawnPollsSkipped = 0L
        @JvmField var spawnShadowMismatches = 0L
        @JvmField var spawnsDropped = 0L
    }

    private val spawnAt = it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<Spawn>()
    private var seenRooms = -1
    private var seenPack: Any? = null
    @Volatile private var worldDirty = true
    @Volatile private var spawnsStale = false
    private val blueClay by lazy { Blocks.DYED_TERRACOTTA.pick(net.minecraft.world.item.DyeColor.BLUE) }

    // located() inputs: rooms (data/rotation/clay/tiles -> adm.ec.features.impl.dungeon.map.tile.DungeonRoom.version), rooms pack, loaded blocks (chunk/clay events)
    private fun inputsChanged(): Boolean {
        val v = adm.ec.features.impl.dungeon.map.tile.DungeonRoom.version
        // no pack yet: .pack starts its (async) load; arriving = identity change
        val p = SecretWaypoints.packRef() ?: SecretWaypoints.pack
        val changed = v != seenRooms || p !== seenPack || worldDirty
        seenRooms = v; seenPack = p; worldDirty = false
        return changed
    }

    private fun emptyState(state: net.minecraft.world.level.block.state.BlockState) = state.isAir || state.block === Blocks.IRON_BARS

    private fun dropSpawn(s: Spawn) {
        spawns.remove(s)
        spawnAt.remove(s.pos.asLong())
        Tw.spawnsDropped++
    }

    private fun addSpawn(s: Spawn, level: ClientLevel?) {
        // placed already: never a watch (the old per-tick check dropped it the next tick)
        if (Tw.events && level != null && !empty(level, s.pos)) return
        spawns += s
        spawnAt.put(s.pos.asLong(), s)
    }

    // nothing spawns pre-run; joined mid-run -> run time in tab list
    private fun hasStarted(): Boolean {
        if (!started) started = DungeonUtils.clockRunning
        return started
    }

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
                val shape = if (kind == ClickEcho.Kind.CHEST) CHEST_SHAPE else Shapes.block()
                addSpawn(Spawn(room, pos, SpawnWatch(pos.x, pos.y, pos.z, reach), look(site, at.rot.ordinal, pos) ?: continue, reach, shape), mc.level)
            }
            for (lever in at.levers) targets[at.world(lever.pos)] = Target(ClickEcho.Kind.LEVER, false, null)
        }
    }

    private fun look(site: SecretSite, rot: Int, pos: BlockPos): BlockEntityRenderState? {
        val state = if (site.type == SecretType.CHEST) ChestRenderState().apply {
            type = ChestType.SINGLE
            facing = Direction.byName(site.facings?.get(rot) ?: return null) ?: return null
            material = ChestRenderState.ChestMaterialType.ENDER_CHEST
            blockEntityType = BlockEntityTypes.ENDER_CHEST
        } else SkullBlockRenderState().apply {
            transformation = SkullBlockRenderer.TRANSFORMATIONS.freeTransformations(site.turns?.get(rot) ?: return null)
            skullType = SkullBlock.Types.SKELETON
            renderType = SkullBlockRenderer.getSkullRenderType(SkullBlock.Types.SKELETON, null)
            blockEntityType = BlockEntityTypes.SKULL
        }
        state.blockPos = pos
        ObeCompat.attachDummy(state, site.type == SecretType.CHEST)
        return state
    }

    // optional OBE compat: OBE NPEs on synthetic states w/o BlockEntity -> attach forced-entity dummy
    private object ObeCompat {
        private val setBlockEntity: MethodHandle?
        private val dummyChest: EnderChestBlockEntity?
        private val dummySkull: SkullBlockEntity?

        init {
            var bind: MethodHandle? = null
            var chest: EnderChestBlockEntity? = null
            var skull: SkullBlockEntity? = null
            try {
                val lookup = MethodHandles.publicLookup()
                val stateExt = Class.forName("fr.madu59.obe.client.renderer.blockentity.ext.BlockEntityRenderStateExt")
                val entityExt = Class.forName("fr.madu59.obe.client.renderer.entity.ext.EntityExt")
                bind = lookup.findVirtual(stateExt, "blockEntity", MethodType.methodType(Void.TYPE, BlockEntity::class.java))
                val force = lookup.findVirtual(entityExt, "obe\$forceEntity", MethodType.methodType(Void.TYPE, Boolean::class.javaPrimitiveType))
                val c = EnderChestBlockEntity(BlockPos.ZERO, Blocks.ENDER_CHEST.defaultBlockState())
                val s = SkullBlockEntity(BlockPos.ZERO, Blocks.SKELETON_SKULL.defaultBlockState())
                force.invoke(c, true)
                force.invoke(s, true)
                chest = c
                skull = s
            } catch (_: Throwable) {
            }
            setBlockEntity = bind
            dummyChest = chest
            dummySkull = skull
        }

        fun attachDummy(state: BlockEntityRenderState, isChest: Boolean) {
            val handle = setBlockEntity ?: return
            val dummy = (if (isChest) dummyChest else dummySkull) ?: return
            try {
                handle.invoke(state, dummy)
            } catch (_: Throwable) {
            }
        }
    }

    // pre-spawn placeholder: air or iron bars
    private fun empty(level: ClientLevel, pos: BlockPos): Boolean {
        val state = level.getBlockState(pos)
        return state.isAir || state.block === Blocks.IRON_BARS
    }

    private fun watchSpawns(level: ClientLevel, room: DungeonRoom?) {
        val p = mc.player ?: return
        val events = Tw.events
        for (i in spawns.indices.reversed()) {
            val s = spawns[i]
            if (!events) {
                if (!empty(level, s.pos)) { spawns.removeAt(i); spawnAt.remove(s.pos.asLong()); continue }
            } else {
                Tw.spawnPollsSkipped++
                if (Tw.shadow && !empty(level, s.pos)) {
                    Tw.spawnShadowMismatches++
                    if (Tw.spawnShadowMismatches <= 20) EngineerClient.logger.warn("[TickWave][SecretPingShadow] spawn at {} filled with no block/chunk event", s.pos)
                    spawns.removeAt(i); spawnAt.remove(s.pos.asLong()); continue
                }
            }
            s.watch.step(p.x, p.y, p.z, s.room === room, tick)
            if (s.watch.coming) anyComing = true
        }
    }

    private fun clicked(pos: BlockPos) {
        val target = targets[pos] ?: return
        val level = mc.level ?: return
        val state = level.getBlockState(pos)
        val counts = when (target.kind) {
            ClickEcho.Kind.CHEST -> state.block === Blocks.CHEST && (level.getBlockEntity(pos) as? ChestBlockEntity)?.getOpenNess(1f) == 0f &&
                (!target.locked || target.lever?.let { pulled(level, it) } == true)
            ClickEcho.Kind.LEVER -> state.block === Blocks.LEVER && !state.getValue(LeverBlock.POWERED) && handPullsLever()
            ClickEcho.Kind.ESSENCE -> state.block is AbstractSkullBlock
        }
        if (counts) echo.click(target.kind, pos.x, pos.y, pos.z, tick)
    }

    private fun pulled(level: ClientLevel, lever: BlockPos): Boolean {
        val state = level.getBlockState(lever)
        return state.block === Blocks.LEVER && state.getValue(LeverBlock.POWERED)
    }

    // sneaking w/ item leaves lever unchanged; shortbow shot consumes click
    private fun handPullsLever(): Boolean {
        val p = mc.player ?: return false
        if (p.isShiftKeyDown && !(p.mainHandItem.isEmpty && p.offhandItem.isEmpty)) return false
        return p.mainHandItem.loreString.none { "Shortbow" in it }
    }

    private fun takesClick(pos: BlockPos): Boolean {
        val block = mc.level?.getBlockState(pos)?.block ?: return false
        return Zpew.ACTS.containsMatchIn(BuiltInRegistries.BLOCK.getKey(block).path)
    }

    // explodes in front of clicked face, either button
    private fun boom(clicked: BlockPos, face: Direction) {
        if (!boomSound || !DungeonUtils.inDungeons) return
        val id = mc.player?.mainHandItem?.itemId
        if (id != "SUPERBOOM_TNT" && id != "INFINITE_SUPERBOOM_TNT") return
        val level = mc.level ?: return
        val at = clicked.relative(face)
        if (!booms.click(at.x, at.y, at.z, tick) || Sounds.mutesSuperboom()) return
        val pitch = floor(63f * (0.8f + 0.2f * Random.nextFloat())) / 63f
        Sounds.asServer { level.playLocalSound(at.x + 0.5, at.y + 0.5, at.z + 0.5, SoundEvents.GENERIC_EXPLODE.value(), SoundSource.MASTER, 1f, pitch, false) }
    }

    private fun show(c: ClickEcho.Click, level: ClientLevel) {
        val pos = BlockPos(c.x, c.y, c.z)
        when (c.kind) {
            ClickEcho.Kind.CHEST -> {
                level.blockEvent(pos, Blocks.CHEST, 1, 1)
                play(level, pos, SoundEvents.CHEST_OPEN, 0.5f, 0.95f)
            }
            ClickEcho.Kind.LEVER -> {
                val state = level.getBlockState(pos)
                if (state.block === Blocks.LEVER) level.setBlock(pos, state.setValue(LeverBlock.POWERED, true), Block.UPDATE_CLIENTS or Block.UPDATE_KNOWN_SHAPE)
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

    // server answers every use w/ block -> only chest lid must be shut here
    private fun takeBack(c: ClickEcho.Click, level: ClientLevel) {
        if (c.kind == ClickEcho.Kind.CHEST) level.blockEvent(BlockPos(c.x, c.y, c.z), Blocks.CHEST, 1, 0)
    }
}
