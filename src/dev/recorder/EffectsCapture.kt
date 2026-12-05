package com.devgineerclient.recorder

import com.devgineerclient.DevgineerClient
import com.devgineerclient.mixin.RecParticleAccessor
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents
import net.minecraft.client.particle.Particle
import net.minecraft.client.resources.sounds.SoundInstance
import net.minecraft.client.sounds.SoundEngine
import net.minecraft.client.sounds.SoundEventListener
import net.minecraft.client.sounds.WeighedSoundEvents
import net.minecraft.core.particles.ParticleOptions
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.resources.Identifier
import net.minecraft.sounds.SoundSource
import net.minecraft.world.entity.Entity
import java.util.IdentityHashMap

// Recorder: sounds/particles client actually played/drew (incl client-predicted, block-break, entity-event, emitter ones never on wire). Lines:
// snd: 1 per SoundEngine.play, written at return; res STARTED|STARTED_SILENTLY|NOT_STARTED (incl early NOT_STARTED listeners never see); listener adds range+subtitle.
// sndstop: each stop (one instance | all matching id/source | all). ptc: 1/tick: req, spawned, emit, opts (see ParticleBuffer).
// All game thread. Sounds -> strings here; particles kept as numbers (1000s/s in boss) -> text on writer thread. Particle buf locked: other-thread spawners can't corrupt.
object EffectsCapture {

    // module's Played Sounds / Spawned Particles settings, pushed by DungeonRecorder
    @Volatile var sounds = true
    @Volatile var particles = true

    private var listening = false

    fun install() {
        // sound manager exists only after CLIENT_STARTED
        ClientLifecycleEvents.CLIENT_STARTED.register { _ -> DevgineerClient.safely("recorder sound listener") { listen() } }
        ClientTickEvents.END_CLIENT_TICK.register { _ ->
            DevgineerClient.safely("recorder effects tick") {
                if (!listening) listen()
                if (Rec.active) flushParticles() else synchronized(lock) { buf.clear() }
            }
        }
    }

    private fun listen() {
        if (listening) return
        // annotated non-null but unset while client builds
        val sm: net.minecraft.client.sounds.SoundManager? = DevgineerClient.mc.soundManager
        if (sm == null) return
        sm.addListener(SoundEventListener { inst, weighed, range -> if (Rec.active && sounds) heard.set(Heard(inst, weighed, range)) })
        listening = true
    }

    private class Heard(val inst: SoundInstance, val weighed: WeighedSoundEvents?, val range: Float)
    private val heard = ThreadLocal<Heard?>()

    @JvmStatic
    // SoundPlayTapMixin @ every RETURN of SoundEngine.play
    fun played(inst: SoundInstance?, result: SoundEngine.PlayResult?) {
        if (!Rec.active || !sounds || inst == null) return
        try {
            val h = heard.get()?.takeIf { it.inst === inst }
            heard.remove()
            val sb = StringBuilder(320)
            sb.append("\"id\":"); idOrNull(sb) { inst.identifier }
            RichJson.member(sb, "file") { val s = inst.sound ?: return@member false; PacketJson.str(sb, s.location.toString()); true }
            RichJson.member(sb, "path") { val s = inst.sound ?: return@member false; PacketJson.str(sb, s.path.toString()); true }
            RichJson.member(sb, "src") { PacketJson.str(sb, inst.source.name); true }
            sb.append(",\"pos\":["); PacketJson.num(sb, inst.x); sb.append(','); PacketJson.num(sb, inst.y); sb.append(','); PacketJson.num(sb, inst.z); sb.append(']')
            // plays returning before resolve() (silent entities, reload, no audio device) have no Sound -> no volume/pitch
            RichJson.member(sb, "vol") { if (inst.sound == null) return@member false; PacketJson.num(sb, inst.volume); true }
            RichJson.member(sb, "pitch") { if (inst.sound == null) return@member false; PacketJson.num(sb, inst.pitch); true }
            RichJson.member(sb, "att") { PacketJson.str(sb, inst.attenuation.name); true }
            sb.append(",\"rel\":").append(inst.isRelative)
            sb.append(",\"loop\":").append(inst.isLooping)
            sb.append(",\"delay\":").append(inst.delay)
            if (h != null) {
                sb.append(",\"range\":"); PacketJson.num(sb, h.range)
                RichJson.member(sb, "sub") { val c = h.weighed?.subtitle ?: return@member false; RichJson.component(sb, c); true }
            }
            sb.append(",\"cls\":"); PacketJson.str(sb, PacketJson.simpleName(inst.javaClass))
            sb.append(",\"res\":"); if (result == null) sb.append("null") else PacketJson.str(sb, result.name)
            Rec.emit("snd", sb.toString())
        } catch (t: Throwable) { fail("snd", t) }
    }

