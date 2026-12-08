package com.adm.features.impl.render

import com.adm.AdmMod
import com.adm.AdmMod.mc
import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency
import com.adm.clickgui.settings.impl.*
import com.adm.events.*
import com.adm.events.core.*
import com.adm.features.Module
import com.adm.features.impl.dungeon.dungeonwaypoints.DungeonWaypoints
import com.adm.utils.*
import com.adm.utils.Color.Companion.withAlpha
import com.adm.utils.network.WebUtils.fetchJson
import com.adm.utils.render.*
import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.google.gson.JsonObject
import com.mojang.authlib.GameProfile
import com.mojang.blaze3d.vertex.PoseStack
import kotlinx.coroutines.launch
import net.fabricmc.fabric.api.client.rendering.v1.RenderStateDataKey
import net.minecraft.client.renderer.entity.state.AvatarRenderState
import net.minecraft.core.BlockPos
import net.minecraft.core.particles.ParticleTypes
import net.minecraft.network.protocol.game.ServerboundUseItemPacket
import net.minecraft.world.item.Items
import net.minecraft.world.phys.*
import java.util.UUID
import kotlin.math.*

object GyroWand : Module(name = "Gyro Wand", description = "Shows area of effect and cooldown of the Gyrokinetic Wand.") {
    private val color by ColorSetting("Color", Colors.MINECRAFT_DARK_PURPLE.withAlpha(0.5f), true, desc = "The color of the Gyrokinetic Wand range.")
    private val showCooldown by BooleanSetting("Show Cooldown", true, desc = "Shows the cooldown of the Gyrokinetic Wand.")
    private val cooldownColor by ColorSetting("Cooldown Color", Colors.MINECRAFT_RED.withAlpha(0.5f), true, desc = "The color of the cooldown of the Gyrokinetic Wand.").withDependency { showCooldown }
    private val depthCheck by BooleanSetting("Depth Check", true, desc = "Whether or not the cylinder should have a depth check.")

    private var groupStart = 0L; private var groupY = 0.0; private var groupSize = 0; private var castAt = 0L; private var usedAt = 0L
    private var cachedTick = Long.MIN_VALUE; private var cachedX = Double.NaN; private var cachedY = Double.NaN; private var cachedZ = Double.NaN
    private var cachedYaw = Float.NaN; private var cachedPitch = Float.NaN; private var cachedCrouch = false; private var cachedCenter: Vec3? = null
    private fun cooling(now: Long) = now - castAt < DungeonUtils.getAbilityCooldown(30_000L)

    init {
        on<ParticleEvent> {
            if (xd != 0.0 || yd != 0.0 || zd != 0.0 || particle !== ParticleTypes.WITCH) return@on
            val now = System.currentTimeMillis(); if (cooling(now) || now - usedAt > 200L + ServerUtils.averagePing) return@on
            if (groupSize == 0 || now - groupStart > 120L || abs(y - groupY) > 0.02) { groupStart = now; groupY = y; groupSize = 1 } else if (++groupSize >= 5) { castAt = now; groupSize = 0 }
        }
        onSend<ServerboundUseItemPacket> { if (mc.player?.mainHandItem?.itemId == "GYROKINETIC_WAND") usedAt = System.currentTimeMillis() }
        on<RenderExtractEvent> {
            val p = mc.player ?: return@on; val held = p.mainHandItem; if (!held.`is`(Items.BLAZE_ROD) || held.itemId != "GYROKINETIC_WAND") return@on
            val level = mc.level ?: return@on; val tick = level.gameTime
            val center = if (tick == cachedTick && p.x == cachedX && p.y == cachedY && p.z == cachedZ && p.yRot == cachedYaw && p.xRot == cachedPitch && p.isCrouching == cachedCrouch) cachedCenter
            else {
                val hit = Etherwarp.getEtherPos(p.position(), 25.0); val b = hit.pos
                val c = if (b != null && hit.state?.isAir == false && level.getBlockState(b.above()).getCollisionShape(level, b.above()).isEmpty) Vec3(b.x + 0.5, b.y + 1.0, b.z + 0.5) else null
                cachedTick = tick; cachedX = p.x; cachedY = p.y; cachedZ = p.z; cachedYaw = p.yRot; cachedPitch = p.xRot; cachedCrouch = p.isCrouching; cachedCenter = c; c
            } ?: return@on
            drawCylinder(center, 10f, 0.3f, if (showCooldown && cooling(System.currentTimeMillis())) cooldownColor else color, 64, depth = depthCheck)
        }
        on<LevelEvent.Load> { castAt = 0L; usedAt = 0L; groupSize = 0; cachedTick = Long.MIN_VALUE; cachedCenter = null }
    }
}

object PlayerSize : Module(name = "Player Size", description = "Changes the size of the player.") {
    private val sizeX by NumberSetting("Size X", 1f, -1.0..3.0, 0.1, desc = "X scale of your client side size.")
    private val sizeY by NumberSetting("Size Y", 1f, -1.0..3.0, 0.1, desc = "Y scale of your client side size.")
    private val sizeZ by NumberSetting("Size Z", 1f, -1.0..3.0, 0.1, desc = "Z scale of your client side size.")
    private val customSizes by BooleanSetting("Show Custom Sizes", true, desc = "Other players' custom sizes.")
    private data class CustomSize(val x: Float, val y: Float, val z: Float)
    @Volatile private var customSizeById: Map<UUID, CustomSize> = emptyMap(); private var fetchedAt = 0L

