package com.devgineerclient.recorder

import com.devgineerclient.DevgineerClient
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.SharedConstants
import net.minecraft.client.multiplayer.ClientPacketListener
import net.minecraft.network.PacketListener

// session opens at login packet (network thread, before WireTap.tap writes it) -> first packets + cached login/config included.
// Pending (`.pending-` dir) until Odin says place is wanted; deleted if never. Ends: reconfig/new login, leave world, close, module off.
// Respawn (Hypixel server switch) doesn't end it: follows lobby -> run. Confirmed + respawn into unwanted place (hub/island) -> ends "left".
// Session keeps its PacketListener: prev world's late disconnect (game thread) must not end new one.
object RecorderLifecycle {

    private val lock = Any()

    // null = unknown -> any disconnect ends it
    @Volatile private var owner: PacketListener? = null
    @Volatile private var confirmed = false
    @Volatile private var startedTick = 0
    @Volatile private var lastRespawnTick = -1
    @Volatile private var confirmedTick = 0

    // 1 min w/o Odin recognising wanted place -> drop
    private const val GIVE_UP_TICKS = 20 * 60
    // after server switch Odin briefly still reports old area
    private const val SETTLE_TICKS = 200

    // via: login/respawn (network thread), join/enable (game thread). Ends open session, replays cache. null if module off
    fun beginWorld(via: String, owner: PacketListener?, selfId: Int): RecorderSession? = synchronized(lock) {
        if (!DungeonRecorder.enabled) return null
        endLocked("replaced")
        DungeonRecorder.pushConfig()
        val onGame = runCatching { DevgineerClient.mc.isSameThread }.getOrDefault(false)
        val base = baseMeta(via, selfId)
        val s = RecorderSession(DungeonRecorder.dir, if (onGame) base + "," + gameMeta() else base)
        this.owner = owner
        confirmed = false
        startedTick = Rec.tick
        Rec.begin(s)
        WireTap.replay(s)
        if (!onGame) {
            // server/settings/filters read on game thread; part opened before -> base only, rest as meta2 line
            DevgineerClient.mc.execute {
                DevgineerClient.safely("recorder meta") {
                    val more = gameMeta()
                    s.metaBody = "$base,$more"
                    if (Rec.session === s) Rec.emit("meta2", more)
                }
            }
        }
        s
    }

    fun endWorld(why: String) = synchronized(lock) { endLocked(why) }

    private fun endLocked(why: String) {
        val s = Rec.session ?: return
        if (confirmed && s.running) Rec.emit("end", "\"why\":${RecorderFiles.q(why)}")
        if (!Rec.end(s)) return
        owner = null
        if (!confirmed) s.abandon() else s.close()
        confirmed = false
    }

    // Odin LevelEvent.Load (game thread): catches worlds whose login was missed
    fun onJoin() {
        if (Rec.session != null || !DungeonRecorder.enabled) return
        WireTap.adoptCurrent()
        val listener = DevgineerClient.mc.connection
        if (beginWorld("join", listener, PacketDecode.selfId) != null) Rec.requestKeyframe("join")
    }

    // Fabric play-disconnect (game thread): ends only if session belongs to listener
    fun onDisconnect(listener: ClientPacketListener) = synchronized(lock) {
        val o = owner
        if (o == null || o === listener) endLocked("disconnect")
    }

    // enabled mid-world: first packets gone -> full snapshot
    fun onEnable() {
        if (DevgineerClient.mc.level == null || Rec.session != null) return
        WireTap.adoptCurrent()
        val self = DevgineerClient.mc.player?.id ?: PacketDecode.selfId
        if (beginWorld("enable", DevgineerClient.mc.connection, self) != null) Rec.requestKeyframe("enable")
    }

    fun onDisable() {
        endWorld("disabled")
        WireTap.reset()
    }

    fun onRespawn() { lastRespawnTick = Rec.tick }

    fun onExit() = endWorld("exit")

    // game thread: confirm pending once Odin knows place, or give up; end confirmed one switched to unwanted place
    fun onTick() {
        val s = Rec.session ?: return
        if (confirmed) {
            val r = lastRespawnTick
            if (r > confirmedTick && Rec.tick - r > SETTLE_TICKS && DungeonRecorder.knownUnwanted()) {
                synchronized(lock) { if (Rec.session === s && confirmed) endLocked("left") }
            }
            return
        }
        if (DungeonRecorder.wanted()) {
            synchronized(lock) {
                if (Rec.session !== s) return
                confirmed = true
                confirmedTick = Rec.tick
                s.confirm(DungeonRecorder.label())
            }
            Rec.requestKeyframe("confirm")
            return
        }
        val age = Rec.tick - startedTick
        if (age > GIVE_UP_TICKS || (age > SETTLE_TICKS && DungeonRecorder.knownUnwanted())) {
            synchronized(lock) { if (Rec.session === s && !confirmed) endLocked("unwanted") }
        }
    }

    private fun version(id: String): String =
        FabricLoader.getInstance().getModContainer(id).map { it.metadata.version.friendlyString }.orElse(null) ?: "?"

    private fun baseMeta(via: String, selfId: Int): String {
        val user = runCatching { DevgineerClient.mc.user }.getOrNull()
        return "\"via\":${RecorderFiles.q(via)},\"mod\":${RecorderFiles.q(version("devgineerclient"))},\"odin\":${RecorderFiles.q(version("odin"))}," +
            "\"fabricApi\":${RecorderFiles.q(version("fabric-api"))},\"mc\":${RecorderFiles.q(runCatching { SharedConstants.getCurrentVersion().name() }.getOrDefault("?"))}," +
            "\"self\":${RecorderFiles.q(user?.name)},\"uuid\":${RecorderFiles.q(user?.profileId?.toString())},\"selfId\":$selfId"
    }

    private fun gameMeta(): String =
        "\"server\":${RecorderFiles.q(DevgineerClient.mc.currentServer?.ip)},\"settings\":${DungeonRecorder.settingsJson()},\"filters\":${DungeonRecorder.filtersJson()}"
}
