package com.engineerclient.visual

import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency; import com.adm.clickgui.settings.impl.*
import com.adm.events.*; import com.adm.events.core.*; import com.adm.features.*; import com.adm.utils.*
import com.adm.utils.skyblock.dungeon.DungeonUtils; import com.engineerclient.EngineerClient
import com.google.gson.*; import com.google.gson.reflect.TypeToken; import it.unimi.dsi.fastutil.floats.FloatConsumer
import net.minecraft.client.Minecraft; import net.minecraft.client.resources.sounds.*; import net.minecraft.client.sounds.*
import net.minecraft.network.protocol.game.ClientboundSoundPacket; import net.minecraft.resources.Identifier
import net.minecraft.sounds.*; import net.minecraft.util.RandomSource; import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.entity.animal.wolf.WolfSoundVariants; import net.minecraft.world.phys.Vec3
import org.lwjgl.openal.AL10; import java.io.InputStream; import java.nio.file.*; import java.util.*
import java.util.concurrent.ConcurrentHashMap; import kotlin.math.*

internal fun superboom(x: Double, y: Double, z: Double, volume: Float, pitch: Float) = volume == 1f && pitch * 63f in 49.9f..62.1f && x - floor(x) == 0.5 && y - floor(y) == 0.5 && z - floor(z) == 0.5

object Sounds : Module(name = "Sounds", category = Category.SKYBLOCK, description = "Per-sound volumes, mono audio, sound tweaks and the old Bonzo sound.", key = null) {
    private val balance by BooleanSetting("Balance Sounds", false, desc = "Sets every sound in the Sound Manager to about the same loudness."); private val balanced by MapSetting("Balanced", mutableMapOf<String, Float>()); private val monoAudio by BooleanSetting("Mono Audio", false, desc = "Plays all game audio through a single centred channel.")
    private val volumes by MapSetting("Volumes", mutableMapOf<String, Float>()); private val open by ActionSetting("Open Sound Manager", desc = "Opens the per-sound volume list.") { val prev = mc.gui.screen(); mc.schedule { mc.gui.setScreen(SoundManagerScreen(prev)) } }
    private val muteCooldown by BooleanSetting("Mute Cooldown Sound", true, desc = "No sound when an ability is on cooldown."); private val hideCooldownMessage by BooleanSetting("Hide Cooldown Message", false, desc = "Hides the \"This ability is on cooldown\" chat message."); private val muteF7 by BooleanSetting("Mute F7 Boss Sounds", false, desc = "Mutes very loud sounds and the wither hurt/death spam in the F7/M7 boss.")
    private val muteAboveCap by BooleanSetting("Mute Sounds Above Cap", false, desc = "Also mutes F7/M7 boss sounds louder than normal (volume over 1).").withDependency { muteF7 }; private val capF7 by BooleanSetting("Cap F7 Boss Sounds", false, desc = "Plays F7/M7 boss sounds louder than normal at normal volume instead.").withDependency { muteF7 }; private val muteWitherborn by BooleanSetting("Mute Witherborn Sound", false, desc = "Mutes the Witherborn wither exploding.")
    private val muteExplosions by BooleanSetting("Mute Explosions", false, desc = "Mutes every explosion sound."); private val keepHype by BooleanSetting("Keep Hyperion Explosions", true, desc = "Hyperion's Implosion still plays.").withDependency { muteExplosions }; private val keepBoom by BooleanSetting("Keep Superboom Explosions", false, desc = "Superboom TNT still booms.").withDependency { muteExplosions }
    private val muteAotv by BooleanSetting("Mute AOTV Sounds", false, desc = "Mutes the Aspect of the End and Aspect of the Void teleport sound."); private val muteBlessing by BooleanSetting("Mute Blessing Jingle", false, desc = "Mutes the five rising harp notes of a paying chest or essence skull in dungeons."); private val muteBonzoStaff by BooleanSetting("Mute Bonzo Staff Sound", false, desc = "Mutes the Bonzo Staff's firework boom.")
    private val muteBlockHits by BooleanSetting("Mute Block Hit Sounds", false, desc = "Mutes the tapping of you or teammates hitting blocks in dungeons."); private val mobDeath by BooleanSetting("Mob Death Sound", false, desc = "Mobs in dungeons die with a sound of your choice."); private val deathSound = createSoundSettings("Death Sound", "entity.experience_orb.pickup") { mobDeath }
    private val lastBreath by BooleanSetting("Last Breath Pull Sound", false, desc = "Ticking sound while drawing a Last Breath, like Spring Boots."); private val lastBreathVolume by NumberSetting("Last Breath Volume", 1f, 0.0..5.0, 0.1f, desc = "Volume of the ticking.").withDependency { lastBreath }; private val lastBreathThreshold by NumberSetting("Last Breath Threshold", 9, 0..21, 1, desc = "Ticks of drawing before the sound changes (21 never).").withDependency { lastBreath }
    private val golemSound by BooleanSetting("Golem Stage 5 Sound", false, desc = "Anvil sound when the End Stone Protector rises."); private val oldTuba by BooleanSetting("Old Tuba Sound", true, desc = "The Weird Tuba plays the 1.8.9 wolf howl."); private val oldRagnarock by BooleanSetting("Old Ragnarock Sound", true, desc = "Ragnarock plays the 1.8.9 wolf howl.")
    private val bonzo by BooleanSetting("Bonzo Sound", false, desc = "The old ghast moan when your Bonzo's Mask saves you."); private val bonzoMute by BooleanSetting("Bonzo Mute New Sound", true, desc = "Mutes Hypixel's eat and cure sounds for a Bonzo proc.").withDependency { bonzo }; private val bonzoVolume by NumberSetting("Bonzo Volume", 1f, 0.1..1.0, 0.05f, desc = "Volume of the moan.").withDependency { bonzo }; private val bonzoPitch by NumberSetting("Bonzo Pitch", 1f, 0.5..2.0, 0.01f, desc = "Pitch of the moan.").withDependency { bonzo }

