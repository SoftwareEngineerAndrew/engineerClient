package adm.line

import net.minecraft.core.BlockPos
import net.minecraft.core.Holder
import net.minecraft.core.particles.ParticleTypes
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.network.protocol.Packet
import net.minecraft.network.protocol.game.ClientboundExplodePacket
import net.minecraft.network.protocol.game.ClientboundLevelEventPacket
import net.minecraft.network.protocol.game.ClientboundSoundPacket
import net.minecraft.resources.Identifier
import net.minecraft.sounds.SoundEvent
import net.minecraft.sounds.SoundEvents
import net.minecraft.sounds.SoundSource
import net.minecraft.util.random.WeightedList
import net.minecraft.world.phys.Vec3
import java.util.Optional

// Stateful 100%-lossless encoder and lockstep Reader for sounds, level events, and explosions:
//   - ClientboundSoundPacket: per-run (sound, source, volume) interning, 1/63 pitch quantization,
//     delta position from YouAt (or previous sound / exact player pos). Drops synthetic proxy RNG seed (0L).
//   - ClientboundLevelEventPacket: packed delta for block break/destroy events (2019/2020, data 0..7),
//     full event line for all other level events.
//   - ClientboundExplodePacket: compact center-only line for standard empty explosions.
object SoundLog {
    var stats: HashMap<String, Int>? = null
    // Verification tap for SoundCheck (null during ADM_TIME / live play -> zero overhead).
    var rawTap: ((Packet<*>) -> Unit)? = null

    data class Def(
        val id: Int,
        val direct: String?,
        val source: Int,
        val vol: Float,
        val holder: Holder<SoundEvent>,
        val soundSource: SoundSource,
    )

    private class DefKey(val id: Int, val direct: String?, val source: Int, val volBits: Int) {
        private val h = ((id * 31 + (direct?.hashCode() ?: 0)) * 31 + source) * 31 + volBits
        override fun hashCode() = h
        override fun equals(other: Any?) =
            other is DefKey && id == other.id && source == other.source && volBits == other.volBits && direct == other.direct
    }

    private val write = Encoder.write

    private val defs = ArrayList<Def>()
    private val defMap = HashMap<DefKey, Int>()
    private var youX8 = 0
    private var youY8 = 0
    private var youZ8 = 0
    private var prevX8 = 0
    private var prevY8 = 0
    private var prevZ8 = 0
    private var hasPrevPos = false
    private var prevEvX = 0
    private var prevEvY = 0
    private var prevEvZ = 0

    private fun to8(v: Double): Int = Math.round(v * 8.0).toInt()

    fun reset() {
        defs.clear()
        defMap.clear()
        youX8 = 0
        youY8 = 0
        youZ8 = 0
        prevX8 = 0
        prevY8 = 0
        prevZ8 = 0
        hasPrevPos = false
        prevEvX = 0
        prevEvY = 0
        prevEvZ = 0
    }

    internal fun youAt(x: Double, y: Double, z: Double) {
        youX8 = to8(x)
        youY8 = to8(y)
        youZ8 = to8(z)
    }

    internal fun resolveDef(id: Int, direct: String?, source: Int, vol: Float): Def {
        val holder: Holder<SoundEvent> = if (id >= 0) {
            BuiltInRegistries.SOUND_EVENT.get(id).orElseThrow { IllegalStateException("unknown sound id $id") }
        } else {
            Holder.direct(SoundEvent.createVariableRangeEvent(Identifier.parse(direct!!)))
        }
        return Def(id, direct, source, vol, holder, SoundSource.entries[source])
    }

    fun define(id: Int, direct: String?, source: Int, vol: Float) {
        val k = DefKey(id, direct, source, vol.toRawBits())
        if (k !in defMap) {
            defMap[k] = defs.size
            defs += resolveDef(id, direct, source, vol)
        }
    }

    fun def(idx: Int): Def = defs[idx]

