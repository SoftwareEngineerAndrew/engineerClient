@file:JvmName("Utils")

package com.adm.utils

import com.adm.AdmMod; import com.adm.AdmMod.mc; import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency; import com.adm.clickgui.settings.impl.*
import com.adm.events.LevelEvent; import com.adm.events.core.EventBus; import com.adm.events.core.on; import com.adm.features.Module
import com.adm.features.impl.dungeon.map.tile.RoomRotation; import com.adm.utils.render.CustomRenderType; import com.engineerclient.misc.LoudSound
import com.google.gson.Gson; import com.google.gson.GsonBuilder; import com.google.gson.reflect.TypeToken; import com.mojang.renderpearl.api.pipeline.RenderPipeline
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap; import net.fabricmc.loader.api.FabricLoader; import net.irisshaders.iris.api.v0.IrisApi; import net.irisshaders.iris.api.v0.IrisProgram
import net.minecraft.client.renderer.rendertype.RenderType; import net.minecraft.client.resources.sounds.SimpleSoundInstance; import net.minecraft.core.BlockPos
import net.minecraft.network.chat.*; import net.minecraft.resources.Identifier; import net.minecraft.sounds.SoundEvent; import net.minecraft.sounds.SoundEvents
import net.minecraft.util.StringUtil; import net.minecraft.world.entity.Entity; import net.minecraft.world.entity.player.Player; import net.minecraft.world.inventory.ContainerInput
import net.minecraft.world.phys.AABB; import net.minecraft.world.phys.Vec3; import java.util.*; import java.util.concurrent.CopyOnWriteArrayList

@JvmInline value class IVec2 private constructor(val data: Long) {
    constructor(x: Int, z: Int) : this((z.toLong() shl 32) or (x.toLong() and 0xFFFF_FFFFL))
    inline val x: Int get() = data.toInt(); inline val z: Int get() = (data shr 32).toInt()
    operator fun component1() = x; operator fun component2() = z
    operator fun plus(rhs: Int) = IVec2(x + rhs, z + rhs); operator fun plus(rhs: IVec2) = IVec2(x + rhs.x, z + rhs.z)
    operator fun minus(rhs: Int) = IVec2(x - rhs, z - rhs); operator fun minus(rhs: IVec2) = IVec2(x - rhs.x, z - rhs.z)
    operator fun times(rhs: Int) = IVec2(x * rhs, z * rhs); operator fun div(rhs: Int) = IVec2(x / rhs, z / rhs)
    override fun toString() = "IVec2(x=$x, z=$z)"
}
val IVec2.sortKey: Int get() = x * 1000 + z

operator fun Vec3.component1() = x; operator fun Vec3.component2() = y; operator fun Vec3.component3() = z
operator fun BlockPos.component1() = x; operator fun BlockPos.component2() = y; operator fun BlockPos.component3() = z
operator fun Vec3.unaryMinus() = Vec3(-x, -y, -z)
fun Vec3.addVec(x: Number = 0.0, y: Number = 0.0, z: Number = 0.0) = Vec3(this.x + x.toDouble(), this.y + y.toDouble(), this.z + z.toDouble())
val BlockPos.center: Vec3 get() = Vec3.atCenterOf(this)
fun BlockPos.rotateAroundNorth(r: RoomRotation) = when (r) { RoomRotation.NORTH -> BlockPos(-x, y, -z); RoomRotation.WEST -> BlockPos(-z, y, x); RoomRotation.SOUTH -> BlockPos(x, y, z); RoomRotation.EAST -> BlockPos(z, y, -x) }
fun Vec3.rotateAroundNorth(r: RoomRotation) = when (r) { RoomRotation.NORTH -> Vec3(-x, y, -z); RoomRotation.WEST -> Vec3(-z, y, x); RoomRotation.SOUTH -> Vec3(x, y, z); RoomRotation.EAST -> Vec3(z, y, -x) }
fun BlockPos.rotateToNorth(r: RoomRotation) = when (r) { RoomRotation.NORTH -> BlockPos(-x, y, -z); RoomRotation.WEST -> BlockPos(z, y, -x); RoomRotation.SOUTH -> BlockPos(x, y, z); RoomRotation.EAST -> BlockPos(-z, y, x) }
fun Vec3.rotateToNorth(r: RoomRotation) = when (r) { RoomRotation.NORTH -> Vec3(-x, y, -z); RoomRotation.WEST -> Vec3(z, y, -x); RoomRotation.SOUTH -> Vec3(x, y, z); RoomRotation.EAST -> Vec3(-z, y, x) }