    private val howl = SoundEvent.createVariableRangeEvent(Identifier.fromNamespaceAndPath("engineerclient", "wolf-howl"))
    fun mutesHype() = enabled && muteExplosions && !keepHype
    private fun holding(name: String) = mc.player?.mainHandItem?.hoverName?.string?.contains(name) == true
    private fun holdingAotv() = holding("Aspect of the End") || holding("Aspect of the Void")
    fun mutesAotv() = enabled && muteAotv && holdingAotv(); @JvmStatic fun mutesFirework(age: Int) = enabled && muteBonzoStaff && age <= 2
    @JvmStatic fun mutesBlockHits() = enabled && muteBlockHits && DungeonUtils.inDungeons; fun mutesSuperboom() = enabled && muteExplosions && !keepBoom; fun mutesJingle() = enabled && muteBlessing
    interface MonoSource { fun ecRecentre() }

    private val recentSounds = Collections.synchronizedSet(LinkedHashSet<Identifier>()); @Volatile var recentSoundsVersion = 0L; private set
    private fun interface Drop { fun test(p: ClientboundSoundPacket): Boolean }
    private class Route(var first: Drop? = null, var after: Drop? = null, var spamLow: Float = Float.NaN, var spamHigh: Float = Float.NaN)
    private val MOB_DEATHS = listOf(SoundEvents.ZOMBIE_DEATH, SoundEvents.SKELETON_DEATH, SoundEvents.WITHER_SKELETON_DEATH, SoundEvents.ENDERMAN_DEATH, SoundEvents.PLAYER_DEATH, SoundEvents.SPIDER_DEATH, SoundEvents.SILVERFISH_DEATH, SoundEvents.BLAZE_DEATH, SoundEvents.HOSTILE_DEATH)