    fun sound(p: ClientboundSoundPacket): Boolean {
        if (!Rooms.on) return false
        val h = p.getSound()
        val regId: Int
        val direct: String?
        if (h.kind() == Holder.Kind.REFERENCE) {
            val id = BuiltInRegistries.SOUND_EVENT.getId(h.value())
            if (id < 0 || BuiltInRegistries.SOUND_EVENT.get(id).orElse(null) != h) return false
            regId = id
            direct = null
        } else {
            val se = h.value()
            if (se.fixedRange().isPresent) return false
            regId = -1
            direct = se.location().toString()
        }
        val source = p.getSource().ordinal
        val vol = p.getVolume()
        val x8 = Math.round(p.getX() * 8.0).toInt()
        val y8 = Math.round(p.getY() * 8.0).toInt()
        val z8 = Math.round(p.getZ() * 8.0).toInt()
        if ((x8.toFloat() / 8.0f).toDouble().toRawBits() != p.getX().toRawBits() ||
            (y8.toFloat() / 8.0f).toDouble().toRawBits() != p.getY().toRawBits() ||
            (z8.toFloat() / 8.0f).toDouble().toRawBits() != p.getZ().toRawBits()
        ) return false

        rawTap?.invoke(p)

        val key = DefKey(regId, direct, source, vol.toRawBits())
        val defIdx = defMap[key] ?: defs.size.also { idx ->
            defMap[key] = idx
            defs += Def(regId, direct, source, vol, h, p.getSource())
            write(SoundDef(regId, direct, source, vol))
            stats?.merge("sounds: def", 1, Int::plus)
        }

        val pitch = p.getPitch()
        val k = Math.round(pitch * 63.0f)
        if (k in 0..254 && (k / 63.0f).toRawBits() == pitch.toRawBits()) {
            when {
                x8 == youX8 && y8 == youY8 && z8 == youZ8 -> {
                    write(SoundYou(defIdx, k))
                    stats?.merge("sounds: you", 1, Int::plus)
                }
                hasPrevPos && x8 == prevX8 && y8 == prevY8 && z8 == prevZ8 -> {
                    write(SoundSame(defIdx, k))
                    stats?.merge("sounds: same", 1, Int::plus)
                }
                else -> {
                    write(SoundAt(defIdx, k, x8 - youX8, y8 - youY8, z8 - youZ8))
                    stats?.merge("sounds: at", 1, Int::plus)
                }
            }
        } else {
            write(SoundRaw(defIdx, pitch, x8, y8, z8))
            stats?.merge("sounds: raw", 1, Int::plus)
        }
        prevX8 = x8
        prevY8 = y8
        prevZ8 = z8
        hasPrevPos = true
        write(SoundSeed(p.getSeed()))
        return true
    }

    fun levelEvent(p: ClientboundLevelEventPacket): Boolean {
        if (!Rooms.on) return false
        val type = p.getType()
        val data = p.getData()
        val pos = p.getPos()
        val global = p.isGlobalEvent()
        if (!global && (type == 2019 || type == 2020) && data in 0..7) {
            rawTap?.invoke(p)
            val packed = ((if (type == 2020) 1 else 0) shl 3) or data
            write(LevelBreak(packed, pos.x - prevEvX, pos.y - prevEvY, pos.z - prevEvZ))
            prevEvX = pos.x
            prevEvY = pos.y
            prevEvZ = pos.z
            stats?.merge("sounds: level.break", 1, Int::plus)
            return true
        }
        if (type < 0) return false
        rawTap?.invoke(p)
        write(LevelEv(type, data, pos.x, pos.y, pos.z, if (global) 1 else 0))
        prevEvX = pos.x
        prevEvY = pos.y
        prevEvZ = pos.z
        stats?.merge("sounds: level.ev", 1, Int::plus)
        return true
    }

    fun explode(p: ClientboundExplodePacket): Boolean {
        if (!Rooms.on) return false
        if (p.radius().toRawBits() != 0 ||
            p.blockCount() != 0 ||
            p.playerKnockback().isPresent ||
            p.explosionParticle() != ParticleTypes.EXPLOSION ||
            p.explosionSound().kind() != Holder.Kind.REFERENCE ||
            p.explosionSound().registeredName != "minecraft:entity.generic.explode" ||
            !p.blockParticles().isEmpty() ||
            !p.playSound()
        ) return false
        rawTap?.invoke(p)
        val c = p.center()
        write(ExplodeAt(c.x, c.y, c.z))
        stats?.merge("sounds: explode", 1, Int::plus)
        return true
    }

