package adm.ec.utils

import adm.ec.AdmMod
import adm.ec.features.Module
import adm.ec.settings.AlwaysActive
import adm.ec.settings.RenderableSetting.Companion.withDependency
import adm.ec.settings.impl.ActionSetting
import adm.ec.settings.impl.NumberSetting
import adm.ec.settings.Setting
import adm.ec.settings.impl.StringSetting
import adm.kit.Alert
import adm.line.TextPlain
import net.minecraft.core.component.DataComponents
import net.minecraft.nbt.CompoundTag
import net.minecraft.network.chat.Component
import net.minecraft.resources.Identifier
import net.minecraft.sounds.SoundEvent
import net.minecraft.world.entity.Entity
import net.minecraft.world.item.ItemStack
import net.minecraft.world.phys.Vec3
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.text.DecimalFormat
import java.time.Duration
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.abs

// --- Chat, titles, commands ---

fun modMessage(message: Any?, prefix: String = "§8[§6EC§8] §f", chatStyle: Boolean = true) {
    val text = message?.toString() ?: "null"
    val mc = runCatching { AdmMod.mc }.getOrNull() ?: return
    val comp = if (message is Component) message else Component.literal(if (chatStyle) "$prefix$text" else text)
    mc.execute {
        if (mc.player == null) return@execute
        adm.ec.events.EventDispatcher.withLocalSystemMessage {
            mc.gui.chatListener().handleSystemMessage(comp, false)
        }
    }
}

fun alert(title: String, subtitle: String = "", playSound: Boolean = true, fadeIn: Int = 4, stay: Int = 35, fadeOut: Int = 8) {
    Alert.title(title, subtitle, fadeIn, stay, fadeOut)
}

fun setTitle(title: String, subtitle: String = "", fadeIn: Int = 4, stay: Int = 35, fadeOut: Int = 8) {
    Alert.title(title, subtitle, fadeIn, stay, fadeOut)
}

fun sendCommand(command: String) {
    Alert.sendCommand(command)
}

// --- Sound helpers ---

fun createSoundSettings(
    name: String,
    defaultId: String,
    defaultVolume: Float = 1f,
    defaultPitch: Float = 1f,
    dependency: () -> Boolean = { true },
): () -> Triple<String, Float, Float> {
    val maxVol = maxOf(2.0, defaultVolume.toDouble())
    val id = StringSetting("$name ID", defaultId, 128, desc = "Sound event identifier.").withDependency(dependency)
    val vol = NumberSetting("$name Volume", defaultVolume.toDouble(), 0.0..maxVol, 0.05, desc = "Volume.").withDependency(dependency)
    val pitch = NumberSetting("$name Pitch", defaultPitch.toDouble(), 0.5..2.0, 0.05, desc = "Pitch.").withDependency(dependency)
    return { Triple(id.value, vol.value.toFloat(), pitch.value.toFloat()) }
}

fun Module.createSoundSettings(
    name: String,
    defaultId: String,
    defaultVolume: Float = 1f,
    defaultPitch: Float = 1f,
    dependency: () -> Boolean = { true },
): () -> Triple<String, Float, Float> {
    val maxVol = maxOf(2.0, defaultVolume.toDouble())
    val id = registerSetting(StringSetting(name, defaultId, 128, desc = "Sound event identifier.").withDependency(dependency))
    val vol = registerSetting(NumberSetting("$name Volume", defaultVolume.toDouble(), 0.0..maxVol, 0.05, desc = "Volume.").withDependency(dependency))
    val pitch = registerSetting(NumberSetting("$name Pitch", defaultPitch.toDouble(), 0.5..2.0, 0.05, desc = "Pitch.").withDependency(dependency))
    registerSetting(
        ActionSetting("Play $name", desc = "Test $name.") {
            playSoundSettings(Triple(id.value, vol.value.toFloat(), pitch.value.toFloat()))
        }.withDependency(dependency)
    )
    return { Triple(id.value, vol.value.toFloat(), pitch.value.toFloat()) }
}

val net.minecraft.network.protocol.game.ClientboundSystemChatPacket.chatText: String
    get() = adm.line.TextPlain.strip(content().string)

fun modMessage(message: Component, prefix: String = "§8[§6EC§8] §f", chatStyle: Boolean = true) {
    modMessage(message as Any?, prefix, chatStyle)
}

fun playSoundSettings(settings: Triple<String, Float, Float>, loud: Boolean = false) {
    val (idStr, volume, pitch) = settings
    val raw = idStr.trim().lowercase(Locale.ROOT)
    if (raw.isEmpty()) return
    val id = Identifier.tryParse(raw) ?: return
    val event = SoundEvent.createVariableRangeEvent(id)
    playSoundAtPlayer(event, volume, pitch, loud)
}

