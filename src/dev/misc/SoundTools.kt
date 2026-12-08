package com.devgineerclient.misc

import com.adm.events.TickEvent
import com.adm.events.core.on
import com.adm.features.*
import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.devgineerclient.DevgineerClient
import com.engineerclient.visual.SoundBalance
import com.google.gson.*
import com.mojang.brigadier.arguments.*
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback
import net.fabricmc.fabric.api.client.command.v2.ClientCommands.*
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents
import net.minecraft.client.resources.sounds.SoundInstance
import net.minecraft.client.sounds.SoundEngine
import net.minecraft.network.chat.*
import java.nio.file.Files
import java.util.Locale
import kotlin.collections.ArrayDeque
import kotlin.math.*

object SoundCollector : Module(name = "Sound Collector", key = null, category = Category.custom("Devgineer Client", 860, 10), description = "Puts every sound the game plays in chat, each with a number. /sound <number> hides that sound (again to show it).") {
    private val ids = HashMap<String, Int>(); private val names = ArrayList<String>(); private val hidden = HashSet<Int>()
    @JvmStatic fun played(inst: SoundInstance?, result: SoundEngine.PlayResult?) {
        if (!enabled || inst == null || result != SoundEngine.PlayResult.STARTED) return
        val name = inst.identifier.toString().removePrefix("minecraft:"); val id = ids.getOrPut(name) { names += name; names.size }; if (id in hidden) return
        DevgineerClient.chat(Component.literal("§7[$id] §f$name §8(${inst.source.name.lowercase()}, vol %.2f, pitch %.2f)".format(Locale.ROOT, inst.volume, inst.pitch)).withStyle { it.withClickEvent(ClickEvent.RunCommand("/sound $id")).withHoverEvent(HoverEvent.ShowText(Component.literal("§7Click to hide this sound"))) })
    }
    fun install() = ClientCommandRegistrationCallback.EVENT.register { d, _ -> d.register(literal("sound").then(argument("id", IntegerArgumentType.integer(1)).executes { c -> val id = IntegerArgumentType.getInteger(c, "id"); val name = names.getOrNull(id - 1); when { name == null -> DevgineerClient.msg("§cNo sound $id yet."); hidden.remove(id) -> DevgineerClient.msg("§aShowing [$id] $name again."); else -> { hidden += id; DevgineerClient.msg("§7Hiding [$id] $name. §8(/sound $id to show it again)") } }; 1 })) }
}

object SoundRecorder : Module(name = "Sound Recorder", key = null, category = Category.custom("Devgineer Client", 860, 10), description = "Records how loud each sound plays for Balance Sounds. /soundrec loud or quiet marks the last sounds.") {
    private const val BINS = 61
    private class Stat { var plays = 0; var maxVolume = 0f; var pitch = 0.0; val gains = IntArray(BINS); val sources = HashMap<String, Int>(); val where = HashMap<String, Int>(); val files = HashMap<String, Int>(); var loud = 0; var quiet = 0 }
    private val stats = HashMap<String, Stat>(); private val recent = ArrayDeque<Pair<Long, String>>(); private var loaded = false; private var dirty = false; private var ticks = 0