object JsonResourceLoader {
    val defaultGson: Gson = GsonBuilder().setPrettyPrinting().create()
    inline fun <reified T> loadJson(identifier: Identifier): T? = try { mc.resourceManager.getResource(identifier).get().openAsReader().use { defaultGson.fromJson(it, object : TypeToken<T>() {}.type) } } catch (e: Exception) { AdmMod.logger.error("Error loading $identifier", e); null }
}

class NameMemo<T>(private val compute: (Component) -> T, private val cap: Int = 4096) {
    constructor(compute: (Component) -> T) : this(compute, 4096)
    private var names = Int2ObjectOpenHashMap<Component>(); private var answers = Int2ObjectOpenHashMap<T>()
    private var prevNames = Int2ObjectOpenHashMap<Component>(); private var prevAnswers = Int2ObjectOpenHashMap<T>()
    init { all += this }
    operator fun get(entity: Entity, name: Component): T {
        val id = entity.id; if (names.get(id) === name) return answers.get(id)
        if (prevNames.get(id) === name) return prevAnswers.get(id).also { put(id, name, it) }
        return compute(name).also { put(id, name, it) }
    }
    private fun put(id: Int, name: Component, answer: T) {
        if (names.size >= cap) { prevNames.clear(); prevAnswers.clear(); val tn = prevNames; prevNames = names; names = tn; val ta = prevAnswers; prevAnswers = answers; answers = ta }
        names.put(id, name); answers.put(id, answer)
    }
    fun clear() { names.clear(); answers.clear(); prevNames.clear(); prevAnswers.clear() }
    private companion object { val all = CopyOnWriteArrayList<NameMemo<*>>(); init { on<LevelEvent.Load> { for (m in all) m.clear() }; EventBus.subscribe(this) } }
}

interface IrisCompatability {
    fun registerPipeline(pipeline: RenderPipeline, shaderType: IrisShaderType) {}
    fun registerRenderType(pipeline: RenderType, shaderType: IrisShaderType) = registerPipeline(pipeline.pipeline(), shaderType)
    companion object : IrisCompatability by resolve() { init { registerRenderType(CustomRenderType.LINES_ESP, IrisShaderType.LINES); registerRenderType(CustomRenderType.LINES_TRANSLUCENT_ESP, IrisShaderType.LINES); registerRenderType(CustomRenderType.QUADS_ESP, IrisShaderType.BASIC) } }
}
enum class IrisShaderType { LINES, BASIC }
internal object IrisCompatImpl : IrisCompatability { private val instance by lazy { IrisApi.getInstance() }; override fun registerPipeline(pipeline: RenderPipeline, shaderType: IrisShaderType) = instance.assignPipeline(pipeline, if (shaderType == IrisShaderType.BASIC) IrisProgram.BASIC else IrisProgram.LINES) }
internal object IrisCompatNoOp : IrisCompatability
fun resolve(): IrisCompatability = if (FabricLoader.getInstance().isModLoaded("iris")) IrisCompatImpl else IrisCompatNoOp