fun playSoundAtPlayer(event: SoundEvent, volume: Float = 1f, pitch: Float = 1f, loud: Boolean = false) {
    Alert.sound(event, if (loud) volume * 1.5f else volume, pitch)
}

fun playSoundSettings(settings: Triple<String, Float, Float>) = playSoundSettings(settings, false)

fun playSoundAtPlayer(event: SoundEvent, volume: Float = 1f, pitch: Float = 1f) = playSoundAtPlayer(event, volume, pitch, false)

// --- Item helpers ---

val ItemStack.customData: CompoundTag
    get() {
        val data = this.get(DataComponents.CUSTOM_DATA) ?: return CompoundTag()
        return data.copyTag()
    }

val ItemStack.itemId: String
    get() {
        val id = customData.getString("id").orElse("")
        return id
    }

val ItemStack.itemUUID: String
    get() = customData.getString("uuid").orElse("")

val ItemStack.lore: List<Component>
    get() = this.get(DataComponents.LORE)?.lines() ?: emptyList()

val ItemStack.loreString: List<String>
    get() = lore.map { it.string }

val ItemStack.hasGlint: Boolean
    get() = this.hasFoil()

val ItemStack.texture: String?
    get() {
        val profile = this.get(DataComponents.PROFILE) ?: return null
        val prop = profile.partialProfile().properties().get("textures").firstOrNull() ?: return null
        return prop.value()
    }

data class SkyblockRarity(val name: String, val color: Color)

fun getSkyblockRarity(lore: List<String>): SkyblockRarity? {
    for (i in lore.lastIndex downTo 0) {
        val clean = lore[i].noControlCodes.trim()
        if (clean.isEmpty()) continue
        for (pair in RARITIES) {
            if (clean.startsWith(pair.name) || clean.endsWith(pair.name)) return pair
        }
    }
    return null
}

private val RARITIES = arrayOf(
    SkyblockRarity("VERY SPECIAL", Color(0xFFFF5555.toInt())),
    SkyblockRarity("SPECIAL", Color(0xFFFF5555.toInt())),
    SkyblockRarity("ULTIMATE", Color(0xFFFF5555.toInt())),
    SkyblockRarity("DIVINE", Color(0xFF55FFFF.toInt())),
    SkyblockRarity("MYTHIC", Color(0xFFFF55FF.toInt())),
    SkyblockRarity("LEGENDARY", Color(0xFFFFAA00.toInt())),
    SkyblockRarity("EPIC", Color(0xFFAA00AA.toInt())),
    SkyblockRarity("RARE", Color(0xFF5555FF.toInt())),
    SkyblockRarity("UNCOMMON", Color(0xFF55FF55.toInt())),
    SkyblockRarity("COMMON", Color(0xFFFFFFFF.toInt())),
)

object IrisCompatability {
    private var resolved = false
    private var instanceMethod: java.lang.reflect.Method? = null
    private var activeMethod: java.lang.reflect.Method? = null

    fun shaderPackInUse(): Boolean {
        if (!resolved) {
            resolved = true
            runCatching {
                val cls = Class.forName("net.irisshaders.iris.api.v0.IrisApi")
                instanceMethod = cls.getMethod("getInstance")
                activeMethod = cls.getMethod("isShaderPackInUse")
            }
        }
        val inst = instanceMethod ?: return false
        val act = activeMethod ?: return false
        return runCatching {
            val api = inst.invoke(null) ?: return false
            act.invoke(api) as? Boolean ?: false
        }.getOrDefault(false)
    }
}

val ItemStack.isEtherwarpItem: Boolean
    get() {
        val data = customData
        if (data.getByte("ethermerge").orElse(0.toByte()).toInt() == 1) return true
        val id = itemId
        return id == "ETHERWARP_CONDUIT"
    }

internal fun magicalPowerForRarity(rarity: String?, itemId: String = ""): Int {
    val base = when (rarity?.trim()?.uppercase()) {
        "COMMON" -> 3
        "UNCOMMON" -> 5
        "RARE" -> 8
        "EPIC" -> 12
        "LEGENDARY" -> 16
        "MYTHIC" -> 22
        "SPECIAL" -> 3
        "VERY SPECIAL", "VERY_SPECIAL" -> 5
        else -> 0
    }
    return if (base > 0 && itemId.equals("HEGEMONY_ARTIFACT", ignoreCase = true)) base * 2 else base
}

