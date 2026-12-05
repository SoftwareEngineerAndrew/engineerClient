package com.devgineerclient.bossrecorder

import com.devgineerclient.DevgineerClient
import com.devgineerclient.mixin.EntityEventPacketAccessor
import com.devgineerclient.mixin.MoveEntityPacketAccessor
import com.devgineerclient.mixin.RotateHeadPacketAccessor
import com.google.gson.JsonPrimitive
import net.minecraft.core.BlockPos
import net.minecraft.core.Holder
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.network.chat.Component
import net.minecraft.network.protocol.Packet
import net.minecraft.network.protocol.common.ClientboundPingPacket
import net.minecraft.network.protocol.game.ClientboundAddEntityPacket
import net.minecraft.network.protocol.game.ClientboundAnimatePacket
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket
import net.minecraft.network.protocol.game.ClientboundBossEventPacket
import net.minecraft.network.protocol.game.ClientboundBundlePacket
import net.minecraft.network.protocol.game.ClientboundDamageEventPacket
import net.minecraft.network.protocol.game.ClientboundEntityEventPacket
import net.minecraft.network.protocol.game.ClientboundEntityPositionSyncPacket
import net.minecraft.network.protocol.game.ClientboundExplodePacket
import net.minecraft.network.protocol.game.ClientboundHurtAnimationPacket
import net.minecraft.network.protocol.game.ClientboundMoveEntityPacket
import net.minecraft.network.protocol.game.ClientboundRemoveEntitiesPacket
import net.minecraft.network.protocol.game.ClientboundRotateHeadPacket
import net.minecraft.network.protocol.game.ClientboundSectionBlocksUpdatePacket
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket
import net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket
import net.minecraft.network.protocol.game.ClientboundSetHealthPacket
import net.minecraft.network.protocol.game.ClientboundSetPassengersPacket
import net.minecraft.network.protocol.game.ClientboundSetTimePacket
import net.minecraft.network.protocol.game.ClientboundSoundEntityPacket
import net.minecraft.network.protocol.game.ClientboundSoundPacket
import net.minecraft.network.protocol.game.ClientboundSwingAnimationPacket
import net.minecraft.network.protocol.game.ClientboundTeleportEntityPacket
import net.minecraft.network.protocol.game.VecDelta
import net.minecraft.sounds.SoundEvent
import net.minecraft.world.BossEvent
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.EntityTypes
import net.minecraft.world.entity.PositionMoveRotation
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.Vec3
import java.util.Locale
import java.util.Optional
import java.util.UUID

// Boss Recorder packet log: server packets as `net` entries stamped w/ server tick n. Client-tick view lags mobs 3t (interp), chat/blocks 1t -> too coarse for boss hp/hitters, skipped moves, targeting, projectile aim, exact spawn/death ticks.
// Always: boss withers' move/head/spawn/remove/data/damage, boss bar, server `time` (gameTime each second). Focus (in boss, or blood door open until Watcher done): all entities' move/spawn(+vel, owner)/remove/death/damage/hurt/swing/data/passengers, explosions, sounds, block changes, own health, pings.
// tap: called by ConnectionTapMixin on network thread for every packet, before any mod can cancel. Reads tick there; game-thread task queued before vanilla handling -> entity still at previous packet's position.
object BossLog {

    fun tap(packet: Packet<*>, s: BossRecording) {
        val tasks = ArrayList<(BossRecording) -> Unit>(1)
        collect(packet, s, tasks)
        if (tasks.isEmpty()) return
        DevgineerClient.mc.execute {
            DevgineerClient.safely("boss recorder") { if (BossRecorder.current === s) tasks.forEach { it(s) } }
        }
    }

