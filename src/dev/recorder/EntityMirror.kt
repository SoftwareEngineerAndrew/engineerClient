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

// move_entity deltas are against a per-entity codec base that the game thread applies later, so this mirrors
// ClientPacketListener's base updates on the network thread in packet order (26.1: teleport_entity leaves the base alone).
// The maps are network-thread only; the game thread reaches in only through [seed] and [packetSpawned].
object EntityMirror {

    private val codecs = HashMap<Int, VecDeltaCodec>()
    private val types = HashMap<Int, String>()

    val packetSpawned: MutableSet<Int> = ConcurrentHashMap.newKeySet()

    // For entities spawned before the recording.
    class Seed(val id: Int, val type: String, val x: Double, val y: Double, val z: Double)

    private val seeds = ConcurrentLinkedQueue<Seed>()

    fun seed(s: Seed) { seeds.add(s) }

    internal fun reset() {
        codecs.clear(); types.clear(); packetSpawned.clear(); seeds.clear()
    }

    // Also called for packets filtered out of the file, so the mirror never misses a step.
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

    // As ClientPacketListener.handleMoveEntity: the decoded position becomes the new base.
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

    internal fun rotateHead(p: ClientboundRotateHeadPacket): String =
        StringBuilder(24).append("\"deg\":[").also { PacketJson.num(it, p.yHeadRot) }.append(']').toString()

    // An absolute teleport says where to; a relative one is resolved by emove.
    private fun teleport(p: ClientboundTeleportEntityPacket): String {
        val r = p.relatives()
        return if (Relative.X in r || Relative.Y in r || Relative.Z in r) "\"absPending\":true" else abs(p.change().position())
    }

    private fun drainSeeds() {
        while (true) {
            val s = seeds.poll() ?: return
            // The network thread may already be past the keyframe's tick for this entity: never overwrite.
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
