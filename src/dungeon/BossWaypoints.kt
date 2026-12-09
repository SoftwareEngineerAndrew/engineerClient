package com.engineerclient.dungeon

import com.engineerclient.EngineerClient
import com.google.gson.GsonBuilder
import com.google.gson.JsonParser
import com.mojang.brigadier.arguments.DoubleArgumentType
import com.mojang.brigadier.arguments.StringArgumentType
import com.mojang.brigadier.builder.ArgumentBuilder
import com.mojang.brigadier.context.CommandContext
import com.adm.events.BlockInteractEvent
import com.adm.events.RenderExtractEvent
import com.adm.events.core.on
import com.adm.features.impl.dungeon.dungeonwaypoints.DungeonWaypoints
import com.adm.utils.Color
import com.adm.utils.render.drawText
import com.engineerclient.render.overlay.OverlayKeys
import com.engineerclient.render.overlay.OverlayLayer
import com.engineerclient.render.overlay.OverlayOwner
import com.adm.utils.skyblock.dungeon.M7Phases
import com.adm.utils.skyblock.dungeon.DungeonUtils
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback
import net.fabricmc.fabric.api.client.command.v2.ClientCommands.argument
import net.fabricmc.fabric.api.client.command.v2.ClientCommands.literal
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.CopyOnWriteArrayList

object BossWaypoints {
    private var editMode = false

    private class Waypoint(
        val x: Double, val y: Double, val z: Double, val dx: Double, val dy: Double, val dz: Double,
        val color: String, val throughWall: Boolean, val floor: Int? = null, val phase: String? = null, var label: String? = null,
    ) {
        @Transient private var box: AABB? = null
        @Transient private var parsed: Color? = null
        @Transient private var top: Vec3? = null
        fun box() = box ?: AABB(x, y, z, x + dx, y + dy, z + dz).also { box = it }
        fun color() = parsed ?: Color(color).also { parsed = it }
        fun top() = top ?: Vec3(x + dx / 2, y + dy + 0.5, z + dz / 2).also { top = it }
        fun showsIn(f: Int?, p: String?) = (floor == null || floor == f) && (phase == null || phase == p)
        fun at(px: Double, py: Double, pz: Double) = x == px && y == py && z == pz
        fun near(px: Double, py: Double, pz: Double, r: Double) = (x - px) * (x - px) + (y - py) * (y - py) + (z - pz) * (z - pz) < r * r
    }

    private val waypoints = CopyOnWriteArrayList<Waypoint>()
    // content version of the waypoint list, bumped by every mutation (add / remove / clear / load) right where it happens.
    // Retained layer key = version + floor + phase (what showsIn() filters on); a waypoint's box/colour/depth are immutable.
    // Was: identity hashes of the shown waypoints (collisions; a list replaced by load() with equal-hash objects stayed stale).
    private val version = com.engineerclient.render.overlay.ContentVersion()
    private val layer = OverlayLayer(OverlayOwner.BOSS_WAYPOINTS, "boss")
    private val gson = GsonBuilder().create()
    private val dir get() = EngineerClient.mc.gameDirectory.toPath().resolve("config")
    private val file get() = dir.resolve("engineerclient").resolve("boss-waypoints.json")

    private fun shown() = DungeonUtils.inDungeons && DungeonUtils.inBoss

    private fun floorNow() = DungeonUtils.floor?.floorNumber

    private fun phaseNow() = DungeonUtils.getF7Phase().takeIf { it != M7Phases.Unknown }?.name

    init {
        load()

        on<RenderExtractEvent> {
            if (!shown() || waypoints.isEmpty()) return@on
            val f = floorNow(); val phase = DungeonUtils.getF7Phase(); val p = phase.takeIf { it != M7Phases.Unknown }?.name
            val key = OverlayKeys.versioned(OverlayKeys.L_BOSS_WAYPOINTS, version.value.toLong(), (f ?: Int.MIN_VALUE).toLong(), phase.ordinal.toLong())
            layer.draw(this, key) { batch ->
                for (i in waypoints.indices) { val w = waypoints[i]; if (w.showsIn(f, p)) batch.filled(w.box(), w.color(), depth = !w.throughWall) }
            }
            for (i in waypoints.indices) {
                val w = waypoints[i]
                if (!w.showsIn(f, p)) continue
                w.label?.let { drawText(it, w.top(), DungeonWaypoints.titleScale, !w.throughWall) }
            }
        }

        on<BlockInteractEvent> {
            if (!editMode || !shown()) return@on
            val x = pos.x.toDouble(); val y = pos.y.toDouble(); val z = pos.z.toDouble()
            val existing = waypoints.firstOrNull { it.at(x, y, z) }
            if (existing != null) { waypoints.remove(existing); version.bump() } else add(x, y, z, 1.0, 1.0, 1.0)
            save()
        }

        ClientCommandRegistrationCallback.EVENT.register { dispatcher, _ ->
            for (name in EngineerClient.COMMANDS) dispatcher.register(literal(name).then(literal("waypoint")
                .then(literal("add").then(xyz(
                    { (x, y, z) -> add(x, y, z, 1.0, 1.0, 1.0); save() },
                    num("dx").then(num("dy").then(num("dz").executes { ctx ->
                        val (x, y, z) = coords(ctx)
                        add(x, y, z, d(ctx, "dx"), d(ctx, "dy"), d(ctx, "dz")); save(); 1
                    }))
                )))
                .then(literal("remove").then(xyz(
                    { (x, y, z) -> remove(x, y, z, 0.5) },
                    num("radius").executes { ctx -> val (x, y, z) = coords(ctx); remove(x, y, z, d(ctx, "radius")); 1 }
                )))
                .then(literal("label").then(num("x").then(num("y").then(num("z")
                    .executes { ctx -> val (x, y, z) = coords(ctx); label(x, y, z, null); 1 }
                    .then(argument("text", StringArgumentType.greedyString()).executes { ctx ->
                        val (x, y, z) = coords(ctx); label(x, y, z, StringArgumentType.getString(ctx, "text")); 1
                    })))))
                .then(literal("edit").executes { toggleEdit(); 1 })
                .then(literal("clear").executes { waypoints.clear(); version.bump(); save(); EngineerClient.msg("§7Boss waypoints cleared."); 1 })))
        }
        EngineerClient.HELP += "§f /adm waypoint§7 add|remove <x y z> [dx dy dz | radius], label <x y z> [text], edit, clear — boss waypoints (Waypoints)"
    }

