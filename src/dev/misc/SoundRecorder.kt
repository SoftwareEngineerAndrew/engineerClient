package com.devgineerclient.misc

import com.devgineerclient.DevgineerClient
import com.engineerclient.visual.SoundBalance
import com.google.gson.GsonBuilder
import com.google.gson.JsonObject
import com.adm.events.TickEvent
import com.adm.events.core.on
import com.adm.features.Category
import com.adm.features.Module
import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.mojang.brigadier.arguments.StringArgumentType
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback
import net.fabricmc.fabric.api.client.command.v2.ClientCommands.argument
import net.fabricmc.fabric.api.client.command.v2.ClientCommands.literal
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents
import net.minecraft.client.resources.sounds.SoundInstance
import net.minecraft.client.sounds.SoundEngine
import java.nio.file.Files
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.roundToInt

object SoundRecorder : Module(
    name = "Sound Recorder",
    key = null,
    category = Category.custom("Devgineer Client", 860, 10),
    description = "Records how loud each sound plays for Balance Sounds. /soundrec loud or quiet marks the last sounds.",
) {
    private const val BINS = 61
    private const val MARK_MS = 3000L

    private class Stat {
        var plays = 0
        var maxVolume = 0f
        var pitch = 0.0
        val gains = IntArray(BINS)
        val sources = HashMap<String, Int>()
        val where = HashMap<String, Int>()
        val files = HashMap<String, Int>()
        var loud = 0
        var quiet = 0
    }

    private val stats = HashMap<String, Stat>()
    private val recent = ArrayDeque<Pair<Long, String>>()
    private var loaded = false
    private var dirty = false
    private var ticks = 0

    @JvmStatic
    fun played(inst: SoundInstance?, result: SoundEngine.PlayResult?) {
        if (!enabled || inst == null || result != SoundEngine.PlayResult.STARTED) return
        load()
        val volume = inst.volume
        val gain = volume.coerceIn(0f, 1f) * falloff(inst, volume)
        if (gain <= 0f) return
        val id = inst.identifier.toString()
        val s = stats.getOrPut(id) { Stat() }
        s.plays++
        s.maxVolume = max(s.maxVolume, volume)
        s.pitch += inst.pitch
        val db = (20 * log10(gain.toDouble())).coerceIn(-60.0, 0.0)
        s.gains[(db + 60).roundToInt().coerceIn(0, BINS - 1)]++
        s.sources.merge(inst.source.name.lowercase(), 1, Int::plus)
        val area = if (DungeonUtils.inBoss) "boss" else if (DungeonUtils.inDungeons) "dungeon" else "other"
        s.where.merge(area, 1, Int::plus)
        val file = inst.sound?.path?.toString()
        if (file != null && s.files.size < 32) s.files.merge(file, 1, Int::plus)
        val now = System.currentTimeMillis()
        recent.addLast(now to id)
        while (recent.isNotEmpty() && now - recent.first().first > MARK_MS) recent.removeFirst()
        dirty = true
    }

    // The game's linear falloff: none for sounds at you, else 1 at the sound down to 0 at its range.
    private fun falloff(inst: SoundInstance, volume: Float): Float {
        if (inst.isRelative || inst.attenuation == SoundInstance.Attenuation.NONE) return 1f
        val range = inst.sound?.getAttenuationDistance(volume) ?: return 1f
        if (range <= 0f) return 1f
        val listener = DevgineerClient.mc.soundManager.listenerTransform.position()
        val dx = inst.x - listener.x
        val dy = inst.y - listener.y
        val dz = inst.z - listener.z
        val distance = Math.sqrt(dx * dx + dy * dy + dz * dz).toFloat()
        return (1f - distance / range).coerceIn(0f, 1f)
    }

    // The gain 90% of plays stay under: how loud the sound is when it's near you.
    private fun loudest(gains: IntArray, plays: Int): Double {
        var seen = 0
        val stop = (plays * 0.9).toInt()
        for (i in 0 until BINS) {
            seen += gains[i]
            if (seen > stop) return i - 60.0
        }
        return 0.0
    }

    private fun mark(loud: Boolean): Int {
        val now = System.currentTimeMillis()
        val ids = recent.filter { now - it.first <= MARK_MS }.map { it.second }.toSet()
        for (id in ids) stats[id]?.let { if (loud) it.loud++ else it.quiet++ }
        if (ids.isNotEmpty()) dirty = true
        DevgineerClient.msg(if (ids.isEmpty()) "§7No sounds in the last 3s." else "§7Marked ${if (loud) "too loud" else "too quiet"}: §f" + ids.joinToString(", ") { it.removePrefix("minecraft:") })
        return 1
    }

    private fun load() {
        if (loaded) return
        loaded = true
        val file = SoundBalance.recordingFile
        if (!Files.exists(file)) return
        try {
            val events = GsonBuilder().create().fromJson(Files.readString(file), JsonObject::class.java).getAsJsonObject("events") ?: return
            for ((id, e) in events.entrySet()) {
                val o = e.asJsonObject
                val s = Stat()
                s.plays = o.get("plays").asInt
                s.maxVolume = o.get("maxVolume")?.asFloat ?: 0f
                s.pitch = (o.get("pitch")?.asDouble ?: 1.0) * s.plays
                s.loud = o.get("markedLoud")?.asInt ?: 0
                s.quiet = o.get("markedQuiet")?.asInt ?: 0
                o.getAsJsonObject("gains")?.entrySet()?.forEach { (k, v) -> k.toIntOrNull()?.let { db -> s.gains[(db + 60).coerceIn(0, BINS - 1)] += v.asInt } }
                o.getAsJsonObject("sources")?.entrySet()?.forEach { (k, v) -> s.sources[k] = v.asInt }
                o.getAsJsonObject("where")?.entrySet()?.forEach { (k, v) -> s.where[k] = v.asInt }
                o.getAsJsonObject("files")?.entrySet()?.forEach { (k, v) -> s.files[k] = v.asInt }
                stats[id] = s
            }
        } catch (t: Throwable) {
            DevgineerClient.logger.error("[dc] sound recording unreadable", t)
        }
    }

    fun save() {
        if (!dirty) return
        dirty = false
        val events = JsonObject()
        for ((id, s) in stats.entries.sortedByDescending { it.value.plays }) {
            val o = JsonObject()
            o.addProperty("plays", s.plays)
            o.addProperty("loud", loudest(s.gains, s.plays))
            o.addProperty("maxVolume", s.maxVolume)
            o.addProperty("pitch", if (s.plays > 0) s.pitch / s.plays else 1.0)
            if (s.loud > 0) o.addProperty("markedLoud", s.loud)
            if (s.quiet > 0) o.addProperty("markedQuiet", s.quiet)
            o.add("gains", JsonObject().apply { for (i in 0 until BINS) if (s.gains[i] > 0) addProperty((i - 60).toString(), s.gains[i]) })
            o.add("sources", JsonObject().apply { s.sources.forEach { (k, v) -> addProperty(k, v) } })
            o.add("where", JsonObject().apply { s.where.forEach { (k, v) -> addProperty(k, v) } })
            o.add("files", JsonObject().apply { s.files.forEach { (k, v) -> addProperty(k, v) } })
            events.add(id, o)
        }
        val root = JsonObject()
        root.addProperty("version", 1)
        root.add("events", events)
        try {
            Files.createDirectories(SoundBalance.recordingFile.parent)
            Files.writeString(SoundBalance.recordingFile, GsonBuilder().setPrettyPrinting().create().toJson(root))
        } catch (t: Throwable) {
            DevgineerClient.logger.error("[dc] sound recording not saved", t)
        }
    }

    override fun onDisable() {
        save()
        super.onDisable()
    }

    init {
        on<TickEvent.End> { if (++ticks % 1200 == 0) save() }
    }

    fun install() {
        ClientLifecycleEvents.CLIENT_STOPPING.register { DevgineerClient.safely("sound recorder exit") { save() } }
        ClientCommandRegistrationCallback.EVENT.register { dispatcher, _ ->
            dispatcher.register(literal("soundrec").then(argument("what", StringArgumentType.word()).executes { c ->
                when (StringArgumentType.getString(c, "what")) {
                    "loud" -> mark(true)
                    "quiet" -> mark(false)
                    "save" -> { dirty = true; save(); DevgineerClient.msg("§aSaved ${stats.size} sounds."); 1 }
                    else -> { DevgineerClient.msg("§7/soundrec loud, quiet or save. §8${stats.values.sumOf { it.plays }} plays of ${stats.size} sounds recorded."); 1 }
                }
            }))
        }
    }
}
