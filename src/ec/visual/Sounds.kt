package com.engineerclient.visual

import adm.ec.settings.RenderableSetting.Companion.withDependency
import adm.ec.settings.impl.ActionSetting
import adm.ec.settings.impl.BooleanSetting
import adm.ec.settings.impl.MapSetting
import adm.ec.settings.impl.NumberSetting
import adm.ec.events.MessageEvent
import adm.ec.events.LevelEvent
import adm.ec.events.TickEvent
import adm.ec.events.core.SubscribeWhile
import adm.ec.events.core.listen
import adm.ec.events.core.on
import adm.ec.features.ModuleManager
import com.engineerclient.EngineerClient
import com.google.gson.reflect.TypeToken
import adm.ec.events.core.onReceive
import adm.ec.features.Category
import adm.ec.features.Module
import adm.ec.utils.createSoundSettings
import adm.ec.utils.itemId
import adm.ec.skyblock.DungeonUtils
import net.minecraft.client.resources.sounds.SimpleSoundInstance
import net.minecraft.client.resources.sounds.SoundInstance
import net.minecraft.network.protocol.game.ClientboundSoundPacket
import net.minecraft.resources.Identifier
import java.util.concurrent.ConcurrentHashMap
import net.minecraft.sounds.SoundEvent
import net.minecraft.world.entity.animal.wolf.WolfSoundVariants
import net.minecraft.sounds.SoundEvents
import net.minecraft.sounds.SoundSource
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.item.ItemStack
import net.minecraft.world.phys.Vec3
import org.lwjgl.openal.AL10
import java.util.Collections
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt

// Superboom TNT explodes at block centre, pitch 50-62/63; no other explosion does both
internal fun superboom(x: Double, y: Double, z: Double, volume: Float, pitch: Float): Boolean {
    fun middle(v: Double) = v - floor(v) == 0.5
    return volume == 1f && pitch * 63f in 49.9f..62.1f && middle(x) && middle(y) && middle(z)
}