    private val routes: Map<Identifier, Route> by lazy {
        val m = HashMap<Identifier, Route>(); fun of(e: SoundEvent) = m.getOrPut(e.location()) { Route() }
        of(SoundEvents.NOTE_BLOCK_HARP.value()).first = Drop { muteBlessing && jingleNote(it) }
        of(SoundEvents.GENERIC_EXPLODE.value()).first = Drop { muteExplosions && !(keepHype && it.volume == 1f && it.pitch == 1f) && !(keepBoom && superboom(it.x, it.y, it.z, it.volume, it.pitch)) }
        for (e in MOB_DEATHS) of(e).first = Drop {
            if (!mobDeath || it.volume != 1f || !DungeonUtils.inDungeons) return@Drop false; val (name, vol, pitch) = deathSound()
            val snd = SoundEvent.createVariableRangeEvent(Identifier.tryParse(name.lowercase()) ?: return@Drop false)
            val src = it.source; val x = it.x; val y = it.y; val z = it.z; mc.execute { mc.level?.playLocalSound(x, y, z, snd, src, vol, pitch, false) }; true
        }
        of(SoundEvents.ENDERMAN_TELEPORT).apply { first = Drop { muteAotv && it.volume == 1f && it.pitch == 1f && holdingAotv() }; after = Drop { muteCooldown && it.pitch == 0f && it.volume == 8f } }
        of(SoundEvents.WITHER_DEATH).apply { first = Drop { muteWitherborn && it.volume == 1f && abs(it.pitch - 1.1904762f) < 0.0001f }; spamLow = 0.87f; spamHigh = 1.16f }
        of(SoundEvents.WITHER_HURT).apply { spamLow = Float.NEGATIVE_INFINITY; spamHigh = Float.POSITIVE_INFINITY }
        of(SoundEvents.WOLF_SOUNDS[WolfSoundVariants.SoundSet.CLASSIC]!!.adultSounds().deathSound().value()).after = Drop { p ->
            val swap = oldTuba && p.volume == 0.5f && holding("Tuba") || oldRagnarock && (p.volume == 1f || abs(p.pitch - 1.4920635f) < 0.001f) && holding("Ragnarock")
            if (swap) { val v = p.volume; val pt = p.pitch; mc.execute { mc.player?.playSound(howl, v, pt) } }; swap
        }
        of(SoundEvents.GENERIC_EAT.value()).after = Drop { bonzoNewSound() && abs(it.pitch - 0.59f) < 0.02f }
        of(SoundEvents.ZOMBIE_VILLAGER_CURE).after = Drop { bonzoNewSound() && abs(it.pitch - 2f) < 0.01f }; m
    }

    private val jingleSteps = floatArrayOf(50f, 56f, 63f, 69f, 75f); private val jingleX = DoubleArray(4); private val jingleY = DoubleArray(4); private val jingleZ = DoubleArray(4); private val jingleNext = IntArray(4); private val jingleAt = LongArray(4)
    private fun jingleNote(p: ClientboundSoundPacket): Boolean {
        if (p.volume != 1f || p.source !== SoundSource.BLOCKS || !DungeonUtils.inDungeons) return false; val step = p.pitch * 63f; val now = System.currentTimeMillis()
        if (abs(step - jingleSteps[0]) < 0.1f) { var slot = 0; for (i in 1 until 4) if (jingleAt[i] < jingleAt[slot]) slot = i; jingleX[slot] = p.x; jingleY[slot] = p.y; jingleZ[slot] = p.z; jingleNext[slot] = 1; jingleAt[slot] = now; return true }
        for (i in 0 until 4) { val next = jingleNext[i]; if (next == 0 || now - jingleAt[i] > 1500L || abs(step - jingleSteps[next]) >= 0.1f || p.x != jingleX[i] || p.y != jingleY[i] || p.z != jingleZ[i]) continue; jingleNext[i] = if (next == jingleSteps.size - 1) 0 else next + 1; jingleAt[i] = now; return true }
        return false
    }
    private fun bonzoNewSound() = bonzo && bonzoMute && mc.player?.getItemBySlot(EquipmentSlot.HEAD)?.hoverName?.string?.contains("Bonzo's Mask") == true
    private fun dropInBoss(p: ClientboundSoundPacket, route: Route?): Boolean {
        val v = p.volume; if (capF7 && v > 1f) { val snd = p.sound.value(); val src = p.source; val x = p.x; val y = p.y; val z = p.z; val pt = p.pitch; mc.execute { mc.level?.playLocalSound(x, y, z, snd, src, 1f, pt, false) }; return true }
        return v >= 2f || muteAboveCap && v > 1f || route != null && v == 0.5f && p.pitch in route.spamLow..route.spamHigh
    }