    @JvmStatic fun played(inst: SoundInstance?, result: SoundEngine.PlayResult?) {
        if (!enabled || inst == null || result != SoundEngine.PlayResult.STARTED) return; load()
        val volume = inst.volume; val gain = volume.coerceIn(0f, 1f) * falloff(inst, volume); if (gain <= 0f) return
        val id = inst.identifier.toString(); val s = stats.getOrPut(id, ::Stat); s.plays++; s.maxVolume = max(s.maxVolume, volume); s.pitch += inst.pitch
        s.gains[(20 * log10(gain.toDouble())).coerceIn(-60.0, 0.0).plus(60).roundToInt().coerceIn(0, BINS - 1)]++
        s.sources.merge(inst.source.name.lowercase(), 1, Int::plus); s.where.merge(if (DungeonUtils.inBoss) "boss" else if (DungeonUtils.inDungeons) "dungeon" else "other", 1, Int::plus)
        inst.sound?.path?.toString()?.let { if (s.files.size < 32) s.files.merge(it, 1, Int::plus) }
        val now = System.currentTimeMillis(); recent.addLast(now to id); while (recent.isNotEmpty() && now - recent.first().first > 3000L) recent.removeFirst(); dirty = true
    }
    private fun falloff(inst: SoundInstance, volume: Float): Float {
        if (inst.isRelative || inst.attenuation == SoundInstance.Attenuation.NONE) return 1f; val range = inst.sound?.getAttenuationDistance(volume)?.takeIf { it > 0f } ?: return 1f
        return (1f - DevgineerClient.mc.soundManager.listenerTransform.position().distanceTo(net.minecraft.world.phys.Vec3(inst.x, inst.y, inst.z)).toFloat() / range).coerceIn(0f, 1f)
    }
    private fun loudest(gains: IntArray, plays: Int): Double { var seen = 0; val stop = (plays * 0.9).toInt(); for (i in 0 until BINS) { seen += gains[i]; if (seen > stop) return i - 60.0 }; return 0.0 }
    private fun mark(loud: Boolean): Int { val now = System.currentTimeMillis(); val ids = recent.filter { now - it.first <= 3000L }.map { it.second }.toSet(); ids.forEach { stats[it]?.let { s -> if (loud) s.loud++ else s.quiet++ } }; if (ids.isNotEmpty()) dirty = true; DevgineerClient.msg(if (ids.isEmpty()) "§7No sounds in the last 3s." else "§7Marked ${if (loud) "too loud" else "too quiet"}: §f${ids.joinToString(", ") { it.removePrefix("minecraft:") }}"); return 1 }
    private fun load() {
        if (loaded) return; loaded = true; val file = SoundBalance.recordingFile; if (!Files.exists(file)) return
        runCatching {
            val events = GsonBuilder().create().fromJson(Files.readString(file), JsonObject::class.java).getAsJsonObject("events") ?: return
            for ((id, e) in events.entrySet()) {
                val o = e.asJsonObject; val s = Stat(); s.plays = o["plays"].asInt; s.maxVolume = o["maxVolume"]?.asFloat ?: 0f; s.pitch = (o["pitch"]?.asDouble ?: 1.0) * s.plays; s.loud = o["markedLoud"]?.asInt ?: 0; s.quiet = o["markedQuiet"]?.asInt ?: 0
                o.getAsJsonObject("gains")?.entrySet()?.forEach { (k, v) -> k.toIntOrNull()?.let { db -> s.gains[(db + 60).coerceIn(0, BINS - 1)] += v.asInt } }
                fun readMap(key: String, m: HashMap<String, Int>) = o.getAsJsonObject(key)?.entrySet()?.forEach { (k, v) -> m[k] = v.asInt }
                readMap("sources", s.sources); readMap("where", s.where); readMap("files", s.files); stats[id] = s
            }
        }.onFailure { DevgineerClient.logger.error("[dc] sound recording unreadable", it) }
    }
    fun save() {
        if (!dirty) return; dirty = false; val events = JsonObject()
        for ((id, s) in stats.entries.sortedByDescending { it.value.plays }) events.add(id, JsonObject().apply {
            addProperty("plays", s.plays); addProperty("loud", loudest(s.gains, s.plays)); addProperty("maxVolume", s.maxVolume); addProperty("pitch", if (s.plays > 0) s.pitch / s.plays else 1.0)
            if (s.loud > 0) addProperty("markedLoud", s.loud); if (s.quiet > 0) addProperty("markedQuiet", s.quiet)
            add("gains", JsonObject().apply { for (i in 0 until BINS) if (s.gains[i] > 0) addProperty((i - 60).toString(), s.gains[i]) })
            fun writeMap(key: String, m: HashMap<String, Int>) = add(key, JsonObject().apply { m.forEach { (k, v) -> addProperty(k, v) } })
            writeMap("sources", s.sources); writeMap("where", s.where); writeMap("files", s.files)
        })
        runCatching { Files.createDirectories(SoundBalance.recordingFile.parent); Files.writeString(SoundBalance.recordingFile, GsonBuilder().setPrettyPrinting().create().toJson(JsonObject().apply { addProperty("version", 1); add("events", events) })) }.onFailure { DevgineerClient.logger.error("[dc] sound recording not saved", it) }
    }
    override fun onDisable() { save(); super.onDisable() }
    init { on<TickEvent.End> { if (++ticks % 1200 == 0) save() } }
    fun install() {
        ClientLifecycleEvents.CLIENT_STOPPING.register { DevgineerClient.safely("sound recorder exit") { save() } }
        ClientCommandRegistrationCallback.EVENT.register { d, _ -> d.register(literal("soundrec").then(argument("what", StringArgumentType.word()).executes { c -> when (StringArgumentType.getString(c, "what")) { "loud" -> mark(true); "quiet" -> mark(false); "save" -> { dirty = true; save(); DevgineerClient.msg("§aSaved ${stats.size} sounds."); 1 }; else -> { DevgineerClient.msg("§7/soundrec loud, quiet or save. §8${stats.values.sumOf { it.plays }} plays of ${stats.size} sounds recorded."); 1 } } })) }
    }
}