    private fun d(ctx: CommandContext<FabricClientCommandSource>, name: String) = DoubleArgumentType.getDouble(ctx, name)
    private fun coords(ctx: CommandContext<FabricClientCommandSource>) = Triple(d(ctx, "x"), d(ctx, "y"), d(ctx, "z"))

    private fun num(name: String) = argument(name, DoubleArgumentType.doubleArg())

    private fun xyz(run: (Triple<Double, Double, Double>) -> Unit, more: ArgumentBuilder<FabricClientCommandSource, *>) =
        num("x").then(num("y").then(num("z").executes { ctx -> run(coords(ctx)); 1 }.then(more)))

    private fun toggleEdit() {
        editMode = !editMode
        EngineerClient.msg("§7Waypoint edit mode: ${if (editMode) "§aon" else "§coff"}")
    }

    private fun add(x: Double, y: Double, z: Double, dx: Double, dy: Double, dz: Double) {
        if (waypoints.any { it.at(x, y, z) }) return
        waypoints += Waypoint(x, y, z, dx, dy, dz, DungeonWaypoints.color.hex(true), !DungeonWaypoints.depthCheck, floorNow(), phaseNow())
        version.bump()
    }

    private fun label(x: Double, y: Double, z: Double, text: String?) {
        val w = waypoints.minByOrNull { (it.x - x) * (it.x - x) + (it.y - y) * (it.y - y) + (it.z - z) * (it.z - z) }
            ?.takeIf { it.near(x, y, z, 1.5) } ?: return EngineerClient.msg("§cNo waypoint there.")
        w.label = text
        save()
    }

    private fun remove(x: Double, y: Double, z: Double, radius: Double) {
        val before = waypoints.size
        if (waypoints.removeIf { it.near(x, y, z, radius) }) version.bump()
        save()
        EngineerClient.msg("§7Removed ${before - waypoints.size} waypoint(s).")
    }

    private fun save() {
        runCatching {
            Files.createDirectories(file.parent)
            val tmp = file.resolveSibling("boss-waypoints.json.tmp")
            Files.writeString(tmp, gson.toJson(mapOf("waypoints" to waypoints)))
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        }.onFailure { EngineerClient.logger.warn("[ec] Couldn't save boss waypoints", it) }
    }

    private fun load() {
        runCatching {
            if (Files.exists(file)) {
                gson.fromJson(Files.readString(file), Saved::class.java)?.waypoints?.let { waypoints += it; version.bump() }
                return
            }
            // First run: import ADM waypoints (colours stored as 0..1 floats).
            val legacy = dir.resolve("blade-addons-waypoints.json")
            if (!Files.exists(legacy)) return
            for (e in JsonParser.parseString(Files.readString(legacy)).asJsonObject.getAsJsonArray("waypoints")) {
                val o = e.asJsonObject
                fun f(k: String) = o.get(k).asDouble
                fun c(k: String) = (o.get(k).asFloat * 255).toInt().coerceIn(0, 255)
                val color = Color(c("r"), c("g"), c("b"), o.get("a").asFloat).hex(true)
                waypoints += Waypoint(f("x"), f("y"), f("z"), f("dx"), f("dy"), f("dz"), color, o.get("throughWall")?.asBoolean ?: false)
                version.bump()
            }
            save()
        }.onFailure {
            EngineerClient.logger.error("[ec] Couldn't read boss waypoints", it)
            // Next save rewrites from what loaded: back up unreadable file.
            runCatching { if (Files.exists(file)) Files.copy(file, file.resolveSibling("boss-waypoints.json.bak"), StandardCopyOption.REPLACE_EXISTING) }
        }
    }

    private class Saved(val waypoints: List<Waypoint>?)
}