    private var drawTicks = 0; private val cooldownLine = Regex("^This ability is on cooldown for \\d+s\\.$")
    init {
        on<LevelEvent.Load> { recentSounds.clear(); drawTicks = 0; syncBalance() }; SubscribeWhile.watch { if (mc.level != null) syncBalance() }
        onReceive<ClientboundSoundPacket> { event ->
            val route = routes[sound.value().location()]; var drop = route?.first?.test(this) == true
            if (!drop && muteF7 && DungeonUtils.inBoss && DungeonUtils.isFloor(7)) drop = dropInBoss(this, route)
            if (route?.after?.test(this) == true) drop = true; if (drop) event.cancel()
        }
        on<MessageEvent.Chat> {
            if (hideCooldownMessage && cooldownLine.matches(message)) cancel()
            if (golemSound && message == "The ground begins to shake as an End Stone Protector rises from below!") mc.player?.playSound(SoundEvents.ANVIL_PLACE, 1f, 1f)
            if (bonzo && message.startsWith("Your") && message.endsWith("Bonzo's Mask saved your life!")) mc.player?.playSound(SoundEvents.GHAST_AMBIENT, bonzoVolume, bonzoPitch)
        }
        on<TickEvent.End> {
            val p = mc.player; val u = p?.useItem
            if (!lastBreath || p == null || !p.isUsingItem || u == null || u !== p.mainHandItem || u.isEmpty || (u.itemId != "LAST_BREATH" && u.itemId != "STARRED_LAST_BREATH")) { drawTicks = 0; return@on }
            val n = ++drawTicks; p.playSound(if (n >= lastBreathThreshold) SoundEvents.ARROW_HIT_PLAYER else SoundEvents.NOTE_BLOCK_PLING.value(), lastBreathVolume, 0.5f + minOf(n, 20) * 0.075f)
        }
    }

    @JvmStatic fun monoActive() = enabled && monoAudio
    @JvmStatic fun centre(source: Int, pos: Vec3, relative: Boolean) { AL10.alSource3f(source, AL10.AL_POSITION, 0f, 0f, -(if (relative) pos.length() else pos.distanceTo(mc.soundManager.listenerTransform.position())).toFloat()) }
    private val idStrings = ConcurrentHashMap<Identifier, String>()
    @JvmStatic fun scaleGain(sound: SoundInstance, gain: Float): Float {
        if (!enabled || volumes.isEmpty()) return gain; val key = sound.identifier
        val id = idStrings[key] ?: key.toString().also { if (idStrings.size >= 4096) idStrings.clear(); idStrings[key] = it }; val mul = volumes[id] ?: return gain
        return if (balanced[id] == mul && sound !in serverSounds || mul == 1f) gain else gain * mul
    }
    @JvmField var fromServer = false; inline fun asServer(play: () -> Unit) { fromServer = true; try { play() } finally { fromServer = false } }
    private val serverSounds: MutableSet<SoundInstance> = Collections.newSetFromMap(WeakHashMap())
    @JvmStatic fun markServer(sound: SoundInstance) { if (fromServer && enabled && balanced.isNotEmpty()) serverSounds += sound }

    private fun syncBalance() {
        if (SoundBalance.running) return
        if (balance && balanced.isEmpty()) {
            EngineerClient.msg("§7Balancing sounds...")
            SoundBalance.run { result -> if (!balance) return@run; for ((id, v) in result) if (id !in volumes) { volumes[id] = v; balanced[id] = v }; ModuleManager.saveConfigurations(); EngineerClient.msg("§aBalanced ${balanced.size} sounds. §7Raise Master Volume if it's all quieter now.") }
        } else if (!balance && balanced.isNotEmpty()) { for ((id, v) in balanced) if (volumes[id] == v) volumes.remove(id); balanced.clear(); ModuleManager.saveConfigurations(); EngineerClient.msg("§7Sounds unbalanced.") }
    }
    @JvmStatic fun recordPlayedSound(sound: SoundInstance) {
        if (!enabled || mc.gui.screen() is SoundManagerScreen) return
        synchronized(recentSounds) { recentSounds.remove(sound.identifier); recentSounds.add(sound.identifier); if (recentSounds.size > 100) recentSounds.remove(recentSounds.first()) }; recentSoundsVersion++
    }
    fun getVolumePercent(id: String) = ((volumes[id] ?: 1f) * 100f).roundToInt()
    fun setVolumePercent(id: String, percent: Int) { val n = ((percent / 5f).roundToInt() * 5).coerceIn(0, 200); if (n == 100) volumes.remove(id) else volumes[id] = n / 100f }
    fun playPreview(sound: SoundEvent) = mc.soundManager.play(SimpleSoundInstance.forUI(sound, 1f, 0.25f))
    fun getRecentSoundIds() = synchronized(recentSounds) { recentSounds.map(Identifier::toString).asReversed() }
}

