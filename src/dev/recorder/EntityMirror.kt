package com.devgineerclient.recorder

import com.devgineerclient.mixin.MoveEntityPacketAccessor
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.network.protocol.Packet
import net.minecraft.network.protocol.game.ClientboundAddEntityPacket
import net.minecraft.network.protocol.game.ClientboundEntityPositionSyncPacket
import net.minecraft.network.protocol.game.ClientboundLoginPacket
import net.minecraft.network.protocol.game.ClientboundMoveEntityPacket
import net.minecraft.network.protocol.game.ClientboundRemoveEntitiesPacket
import net.minecraft.network.protocol.game.ClientboundRespawnPacket
import net.minecraft.network.protocol.game.ClientboundRotateHeadPacket
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket
import net.minecraft.network.protocol.game.ClientboundTeleportEntityPacket
import net.minecraft.network.protocol.game.VecDeltaCodec
import net.minecraft.world.entity.Relative
import net.minecraft.world.phys.Vec3
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue

// Mirrors client position codecs on network thread in packet order so each relative-move line can state true position. move_entity = delta (1/4096 block) vs per-entity codec base, moved by add_entity, position sync, positioned moves; entity's own base unusable (game thread applies later, may be ahead/behind).
// Updated exactly as ClientPacketListener (checked vs MC 26.1: teleport_entity leaves base alone -> relative tp only marks abs pending; EntityCapture emove holds landing). Also tracks type per id so set_entity_data lines (type-specific indices) are labelled.
// Maps network-thread only; game thread only via seed / packetSpawned (concurrent).
object EntityMirror {

    private val codecs = HashMap<Int, VecDeltaCodec>()
    private val types = HashMap<Int, String>()

    // Ids from add_entity not yet seen loaded by game -> EntityCapture "src".
    val packetSpawned: MutableSet<Int> = ConcurrentHashMap.newKeySet()

    // Base + type from game thread (keyframes) for entities spawned before recording; queued, fills only unknown ids.
    class Seed(val id: Int, val type: String, val x: Double, val y: Double, val z: Double)

    private val seeds = ConcurrentLinkedQueue<Seed>()

    fun seed(s: Seed) { seeds.add(s) }

    internal fun reset() {
        codecs.clear(); types.clear(); packetSpawned.clear(); seeds.clear()
    }

    // Members appended to p's packet line (no leading comma), or null. Network thread, packet order; also called for packets filtered from file so mirror never misses a step.
    fun annotate(p: Packet<*>): String? {
        drainSeeds()
        return when (p) {
            is ClientboundLoginPacket, is ClientboundRespawnPacket -> { reset(); null }
            is ClientboundAddEntityPacket -> { added(p.id, BuiltInRegistries.ENTITY_TYPE.getKey(p.type).toString(), p.x, p.y, p.z); null }
            is ClientboundEntityPositionSyncPacket -> sync(p.id(), p.position().endPosition())
            is ClientboundMoveEntityPacket -> move((p as MoveEntityPacketAccessor).ec_getEntityId(), p)
            is ClientboundRotateHeadPacket -> rotateHead(p)
            is ClientboundRemoveEntitiesPacket -> { val ids = p.entityIds; for (i in 0 until ids.size) removed(ids.getInt(i)); null }
            is ClientboundSetEntityDataPacket -> "\"etype\":" + RecorderFiles.q(types[p.id()])
            is ClientboundTeleportEntityPacket -> teleport(p)
            else -> null
        }
    }

    internal fun added(id: Int, type: String, x: Double, y: Double, z: Double) {
        codecs[id] = VecDeltaCodec().also { it.setBase(Vec3(x, y, z)) }
        types[id] = type
        packetSpawned.add(id)
    }

    internal fun removed(id: Int) {
        codecs.remove(id); types.remove(id)
    }

    internal fun sync(id: Int, pos: Vec3): String {
        codecs.getOrPut(id) { VecDeltaCodec() }.setBase(pos)
        return abs(pos)
    }

    // = ClientPacketListener.handleMoveEntity: decode vs base, result becomes base.
    internal fun move(id: Int, p: ClientboundMoveEntityPacket): String? {
        val sb = StringBuilder(64)
        if (p.hasPosition()) {
            val c = codecs[id]
            if (c == null) sb.append("\"abs\":null,\"why\":\"no base\"")
            else {
                val v = p.positionDelta.decode(c).endPosition()
                c.setBase(v)
                sb.append(abs(v))
            }
        }
        if (p.hasRotation()) {
            if (sb.isNotEmpty()) sb.append(',')
            sb.append("\"deg\":["); PacketJson.num(sb, p.yRot); sb.append(','); PacketJson.num(sb, p.xRot); sb.append(']')
        }
        return if (sb.isEmpty()) null else sb.toString()
    }

    // head yaw = byte * 360/256, as game applies.
    internal fun rotateHead(p: ClientboundRotateHeadPacket): String =
        StringBuilder(24).append("\"deg\":[").also { PacketJson.num(it, p.yHeadRot) }.append(']').toString()

    // Base unchanged (26.1); absolute tp states dest, relative one resolved by emove.
    private fun teleport(p: ClientboundTeleportEntityPacket): String {
        val r = p.relatives()
        return if (Relative.X in r || Relative.Y in r || Relative.Z in r) "\"absPending\":true" else abs(p.change().position())
    }

    private fun drainSeeds() {
        while (true) {
            val s = seeds.poll() ?: return
            // network thread may already be past keyframe's tick for this entity: never overwrite
            if (s.id !in codecs) codecs[s.id] = VecDeltaCodec().also { it.setBase(Vec3(s.x, s.y, s.z)) }
            types.putIfAbsent(s.id, s.type)
        }
    }

    private fun abs(v: Vec3): String {
        val sb = StringBuilder(64).append("\"abs\":[")
        PacketJson.num(sb, v.x); sb.append(','); PacketJson.num(sb, v.y); sb.append(','); PacketJson.num(sb, v.z)
        return sb.append(']').toString()
    }
}