    @JvmStatic
    // lets mixin skip querying engine when off
    fun recordingSounds(): Boolean = Rec.active && sounds

    @JvmStatic
    // SoundPlayTapMixin @ HEAD of stop(SoundInstance), stop(Identifier, SoundSource) (null = any), stopAll
    fun stopped(inst: SoundInstance?, active: Boolean) {
        if (!Rec.active || !sounds) return
        try {
            val sb = StringBuilder(128)
            sb.append("\"what\":\"inst\",\"id\":")
            if (inst == null) sb.append("null") else idOrNull(sb) { inst.identifier }
            if (inst != null) {
                RichJson.member(sb, "src") { PacketJson.str(sb, inst.source.name); true }
                sb.append(",\"cls\":"); PacketJson.str(sb, PacketJson.simpleName(inst.javaClass))
            }
            sb.append(",\"active\":").append(active)
            Rec.emit("sndstop", sb.toString())
        } catch (t: Throwable) { fail("sndstop", t) }
    }

    @JvmStatic
    fun stoppedMatching(id: Identifier?, src: SoundSource?) {
        if (!Rec.active || !sounds) return
        try {
            val sb = StringBuilder(96)
            sb.append("\"what\":\"match\",\"id\":"); if (id == null) sb.append("null") else PacketJson.str(sb, id.toString())
            sb.append(",\"src\":"); if (src == null) sb.append("null") else PacketJson.str(sb, src.name)
            Rec.emit("sndstop", sb.toString())
        } catch (t: Throwable) { fail("sndstop", t) }
    }

    @JvmStatic
    fun stoppedAll() {
        if (!Rec.active || !sounds) return
        try { Rec.emit("sndstop", "\"what\":\"all\"") } catch (t: Throwable) { fail("sndstop", t) }
    }

    private inline fun idOrNull(sb: StringBuilder, id: () -> Identifier?) {
        val v = runCatching(id).getOrNull()
        if (v == null) sb.append("null") else PacketJson.str(sb, v.toString())
    }

    private val lock = Any()
    private val buf = ParticleBuffer { optsJson(it as ParticleOptions) }

    @JvmStatic
    // ParticleTapMixin @ HEAD / requestDone @ RETURN of ClientLevel.doAddParticle; spawned: ParticleEngineTapMixin @ HEAD of ParticleEngine.add;
    // emitter: @ HEAD of both createTrackingEmitter overloads (lifetime -1 = default)
    fun requested(opts: ParticleOptions?, force: Boolean, always: Boolean, x: Double, y: Double, z: Double, dx: Double, dy: Double, dz: Double) {
        if (!Rec.active || !particles || opts == null) return
        try {
            val id = particleId(opts)
            synchronized(lock) { buf.request(id, opts, x, y, z, dx, dy, dz, force, always) }
        } catch (t: Throwable) { fail("ptc", t) }
    }

    @JvmStatic
    fun requestDone() {
        if (!Rec.active || !particles) return
        try { synchronized(lock) { buf.requestDone() } } catch (t: Throwable) { fail("ptc", t) }
    }

    @JvmStatic
    fun spawned(p: Particle?) {
        if (!Rec.active || !particles || p == null) return
        try {
            val a = p as RecParticleAccessor
            synchronized(lock) {
                buf.spawned(particleClass(p.javaClass), a.ec_getX(), a.ec_getY(), a.ec_getZ(), a.ec_getXd(), a.ec_getYd(), a.ec_getZd(), a.ec_getLifetime())
            }
        } catch (t: Throwable) { fail("ptc", t) }
    }

    @JvmStatic
    fun emitter(entity: Entity?, opts: ParticleOptions?, lifetime: Int) {
        if (!Rec.active || !particles || opts == null) return
        try {
            val id = entity?.id ?: -1
            val type = entity?.let { runCatching { BuiltInRegistries.ENTITY_TYPE.getKey(it.type).toString() }.getOrNull() }
            synchronized(lock) { buf.emitter(id, type, opts, lifetime) }
        } catch (t: Throwable) { fail("ptc", t) }
    }

