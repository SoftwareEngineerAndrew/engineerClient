package com.engineerclient.dungeon

import com.adm.features.impl.dungeon.map.DungeonScan
import com.adm.features.impl.dungeon.map.tile.DungeonRoom
import com.adm.utils.ServerUtils
import com.adm.utils.modMessage
import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.engineerclient.culling.EntityVisibilityBridge
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import io.github.aeterna.Aeterna
import io.github.aeterna.Tunables
import java.nio.file.Files
import java.nio.file.Path
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import net.minecraft.client.Minecraft
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.decoration.ArmorStand

/**
 * Debug: one key (Visibility > Dump Entities, unbound by default) writes everything the client knows about every loaded entity
 * to config/engineerclient/entity-dumps/entities-<time>.jsonl: line 1 = context (you, room, floor, tick, ping, ghost tunables),
 * then one JSON object per entity (identity, position / old position / motion / interpolation, collision + flags, bounding box,
 * riding, living state, equipment, effects, attributes, synched data, armor-stand pose, Hypixel name stand pairing, the dungeon
 * room under it and its checkmark, and the Ghost Mobs packet history: last packet kind, count, kinds seen, ticks since heard).
 * Gathered on the client thread at the key press, written on a virtual thread. For telling ghosts (died out of range) from live
 * mobs: compare their fields in a dump taken while looking at both.
 */
object EntityDump {
    private val mc: Minecraft get() = Minecraft.getInstance()
    private val STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")

    fun dump() {
        val level = mc.level ?: return
        val player = mc.player ?: return
        val lines = ArrayList<String>(512)
        val now = GhostMobs.tickNow()
        lines += JsonObject().apply {
            addProperty("kind", "context")
            addProperty("time", LocalDateTime.now().toString())
            addProperty("ghostTick", now)
            addProperty("gameTime", level.gameTime)
            addProperty("pingMs", ServerUtils.averagePing)
            addProperty("pingTicks", ServerUtils.pingTicks)
            addProperty("inDungeons", DungeonUtils.inDungeons)
            addProperty("inBoss", DungeonUtils.inBoss)
            addProperty("floor", DungeonUtils.floor?.toString())
            addProperty("room", DungeonUtils.currentRoomName)
            add("you", vec(player.x, player.y, player.z))
            addProperty("youYaw", player.yRot); addProperty("youPitch", player.xRot)
            addProperty("ghostTunables", Tunables.describeGhostMobs())
            addProperty("ghostLine", GhostMobs.line())
            addProperty("entityCount", level.entityCount)
        }.toString()
        var n = 0
        for (e in level.entitiesForRendering()) {
            lines += try { entity(e, player, now).toString() } catch (t: Throwable) {
                JsonObject().apply { addProperty("kind", "error"); addProperty("id", e.id); addProperty("error", t.toString()) }.toString()
            }
            n++
        }
        val dir = mc.gameDirectory.toPath().resolve("config/engineerclient/entity-dumps")
        val file = dir.resolve("entities-" + LocalDateTime.now().format(STAMP) + ".jsonl")
        Thread.ofVirtual().name("ec-entity-dump").start {
            try {
                Files.createDirectories(dir)
                Files.write(file, lines)
                Aeterna.LOG.info("[ENTDUMP][WRITE] file={} entities={} ghostTick={}", file, n, now)
            } catch (t: Throwable) {
                Aeterna.LOG.warn("[ENTDUMP][FAIL] file={} error={}", file, t.toString())
            }
        }
        modMessage("§7Entity dump: §f$n §7entities -> §f${file.fileName}")
    }

    private fun vec(x: Double, y: Double, z: Double) = JsonArray().apply { add(x); add(y); add(z) }

    private fun roomAt(x: Double, z: Double): DungeonRoom? {
        val col = (Math.floor(x).toInt() + 201) shr 5
        val row = (Math.floor(z).toInt() + 201) shr 5
        if (col !in 0..5 || row !in 0..5) return null
        return DungeonScan.tiles.getOrNull(row * 6 + col)?.room
    }

