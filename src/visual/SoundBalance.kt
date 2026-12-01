package com.engineerclient.visual

import com.engineerclient.EngineerClient
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.reflect.TypeToken
import it.unimi.dsi.fastutil.floats.FloatConsumer
import net.minecraft.client.Minecraft
import net.minecraft.client.resources.sounds.Sound
import net.minecraft.client.sounds.JOrbisAudioStream
import net.minecraft.client.sounds.WeighedSoundEvents
import net.minecraft.client.sounds.Weighted
import net.minecraft.resources.Identifier
import net.minecraft.util.RandomSource
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Path
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

object SoundBalance {
    private val mc get() = Minecraft.getInstance()
    private val dir: Path get() = mc.gameDirectory.toPath().resolve("config").resolve("engineerclient")
    private val cacheFile get() = dir.resolve("sound-loudness.json")
    val recordingFile: Path get() = dir.resolve("sound-recording.json")

    private const val SKIP_BELOW = -70.0
    private const val MAX_SECONDS = 6
    private val gson = Gson()

    @Volatile var running = false
        private set

    private val loudness = HashMap<String, Double>()

    // LUFS of the loudest 400 ms.
    fun fileLoudness(path: Identifier): Double? {
        val key = path.toString()
        synchronized(loudness) { loudness[key]?.let { return it.takeIf { !it.isNaN() } } }
        val value = try { measure(path) } catch (_: Throwable) { null }
        synchronized(loudness) { loudness[key] = value ?: Double.NaN }
        return value
    }

    private fun measure(path: Identifier): Double? {
        val resource = mc.resourceManager.getResource(path).orElse(null) ?: return null
        return resource.open().use { loudnessOf(it) }
    }

    fun loudnessOf(input: InputStream): Double? = JOrbisAudioStream(input).use { stream ->
        val channels = stream.format.channels
        val rate = stream.format.sampleRate.toDouble()
        val k = KWeight(rate, channels)
        val window = (rate * 0.4).toInt()
        val hop = (rate * 0.1).toInt()
        val limit = (rate * MAX_SECONDS).toLong() * channels
        val power = DoubleArray(window)
        var frames = 0L
        var channel = 0
        var framePower = 0.0
        var count = 0L
        var sum = 0.0
        var best = 0.0
        val sink = FloatConsumer { s ->
            val y = k.filter(channel, s.toDouble())
            framePower += y * y
            count++
            if (++channel == channels) {
                channel = 0
                val slot = (frames % window).toInt()
                sum += framePower - (if (frames >= window) power[slot] else 0.0)
                power[slot] = framePower
                framePower = 0.0
                frames++
                if (frames % hop == 0L) best = max(best, sum)
            }
        }
        while (count < limit && stream.readChunk(sink)) {
        }
        best = max(best, sum)
        if (frames == 0L || best <= 0.0) null else -0.691 + 10 * log10(best / window)
    }

    // ITU-R BS.1770 K-weighting.
    private class KWeight(rate: Double, channels: Int) {
        private val shelf = biquadShelf(rate)
        private val pass = biquadPass(rate)
        private val state = Array(channels) { DoubleArray(8) }

        fun filter(channel: Int, x: Double): Double {
            val s = state[channel]
            val y1 = shelf[0] * x + shelf[1] * s[0] + shelf[2] * s[1] - shelf[3] * s[2] - shelf[4] * s[3]
            s[1] = s[0]; s[0] = x; s[3] = s[2]; s[2] = y1
            val y2 = pass[0] * y1 + pass[1] * s[4] + pass[2] * s[5] - pass[3] * s[6] - pass[4] * s[7]
            s[5] = s[4]; s[4] = y1; s[7] = s[6]; s[6] = y2
            return y2
        }

        private fun biquadShelf(rate: Double): DoubleArray {
            val a = 10.0.pow(3.999843853973347 / 40)
            val w = 2 * PI * 1681.974450955533 / rate
            val alpha = sin(w) / (2 * 0.7071752369554196)
            val c = cos(w)
            val sa = 2 * sqrt(a) * alpha
            val a0 = (a + 1) - (a - 1) * c + sa
            return doubleArrayOf(
                a * ((a + 1) + (a - 1) * c + sa) / a0,
                -2 * a * ((a - 1) + (a + 1) * c) / a0,
                a * ((a + 1) + (a - 1) * c - sa) / a0,
                2 * ((a - 1) - (a + 1) * c) / a0,
                ((a + 1) - (a - 1) * c - sa) / a0,
            )
        }

        private fun biquadPass(rate: Double): DoubleArray {
            val w = 2 * PI * 38.13547087602444 / rate
            val alpha = sin(w) / (2 * 0.5003270373238773)
            val c = cos(w)
            val a0 = 1 + alpha
            return doubleArrayOf((1 + c) / 2 / a0, -(1 + c) / a0, (1 + c) / 2 / a0, -2 * c / a0, (1 - alpha) / a0)
        }
    }