object SoundBalance {
    private val mc get() = Minecraft.getInstance(); private val dir: Path get() = mc.gameDirectory.toPath().resolve("config").resolve("engineerclient")
    private val cacheFile get() = dir.resolve("sound-loudness.json"); val recordingFile: Path get() = dir.resolve("sound-recording.json")
    private val gson = Gson(); @Volatile var running = false; private set; private val loudness = HashMap<String, Double>()

    fun fileLoudness(path: Identifier): Double? {
        val key = path.toString(); synchronized(loudness) { loudness[key]?.let { return it.takeIf { !it.isNaN() } } }
        val value = runCatching { mc.resourceManager.getResource(path).orElse(null)?.open()?.use(::loudnessOf) }.getOrNull(); synchronized(loudness) { loudness[key] = value ?: Double.NaN }; return value
    }
    fun loudnessOf(input: InputStream): Double? = JOrbisAudioStream(input).use { stream ->
        val channels = stream.format.channels; val rate = stream.format.sampleRate.toDouble(); val k = KWeight(rate, channels)
        val window = (rate * 0.4).toInt(); val hop = (rate * 0.1).toInt(); val limit = (rate * 6).toLong() * channels; val power = DoubleArray(window)
        var frames = 0L; var ch = 0; var fp = 0.0; var count = 0L; var sum = 0.0; var best = 0.0
        val sink = FloatConsumer { s -> val y = k.filter(ch, s.toDouble()); fp += y * y; count++; if (++ch == channels) { ch = 0; val slot = (frames % window).toInt(); sum += fp - (if (frames >= window) power[slot] else 0.0); power[slot] = fp; fp = 0.0; frames++; if (frames % hop == 0L) best = max(best, sum) } }
        while (count < limit && stream.readChunk(sink)) {}; best = max(best, sum); if (frames == 0L || best <= 0.0) null else -0.691 + 10 * log10(best / window)
    }
    private class KWeight(rate: Double, channels: Int) {
        private val shelf = run { val a = 10.0.pow(3.999843853973347 / 40); val w = 2 * PI * 1681.974450955533 / rate; val c = cos(w); val sa = 2 * sqrt(a) * sin(w) / (2 * 0.7071752369554196); val a0 = (a + 1) - (a - 1) * c + sa; doubleArrayOf(a * ((a + 1) + (a - 1) * c + sa) / a0, -2 * a * ((a - 1) + (a + 1) * c) / a0, a * ((a + 1) + (a - 1) * c - sa) / a0, 2 * ((a - 1) - (a + 1) * c) / a0, ((a + 1) - (a - 1) * c - sa) / a0) }
        private val pass = run { val w = 2 * PI * 38.13547087602444 / rate; val alpha = sin(w) / (2 * 0.5003270373238773); val c = cos(w); val a0 = 1 + alpha; doubleArrayOf((1 + c) / 2 / a0, -(1 + c) / a0, (1 + c) / 2 / a0, -2 * c / a0, (1 - alpha) / a0) }
        private val state = Array(channels) { DoubleArray(8) }
        fun filter(channel: Int, x: Double): Double { val s = state[channel]; val y1 = shelf[0] * x + shelf[1] * s[0] + shelf[2] * s[1] - shelf[3] * s[2] - shelf[4] * s[3]; s[1] = s[0]; s[0] = x; s[3] = s[2]; s[2] = y1; val y2 = pass[0] * y1 + pass[1] * s[4] + pass[2] * s[5] - pass[3] * s[6] - pass[4] * s[7]; s[5] = s[4]; s[4] = y1; s[7] = s[6]; s[6] = y2; return y2 }
    }
    private fun variants(event: WeighedSoundEvents, out: MutableList<Pair<Sound, Int>>, depth: Int = 0) {
        if (depth > 4) return; for (w in event.list) when (w) { is Sound -> out += w to w.weight; is WeighedSoundEvents -> variants(w, out, depth + 1); else -> (w as Weighted<*>).getSound(RandomSource.create(0L)).let { if (it is Sound) out += it to w.weight } }
    }
    private fun eventLoudness(id: Identifier, event: WeighedSoundEvents, played: Map<String, Double>): Double? {
        val list = ArrayList<Pair<Sound, Int>>(); variants(event, list); if (list.isEmpty() || list.any { it.first.shouldStream() }) return null
        val random = RandomSource.create(0L); var total = 0.0; var weights = 0
        for ((sound, weight) in list) { val file = fileLoudness(sound.path) ?: continue; val vol = if (played.containsKey(id.toString())) 1f else sound.volume.sample(random).coerceIn(0f, 1f); if (vol > 0f) { total += (file + 20 * log10(vol.toDouble())) * weight; weights += weight } }
        return if (weights == 0) null else (total / weights + (played[id.toString()] ?: 0.0)).takeIf { it > -70.0 }
    }
    class Recorded(val loud: Double?, val markedLoud: Int, val markedQuiet: Int)
    fun recorded(): Map<String, Recorded> = if (!Files.exists(recordingFile)) emptyMap() else runCatching {
        val events = gson.fromJson(Files.readString(recordingFile), JsonObject::class.java).getAsJsonObject("events") ?: return emptyMap()
        events.entrySet().associate { (id, e) -> val o = e.asJsonObject; id to Recorded(if ((o.get("plays")?.asInt ?: 0) >= 3) o.get("loud")?.asDouble else null, o.get("markedLoud")?.asInt ?: 0, o.get("markedQuiet")?.asInt ?: 0) }
    }.getOrDefault(emptyMap())
    fun compute(): Map<String, Float> {
        if (synchronized(loudness) { loudness.isEmpty() } && Files.exists(cacheFile)) runCatching { val map: Map<String, Double> = gson.fromJson(Files.readString(cacheFile), object : TypeToken<Map<String, Double>>() {}.type); synchronized(loudness) { loudness.putAll(map) } }
        val recorded = recorded(); val played = recorded.mapNotNull { (id, r) -> r.loud?.let { id to it } }.toMap(); val manager = mc.soundManager; val levels = HashMap<String, Double>()
        for (id in manager.availableSounds.toList()) if (!id.path.startsWith("music")) manager.getSoundEvent(id)?.let { eventLoudness(id, it, played)?.let { l -> levels[id.toString()] = l } }
        runCatching { Files.createDirectories(dir); Files.writeString(cacheFile, gson.toJson(synchronized(loudness) { loudness.filterValues { !it.isNaN() } })) }
        if (levels.isEmpty()) return emptyMap(); val target = levels.values.sorted()[levels.size / 2]
        return buildMap { for ((id, level) in levels) { val r = recorded[id]; var gain = 10.0.pow((target - level) / 40).coerceAtMost(1.0); if (r != null) gain *= 2.0.pow(r.markedQuiet.coerceAtMost(2) - r.markedLoud.coerceAtMost(3)); val step = ((gain.coerceIn(0.05, 2.0) * 20).roundToInt() / 20f).coerceIn(0.05f, 2f); if (step != 1f) put(id, step) } }
    }
    fun run(done: (Map<String, Float>) -> Unit) {
        if (running) return; running = true
        Thread({ val res = try { compute() } catch (t: Throwable) { EngineerClient.logger.error("Balance Sounds failed", t); emptyMap() }; mc.execute { running = false; done(res) } }, "ec-sound-balance").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }.start()
    }
}