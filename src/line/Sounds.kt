package adm.line

import adm.line.Encoder.raw
import adm.line.Values.json
import adm.line.Values.key
import adm.line.Values.sound
import net.minecraft.core.particles.ParticleTypes
import net.minecraft.network.protocol.common.*
import net.minecraft.network.protocol.game.*

data class Sound(val sound: String, val source: String, val x: Double, val y: Double, val z: Double, val volume: Float, val pitch: Float, val seed: Long) : Event
data class EntSound(val sound: String, val source: String, val id: Int, val volume: Float, val pitch: Float, val seed: Long) : Event
data class StopSound(val sound: String?, val source: String?) : Event
data class Particle(val particle: String, val x: Double, val y: Double, val z: Double, val dx: Float, val dy: Float, val dz: Float, val sx: Float, val sy: Float, val sz: Float, val count: Int, val force: Boolean, val always: Boolean, val alt: Boolean) : Event
class MapData(val id: Int, val scale: Int, val locked: Boolean, val decorations: String?, val x: Int, val y: Int, val w: Int, val h: Int, val colors: ByteArray?) : Event
data class Waypoint(val op: String, val waypoint: String) : Event
data class Effects(val ids: List<String>) : Event

interface Sounds : Family {
    override fun handleSoundEvent(p: ClientboundSoundPacket) {
        if (SoundLog.sound(p)) Encoder.claim()
        raw { Sound(sound(p.getSound()), p.getSource().name, p.getX(), p.getY(), p.getZ(), p.getVolume(), p.getPitch(), p.getSeed()) }
    }
    override fun handleSoundEntityEvent(p: ClientboundSoundEntityPacket) = raw { EntSound(sound(p.getSound()), p.getSource().name, p.getId(), p.getVolume(), p.getPitch(), p.getSeed()) }
    override fun handleStopSoundEvent(p: ClientboundStopSoundPacket) = raw { StopSound(p.getName()?.toString(), p.getSource()?.name) }
    override fun handleParticleEvent(p: ClientboundLevelParticlesPacket) {
        when (ParticleLog.particle(p)) {
            1 -> Encoder.claim()
            2 -> Encoder.drop()
        }
        raw {
            Particle(json(ParticleTypes.CODEC, p.particle()), p.x(), p.y(), p.z(), p.xDist(), p.yDist(), p.zDist(),
                p.xMaxSpeed(), p.yMaxSpeed(), p.zMaxSpeed(), p.count(), p.overrideLimiter(), p.alwaysShow(), p.randomizationType().isAlternative())
        }
    }
    override fun handleMapItemData(p: ClientboundMapItemDataPacket) {
        if (MiscLog.mapData(p)) Encoder.claim()
        raw {
            val c = p.colorPatch().orElse(null)
            val d = p.decorations().map { l -> l.joinToString(";") { "${key(it.type())} ${it.x()} ${it.y()} ${it.rot()} ${it.name().map { n -> n.string }.orElse("")}" } }
            MapData(p.mapId().id(), p.scale().toInt(), p.locked(), d.orElse(null), c?.startX() ?: 0, c?.startY() ?: 0, c?.width() ?: 0, c?.height() ?: 0, c?.mapColors())
        }
    }
    override fun handleWaypoint(p: ClientboundTrackedWaypointPacket) = raw {
        val op: Any = p.operation()
        Waypoint(op.toString(), p.waypoint().toString())
    }
    override fun handlePostEffects(p: ClientboundPostEffectsPacket) = raw { Effects(p.postEffects().map { e -> e.toString() }) }
}
