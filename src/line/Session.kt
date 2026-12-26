package adm.line

import adm.line.Encoder.raw
import adm.line.Values.text
import net.minecraft.network.protocol.common.*
import net.minecraft.network.protocol.game.*
import java.util.UUID

data class Tick(val n: Int, val ms: Long) : Event
data class Stick(val id: Int) : Event
data class Rtt(val ms: Long) : Event
data class Time(val game: Long, val clocks: List<String>) : Event
data class Rate(val rate: Float, val frozen: Boolean) : Event
data class Step(val ticks: Int) : Event
data class Bundle(val start: Boolean) : Event
data class Login(val id: Int, val dimension: String, val minY: Int, val mode: String, val hardcore: Boolean, val chunkRadius: Int, val simulation: Int) : Event
data class World(val dimension: String, val minY: Int, val mode: String, val keep: Int) : Event
data class Location(val server: String, val type: String?, val lobby: String?, val mode: String?, val map: String?) : Event
data class Party(val members: List<Member>?) : Event
data class Profile(val uuid: UUID, val actions: Set<String>, val name: String?, val skin: String?, val skinSig: String?, val listed: Boolean, val latency: Int, val mode: String?, val display: Text?, val hat: Boolean, val order: Int) : Event
data class Unprofile(val uuids: List<UUID>) : Event
data class Game(val event: Int, val param: Float) : Event
data class Camera(val id: Int) : Event
data class Options(val view: Int, val info: String) : Event
data class Left(val reason: Text?) : Event

interface Session : Family {
    override fun handleClientTickEnd(p: ServerboundClientTickEndPacket) {
        Mobs.flush()
        Stands.flush()
        Projectiles.flush()
        MenuLog.flush()
        ParticleLog.flush()
        TabLog.flush()
        Blocks.flushTick(Encoder.write)
        Stands.flushTick()
        Stands.flush()
        Displays.flushTick()
        You.tick()
        if (Rooms.on) {
            RunManifest.recordClientTick()
            Encoder.onClientTickEnd()
        }
        val n = ++Encoder.tick
        Encoder.claim()
        if (Encoder.tap != null || Encoder.all || adm.kit.Bus.wants(Tick::class.java)) Encoder.emit(Tick(n, System.currentTimeMillis()))
    }
    override fun handlePing(p: ClientboundPingPacket) {
        if (Rooms.on) {
            Encoder.emitTs()
            RunManifest.recordServerTick()
        }
        if (MiscLog.ping(p)) Encoder.claim()
        raw { Stick(p.getId()) }
    }
    override fun handlePong(p: ServerboundPongPacket) {
        if (MiscLog.pong(p)) Encoder.claim() else Encoder.drop()
    }
    override fun handleBundlePacket(p: ClientboundBundlePacket) {
        Encoder.claim()
        val inDungeon = Rooms.on
        if (inDungeon) {
            Encoder.emitTs()
            Encoder.write(SessBstart)
        }
        raw { Bundle(true) }
        for (s in p.subPackets()) Encoder.told(s)
        if (inDungeon && Rooms.on) Encoder.write(SessBend)
        raw { Bundle(false) }
    }
    override fun handleSetTime(p: ClientboundSetTimePacket) {
        if (MiscLog.setTime(p)) Encoder.claim()
        raw { Time(p.gameTime(), p.clockUpdates().map { (k, v) -> "${Values.key(k)} ${v.totalTicks()} ${v.partialTick()} ${v.rate()}" }) }
    }
    override fun handleTickingState(p: ClientboundTickingStatePacket) = raw { Rate(p.tickRate(), p.isFrozen()) }
    override fun handleTickingStep(p: ClientboundTickingStepPacket) = raw { Step(p.tickSteps()) }
    override fun handleLogin(p: ClientboundLoginPacket) {
        if (Encoder.live) Values.registries = Encoder.mc.connection?.registryAccess()
        You.entityId = p.playerId()
        val s = p.commonPlayerSpawnInfo()
        val minY = s.dimensionType().value().minY()
        raw { Login(p.playerId(), s.dimension().identifier().toString(), minY, s.gameType().name, p.hardcore(), p.chunkRadius(), p.simulationDistance()) }
        Blocks.away(Encoder.write)
        Rooms.reset(minY)
        Mates.away()
        Mobs.away()
        Projectiles.away()
        Stands.away()
        Displays.away()
        MiscEntities.away()
        MenuLog.away()
        ParticleLog.away()
        TabLog.away()
    }
    override fun handleRespawn(p: ClientboundRespawnPacket) {
        val s = p.commonPlayerSpawnInfo()
        val minY = s.dimensionType().value().minY()
        raw { World(s.dimension().identifier().toString(), minY, s.gameType().name, p.dataToKeep().toInt()) }
        Blocks.away(Encoder.write)
        Rooms.reset(minY)
        Mates.away()
        Mobs.away()
        Projectiles.away()
        Stands.away()
        Displays.away()
        MiscEntities.away()
        MenuLog.away()
        ParticleLog.away()
        TabLog.away()
    }
    override fun handlePlayerInfoUpdate(p: ClientboundPlayerInfoUpdatePacket) {
        RunManifest.onPlayerInfo(p)
        if (TabLog.update(p)) Encoder.claim()
        val a = p.actions().map { it.name }.toSet()
        for (e in p.entries()) raw { profile(e, a) }
    }
    override fun handlePlayerInfoRemove(p: ClientboundPlayerInfoRemovePacket) {
        if (TabLog.remove(p)) Encoder.claim()
        raw { Unprofile(p.profileIds()) }
    }
    override fun handleGameEvent(p: ClientboundGameEventPacket) = raw { Game(Peek.id(p.getEvent()), p.getParam()) }
    override fun handleSetCamera(p: ClientboundSetCameraPacket) = raw { Camera(Peek.id(p)) }
    override fun handleDisconnect(p: ClientboundDisconnectPacket) {
        Core.reset()
        raw { Left(text(p.reason())) }
    }
    override fun handleClientInformation(p: ServerboundClientInformationPacket) = p.information().let { raw { Options(it.viewDistance(), it.toString()) } }

    private fun profile(e: ClientboundPlayerInfoUpdatePacket.Entry, a: Set<String>): Profile {
        val g = e.profile()
        val t = g?.properties()?.get("textures")?.firstOrNull()
        return Profile(e.profileId(), a, g?.name(), t?.value(), t?.signature(), e.listed(), e.latency(), e.gameMode().name,
            e.displayName()?.let(::text), e.showHat(), e.listOrder())
    }

    companion object {
        fun hypixel(e: Event) {
            if (e is Location) {
                if (Rooms.on) { Mobs.flush(); Stands.flush(); Blocks.flushTick(Encoder.write); MenuLog.flush(); ParticleLog.flush(); TabLog.flush() }
                Rooms.on = e.mode == "dungeon"
                You.restart()
                Encoder.write(SessionLocation(e.server, e.type, e.lobby, e.mode, e.map))
            }
            if (Encoder.all || adm.kit.Bus.wants(e.javaClass)) Encoder.emit(e)
        }
    }
}