fun playSoundSettings(soundSettings: Triple<String, Float, Float>, loud: Boolean = false) { val (n, v, p) = soundSettings; playSoundAtPlayer(SoundEvent.createVariableRangeEvent(Identifier.tryParse(StringUtil.filterText(n.lowercase())) ?: return), v, p, loud) }
fun playSoundAtPlayer(event: SoundEvent, volume: Float = 1f, pitch: Float = 1f, loud: Boolean = false) = mc.execute { mc.soundManager.playDelayed(if (loud && LoudSound.isLoud(volume)) LoudSound(event, pitch, volume) else SimpleSoundInstance.forUI(event, pitch, volume), 0) }
fun setTitle(title: String) { mc.gui.hud.setTimes(0, 20, 5); mc.gui.hud.setTitle(Component.literal(title)) }
fun setSubtitle(subtitle: String) { mc.gui.hud.setTimes(0, 20, 5); mc.gui.hud.setSubtitle(Component.literal(subtitle)) }
fun alert(title: String, playSound: Boolean = true) { setTitle(title); if (playSound) playSoundAtPlayer(SoundEvents.NOTE_BLOCK_PLING.value()) }
fun getPositionString() = with(mc.player?.blockPosition() ?: BlockPos(0, 0, 0)) { "x: $x, y: $y, z: $z" }

inline val String?.noControlCodes: String get() {
    val s = this ?: return ""; if (s.indexOf('§') == -1) return s
    val out = CharArray(s.length); var outPos = 0; var i = 0; while (i < s.length) { val c = s[i]; if (c == '§') i += 2 else { out[outPos++] = c; i++ } }; return String(out, 0, outPos)
}
fun String.containsOneOf(vararg options: String, ignoreCase: Boolean = false) = options.any { contains(it, ignoreCase) }
fun String.containsOneOf(options: Collection<String>, ignoreCase: Boolean = false) = options.any { contains(it, ignoreCase) }
fun String.startsWithOneOf(vararg options: String, ignoreCase: Boolean = false) = options.any { startsWith(it, ignoreCase) }
fun Any?.equalsOneOf(vararg options: Any?) = options.any { this == it }

fun logError(throwable: Throwable, context: Any) = logError(throwable, "${context::class.simpleName}")
fun logError(throwable: Throwable, where: String) {
    val msg = "${AdmMod.version} Caught an ${throwable::class.simpleName ?: "error"} at $where."; AdmMod.logger.error(msg, throwable)
    val trace = throwable.stackTraceToString().lineSequence().take(10).joinToString("\n")
    modMessage(Component.literal("$msg §cClick to copy it.").withStyle { it.withClickEvent(ClickEvent.CopyToClipboard("$msg\n``` ${throwable.message}\n$trace```")).withHoverEvent(HoverEvent.ShowText(Component.literal("§6Click to copy the error to your clipboard."))) })
}
fun setClipboardContent(string: String) { try { mc.keyboardHandler.clipboard = string.ifEmpty { " " } } catch (e: Exception) { AdmMod.logger.error("Failed to set Clipboard Content", e) } }
fun String.capitalizeFirst(): String = if (isNotEmpty() && this[0] in 'a'..'z') this[0].uppercaseChar() + substring(1) else this
fun String.capitalizeWords(): String = split(" ").joinToString(" ") { it.replaceFirstChar(Char::titlecase) }
fun Number.toFixed(decimals: Int = 2): String = "%.${decimals}f".format(Locale.US, this)

class FormatCache(size: Int = 4, private val format: (Double) -> String) {
    private val keys = LongArray(size); private val texts = arrayOfNulls<String>(size); private var next = 0
    operator fun invoke(v: Double): String {
        val bits = java.lang.Double.doubleToRawLongBits(v); for (i in keys.indices) if (keys[i] == bits) texts[i]?.let { return it }
        return format(v).also { keys[next] = bits; texts[next] = it; next = (next + 1) % keys.size }
    }
}

fun formatTime(time: Long, decimalPlaces: Int = 2): String {
    if (time == 0L) return "0s"; var rem = time
    val h = (rem / 3600000).toInt().also { rem -= it * 3600000 }.let { if (it > 0) "${it}h " else "" }
    val m = (rem / 60000).toInt().also { rem -= it * 60000 }.let { if (it > 0) "${it}m " else "" }
    return "$h$m${(rem / 1000f).toFixed(decimalPlaces)}s"
}

