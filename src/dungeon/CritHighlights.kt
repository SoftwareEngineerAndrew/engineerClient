package com.engineerclient.dungeon

import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency
import com.adm.clickgui.settings.impl.BooleanSetting
import com.adm.clickgui.settings.impl.ColorSetting
import com.adm.clickgui.settings.impl.NumberSetting
import com.adm.events.LevelEvent
import com.adm.events.RenderExtractEvent
import com.adm.events.TickEvent
import com.adm.events.core.on
import com.adm.events.core.onReceive
import com.adm.features.Category
import com.adm.features.Module
import com.adm.utils.Color
import com.adm.utils.itemId
import com.adm.utils.render.BoxBatch
import com.engineerclient.render.overlay.OverlayDynamic
import com.engineerclient.render.overlay.OverlayOwner
import com.adm.utils.skyblock.dungeon.DungeonClass
import com.adm.utils.skyblock.dungeon.DungeonUtils
import net.fabricmc.fabric.api.event.player.AttackEntityCallback
import net.minecraft.network.protocol.game.ClientboundAddEntityPacket
import net.minecraft.util.Mth
import net.minecraft.world.InteractionResult
import net.minecraft.world.entity.EntityTypes
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.entity.item.ItemEntity
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.phys.Vec3
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.math.cos