    private fun flushParticles() {
        val snap = synchronized(lock) { buf.take() } ?: return
        Rec.emitLazy("ptc", snap.est, "ptc") { snap.json() }
    }

    // cache: burst of 1000s = 1 registry lookup
    private val particleIds = java.util.concurrent.ConcurrentHashMap<Any, String>()

    private fun particleId(o: ParticleOptions): String = particleIds.getOrPut(o.type) {
        runCatching { BuiltInRegistries.PARTICLE_TYPE.getKey(o.type)?.toString() }.getOrNull() ?: PacketJson.simpleName(o.javaClass)
    }

    private fun optsJson(o: ParticleOptions): String = StringBuilder(64).also { RichJson.particle(it, o) }.toString()

    private val classNames = HashMap<Class<*>, String>()

    private fun particleClass(c: Class<*>): String = classNames.getOrPut(c) { ParticleBuffer.className(c.name) }

    private var failures = 0

    // error line (first few also logged), never throws into game
    private fun fail(what: String, t: Throwable) {
        if (failures++ < 5) DevgineerClient.logger.error("[dc] recorder $what capture failed", t)
        runCatching { Rec.emit("error", "\"p\":${RecorderFiles.q("effects:$what")},\"err\":${RecorderFiles.q(t.toString())}") }
    }
}

// One tick's particles; pure (headless tests). Game thread stores primitives only; Snapshot.json on writer thread. Rows:
// req: [typeId,x,y,z,dx,dy,dz,force,always,o,made] (o = opts index; made = particles added, 0 filtered by option/distance, null never returned)
// spawned: [class,x,y,z,xd,yd,zd,lifetime]; emit: [entityId,entityType,o,lifetime] (-1 default); opts: {type,opts} per distinct (immutable) options instance this tick
class ParticleBuffer(private val optsJson: (Any) -> String) {
    private var reqD = DoubleArray(6 * 64)
    private var reqI = IntArray(REQ_INTS * 64)
    private var nReq = 0
    private var spD = DoubleArray(6 * 64)
    private var spI = IntArray(2 * 64)
    private var nSp = 0
    private val emitRows = ArrayList<Emit>()
    internal class Emit(val id: Int, val type: String?, val o: Int, val lifetime: Int)
    private val strings = ArrayList<String>()
    private val stringIndex = HashMap<String, Int>()
    private val opts = ArrayList<Any>()
    private val optsIndex = IdentityHashMap<Any, Int>()
    private var spawnedCount = 0
    private var openRequest = -1
    private var openRequestSpawnedAt = -1

    fun optsIndex(key: Any): Int = optsIndex.getOrPut(key) { opts += key; opts.size - 1 }

    private fun str(s: String): Int = stringIndex.getOrPut(s) { strings += s; strings.size - 1 }

    fun request(typeId: String, key: Any, x: Double, y: Double, z: Double, dx: Double, dy: Double, dz: Double, force: Boolean, always: Boolean) {
        closeOpen()
        if (nReq * REQ_INTS == reqI.size) { reqI = reqI.copyOf(reqI.size * 2); reqD = reqD.copyOf(reqD.size * 2) }
        val d = nReq * 6
        reqD[d] = x; reqD[d + 1] = y; reqD[d + 2] = z; reqD[d + 3] = dx; reqD[d + 4] = dy; reqD[d + 5] = dz
        val i = nReq * REQ_INTS
        reqI[i] = str(typeId); reqI[i + 1] = (if (force) 1 else 0) or (if (always) 2 else 0); reqI[i + 2] = optsIndex(key); reqI[i + 3] = -1
        openRequest = nReq
        openRequestSpawnedAt = spawnedCount
        nReq++
    }

    fun requestDone() {
        if (openRequest < 0) return
        reqI[openRequest * REQ_INTS + 3] = spawnedCount - openRequestSpawnedAt
        openRequest = -1; openRequestSpawnedAt = -1
    }

    private fun closeOpen() { openRequest = -1; openRequestSpawnedAt = -1 }

