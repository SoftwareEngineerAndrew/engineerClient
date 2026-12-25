package adm.features.waypoints

import adm.kit.Alert
import adm.kit.Feature
import adm.kit.WorldRender
import adm.line.ChatMsg
import adm.line.ChatPlain
import adm.line.Core
import adm.line.Encoder
import adm.line.Login
import adm.line.TextPlain
import adm.line.World
import net.minecraft.client.Minecraft
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.sqrt

object Waypoints : Feature("waypoints") {
    data class Point(
        val name: String,
        val x: Double,
        val y: Double,
        val z: Double,
        val argb: Int = 0xFF55FFFF.toInt(),
        val fromChat: Boolean = false,
    )

    val showBoxes by toggle("Show boxes", true)
    val showLabels by toggle("Show labels", true)
    val chatCoords by toggle("Parse chat coords", true)

    private val COORDS_RE = Regex("""x:\s*(-?\d+(?:\.\d+)?)\s*,?\s*y:\s*(-?\d+(?:\.\d+)?)\s*,?\s*z:\s*(-?\d+(?:\.\d+)?)""", RegexOption.IGNORE_CASE)
    private val points = CopyOnWriteArrayList<Point>()

    fun all(): List<Point> = points

    fun add(name: String, x: Double, y: Double, z: Double, argb: Int = 0xFF55FFFF.toInt()) {
        points.removeAll { it.name.equals(name, ignoreCase = true) }
        points += Point(name, x, y, z, argb)
        Alert.chat("Added waypoint §e$name §7(${x.toInt()}, ${y.toInt()}, ${z.toInt()})")
    }

    fun remove(name: String): Boolean {
        val removed = points.removeAll { it.name.equals(name, ignoreCase = true) }
        Alert.chat(if (removed) "Removed waypoint §e$name" else "No waypoint named §e$name")
        return removed
    }

    fun clear() {
        points.clear()
        Alert.chat("Cleared all waypoints.")
    }

    fun clearChatWaypoints() {
        points.removeAll { it.fromChat }
    }

    fun list() {
        if (points.isEmpty()) {
            Alert.chat("No waypoints set.")
            return
        }
        Alert.chat("Waypoints: " + points.joinToString(", ") { "${it.name} (${it.x.toInt()},${it.y.toInt()},${it.z.toInt()})" })
    }

    fun parseChatCoords(msg: String): Point? {
        val clean = TextPlain.strip(msg).trim()
        val m = COORDS_RE.find(clean) ?: return null
        val x = m.groupValues[1].toDoubleOrNull() ?: return null
        val y = m.groupValues[2].toDoubleOrNull() ?: return null
        val z = m.groupValues[3].toDoubleOrNull() ?: return null
        val tag = clean.substringBefore(':').takeLast(14).trim().ifEmpty { "Coords" }
        return Point(tag, x, y, z, 0xFF55FF55.toInt(), fromChat = true)
    }

    init {
        on<Login> { clearChatWaypoints() }
        on<World> { clearChatWaypoints() }
        on<ChatPlain> { e -> handleChat(e.text ?: "") }
        on<ChatMsg> { e -> if (e.overlay == 0) handleChat(TextPlain.blob(e.data)) }

        WorldRender.register(this) { ctx ->
            if (!Encoder.live || points.isEmpty()) return@register
            val px = Minecraft.getInstance().player?.x ?: ctx.cam.x
            val py = Minecraft.getInstance().player?.y ?: ctx.cam.y
            val pz = Minecraft.getInstance().player?.z ?: ctx.cam.z
            for (pt in points) {
                if (showBoxes) {
                    ctx.outlineBox(pt.x - 0.5, pt.y, pt.z - 0.5, pt.x + 0.5, pt.y + 1.0, pt.z + 0.5, pt.argb, 2.5f, depth = false)
                }
                if (showLabels) {
                    val dx = pt.x - px
                    val dy = pt.y - py
                    val dz = pt.z - pz
                    val dist = sqrt(dx * dx + dy * dy + dz * dz).toInt()
                    ctx.label(pt.x, pt.y + 1.35, pt.z, "§e${pt.name} §7(${dist}m)")
                }
            }
        }
    }

    private fun handleChat(raw: String) {
        if (!chatCoords || !Core.inDungeon || ecOn("dungeon waypoints")) return
        val pt = parseChatCoords(raw) ?: return
        points.removeAll { it.name.equals(pt.name, ignoreCase = true) }
        points += pt
    }
}