object CritHighlights : Module(
    name = "Crit Highlights",
    category = Category.DUNGEON,
    description = "Boxes mobs that take extra damage; worked out client side, so lag shifts it.",
    key = null,
) {
    private val iced by BooleanSetting("Iced Mobs", true, desc = "Mobs frozen by Ice Spray.")
    private val icedOutline by ColorSetting("Iced Outline", Color(-5383962), true, desc = "Iced box outline.").withDependency { iced }
    private val icedFill by ColorSetting("Iced Fill", Color(1353563366), true, desc = "Iced box fill.").withDependency { iced }
    private val blade by BooleanSetting("Adaptive Blade Hits", true, desc = "As Archer, mobs you hit with the Adaptive Blade.")
    private val bladeOutline by ColorSetting("Blade Outline", Color(255, 170, 0, 1f), true, desc = "Blade box outline.").withDependency { blade }
    private val bladeFill by ColorSetting("Blade Fill", Color(255, 170, 0, 0.3f), true, desc = "Blade box fill.").withDependency { blade }
    private val lineWidth by NumberSetting("Line Width", 3f, 0.0..10.0, 0.5f, desc = "Outline width.")

    // wiki: Ice Spray cone 7 long, 60 deg wide, through walls, freeze 5 s
    private const val SPRAY_RANGE = 7.0
    private val SPRAY_CONE = cos(Math.toRadians(30.0))
    private const val FROZEN_TICKS = 100
    // wiki: Archer melee with Adaptive Blade (id STONE_BLADE) -> +10% from own arrows for 5 s
    private const val BLADE_TICKS = 100

    private val spawned = ConcurrentLinkedQueue<Int>()
    private val waiting = ArrayList<IntArray>()
    private val frozen = LinkedHashMap<LivingEntity, Int>()
    private val bladed = LinkedHashMap<LivingEntity, Int>()
    @Volatile private var serverTicks = 0
    private var heldSprayAt = -100

    private fun isSpray(stack: ItemStack) = stack.itemId.let { it == "ICE_SPRAY_WAND" || it == "STARRED_ICE_SPRAY_WAND" }
    private fun isBlade(stack: ItemStack) = stack.itemId.let { it == "STONE_BLADE" || it == "STARRED_STONE_BLADE" }

    private fun clear() { spawned.clear(); waiting.clear(); frozen.clear(); bladed.clear() }

    init {
        AttackEntityCallback.EVENT.register { player, level, _, entity, _ ->
            if (level.isClientSide && enabled && blade && DungeonUtils.inDungeons && entity is LivingEntity && entity !is Player &&
                DungeonUtils.currentDungeonPlayer.clazz == DungeonClass.ARCHER && isBlade(player.mainHandItem)
            ) bladed[entity] = serverTicks + BLADE_TICKS
            InteractionResult.PASS
        }
        onReceive<ClientboundAddEntityPacket> { if (iced && type == EntityTypes.ITEM) spawned.add(id) }
        on<TickEvent.Server> { serverTicks++ }
        on<LevelEvent.Load> { clear(); heldSprayAt = -100 }

        on<TickEvent.End> {
            val level = mc.level ?: return@on
            val me = mc.player ?: return@on
            val now = serverTicks
            if (!DungeonUtils.inDungeons) { clear(); return@on }
            frozen.entries.removeIf { now >= it.value || it.key.isRemoved || it.key.isDeadOrDying }
            bladed.entries.removeIf { now >= it.value || it.key.isRemoved || it.key.isDeadOrDying }
            if (!iced) { spawned.clear(); waiting.clear(); return@on }
            if (isSpray(me.mainHandItem)) heldSprayAt = now

            // a spray drops short-lived ICE item entities
            while (true) waiting += intArrayOf(spawned.poll() ?: break, 5)
            var ice = false
            val it = waiting.iterator()
            while (it.hasNext()) {
                val w = it.next()
                val item = level.getEntity(w[0]) as? ItemEntity
                if (item != null) { it.remove(); if (item.item.`is`(Items.ICE)) ice = true }
                else if (--w[1] < 0) it.remove()
            }
            if (!ice) return@on

            val sprayers = DungeonUtils.dungeonTeammates.mapNotNull { p -> p.entity?.takeIf { isSpray(it.mainHandItem) } }.toMutableList()
            if (sprayers.isEmpty() && now - heldSprayAt < 5) sprayers += me
            for (sprayer in sprayers) freezeInFront(sprayer, now)
        }

        on<RenderExtractEvent> {
            val pt = mc.deltaTracker.getGameTimeDeltaPartialTick(false).toDouble()
            boxes.clear()
            if (blade) for (mob in bladed.keys) box(mob, pt, 0.1, bladeFill, bladeOutline)
            if (iced) for (mob in frozen.keys) box(mob, pt, if (mob in bladed) 0.2 else 0.1, icedFill, icedOutline)
            dynamic.draw(this, boxes)
        }
    }

    // mob boxes follow interpolated positions every frame: instanced (World Overlays)
    private val boxes = BoxBatch()
    private val dynamic = OverlayDynamic(OverlayOwner.CRIT_HIGHLIGHTS, "mobs")

    private fun box(mob: LivingEntity, pt: Double, grow: Double, fill: Color, outline: Color) {
        val box = mob.getDimensions(mob.pose).makeBoundingBox(Mth.lerp(pt, mob.xOld, mob.x), Mth.lerp(pt, mob.yOld, mob.y), Mth.lerp(pt, mob.zOld, mob.z)).inflate(grow)
        boxes.filled(box, fill, depth = true)
        boxes.outline(box, outline, lineWidth, true)
    }

    private fun freezeInFront(sprayer: Player, now: Int) {
        val level = mc.level ?: return
        val eye = sprayer.eyePosition
        val look = sprayer.lookAngle
        val teammates = DungeonUtils.dungeonTeammates.mapNotNullTo(HashSet()) { it.entity }
        for (entity in level.entitiesForRendering()) {
            if (entity !is LivingEntity || entity is ArmorStand || entity === sprayer || entity === mc.player || entity in teammates) continue
            val bb = entity.boundingBox
            val points = listOf(bb.center, Vec3(bb.minX, bb.minY, bb.minZ), Vec3(bb.maxX, bb.minY, bb.minZ), Vec3(bb.minX, bb.minY, bb.maxZ), Vec3(bb.maxX, bb.minY, bb.maxZ),
                Vec3(bb.minX, bb.maxY, bb.minZ), Vec3(bb.maxX, bb.maxY, bb.minZ), Vec3(bb.minX, bb.maxY, bb.maxZ), Vec3(bb.maxX, bb.maxY, bb.maxZ))
            val inCone = points.any { p ->
                val d = p.subtract(eye)
                val len = d.length()
                len <= SPRAY_RANGE && (len < 0.01 || d.dot(look) / len >= SPRAY_CONE)
            }
            if (inCone) frozen[entity] = now + FROZEN_TICKS
        }
    }
}