    private fun collect(p: Packet<*>, s: BossRecording, out: MutableList<(BossRecording) -> Unit>, inBundle: Boolean = false) {
        // Tick = top-level ping w/ non-zero id (as Odin). Pings in bundles aren't ticks: Hypixel anticheat sends a pair around each own entity-flag change; counting them ran n 9-18% fast.
        if (p is ClientboundPingPacket && p.id != 0 && !inBundle) s.serverTicks++
        val n = s.serverTicks
        val focus = s.focus
        fun watched(id: Int) = focus || id in s.bossIds
        fun add(entry: String) { out += { it.net(n, entry) } }

        when (p) {
            is ClientboundBundlePacket -> p.subPackets().forEach { collect(it, s, out, inBundle = true) }

            is ClientboundSetTimePacket -> add("\"time\",${p.gameTime()}")
            is ClientboundPingPacket -> if (focus) add(if (inBundle) "\"pg\",${p.id},1" else "\"pg\",${p.id}")

            is ClientboundMoveEntityPacket -> {
                val id = (p as MoveEntityPacketAccessor).ec_getEntityId()
                if (!watched(id)) return
                val pos = p.hasPosition()
                val (dx, dy, dz) = delta(p.positionDelta)
                val rot = if (p.hasRotation()) "${a(p.getYRot())},${a(p.getXRot())}" else "null,null"
                val g = if (p.isOnGround()) 1 else 0
                out += { r ->
                    val e = DevgineerClient.mc.level?.getEntity(id)
                    when {
                        !pos -> r.net(n, "\"m\",$id,null,null,null,$rot,$g")
                        e != null -> { val v = p.positionDelta.decode(e.positionCodec).endPosition(); r.net(n, "\"m\",$id,${b(v.x)},${b(v.y)},${b(v.z)},$rot,$g") }
                        // Not in world yet (add packet still queued): raw delta, 1/4096 blocks.
                        else -> r.net(n, "\"md\",$id,$dx,$dy,$dz,$rot,$g")
                    }
                }
            }
            is ClientboundTeleportEntityPacket -> {
                val id = p.id()
                if (!watched(id)) return
                val change = p.change(); val rel = p.relatives(); val g = if (p.onGround()) 1 else 0
                out += { r ->
                    val e = DevgineerClient.mc.level?.getEntity(id)
                    val abs = if (e != null) PositionMoveRotation.calculateAbsolute(PositionMoveRotation.of(e), change, rel) else change
                    val flag = if (e == null && rel.isNotEmpty()) ",1" else ""
                    r.net(n, "\"tp\",$id,${pmr(abs)},$g$flag")
                }
            }
            // 26.3 sync packets carry no motion (pmr never wrote it).
            is ClientboundEntityPositionSyncPacket -> if (watched(p.id())) add("\"sy\",${p.id()},${pmr(PositionMoveRotation(p.position().endPosition(), Vec3.ZERO, p.yRot(), p.xRot()))},${if (p.onGround()) 1 else 0}")
            is ClientboundRotateHeadPacket -> {
                val id = (p as RotateHeadPacketAccessor).ec_getEntityId()
                if (watched(id)) add("\"h\",$id,${a(p.getYHeadRot())}")
            }
            is ClientboundSetEntityMotionPacket -> if (watched(p.id())) add("\"v\",${p.id()},${v(p.movement().x)},${v(p.movement().y)},${v(p.movement().z)}")

            is ClientboundAddEntityPacket -> {
                if (p.type == EntityTypes.WITHER) s.bossIds += p.id
                if (!(focus || p.type == EntityTypes.WITHER)) return
                val m = p.movement
                val entry = "\"a\",${p.id},${js(BuiltInRegistries.ENTITY_TYPE.getKey(p.type).toString())},${b(p.x)},${b(p.y)},${b(p.z)}," +
                    "${v(m.x)},${v(m.y)},${v(m.z)},${a(p.yRot)},${a(p.xRot)},${a(p.yHeadRot)},${p.data}"
                if (p.type != EntityTypes.PLAYER) { add(entry); return }
                // Players + Hypixel player-shaped NPCs: name from tab list (server fills it before add).
                val uuid = p.uuid
                out += { r -> r.net(n, entry + "," + js(DevgineerClient.mc.connection?.getPlayerInfo(uuid)?.profile?.name ?: "")) }
            }
            is ClientboundRemoveEntitiesPacket -> {
                val ids = p.entityIds.filter { watched(it) }
                p.entityIds.forEach { s.bossIds.remove(it) }
                if (ids.isNotEmpty()) add("\"r\",[${ids.joinToString(",")}]")
            }
            is ClientboundEntityEventPacket -> {
                val id = (p as EntityEventPacketAccessor).ec_getEntityId()
                if (watched(id)) add("\"ev\",$id,${p.eventId}")
            }
            is ClientboundDamageEventPacket -> if (watched(p.entityId())) {
                val at = p.sourcePosition().map { ",${b(it.x)},${b(it.y)},${b(it.z)}" }.orElse("")
                add("\"dmg\",${p.entityId()},${js(p.sourceType().registeredName)},${p.sourceCauseId()},${p.sourceDirectId()}$at")
            }
            is ClientboundHurtAnimationPacket -> if (watched(p.id())) add("\"hurt\",${p.id()},${a(p.yaw())}")
            // 26.3 split swings into own packet + renumbered; logged in 26.2 numbering (0/3 swing main/off, 2 wake, 4/5 crit/magic crit).
            is ClientboundAnimatePacket -> if (watched(p.id)) add("\"an\",${p.id},${p.action + if (p.action == ClientboundAnimatePacket.WAKE_UP) 2 else 3}")
            is ClientboundSwingAnimationPacket -> if (watched(p.entityId())) add("\"an\",${p.entityId()},${if (p.hand() == InteractionHand.MAIN_HAND) 0 else 3}")
            is ClientboundSetEntityDataPacket -> if (watched(p.id())) {
                val vals = p.packedItems().mapNotNull { d -> dataValue(d.value())?.let { "[${d.id()},$it]" } }
                if (vals.isNotEmpty()) add("\"d\",${p.id()},[${vals.joinToString(",")}]")
            }
            is ClientboundSetPassengersPacket -> if (focus) add("\"pas\",${p.vehicle},[${p.passengers.joinToString(",")}]")

            is ClientboundBossEventPacket -> p.dispatch(object : ClientboundBossEventPacket.Handler {
                override fun add(id: UUID, name: Component, progress: Float, color: BossEvent.BossBarColor, overlay: BossEvent.BossBarOverlay, darken: Boolean, music: Boolean, fog: Boolean) =
                    add("\"bb\",\"add\",${js(id.toString())},${js(name.string)},${f(progress)},${js(color.name)}")
                override fun remove(id: UUID) = add("\"bb\",\"remove\",${js(id.toString())}")
                override fun updateProgress(id: UUID, progress: Float) = add("\"bb\",\"progress\",${js(id.toString())},${f(progress)}")
                override fun updateName(id: UUID, name: Component) = add("\"bb\",\"name\",${js(id.toString())},${js(name.string)}")
            })

            is ClientboundExplodePacket -> if (focus) {
                val c = p.center()
                val kb = p.playerKnockback().map { ",${v(it.x)},${v(it.y)},${v(it.z)}" }.orElse("")
                add("\"ex\",${b(c.x)},${b(c.y)},${b(c.z)},${f(p.radius())},${p.blockCount()}$kb")
            }
            is ClientboundSoundPacket -> if (focus && BossRecorder.sounds)
                add("\"snd\",${js(sound(p.sound))},${js(p.source.getName())},${b(p.x)},${b(p.y)},${b(p.z)},${f(p.volume)},${f(p.pitch)}")
            is ClientboundSoundEntityPacket -> if (focus && BossRecorder.sounds)
                add("\"sde\",${js(sound(p.sound))},${p.id},${f(p.volume)},${f(p.pitch)}")
            is ClientboundSetHealthPacket -> if (focus) add("\"hp\",${f(p.health)},${p.food},${f(p.saturation)}")

            is ClientboundBlockUpdatePacket -> if (focus && BossRecorder.blocks) {
                val pos = p.pos; val state = p.blockState
                out += { it.netBlock(n, pos, state) }
            }
            is ClientboundSectionBlocksUpdatePacket -> if (focus && BossRecorder.blocks) {
                val changes = ArrayList<Pair<BlockPos, BlockState>>()
                p.runUpdates { pos, state -> changes += pos.immutable() to state }
                out += { r -> changes.forEach { (pos, state) -> r.netBlock(n, pos, state) } }
            }
        }
    }