val ItemStack.magicalPower: Int
    get() {
        val lore = loreString
        if (lore.isEmpty()) return 0
        for (i in lore.lastIndex downTo 0) {
            val clean = lore[i].noControlCodes.uppercase()
            if (!clean.contains("ACCESSORY") && !clean.contains("HATCESSORY")) continue
            val rarity = when {
                clean.contains("VERY SPECIAL") -> "VERY SPECIAL"
                clean.contains("SPECIAL") -> "SPECIAL"
                clean.contains("MYTHIC") -> "MYTHIC"
                clean.contains("LEGENDARY") -> "LEGENDARY"
                clean.contains("EPIC") -> "EPIC"
                clean.contains("RARE") -> "RARE"
                clean.contains("UNCOMMON") -> "UNCOMMON"
                clean.contains("COMMON") -> "COMMON"
                else -> null
            }
            return magicalPowerForRarity(rarity, itemId)
        }
        return 0
    }

// --- String / Number helpers ---

private val CONTROL_CODE_RE = Regex("§.")

val String.noControlCodes: String
    get() = TextPlain.strip(this)

fun Number.toFixed(decimals: Int = 2): String =
    String.format(Locale.ROOT, "%.${decimals.coerceAtLeast(0)}f", this.toDouble())

fun formatNumber(value: String): String =
    value.toDoubleOrNull()?.let { formatNumber(it) } ?: value

fun formatNumber(value: Number): String {
    val d = value.toDouble()
    val a = abs(d)
    return when {
        a >= 1_000_000_000.0 -> "${(d / 1_000_000_000.0).toFixed(2)}B"
        a >= 1_000_000.0 -> "${(d / 1_000_000.0).toFixed(2)}M"
        a >= 1_000.0 -> "${(d / 1_000.0).toFixed(1)}K"
        else -> DecimalFormat("#,###.##").format(d)
    }
}

fun hexText(hex: String, text: String): String = text
fun hexText(text: String): Component = Component.literal(text)

fun Any?.equalsOneOf(vararg others: Any?): Boolean = others.any { it == this }

fun String.containsOneOf(vararg others: CharSequence, ignoreCase: Boolean = false): Boolean =
    others.any { this.contains(it, ignoreCase) }

fun String.capitalizeWords(): String =
    split(' ').joinToString(" ") { w -> w.lowercase().replaceFirstChar { it.uppercaseChar() } }

fun romanToInt(roman: String): Int = adm.line.Blessings.parseRoman(roman.trim())

// --- Math / Entity helpers ---

data class IVec2(val x: Int, val z: Int) {
    val data: Int get() = (z shl 16) or (x and 0xFFFF)
}

fun Vec3.addVec(x: Double = 0.0, y: Double = 0.0, z: Double = 0.0): Vec3 =
    Vec3(this.x + x, this.y + y, this.z + z)

val Entity.renderX: Double get() = this.x
val Entity.renderY: Double get() = this.y
val Entity.renderZ: Double get() = this.z

// --- Server stats ---

object ServerUtils {
    @Volatile var averageTps: Float = 20f
    @Volatile var averagePing: Float = 0f
    @Volatile var currentPing: Int = 0
    @Volatile var tps: Float = 20f
    @Volatile var ping: Long = 0L
    @Volatile var serverTicks: Long = 0L
    @Volatile var lastServerTickNanos: Long = 0L
    @Volatile var pingTicks: Int = 0
    @Volatile var lowestPing: Long = 0L
    @Volatile var lowestPingTicks: Int = 0
    @Volatile var clientServerTick: Long = 0L
    @Volatile var serverTick: Long = 0L
    @Volatile var arrivedMs: Long = 0L
    val wallMillis: Long get() = System.currentTimeMillis()

    @JvmStatic
    fun isTickMarker(packet: Any?): Boolean =
        packet is net.minecraft.network.protocol.common.ClientboundPingPacket && packet.id != 0

    @JvmStatic
    fun onServerTickPacket(packet: Any?) {
        if (!isTickMarker(packet)) return
        val tick = synchronized(this) {
            serverTicks++
            serverTick = serverTicks
            arrivedMs = System.currentTimeMillis()
            lastServerTickNanos = System.nanoTime()
            pingTicks = kotlin.math.round(averagePing / 50f).toInt().coerceAtLeast(0)
            lowestPingTicks = if (lowestPing > 0L) kotlin.math.round(lowestPing / 50.0).toInt().coerceAtLeast(0) else 0
            serverTicks
        }
        if (adm.ec.events.core.EventBus.hasListeners(adm.ec.events.TickEvent.Server::class.java)) {
            adm.ec.events.core.EventBus.post(adm.ec.events.TickEvent.Server)
        }
        runCatching {
            val client = net.minecraft.client.Minecraft.getInstance()
            client?.execute {
                clientServerTick = tick
                if (adm.ec.events.core.EventBus.hasListeners(adm.ec.events.TickEvent.ServerClient::class.java)) {
                    adm.ec.events.core.EventBus.post(adm.ec.events.TickEvent.ServerClient)
                }
            }
        }
    }

    private var lastTimePacketMs: Long = 0L
    private val samples = FloatArray(20) { 20f }
    private var idx = 0