    // Lockstep decoder mirroring SoundLog's state machine to reconstruct exact MC sound/level/explode packets.
    class Reader {
        private val defs = ArrayList<Def>()
        private val youPos = YouPosTracker()
        private val youTmp = DoubleArray(3)
        private var youX8 = 0
        private var youY8 = 0
        private var youZ8 = 0
        private var prevX8 = 0
        private var prevY8 = 0
        private var prevZ8 = 0
        private var prevEvX = 0
        private var prevEvY = 0
        private var prevEvZ = 0

        fun reset() {
            defs.clear()
            youPos.reset()
            youX8 = 0
            youY8 = 0
            youZ8 = 0
            prevX8 = 0
            prevY8 = 0
            prevZ8 = 0
            prevEvX = 0
            prevEvY = 0
            prevEvZ = 0
        }

        private fun emitSound(defIdx: Int, pitch: Float, x8: Int, y8: Int, z8: Int, out: MutableList<Packet<*>>) {
            val d = defs[defIdx]
            prevX8 = x8
            prevY8 = y8
            prevZ8 = z8
            out += ClientboundSoundPacket(d.holder, d.soundSource, x8 / 8.0, y8 / 8.0, z8 / 8.0, d.vol, pitch, 0L)
        }

        fun expand(l: Line, out: MutableList<Packet<*>>): Boolean {
            when (l) {
                is YouAt -> {
                    youPos.setAbs(l.x, l.y, l.z)
                    youX8 = to8(l.x)
                    youY8 = to8(l.y)
                    youZ8 = to8(l.z)
                }
                is YouAtg -> {
                    youPos.decode(true, l.r, youTmp)
                    youX8 = to8(youPos.x1)
                    youY8 = to8(youPos.y1)
                    youZ8 = to8(youPos.z1)
                }
                is YouAta -> {
                    youPos.decode(false, l.r, youTmp)
                    youX8 = to8(youPos.x1)
                    youY8 = to8(youPos.y1)
                    youZ8 = to8(youPos.z1)
                }
                is SoundDef -> defs += resolveDef(l.id, l.direct, l.source, l.vol)
                is SoundYou -> emitSound(l.def, l.pitch / 63.0f, youX8, youY8, youZ8, out)
                is SoundSame -> emitSound(l.def, l.pitch / 63.0f, prevX8, prevY8, prevZ8, out)
                is SoundAt -> emitSound(l.def, l.pitch / 63.0f, youX8 + l.dx, youY8 + l.dy, youZ8 + l.dz, out)
                is SoundRaw -> emitSound(l.def, l.pitch, l.x8, l.y8, l.z8, out)
                is LevelBreak -> {
                    val type = if ((l.packed and 8) != 0) 2020 else 2019
                    val data = l.packed and 7
                    val x = prevEvX + l.dx
                    val y = prevEvY + l.dy
                    val z = prevEvZ + l.dz
                    prevEvX = x
                    prevEvY = y
                    prevEvZ = z
                    out += ClientboundLevelEventPacket(type, BlockPos(x, y, z), data, false)
                }
                is LevelEv -> {
                    prevEvX = l.x
                    prevEvY = l.y
                    prevEvZ = l.z
                    out += ClientboundLevelEventPacket(l.type, BlockPos(l.x, l.y, l.z), l.data, l.global != 0)
                }
                is ExplodeAt -> {
                    out += ClientboundExplodePacket(
                        Vec3(l.x, l.y, l.z),
                        0f,
                        0,
                        Optional.empty(),
                        ParticleTypes.EXPLOSION,
                        SoundEvents.GENERIC_EXPLODE,
                        WeightedList.of(),
                        true,
                    )
                }
                else -> return false
            }
            return true
        }
    }
}