    // Keep numbers/flags/names (health lives here); skip items/poses.
    private fun dataValue(v: Any?): String? = when (v) {
        is Boolean -> v.toString()
        is Byte, is Short, is Int, is Long -> v.toString()
        is Float -> if (v.isFinite()) v.toString() else null
        is Double -> if (v.isFinite()) v.toString() else null
        is String -> js(v)
        is Component -> js(v.string)
        is Optional<*> -> if (v.isEmpty) null else (v.get() as? Component)?.let { js(it.string) }
        else -> null
    }

    private fun sound(h: Holder<SoundEvent>): String = h.unwrapKey().map { it.identifier().toString() }.orElseGet { h.value().location().toString() }

    private fun pmr(p: PositionMoveRotation) = "${b(p.position().x)},${b(p.position().y)},${b(p.position().z)},${a(p.yRot())},${a(p.xRot())}"

    // Whole delta in 1/4096 blocks; 26.3 may send steps, each relative to previous.
    private fun delta(d: VecDelta): Triple<Long, Long, Long> = when (d) {
        is VecDelta.Linear -> Triple(d.xa.toLong(), d.ya.toLong(), d.za.toLong())
        is VecDelta.Stepped -> Triple(d.steps.sumOf { it.xa.toLong() }, d.steps.sumOf { it.ya.toLong() }, d.steps.sumOf { it.za.toLong() })
    }

    private fun js(s: String) = JsonPrimitive(s).toString()
    private fun b(v: Double) = String.format(Locale.ROOT, "%.5f", v)
    private fun v(v: Double) = String.format(Locale.ROOT, "%.4f", v)
    private fun a(v: Float) = String.format(Locale.ROOT, "%.1f", v)
    private fun f(v: Float) = if (v.isFinite()) v.toString() else "null"
}
