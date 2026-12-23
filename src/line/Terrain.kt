package adm.line

import adm.line.Encoder.raw
import adm.line.Values.json
import adm.line.Values.light
import adm.line.Values.sound
import adm.line.Values.state
import adm.line.Values.xyz
import net.minecraft.core.particles.ParticleTypes
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.network.protocol.game.*

class Chunk(val x: Int, val z: Int, val sections: ByteArray, val heightmaps: Map<String, LongArray>, val entities: List<BlockEntity>, val light: Light) : Event
data class Unchunk(val x: Int, val z: Int) : Event
data class Block(val x: Int, val y: Int, val z: Int, val state: Int) : Event
data class BlockData(val x: Int, val y: Int, val z: Int, val type: String, val nbt: String) : Event
data class BlockEvent(val x: Int, val y: Int, val z: Int, val a: Int, val b: Int, val block: String) : Event
data class Breaking(val id: Int, val x: Int, val y: Int, val z: Int, val progress: Int) : Event
data class Ack(val seq: Int) : Event
data class LevelEvent(val type: Int, val data: Int, val x: Int, val y: Int, val z: Int, val global: Boolean) : Event
data class Explode(val x: Double, val y: Double, val z: Double, val radius: Float, val blocks: Int, val push: DoubleArray?, val particle: String, val sound: String, val blockParticles: String, val loud: Boolean) : Event
data class Transient(val x: Int, val y: Int, val z: Int, val state: Int) : Event
class Biomes(val x: IntArray, val z: IntArray, val data: List<ByteArray>) : Event
class Relight(val x: Int, val z: Int, val light: Light) : Event

interface Terrain : Family {
    override fun handleLevelChunkWithLight(p: ClientboundLevelChunkWithLightPacket) {
        val sections = p.chunkData.getReadBuffer().array()
        raw { chunk(p, sections) }
        if (Rooms.chunk(p.x, p.z, sections, Encoder.write)) {
            MiscLog.chunkBlockEntities(p)
            Encoder.claim()
        }
    }
    override fun handleForgetLevelChunk(p: ClientboundForgetLevelChunkPacket) {
        if (MiscLog.forgetChunk(p)) Encoder.claim() else Encoder.drop()
        raw { Unchunk(p.pos().x(), p.pos().z()) }
    }
    override fun handleBlockUpdate(p: ClientboundBlockUpdatePacket) {
        val pos = p.getPos()
        val st = state(p.getBlockState())
        if (Rooms.on) {
            Blocks.blockUpdate(pos.x, pos.y, pos.z, st, Encoder.write)
            Encoder.claim()
        }
        if ((Rooms.on && Encoder.tap != null) || Encoder.all || adm.kit.Bus.wants(Block::class.java)) {
            Encoder.emit(Block(pos.x, pos.y, pos.z, st))
        }
    }
    override fun handleChunkBlocksUpdate(p: ClientboundSectionBlocksUpdatePacket) {
        if (Rooms.on) {
            Blocks.sectionUpdate(p, Encoder.write)
            Encoder.claim()
        }
        if ((Rooms.on && Encoder.tap != null) || Encoder.all || adm.kit.Bus.wants(Blocks::class.java)) {
            val xyz = ArrayList<Int>()
            val states = ArrayList<Int>()
            p.runUpdates { b, s -> xyz += b.x; xyz += b.y; xyz += b.z; states += state(s) }
            Encoder.emit(Blocks(xyz.toIntArray(), states.toIntArray()))
        }
    }
    override fun handleBlockEntityData(p: ClientboundBlockEntityDataPacket) {
        if (MiscLog.blockEntity(p)) Encoder.claim()
        raw { p.getPos().let { BlockData(it.x, it.y, it.z, BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(p.getType()).toString(), p.getTag().toString()) } }
    }
    override fun handleBlockEvent(p: ClientboundBlockEventPacket) {
        if (MiscLog.blockEvent(p)) Encoder.claim()
        raw { p.getPos().let { BlockEvent(it.x, it.y, it.z, p.getB0(), p.getB1(), BuiltInRegistries.BLOCK.getKey(p.getBlock()).toString()) } }
    }
    override fun handleBlockDestruction(p: ClientboundBlockDestructionPacket) {
        val id = p.getId()
        if (Mates.has(id)) {
            both(id, Mates::mine) { p.getPos().let { Breaking(id, it.x, it.y, it.z, p.getProgress()) } }
            return
        }
        if (Rooms.on) {
            val prog = p.getProgress()
            if (prog in 0..255) {
                val pos = p.getPos()
                Encoder.write(BlockCrack(id, pos.x, pos.y, pos.z, prog))
                Encoder.claim()
            }
        }
        raw { p.getPos().let { Breaking(id, it.x, it.y, it.z, p.getProgress()) } }
    }
    override fun handleBlockChangedAck(p: ClientboundBlockChangedAckPacket) {
        if (MiscLog.ack(p)) Encoder.claim()
        raw { Ack(p.sequence()) }
    }
    override fun handleLevelEvent(p: ClientboundLevelEventPacket) {
        if (SoundLog.levelEvent(p)) Encoder.claim()
        raw { p.getPos().let { LevelEvent(p.getType(), p.getData(), it.x, it.y, it.z, p.isGlobalEvent()) } }
    }
    override fun handleExplosion(p: ClientboundExplodePacket) {
        if (SoundLog.explode(p)) Encoder.claim()
        raw {
            p.center().let { c ->
                Explode(c.x, c.y, c.z, p.radius(), p.blockCount(), p.playerKnockback().map(::xyz).orElse(null),
                    json(ParticleTypes.CODEC, p.explosionParticle()), sound(p.explosionSound()), p.blockParticles().toString(), p.playSound())
            }
        }
    }
    override fun handleAddTransientBlockPacket(p: ClientboundAddTransientBlockPacket) = raw { p.getPos().let { Transient(it.x, it.y, it.z, state(p.getBlockState())) } }
    override fun handleChunksBiomes(p: ClientboundChunksBiomesPacket) = raw { p.chunkBiomeData().let { d -> Biomes(d.map { it.pos().x() }.toIntArray(), d.map { it.pos().z() }.toIntArray(), d.map { it.buffer() }) } }
    override fun handleLightUpdatePacket(p: ClientboundLightUpdatePacket) = raw { Relight(p.x, p.z, light(p.lightData)) }

    private fun chunk(p: ClientboundLevelChunkWithLightPacket, sections: ByteArray): Chunk {
        val d = p.chunkData
        val entities = ArrayList<BlockEntity>()
        d.forEachBlockEntityTag(p.x, p.z) { b, type, tag ->
            entities += BlockEntity(b.x, b.y, b.z, BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(type).toString(), tag.toString())
        }
        return Chunk(p.x, p.z, sections, d.getHeightmaps().mapKeys { it.key.serializedName }, entities, light(p.lightData))
    }
}