    private fun variants(event: WeighedSoundEvents, out: MutableList<Pair<Sound, Int>>, depth: Int = 0) {
        if (depth > 4) return
        for (w in event.list) when (w) {
            is Sound -> out += w to w.weight
            is WeighedSoundEvents -> variants(w, out, depth + 1)
            else -> (w as Weighted<*>).getSound(RandomSource.create(0L)).let { if (it is Sound) out += it to w.weight }
        }
    }

    // Unrecorded sounds count as played at full volume right at you.
    private fun eventLoudness(id: Identifier, event: WeighedSoundEvents, played: Map<String, Double>): Double? {
        val list = ArrayList<Pair<Sound, Int>>()
        variants(event, list)
        if (list.isEmpty() || list.any { it.first.shouldStream() }) return null
        val random = RandomSource.create(0L)
        var total = 0.0
        var weights = 0
        for ((sound, weight) in list) {
            val file = fileLoudness(sound.path) ?: continue
            val volume = if (played.containsKey(id.toString())) 1f else sound.volume.sample(random).coerceIn(0f, 1f)
            if (volume <= 0f) continue
            total += (file + 20 * log10(volume.toDouble())) * weight
            weights += weight
        }
        if (weights == 0) return null
        val value = total / weights + (played[id.toString()] ?: 0.0)
        return value.takeIf { it > SKIP_BELOW }
    }

    private fun skipped(id: Identifier) = id.path.startsWith("music")

    class Recorded(val loud: Double?, val markedLoud: Int, val markedQuiet: Int)

    fun recorded(): Map<String, Recorded> {
        val file = recordingFile
        if (!Files.exists(file)) return emptyMap()
        return try {
            val events = gson.fromJson(Files.readString(file), JsonObject::class.java).getAsJsonObject("events") ?: return emptyMap()
            events.entrySet().associate { (id, e) ->
                val o = e.asJsonObject
                val loud = if ((o.get("plays")?.asInt ?: 0) >= 3) o.get("loud")?.asDouble else null
                id to Recorded(loud, o.get("markedLoud")?.asInt ?: 0, o.get("markedQuiet")?.asInt ?: 0)
            }
        } catch (_: Throwable) { emptyMap() }
    }

    // Only turns sounds down, by half of how much louder they are than the typical sound, so alerts still stand out. A
    // quiet file can still be loud in game (fire plays from every block around you), so nothing is turned up unless it
    // was marked too quiet. Each mark halves or doubles.
    fun compute(): Map<String, Float> {
        loadCache()
        val recorded = recorded()
        val played = recorded.mapNotNull { (id, r) -> r.loud?.let { id to it } }.toMap()
        val manager = mc.soundManager
        val levels = HashMap<String, Double>()
        for (id in manager.availableSounds.toList()) {
            if (skipped(id)) continue
            val event = manager.getSoundEvent(id) ?: continue
            eventLoudness(id, event, played)?.let { levels[id.toString()] = it }
        }
        saveCache()
        if (levels.isEmpty()) return emptyMap()
        val sorted = levels.values.sorted()
        val target = sorted[sorted.size / 2]
        val out = HashMap<String, Float>()
        for ((id, level) in levels) {
            val r = recorded[id]
            var gain = 10.0.pow((target - level) / 40).coerceAtMost(1.0)
            if (r != null) gain *= 2.0.pow(r.markedQuiet.coerceAtMost(2) - r.markedLoud.coerceAtMost(3))
            val step = ((gain.coerceIn(0.05, 2.0) * 20).roundToInt() / 20f).coerceIn(0.05f, 2f)
            if (step != 1f) out[id] = step
        }
        return out
    }

    fun run(done: (Map<String, Float>) -> Unit) {
        if (running) return
        running = true
        Thread({
            val result = try { compute() } catch (t: Throwable) {
                EngineerClient.logger.error("Balance Sounds failed", t)
                emptyMap()
            }
            mc.execute {
                running = false
                done(result)
            }
        }, "ec-sound-balance").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }.start()
    }

    private fun loadCache() {
        if (synchronized(loudness) { loudness.isNotEmpty() } || !Files.exists(cacheFile)) return
        try {
            val map: Map<String, Double> = gson.fromJson(Files.readString(cacheFile), object : TypeToken<Map<String, Double>>() {}.type)
            synchronized(loudness) { loudness.putAll(map) }
        } catch (_: Throwable) {
        }
    }

    private fun saveCache() {
        try {
            Files.createDirectories(dir)
            val copy = synchronized(loudness) { loudness.filterValues { !it.isNaN() } }
            Files.writeString(cacheFile, gson.toJson(copy))
        } catch (_: Throwable) {
        }
    }
}