    private fun entity(e: Entity, player: Entity, now: Int): JsonObject = JsonObject().apply {
        addProperty("kind", "entity")
        addProperty("id", e.id)
        addProperty("uuid", e.uuid.toString())
        addProperty("uuidVersion", e.uuid.version())
        addProperty("type", BuiltInRegistries.ENTITY_TYPE.getKey(e.type).toString())
        addProperty("class", e.javaClass.simpleName)
        addProperty("name", e.name.string)
        e.customName?.let { addProperty("customName", it.string) }
        addProperty("customNameVisible", e.isCustomNameVisible)
        addProperty("alive", e.isAlive)
        addProperty("removed", e.isRemoved)
        e.removalReason?.let { addProperty("removalReason", it.name) }
        addProperty("tickCount", e.tickCount)
        add("pos", vec(e.x, e.y, e.z))
        add("posOld", vec(e.xOld, e.yOld, e.zOld))
        add("posO", vec(e.xo, e.yo, e.zo))
        e.deltaMovement.let { add("motion", vec(it.x, it.y, it.z)) }
        addProperty("yaw", e.yRot); addProperty("pitch", e.xRot)
        addProperty("dist", Math.sqrt(player.distanceToSqr(e)))
        addProperty("onGround", e.onGround())
        addProperty("hCollision", e.horizontalCollision)
        addProperty("vCollision", e.verticalCollision)
        addProperty("noPhysics", e.noPhysics)
        addProperty("noGravity", e.isNoGravity)
        addProperty("invisible", e.isInvisible)
        addProperty("invisibleToYou", e.isInvisibleTo(player as net.minecraft.world.entity.player.Player))
        addProperty("invulnerable", e.isInvulnerable)
        addProperty("pickable", e.isPickable)
        addProperty("attackable", e.isAttackable)
        addProperty("pushable", e.isPushable)
        addProperty("silent", e.isSilent)
        addProperty("glowingTag", e.hasGlowingTag())
        addProperty("glowing", e.isCurrentlyGlowing)
        addProperty("onFire", e.isOnFire)
        addProperty("inWater", e.isInWater)
        addProperty("fallDistance", e.fallDistance)
        addProperty("crouching", e.isShiftKeyDown); addProperty("sprinting", e.isSprinting)
        e.boundingBox.let { add("bbox", JsonArray().apply { add(it.minX); add(it.minY); add(it.minZ); add(it.maxX); add(it.maxY); add(it.maxZ) }) }
        addProperty("bbWidth", e.bbWidth); addProperty("bbHeight", e.bbHeight)
        e.getInterpolation().let { h ->
            addProperty("interpActive", h.hasActiveInterpolation())
            h.target()?.let { t -> add("interpTarget", vec(t.position().x, t.position().y, t.position().z)) }
        }
        e.vehicle?.let { addProperty("vehicle", it.id) }
        if (e.passengers.isNotEmpty()) add("passengers", JsonArray().apply { e.passengers.forEach { add(it.id) } })
        addProperty("lineOfSight", (player as LivingEntity).hasLineOfSight(e))
        // synched data: every value the server set away from its default
        e.entityData.nonDefaultValues?.let { vals ->
            add("data", JsonArray().apply { vals.forEach { v -> add(JsonObject().apply { addProperty("idx", v.id()); addProperty("value", v.value().toString().take(300)) }) } })
        }
        if (e is LivingEntity) {
            addProperty("health", e.health); addProperty("maxHealth", e.maxHealth)
            addProperty("absorption", e.absorptionAmount)
            addProperty("deathTime", e.deathTime); addProperty("hurtTime", e.hurtTime)
            addProperty("deadOrDying", e.isDeadOrDying)
            addProperty("headYaw", e.yHeadRot); addProperty("bodyYaw", e.yBodyRot)
            addProperty("usingItem", e.isUsingItem); addProperty("swinging", e.isSwinging); addProperty("swingAnim", e.getSwingAnimation(0f))
            addProperty("walkSpeed", e.walkAnimation.speed()); addProperty("walkPos", e.walkAnimation.position())
            addProperty("scale", e.scale); addProperty("baby", e.isBaby)
            addProperty("armor", e.armorValue)
            add("equipment", JsonObject().apply {
                for (slot in EquipmentSlot.entries) {
                    val s = e.getItemBySlot(slot)
                    if (s.isEmpty) continue
                    add(slot.name, JsonObject().apply {
                        addProperty("item", BuiltInRegistries.ITEM.getKey(s.item).toString())
                        addProperty("count", s.count)
                        addProperty("name", s.hoverName.string)
                        addProperty("componentsHash", s.componentsPatch.hashCode())
                        addProperty("componentsVersion", io.github.aeterna.ItemRoots.componentVersion(s))
                    })
                }
            })
            add("effects", JsonArray().apply {
                e.activeEffects.forEach { fx -> add("${fx.effect.registeredName} amp ${fx.amplifier} dur ${fx.duration}") }
            })
            add("attributes", JsonArray().apply {
                e.attributes.syncableAttributes.forEach { a -> add("${a.attribute.registeredName} base ${a.baseValue} value ${a.value} mods ${a.modifiers.size}") }
            })
        }
        if (e is ArmorStand) {
            addProperty("marker", e.isMarker); addProperty("small", e.isSmall); addProperty("showArms", e.showArms())
            addProperty("noBasePlate", !e.showBasePlate())
            addProperty("headPose", e.headPose.toString())
            // Hypixel's name stand sits at mob id + 1 (+3 Withermancer)
            e.level().getEntity(e.id - 1)?.let { addProperty("ownerMinus1", BuiltInRegistries.ENTITY_TYPE.getKey(it.type).toString() + "#" + it.id) }
            e.level().getEntity(e.id - 3)?.let { addProperty("ownerMinus3", BuiltInRegistries.ENTITY_TYPE.getKey(it.type).toString() + "#" + it.id) }
            addProperty("ghostTag", GhostMobs.isGhostTag(e))
        } else {
            e.level().getEntity(e.id + 1)?.let { s -> if (s is ArmorStand) addProperty("standPlus1", s.customName?.string ?: "(no name)") }
            e.level().getEntity(e.id + 3)?.let { s -> if (s is ArmorStand) addProperty("standPlus3", s.customName?.string ?: "(no name)") }
        }
        roomAt(e.x, e.z)?.let { r ->
            addProperty("roomName", r.name); addProperty("roomCheckmark", r.checkmark.name); addProperty("roomType", r.type.name)
        }
        val g = e as GhostState
        addProperty("ghost", g.`ec$ghost`())
        addProperty("heardTick", g.`ec$ghostHeardTick`())
        addProperty("ticksSinceHeard", if (g.`ec$ghostHeardTick`() < 0) -1 else now - g.`ec$ghostHeardTick`())
        addProperty("idEverActivated", GhostMobs.wasActivated(e.id))
        addProperty("spokeSinceAdd", g.`ec$ghostKinds`() and GhostMobs.SPEAK_MASK != 0)
        addProperty("dwellSince", g.`ec$ghostDwellSince`())
        addProperty("firstHeardTick", g.`ec$ghostFirstTick`())
        addProperty("packets", g.`ec$ghostPackets`())
        val lk = g.`ec$ghostLastKind`()
        addProperty("lastPacket", if (lk < 0) "none" else GhostMobs.KIND_NAMES[lk])
        add("packetKinds", JsonArray().apply { for (i in GhostMobs.KIND_NAMES.indices) if (g.`ec$ghostKinds`() and (1 shl i) != 0) add(GhostMobs.KIND_NAMES[i]) })
        addProperty("starredOrHighlighted", EntityVisibilityBridge.isStarredOrHighlighted(e))
    }
}