    fun spawned(cls: String, x: Double, y: Double, z: Double, xd: Double, yd: Double, zd: Double, lifetime: Int) {
        spawnedCount++
        if (nSp * 2 == spI.size) { spI = spI.copyOf(spI.size * 2); spD = spD.copyOf(spD.size * 2) }
        val d = nSp * 6
        spD[d] = x; spD[d + 1] = y; spD[d + 2] = z; spD[d + 3] = xd; spD[d + 4] = yd; spD[d + 5] = zd
        spI[nSp * 2] = str(cls); spI[nSp * 2 + 1] = lifetime
        nSp++
    }

    fun emitter(entityId: Int, entityType: String?, key: Any, lifetime: Int) {
        emitRows += Emit(entityId, entityType, optsIndex(key), lifetime)
    }

    class Snapshot internal constructor(
        private val reqD: DoubleArray, private val reqI: IntArray, private val nReq: Int,
        private val spD: DoubleArray, private val spI: IntArray, private val nSp: Int,
        private val emits: List<Emit>, private val strings: List<String>, private val opts: List<Any>, private val optsJson: (Any) -> String,
    ) {
        val est: Int get() = 64 + nReq * 160 + nSp * 150 + emits.size * 48 + opts.size * 96

        fun json(): String {
            val sb = StringBuilder(est)
            sb.append("\"opts\":[")
            opts.forEachIndexed { i, o -> if (i > 0) sb.append(','); sb.append(optsJson(o)) }
            sb.append(']')
            if (nReq > 0) {
                sb.append(",\"req\":[")
                for (r in 0 until nReq) {
                    if (r > 0) sb.append(',')
                    val i = r * REQ_INTS
                    sb.append('['); PacketJson.str(sb, strings[reqI[i]])
                    for (k in 0 until 6) { sb.append(','); PacketJson.num(sb, reqD[r * 6 + k]) }
                    val f = reqI[i + 1]
                    sb.append(',').append(f and 1 != 0).append(',').append(f and 2 != 0).append(',').append(reqI[i + 2]).append(',')
                    val made = reqI[i + 3]
                    if (made < 0) sb.append("null") else sb.append(made)
                    sb.append(']')
                }
                sb.append(']')
            }
            if (nSp > 0) {
                sb.append(",\"spawned\":[")
                for (r in 0 until nSp) {
                    if (r > 0) sb.append(',')
                    sb.append('['); PacketJson.str(sb, strings[spI[r * 2]])
                    for (k in 0 until 6) { sb.append(','); PacketJson.num(sb, spD[r * 6 + k]) }
                    sb.append(',').append(spI[r * 2 + 1]).append(']')
                }
                sb.append(']')
            }
            if (emits.isNotEmpty()) {
                sb.append(",\"emit\":[")
                emits.forEachIndexed { i, e ->
                    if (i > 0) sb.append(',')
                    sb.append('[').append(e.id).append(',')
                    if (e.type == null) sb.append("null") else PacketJson.str(sb, e.type)
                    sb.append(',').append(e.o).append(',').append(e.lifetime).append(']')
                }
                sb.append(']')
            }
            return sb.toString()
        }
    }

    // null if nothing happened; starts next tick
    fun take(): Snapshot? {
        closeOpen()
        if (nReq == 0 && nSp == 0 && emitRows.isEmpty()) { clear(); return null }
        val s = Snapshot(reqD.copyOf(nReq * 6), reqI.copyOf(nReq * REQ_INTS), nReq, spD.copyOf(nSp * 6), spI.copyOf(nSp * 2), nSp,
            ArrayList(emitRows), ArrayList(strings), ArrayList(opts), optsJson)
        clear()
        return s
    }

    fun clear() {
        nReq = 0; nSp = 0; emitRows.clear(); strings.clear(); stringIndex.clear()
        opts.clear(); optsIndex.clear(); spawnedCount = 0; openRequest = -1; openRequestSpawnedAt = -1
        if (reqI.size > REQ_INTS * 65536) { reqD = DoubleArray(6 * 64); reqI = IntArray(REQ_INTS * 64) }
        if (spI.size > 2 * 65536) { spD = DoubleArray(6 * 64); spI = IntArray(2 * 64) }
    }

    companion object {
        private const val VANILLA = "net.minecraft.client.particle."
        // per req: type str idx, force|always bits, opts idx, made (-1 never returned)
        private const val REQ_INTS = 4

        // vanilla particle classes w/o package (nested keep $), others full binary name
        fun className(binaryName: String): String = if (binaryName.startsWith(VANILLA)) binaryName.substring(VANILLA.length) else binaryName
    }
}