inline val Entity.renderX: Double get() = xo + (x - xo) * mc.deltaTracker.getGameTimeDeltaPartialTick(true)
inline val Entity.renderY: Double get() = yo + (y - yo) * mc.deltaTracker.getGameTimeDeltaPartialTick(true)
inline val Entity.renderZ: Double get() = zo + (z - zo) * mc.deltaTracker.getGameTimeDeltaPartialTick(true)
inline val Entity.renderPos: Vec3 get() = Vec3(renderX, renderY, renderZ)
inline val Entity.renderBoundingBox: AABB get() = boundingBox.move(renderX - x, renderY - y, renderZ - z)

fun fillItemFromSack(amount: Int, itemId: String, sackName: String, sendMessage: Boolean) {
    val needed = mc.player?.inventory?.find { it.itemId == itemId }?.count ?: 0
    if (needed != amount) sendCommand("gfs $sackName ${amount - needed}") else if (sendMessage) modMessage("§cAlready at max stack size.")
}

private val romanMap = mapOf('I' to 1, 'V' to 5, 'X' to 10, 'L' to 50, 'C' to 100, 'D' to 500, 'M' to 1000)
private val numberRegex = Regex("^[0-9]+$")
fun romanToInt(s: String): Int {
    if (s.matches(numberRegex)) return s.toInt(); var result = 0
    for (i in 0 until s.length - 1) { val c = romanMap[s[i]] ?: 0; result += if (c < (romanMap[s[i + 1]] ?: 0)) -c else c }
    return result + (romanMap[s.last()] ?: 0)
}
fun BlockPos.getBlockBounds() = mc.level?.let { l -> l.getBlockState(this).getShape(l, this).singleEncompassing().takeIf { !it.isEmpty }?.bounds() }
fun Player.clickSlot(slotIndex: Int, button: Int = 0, containerInput: ContainerInput = ContainerInput.PICKUP) { mc.gameMode?.handleContainerInput(containerMenu.containerId, slotIndex, button, containerInput, this) }
fun formatNumber(numStr: String): String {
    val num = numStr.replace(",", "").toDoubleOrNull() ?: return numStr
    return when { num >= 1_000_000_000 -> "%.2fB".format(num / 1_000_000_000); num >= 1_000_000 -> "%.2fM".format(num / 1_000_000); num >= 1_000 -> "%.2fK".format(num / 1_000); else -> "%.0f".format(num) }
}
fun Module.createSoundSettings(name: String, default: String, maxVolume: Double = 1.0, dependencies: () -> Boolean): () -> Triple<String, Float, Float> {
    val sound = +StringSetting(name, default, desc = "Name of a custom sound to play.", length = 64, placeholder = "entity.experience_orb.pickup").withDependency { dependencies() }
    val pitch = +NumberSetting("$name Pitch", 1f, 0.1..2.0, 0.01f, desc = "Pitch of the sound to play.").withDependency { dependencies() }
    val volume = +NumberSetting("$name Volume", 1f, 0.1..maxVolume, 0.01f, desc = "Volume of the sound to play.").withDependency { dependencies() }
    val settings = { Triple(sound.value, volume.value, pitch.value) }
    +ActionSetting("Play $name", desc = "Plays the selected sound.") { playSoundSettings(settings(), maxVolume > 1.0) }.withDependency { dependencies() }; return settings
}

private val xpTable = intArrayOf(
    50, 75, 110, 160, 230, 330, 470, 670, 950, 1340, 1890, 2665, 3760, 5260, 7380, 10300, 14400, 20000,
    27600, 38000, 52500, 71500, 97000, 132000, 180000, 243000, 328000, 445000, 600000, 800000, 1065000,
    1410000, 1900000, 2500000, 3300000, 4300000, 5600000, 7200000, 9200000, 12000000, 15000000, 19000000,
    24000000, 30000000, 38000000, 48000000, 60000000, 75000000, 93000000, 116250000, 200000000
)
fun calculateDungeonLevel(xp: Double): Double {
    if (xp <= 0) return 0.0; var total = 0.0
    for (level in xpTable.indices) { val req = xpTable[level]; if (xp < total + req) return level + (xp - total) / req; total += req }
    return xpTable.size + (xp - total) / 200000000
}
