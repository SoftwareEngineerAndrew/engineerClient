package com.devgineerclient.recorder

import com.devgineerclient.DevgineerClient
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.SharedConstants
import net.minecraft.client.multiplayer.ClientPacketListener
import net.minecraft.network.PacketListener

// A session opens at the login packet on the network thread so the first packets and the login
// before it are in it; it stays pending until Odin says the place is worth recording.
// A respawn (Hypixel server switch) doesn't end it, so one recording follows the player into the run.
// Each session keeps its packet listener: the previous world's late disconnect must not end the new one.
object RecorderLifecycle {

    private val lock = Any()

    // null: unknown, so any disconnect ends it.
    @Volatile private var owner: PacketListener? = null
    @Volatile private var confirmed = false
    @Volatile private var startedTick = 0
    @Volatile private var lastRespawnTick = -1
    @Volatile private var confirmedTick = 0

    private const val GIVE_UP_TICKS = 20 * 60
    // After a server switch Odin still reports the old area for a moment.
    private const val SETTLE_TICKS = 200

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
            // Server, settings and filters are read on the game thread; a part opened before they arrive
            // gets them as a meta2 line.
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

    fun onJoin() {
        if (Rec.session != null || !DungeonRecorder.enabled) return
        WireTap.adoptCurrent()
        val listener = DevgineerClient.mc.connection
        if (beginWorld("join", listener, PacketDecode.selfId) != null) Rec.requestKeyframe("join")
    }

    fun onDisconnect(listener: ClientPacketListener) = synchronized(lock) {
        val o = owner
        if (o == null || o === listener) endLocked("disconnect")
    }

    // The world's first packets are gone, so this starts with a full snapshot.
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