    @JvmStatic fun preRenderCallbackScaleHook(state: AvatarRenderState, matrix: PoseStack) {
        if (!enabled) return; val id = state.getData(GAME_PROFILE_KEY)?.id ?: return
        val x: Float; val y: Float; val z: Float
        if (id == mc.player?.gameProfile?.id) { x = sizeX; y = sizeY; z = sizeZ } else {
            if (!customSizes) return; val now = System.currentTimeMillis()
            if (fetchedAt == 0L || now - fetchedAt >= 1_800_000L) { fetchedAt = now; AdmMod.scope.launch { loadCustomSizes() } }
            val c = customSizeById[id] ?: return; x = c.x; y = c.y; z = c.z
        }
        if (x == 1f && y == 1f && z == 1f) return; if (y < 0) matrix.translate(0f, y * 2, 0f); matrix.scale(x, y, z)
        state.nameTagAttachment?.let { state.nameTagAttachment = Vec3(it.x, (it.y + 0.15) * abs(y), it.z) }
    }

    private suspend fun loadCustomSizes() {
        val data = fetchJson<JsonObject>("https://api.noamm.org/cosmeticPeople.json").getOrNull() ?: return
        fun JsonObject.sz(k: String) = get(k)?.takeIf { it.isJsonPrimitive }?.asFloat ?: 1f
        customSizeById = data.entrySet().mapNotNull { (k, v) ->
            val o = v as? JsonObject ?: return@mapNotNull null; val s = CustomSize(o.sz("sizeX"), o.sz("sizeY"), o.sz("sizeZ"))
            if (s.x == 1f && s.y == 1f && s.z == 1f) null else runCatching { UUID.fromString(k) }.getOrNull()?.let { it to s }
        }.toMap()
    }
    @JvmStatic val GAME_PROFILE_KEY: RenderStateDataKey<GameProfile> = RenderStateDataKey.create { "engineerclient:game_profile" }
}

object TemporaryWaypoints {
    private val partyRegex = Regex("^Party > (?:\\[[^]]*?])? ?(\\w{1,16})(?: [ቾ⚒])?: x: (-?\\d+), y: (-?\\d+), z: (-?\\d+).*")
    private val allChatRegex = Regex("^(?:Co-op > )?(?:\\[\\d+] )?(?:\\S+ )?(?:\\[[^]]*?] )?(\\w{1,16})(?: [ቾ⚒])?: x: (-?\\d+), y: (-?\\d+), z: (-?\\d+).*")
    private val temporaryWaypoints = mutableListOf<Waypoint>()
    private val colors = arrayOf(Colors.MINECRAFT_GOLD, Colors.MINECRAFT_GREEN, Colors.MINECRAFT_LIGHT_PURPLE, Colors.MINECRAFT_DARK_AQUA, Colors.MINECRAFT_YELLOW, Colors.MINECRAFT_DARK_RED, Colors.WHITE, Colors.MINECRAFT_DARK_PURPLE, Colors.MINECRAFT_BLUE, Colors.MINECRAFT_RED, Colors.MINECRAFT_DARK_GREEN)

    init {
        on<MessageEvent.Chat> {
            if (!DungeonWaypoints.partyWaypoints || !message.contains("x: ")) return@on
            val m = partyRegex.matchEntire(message) ?: (if (DungeonWaypoints.allChatWaypoints && !message.startsWith("Party > ")) allChatRegex.matchEntire(message) else null) ?: return@on
            val (name, x, y, z) = m.destructured; if (name == mc.player?.name?.string && !DungeonWaypoints.personalWaypoints) return@on
            val xi = x.toIntOrNull() ?: return@on; val yi = y.toIntOrNull() ?: return@on; val zi = z.toIntOrNull() ?: return@on
            if (abs(xi) > 5000 || abs(yi) > 5000 || abs(zi) > 5000) return@on modMessage("§cWaypoint out of bounds.")
            if (temporaryWaypoints.any { it.blockPos.x == xi && it.blockPos.y == yi && it.blockPos.z == zi }) return@on modMessage("§cWaypoint already exists at $xi, $yi, $zi.")
            modMessage("§aAdded temporary waypoint at §6$xi§r, §3$yi§r, §d$zi§r.")
            temporaryWaypoints.add(Waypoint("§6$name", BlockPos(xi, yi, zi), if (DungeonWaypoints.randomChatColor) colors.random() else DungeonWaypoints.chatWaypointColor, DungeonWaypoints.chatWaypointSeconds * 1000L))
        }
        on<RenderExtractEvent> {
            if (temporaryWaypoints.isEmpty()) return@on; val p = mc.player; val now = System.currentTimeMillis(); val arrival = DungeonWaypoints.removeOnArrival; val it = temporaryWaypoints.iterator()
            while (it.hasNext()) {
                val w = it.next(); if (now > w.timeAdded + w.duration) { it.remove(); continue }
                if (arrival && p != null) { if (p.blockPosition().distSqr(w.blockPos) >= 25.0) w.away = true else if (w.away) { it.remove(); continue } }
                if (p == null) continue; val dist = p.blockPosition().distManhattan(w.blockPos)
                if (dist != w.labelDist) { w.labelDist = dist; w.label = "${w.name} §f(§3${dist}m§f)" }
                drawWireFrameBox(w.box, w.color, depth = false); drawBeaconBeam(w.blockPos, w.color); drawText(w.label, w.labelPos, max(1f, dist * 0.05f), false)
            }
        }
        on<LevelEvent.Load> { temporaryWaypoints.clear() }
    }
    private class Waypoint(val name: String, val blockPos: BlockPos, val color: Color, val duration: Long, val timeAdded: Long = System.currentTimeMillis()) {
        var away = false; val box = AABB(blockPos); val labelPos: Vec3 = Vec3.atCenterOf(blockPos).add(0.0, 1.7, 0.0); var labelDist = -1; var label = ""
    }
}