object Sounds : Module(
    name = "Sounds",
    category = Category.SKYBLOCK,
    description = "Per-sound volumes, mono audio, sound tweaks and the old Bonzo sound.",
    key = null,
) {
    private val balance by BooleanSetting("Balance Sounds", false, desc = "Sets every sound in the Sound Manager to about the same loudness.")
    private val balanced by MapSetting("Balanced", mutableMapOf<String, Float>(), mapType = object : TypeToken<MutableMap<String, Float>>() {}.type)
    private val monoAudio by BooleanSetting("Mono Audio", false, desc = "Plays all game audio through a single centred channel.")
    private val volumes by MapSetting("Volumes", mutableMapOf<String, Float>(), mapType = object : TypeToken<MutableMap<String, Float>>() {}.type)
    private val open by ActionSetting("Open Sound Manager", desc = "Opens the per-sound volume list.") {
        val previous = mc.gui.screen()
        mc.schedule { mc.gui.setScreen(SoundManagerScreen(previous)) }
    }
    private val muteCooldown by BooleanSetting("Mute Cooldown Sound", true, desc = "No sound when an ability is on cooldown.")
    private val hideCooldownMessage by BooleanSetting("Hide Cooldown Message", false, desc = "Hides the \"This ability is on cooldown\" chat message.")
    private val muteF7 by BooleanSetting("Mute F7 Boss Sounds", false, desc = "Mutes very loud sounds and the wither hurt/death spam in the F7/M7 boss.")
    private val muteAboveCap by BooleanSetting("Mute Sounds Above Cap", false, desc = "Also mutes F7/M7 boss sounds louder than normal (volume over 1).").withDependency { muteF7 }
    private val capF7 by BooleanSetting("Cap F7 Boss Sounds", false, desc = "Plays F7/M7 boss sounds louder than normal at normal volume instead.").withDependency { muteF7 }
    private val muteWitherborn by BooleanSetting("Mute Witherborn Sound", false, desc = "Mutes the Witherborn wither exploding.")
    private val muteExplosions by BooleanSetting("Mute Explosions", false, desc = "Mutes every explosion sound.")
    private val keepHype by BooleanSetting("Keep Hyperion Explosions", true, desc = "Hyperion's Implosion still plays.").withDependency { muteExplosions }
    private val keepBoom by BooleanSetting("Keep Superboom Explosions", false, desc = "Superboom TNT still booms.").withDependency { muteExplosions }
    private val muteAotv by BooleanSetting("Mute AOTV Sounds", false, desc = "Mutes the Aspect of the End and Aspect of the Void teleport sound.")
    private val muteBlessing by BooleanSetting("Mute Blessing Jingle", false, desc = "Mutes the five rising harp notes of a paying chest or essence skull in dungeons.")
    private val muteBonzoStaff by BooleanSetting("Mute Bonzo Staff Sound", false, desc = "Mutes the Bonzo Staff's ghast shot and firework boom.")
    private val muteBlockHits by BooleanSetting("Mute Block Hit Sounds", false, desc = "Mutes the tapping of you or teammates hitting blocks in dungeons.")
    private val mobDeath by BooleanSetting("Mob Death Sound", false, desc = "Mobs in dungeons die with a sound of your choice.")
    private val deathSound = createSoundSettings("Death Sound", "entity.experience_orb.pickup") { mobDeath }
    private val lastBreath by BooleanSetting("Last Breath Pull Sound", false, desc = "Ticking sound while drawing a Last Breath, like Spring Boots.")
    private val lastBreathVolume by NumberSetting("Last Breath Volume", 1f, 0.0..5.0, 0.1f, desc = "Volume of the ticking.").withDependency { lastBreath }
    private val lastBreathThreshold by NumberSetting("Last Breath Threshold", 9, 0..21, 1, desc = "Ticks of drawing before the sound changes (21 never).").withDependency { lastBreath }
    private val golemSound by BooleanSetting("Golem Stage 5 Sound", false, desc = "Anvil sound when the End Stone Protector rises.")
    private val oldTuba by BooleanSetting("Old Tuba Sound", true, desc = "The Weird Tuba plays the 1.8.9 wolf howl.")
    private val oldRagnarock by BooleanSetting("Old Ragnarock Sound", true, desc = "Ragnarock plays the 1.8.9 wolf howl.")
    private val bonzo by BooleanSetting("Bonzo Sound", false, desc = "The old ghast moan when your Bonzo's Mask saves you.")
    private val bonzoMute by BooleanSetting("Bonzo Mute New Sound", true, desc = "Mutes Hypixel's eat and cure sounds for a Bonzo proc.").withDependency { bonzo }
    private val bonzoVolume by NumberSetting("Bonzo Volume", 1f, 0.1..1.0, 0.05f, desc = "Volume of the moan.").withDependency { bonzo }
    private val bonzoPitch by NumberSetting("Bonzo Pitch", 1f, 0.5..2.0, 0.01f, desc = "Pitch of the moan.").withDependency { bonzo }

    private val howl = SoundEvent.createVariableRangeEvent(Identifier.fromNamespaceAndPath("engineerclient", "wolf-howl"))

    private fun holdingAotv() = holding("Aspect of the End") || holding("Aspect of the Void")
    fun mutesAotv() = enabled && muteAotv && holdingAotv()
    fun mutesHype() = enabled && muteExplosions && !keepHype
    private fun holding(name: String) = mc.player?.mainHandItem?.hoverName?.string?.contains(name) == true

    interface MonoSource {
        fun ecRecentre()
    }

    private val historyLock = Any()
    private val playedHistory = ArrayDeque<Identifier>(64)
    @Volatile var historyEpoch = 0L
        private set

    private fun interface Drop {
        fun test(p: ClientboundSoundPacket): Boolean
    }

    // first may drop before boss rules; after always runs; spam = pitch range muted at vol 0.5 in boss
    private class Route {
        var first: Drop? = null
        var after: Drop? = null
        var spamLow = Float.NaN
        var spamHigh = Float.NaN
    }

    private val routes: Map<Identifier, Route> by lazy {
        val m = HashMap<Identifier, Route>()
        fun at(id: Identifier): Route = m.getOrPut(id) { Route() }
        fun of(e: SoundEvent): Route = at(e.location())

        of(SoundEvents.NOTE_BLOCK_HARP.value()).first = Drop { muteBlessing && jingleNote(it) }
        of(SoundEvents.GENERIC_EXPLODE.value()).first = Drop {
            // Hyperion Implosion: only explosion at vol 1, pitch 1
            muteExplosions && !(keepHype && it.volume == 1f && it.pitch == 1f) && !(keepBoom && superboom(it.x, it.y, it.z, it.volume, it.pitch))
        }
        for (e in MOB_DEATHS) of(e).first = Drop { customDeath(it) }
        of(SoundEvents.ENDERMAN_TELEPORT).apply {
            first = Drop { muteAotv && it.volume == 1f && it.pitch == 1f && holdingAotv() }
            after = Drop { muteCooldown && it.pitch == 0f && it.volume == 8f }
        }
        of(SoundEvents.WITHER_DEATH).apply {
            first = Drop { muteWitherborn && it.volume == 1f && abs(it.pitch - 1.1904762f) < 0.0001f }
            spamLow = 0.87f
            spamHigh = 1.16f
        }
        of(SoundEvents.WITHER_HURT).apply {
            spamLow = Float.NEGATIVE_INFINITY
            spamHigh = Float.POSITIVE_INFINITY
        }
        of(SoundEvents.WOLF_SOUNDS[WolfSoundVariants.SoundSet.CLASSIC]!!.adultSounds().deathSound().value()).after = Drop { p ->
            val swap = oldTuba && p.volume == 0.5f && holding("Tuba") ||
                oldRagnarock && (p.volume == 1f || abs(p.pitch - 1.4920635f) < 0.001f) && holding("Ragnarock")
            if (swap) {
                val volume = p.volume
                val pitch = p.pitch
                mc.execute { mc.player?.playSound(howl, volume, pitch) }
            }
            swap
        }
        // staff shot: ghast ambient vol 1, pitch 88-113/63
        of(SoundEvents.GHAST_AMBIENT).first = Drop { muteBonzoStaff && it.volume == 1f && it.pitch * 63f in 87.9f..113.1f }
        of(SoundEvents.GENERIC_EAT.value()).after = Drop { bonzoNewSound() && abs(it.pitch - 0.59f) < 0.02f }
        of(SoundEvents.ZOMBIE_VILLAGER_CURE).after = Drop { bonzoNewSound() && abs(it.pitch - 2f) < 0.01f }
        m
    }

    private val MOB_DEATHS by lazy {
        listOf(
            SoundEvents.ZOMBIE_DEATH, SoundEvents.SKELETON_DEATH, SoundEvents.WITHER_SKELETON_DEATH, SoundEvents.ENDERMAN_DEATH, SoundEvents.PLAYER_DEATH,
            SoundEvents.SPIDER_DEATH, SoundEvents.SILVERFISH_DEATH, SoundEvents.BLAZE_DEATH, SoundEvents.HOSTILE_DEATH,
        )
    }

    private fun customDeath(p: ClientboundSoundPacket): Boolean {
        if (!mobDeath || p.volume != 1f || !DungeonUtils.inDungeons) return false
        val (name, volume, pitch) = deathSound()
        val sound = SoundEvent.createVariableRangeEvent(Identifier.tryParse(name.lowercase()) ?: return false)
        val source = p.source
        val x = p.x
        val y = p.y
        val z = p.z
        mc.execute { mc.level?.playLocalSound(x, y, z, sound, source, volume, pitch, false) }
        return true
    }

    // jingle: harp vol 1, one spot, pitches 50,56,63,69,75 /63 ~5t apart; other harps (Ice Fill, player items) differ in
    // vol/pitch/spot
    private val jingleSteps = floatArrayOf(50f, 56f, 63f, 69f, 75f)
    private const val JINGLES = 4
    private val jingleX = DoubleArray(JINGLES)
    private val jingleY = DoubleArray(JINGLES)
    private val jingleZ = DoubleArray(JINGLES)
    private val jingleNext = IntArray(JINGLES)
    private val jingleAt = LongArray(JINGLES)

    // staff firework bursts on spawn; others fly first. 2t window for split pkts
    @JvmStatic
    fun mutesFirework(age: Int) = enabled && muteBonzoStaff && age <= 2

    @JvmStatic
    fun mutesBlockHits() = enabled && muteBlockHits && DungeonUtils.inDungeons

    fun mutesSuperboom() = enabled && muteExplosions && !keepBoom
    fun mutesJingle() = enabled && muteBlessing

    private fun jingleNote(p: ClientboundSoundPacket): Boolean {
        if (p.volume != 1f || p.source !== SoundSource.BLOCKS || !DungeonUtils.inDungeons) return false
        val step = p.pitch * 63f
        val now = System.currentTimeMillis()
        if (abs(step - jingleSteps[0]) < 0.1f) {
            var slot = 0
            for (i in 1 until JINGLES) if (jingleAt[i] < jingleAt[slot]) slot = i
            jingleX[slot] = p.x; jingleY[slot] = p.y; jingleZ[slot] = p.z
            jingleNext[slot] = 1
            jingleAt[slot] = now
            return true
        }
        for (i in 0 until JINGLES) {
            val next = jingleNext[i]
            if (next == 0 || now - jingleAt[i] > 1500L || abs(step - jingleSteps[next]) >= 0.1f) continue
            if (p.x != jingleX[i] || p.y != jingleY[i] || p.z != jingleZ[i]) continue
            jingleNext[i] = if (next == jingleSteps.size - 1) 0 else next + 1
            jingleAt[i] = now
            return true
        }
        return false
    }

    private fun bonzoNewSound() = bonzo && bonzoMute &&
        mc.player?.getItemBySlot(EquipmentSlot.HEAD)?.hoverName?.string?.contains("Bonzo's Mask") == true

    private fun dropInBoss(p: ClientboundSoundPacket, route: Route?): Boolean {
        val volume = p.volume
        if (capF7 && volume > 1f) {
            val sound = p.sound.value()
            val source = p.source
            val x = p.x
            val y = p.y
            val z = p.z
            val pitch = p.pitch
            mc.execute { mc.level?.playLocalSound(x, y, z, sound, source, 1f, pitch, false) }
            return true
        }
        if (volume >= 2f || muteAboveCap && volume > 1f) return true
        if (route == null || volume != 0.5f) return false
        val pitch = p.pitch
        return pitch >= route.spamLow && pitch <= route.spamHigh
    }

    private var drawTicks = 0
    private val cooldownLine = Regex("^This ability is on cooldown for \\d+s\\.$")
    private const val GOLEM_RISE = "The ground begins to shake as an End Stone Protector rises from below!"

    private fun isLastBreath(stack: ItemStack): Boolean {
        val id = stack.itemId
        return id == "LAST_BREATH" || id == "STARRED_LAST_BREATH"
    }

    init {
        on<LevelEvent.Load> {
            synchronized(historyLock) { playedHistory.clear() }
            historyEpoch++
            drawTicks = 0
            syncBalance()
        }
        SubscribeWhile.watch { if (mc.level != null) syncBalance() }

        // Every route Drop and dropInBoss is false with all these off.
        PacketRoutes.listen({ enabled && (muteBlessing || muteExplosions || mobDeath || muteAotv || muteCooldown || muteWitherborn ||
            oldTuba || oldRagnarock || muteBonzoStaff || bonzo && bonzoMute || muteF7) }) {
            onReceive<ClientboundSoundPacket> { event ->
                val route = routes[sound.value().location()]
                var drop = route?.first?.test(this) == true
                if (!drop && muteF7 && DungeonUtils.inBoss && DungeonUtils.isFloor(7)) drop = dropInBoss(this, route)
                if (route?.after?.test(this) == true) drop = true
                if (drop) event.cancel()
            }
        }

        ChatLines.listen({ enabled && (hideCooldownMessage || golemSound || bonzo) }) {
            on<MessageEvent.Chat> {
                if (hideCooldownMessage && cooldownLine.matches(text)) cancel()
                if (golemSound && text == GOLEM_RISE) mc.player?.playSound(SoundEvents.ANVIL_PLACE, 1f, 1f)
                if (bonzo && text.startsWith("Your") && text.endsWith("Bonzo's Mask saved your life!"))
                    mc.player?.playSound(SoundEvents.GHAST_AMBIENT, bonzoVolume, bonzoPitch)
            }
        }

        LastBreathTicks.listen({ enabled && lastBreath }, { drawTicks = 0 }) {
            on<TickEvent.End> {
            val player = mc.player
            val using = player?.useItem
            if (player == null || !player.isUsingItem || using == null || using !== player.mainHandItem || using.isEmpty || !isLastBreath(using)) {
                drawTicks = 0
                return@on
            }
            val n = ++drawTicks
            val pitch = 0.5f + minOf(n, 20) * 0.075f
            val tick = if (n >= lastBreathThreshold) SoundEvents.ARROW_HIT_PLAYER else SoundEvents.NOTE_BLOCK_PLING.value()
            player.playSound(tick, lastBreathVolume, pitch)
            }
        }
    }

    private object PacketRoutes
    private object ChatLines
    private object LastBreathTicks

    @JvmStatic
    fun monoActive(): Boolean = enabled && monoAudio

    // straight ahead at real distance: keeps falloff, loses direction
    @JvmStatic
    fun centre(source: Int, pos: Vec3, relative: Boolean) {
        val distance = if (relative) pos.length() else pos.distanceTo(mc.soundManager.listenerTransform.position())
        AL10.alSource3f(source, AL10.AL_POSITION, 0f, 0f, -distance.toFloat())
    }

    // tickable sounds query volume per tick -> id string built once
    private val idStrings = ConcurrentHashMap<Identifier, String>()

    @JvmStatic
    fun scaleGain(sound: SoundInstance, gain: Float): Float {
        if (!enabled || volumes.isEmpty()) return gain
        val key = sound.identifier
        val id = idStrings[key] ?: key.toString().also {
            if (idStrings.size >= 4096) idStrings.clear()
            idStrings[key] = it
        }
        val multiplier = volumes[id] ?: return gain
        // Balance Sounds = server sounds only; client alerts keep volume
        if (balanced[id] == multiplier && sound !in serverSounds) return gain
        return if (multiplier != 1f) gain * multiplier else gain
    }

    @JvmField var fromServer = false

    // client sound replacing server's: Balance Sounds treats as server
    inline fun asServer(play: () -> Unit) {
        fromServer = true
        try { play() } finally { fromServer = false }
    }

    private val serverSounds: MutableSet<SoundInstance> = Collections.newSetFromMap(java.util.WeakHashMap())

    @JvmStatic
    fun markServer(sound: SoundInstance) {
        if (fromServer && enabled && balanced.isNotEmpty()) serverSounds += sound
    }

    private fun syncBalance() {
        if (SoundBalance.running) return
        if (balance && balanced.isEmpty()) {
            EngineerClient.msg("§7Balancing sounds...")
            SoundBalance.run { result ->
                if (!balance) return@run
                // user-set sounds keep user volume
                for ((id, v) in result) if (id !in volumes) { volumes[id] = v; balanced[id] = v }
                ModuleManager.saveConfigurations()
                EngineerClient.msg("§aBalanced ${balanced.size} sounds. §7Raise Master Volume if it's all quieter now.")
            }
        } else if (!balance && balanced.isNotEmpty()) {
            for ((id, v) in balanced) if (volumes[id] == v) volumes.remove(id)
            balanced.clear()
            ModuleManager.saveConfigurations()
            EngineerClient.msg("§7Sounds unbalanced.")
        }
    }

    @JvmStatic
    fun trackPlayback(instance: SoundInstance) {
        if (!enabled || mc.gui.screen() is SoundManagerScreen) return
        val id = instance.identifier
        synchronized(historyLock) {
            playedHistory.remove(id)
            playedHistory.addFirst(id)
            while (playedHistory.size > 64) playedHistory.removeLast()
        }
        historyEpoch++
    }

    fun recentIdentifiers(): List<Identifier> = synchronized(historyLock) { playedHistory.toList() }

    fun gainFor(id: String): Float = volumes[id] ?: 1f

    fun setGain(id: String, gain: Float) {
        val snapped = (gain.coerceIn(0f, 2f) * 100f).roundToInt() / 100f
        if (abs(snapped - 1f) < 0.005f) volumes.remove(id) else volumes[id] = snapped
    }

    fun resetGain(id: String) {
        volumes.remove(id)
    }

    fun hasCustomGain(id: String): Boolean = id in volumes

    fun customGainCount(): Int = volumes.size

    fun isBalanceEnabled(): Boolean = balance

    fun audition(event: SoundEvent, id: String) {
        val vol = (0.5f * gainFor(id)).coerceIn(0.15f, 1.0f)
        mc.soundManager.play(SimpleSoundInstance.forUI(event, 1f, vol))
    }
}