    private val pingSamples = IntArray(8)
    private var pingIdx = 0
    private var pingCount = 0

    fun onServerTimePacket() {
        val now = System.currentTimeMillis()
        if (lastTimePacketMs != 0L) {
            val dt = (now - lastTimePacketMs).coerceAtLeast(1L)
            val est = (20_000f / dt).coerceIn(0f, 20f)
            samples[idx] = est
            idx = (idx + 1) % samples.size
            tps = est
            averageTps = samples.average().toFloat()
        }
        lastTimePacketMs = now
    }

    @Synchronized
    fun onPing(ms: Int) {
        if (ms < 0) return
        currentPing = ms
        ping = ms.toLong()
        if (ms > 0 && (lowestPing == 0L || ms < lowestPing)) {
            lowestPing = ms.toLong()
        }
        pingSamples[pingIdx] = ms
        pingIdx = (pingIdx + 1) % pingSamples.size
        if (pingCount < pingSamples.size) pingCount++
        var sum = 0L
        for (i in 0 until pingCount) sum += pingSamples[i]
        averagePing = sum.toFloat() / pingCount
        pingTicks = kotlin.math.round(averagePing / 50f).toInt().coerceAtLeast(0)
        lowestPingTicks = if (lowestPing > 0L) kotlin.math.round(lowestPing / 50.0).toInt().coerceAtLeast(0) else 0
    }

    fun onPing(ms: Long) = onPing(ms.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())

    @Synchronized
    fun reset() {
        lastTimePacketMs = 0L
        tps = 20f
        averageTps = 20f
        samples.fill(20f)
        currentPing = 0
        ping = 0L
        averagePing = 0f
        lowestPing = 0L
        pingTicks = 0
        lowestPingTicks = 0
        serverTicks = 0L
        serverTick = 0L
        clientServerTick = 0L
        arrivedMs = 0L
        lastServerTickNanos = 0L
        pingIdx = 0
        pingCount = 0
        pingSamples.fill(0)
    }
}

// --- Zero-alloc caches ---

class FormatCache(
    capacity: Int = 4,
    private val formatter: (Double) -> String,
) {
    private val size = capacity.coerceIn(1, 64)
    private val keys = LongArray(size) { Long.MIN_VALUE }
    private val values = arrayOfNulls<String>(size)
    private var cursor = 0

    operator fun invoke(value: Double): String {
        val bits = java.lang.Double.doubleToRawLongBits(if (value == 0.0) 0.0 else value)
        for (i in 0 until size) {
            val v = values[i]
            if (v != null && keys[i] == bits) return v
        }
        val formatted = formatter(value)
        keys[cursor] = bits
        values[cursor] = formatted
        cursor = (cursor + 1) % size
        return formatted
    }

    fun clear() {
        keys.fill(Long.MIN_VALUE)
        values.fill(null)
        cursor = 0
    }
}

class NameMemo<T>(private val maxSize: Int = 256, private val compute: (Component) -> T) {
    constructor(compute: (Component) -> T, maxSize: Int) : this(maxSize, compute)

    private val cache = ConcurrentHashMap<String, Any>()

    operator fun invoke(component: Component): T {
        val key = component.string
        val hit = cache[key]
        if (hit != null) {
            @Suppress("UNCHECKED_CAST")
            return (if (hit === NULL_SENTINEL) null else hit) as T
        }
        if (cache.size >= maxSize) cache.clear()
        val v = compute(component)
        cache[key] = v ?: NULL_SENTINEL
        return v
    }

    operator fun get(entity: Any?, component: Component): T = invoke(component)
    fun get(component: Component): T = invoke(component)
    fun clear() = cache.clear()

    private companion object {
        val NULL_SENTINEL = Any()
    }
}

// --- Personal bests ---

class PersonalBest(val owner: Any, val name: String, val formatter: ((String) -> String)? = null) {
    private val values = ConcurrentHashMap<String, Double>()

    fun time(index: String, time: Double, unit: String = "s", message: String = "", addPBString: Boolean = true, sendOnlyPB: Boolean = false, sendMessage: Boolean = true): Boolean {
        val prev = values[index]
        val isBest = prev == null || time < prev
        if (isBest) values[index] = time
        if (sendMessage && message.isNotEmpty() && (!sendOnlyPB || isBest)) {
            val pb = if (addPBString && isBest) " §d(NEW PB!)" else ""
            val formatted = formatter?.invoke("${time.toFixed(2)}$unit") ?: "${time.toFixed(2)}$unit"
            modMessage("$message $formatted$pb")
        }
        return isBest
    }

    fun get(index: String): Double? = values[index]
    fun set(index: String, value: Double) { values[index] = value }
    fun clear() = values.clear()
}
