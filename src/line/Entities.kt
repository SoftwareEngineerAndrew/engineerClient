package adm.line

import adm.line.Encoder.raw
import adm.line.Values.item
import adm.line.Values.key
import adm.line.Values.xyz
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.network.protocol.game.*
import net.minecraft.world.entity.EntityTypes
import net.minecraft.world.entity.PositionPath
import java.util.UUID

data class Spawn(val id: Int, val uuid: UUID, val type: String, val x: Double, val y: Double, val z: Double, val vx: Double, val vy: Double, val vz: Double, val xRot: Float, val yRot: Float, val head: Float, val data: Int) : Event
class Gone(val ids: IntArray) : Event
class Move(val id: Int, val d: ShortArray, val ticks: IntArray?, val yRot: Float, val xRot: Float, val turned: Boolean, val ground: Boolean) : Event
class Sync(val id: Int, val x: Double, val y: Double, val z: Double, val steps: DoubleArray?, val ticks: IntArray?, val yRot: Float, val xRot: Float, val moved: Boolean, val turned: Boolean, val ground: Boolean) : Event
data class Teleport(val id: Int, val x: Double, val y: Double, val z: Double, val vx: Double, val vy: Double, val vz: Double, val yRot: Float, val xRot: Float, val relative: Set<String>, val ground: Boolean) : Event
data class Head(val id: Int, val yaw: Float) : Event
data class Motion(val id: Int, val vx: Double, val vy: Double, val vz: Double) : Event
class Data(val id: Int, val values: List<Datum>) : Event
class Gear(val id: Int, val slots: List<String>, val items: List<Item?>) : Event
class Riders(val vehicle: Int, val riders: IntArray) : Event
data class Leash(val id: Int, val holder: Int) : Event
data class EntityEvent(val id: Int, val code: Int) : Event
data class Hurt(val id: Int, val yaw: Float) : Event
data class Damage(val id: Int, val type: String, val cause: Int, val direct: Int, val at: DoubleArray?) : Event
data class Animate(val id: Int, val action: Int) : Event
data class Swing(val id: Int, val hand: String, val animation: String) : Event
class Attributes(val id: Int, val values: List<Attribute>) : Event
data class Effect(val id: Int, val effect: String, val amplifier: Int, val ticks: Int, val flags: Int) : Event
data class NoEffect(val id: Int, val effect: String) : Event
data class Pickup(val item: Int, val by: Int, val count: Int) : Event
data class Power(val id: Int, val power: Double) : Event
data class Cart(val id: Int, val steps: String) : Event
data class Vehicle(val x: Double, val y: Double, val z: Double, val yRot: Float, val xRot: Float) : Event
data class LookAt(val x: Double, val y: Double, val z: Double, val entity: Int, val from: String, val to: String, val atEntity: Boolean) : Event

interface Entities : Family {
    override fun handleAddEntity(p: ClientboundAddEntityPacket) {
        val hit = Mates.spawn(p) || Mobs.spawn(p) || Projectiles.spawn(p) || Stands.spawn(p) || Displays.spawn(p) || MiscEntities.spawn(p)
        if (hit) {
            Encoder.claim()
            if (p.getType() !== EntityTypes.PLAYER) EntUuids.record(p.getId(), p.getUUID())
        }
        if ((hit && Encoder.tap != null && !Stands.has(p.getId()) && !Displays.has(p.getId())) || Encoder.all || adm.kit.Bus.wants(Spawn::class.java)) {
            Encoder.emit(p.getMovement().let { m ->
                Spawn(p.getId(), p.getUUID(), BuiltInRegistries.ENTITY_TYPE.getKey(p.getType()).toString(), p.getX(), p.getY(), p.getZ(),
                    m.x, m.y, m.z, p.getXRot(), p.getYRot(), p.getYHeadRot(), p.getData())
            })
        }
    }
    override fun handleRemoveEntities(p: ClientboundRemoveEntitiesPacket) {
        val anyKnown = Mobs.gone(p.entityIds(), Mates::remove, Projectiles::removeOne, Stands::removeOne, Displays::removeOne, MiscEntities::removeOne)
        if (Rooms.on) {
            if (anyKnown) Encoder.claim() else Encoder.drop()
        }
        if (Encoder.tap != null || Encoder.all || adm.kit.Bus.wants(Gone::class.java)) Encoder.emit(Gone(p.entityIds().toIntArray()))
    }
    override fun handleMoveEntity(p: ClientboundMoveEntityPacket) {
        val hit = Mates.move(p) || Mobs.move(p) || Projectiles.move(p) || Stands.move(p) || Displays.move(p) || MiscEntities.move(p)
        val id = Peek.id(p)
        if (hit) Encoder.claim()
        else if (Rooms.on && !isKnownEntity(id)) Encoder.drop()
        if ((hit && Encoder.tap != null && !Stands.has(id) && !Displays.has(id)) || Encoder.all || adm.kit.Bus.wants(Move::class.java)) Encoder.emit(move(p))
    }
    override fun handleEntityPositionSync(p: ClientboundEntityPositionSyncPacket) {
        val hit = Mates.sync(p) || Mobs.sync(p) || Projectiles.sync(p) || Stands.sync(p) || Displays.sync(p) || MiscEntities.sync(p)
        val id = p.id()
        if (hit) Encoder.claim()
        else if (Rooms.on && !isKnownEntity(id)) Encoder.drop()
        if ((hit && Encoder.tap != null && !Stands.has(id) && !Displays.has(id)) || Encoder.all || adm.kit.Bus.wants(Sync::class.java)) Encoder.emit(sync(p))
    }
    override fun handleTeleportEntity(p: ClientboundTeleportEntityPacket) {
        raw {
            p.change().let { c ->
                Teleport(p.id(), c.position().x, c.position().y, c.position().z, c.deltaMovement().x, c.deltaMovement().y, c.deltaMovement().z,
                    c.yRot(), c.xRot(), p.relatives().map { it.name }.toSet(), p.onGround())
            }
        }
    }
    override fun handleRotateMob(p: ClientboundRotateHeadPacket) {
        val hit = Mates.head(p) || Mobs.head(p) || Projectiles.head(p) || Stands.head(p) || Displays.head(p) || MiscEntities.head(p)
        val id = Peek.id(p)
        if (hit) Encoder.claim()
        else if (Rooms.on && !isKnownEntity(id)) Encoder.drop()
        if ((hit && Encoder.tap != null && !Stands.has(id) && !Displays.has(id)) || Encoder.all || adm.kit.Bus.wants(Head::class.java)) Encoder.emit(Head(id, p.getYHeadRot()))
    }
    override fun handleSetEntityMotion(p: ClientboundSetEntityMotionPacket) {
        val id = p.id()
        if (Mobs.motion(p) || Projectiles.motion(p) || MiscEntities.motion(p) || You.motion(p)) {
            Encoder.claim()
            if (Encoder.tap != null || Encoder.all || adm.kit.Bus.wants(Motion::class.java)) {
                Encoder.emit(p.movement().let { Motion(id, it.x, it.y, it.z) })
            }
        } else if (Stands.motion(p) || Displays.motion(p)) {
            Encoder.claim()
            raw { p.movement().let { Motion(id, it.x, it.y, it.z) } }
        } else if (Mates.has(id)) {
            both(id, Mates::motion) { p.movement().let { Motion(id, it.x, it.y, it.z) } }
        } else {
            if (Rooms.on && You.hasKnownSelf() && !isKnownEntity(id)) Encoder.drop()
            raw { p.movement().let { Motion(id, it.x, it.y, it.z) } }
        }
    }
    override fun handleSetEntityData(p: ClientboundSetEntityDataPacket) {
        val id = p.id()
        if (Mobs.standData(p) || Stands.dataPacket(p) || Displays.dataPacket(p)) {
            Encoder.claim()
            raw { Data(id, p.packedItems().map(Values::datum)) }
        } else if (You.dataPacket(p) || MiscEntities.dataPacket(p)) {
            Encoder.claim()
            if (Encoder.tap != null || Encoder.all || adm.kit.Bus.wants(Data::class.java)) {
                Encoder.emit(Data(id, p.packedItems().map(Values::datum)))
            }
        } else if (Mates.has(id) || Mobs.hasMob(id) || Projectiles.has(id)) {
            entity3(id, Mates::data, Mobs::data, Projectiles::data) { Data(id, p.packedItems().map(Values::datum)) }
        } else {
            if (Rooms.on && You.hasKnownSelf() && !isKnownEntity(id)) Encoder.drop()
            raw { Data(id, p.packedItems().map(Values::datum)) }
        }
    }
    override fun handleSetEquipment(p: ClientboundSetEquipmentPacket) {
        val id = p.getEntity()
        if (Mates.has(id) && Mates.cosmetic(p)) {
            Encoder.claim()
            if (Encoder.tap != null || Encoder.all || adm.kit.Bus.wants(Gear::class.java)) {
                Encoder.emit(Gear(id, p.getSlots().map { it.first.name }, p.getSlots().map { item(it.second) }))
            }
        } else if (Mobs.standGear(id) || Stands.gearPacket(p)) {
            Encoder.claim()
            raw { Gear(id, p.getSlots().map { it.first.name }, p.getSlots().map { item(it.second) }) }
        } else if (Mates.has(id) || Mobs.hasMob(id)) {
            entity(id, Mates::gear, Mobs::gear) { Gear(id, p.getSlots().map { it.first.name }, p.getSlots().map { item(it.second) }) }
        } else {
            if (Rooms.on && !isKnownEntity(id)) Encoder.drop()
            raw { Gear(id, p.getSlots().map { it.first.name }, p.getSlots().map { item(it.second) }) }
        }
    }
    override fun handleSetEntityPassengersPacket(p: ClientboundSetPassengersPacket) {
        val veh = p.getVehicle()
        val hit = Mobs.riders(p) || Stands.riders(p) || MiscEntities.riders(p)
        if (hit) Encoder.claim()
        else if (Rooms.on && !isKnownEntity(veh)) Encoder.drop()
        if ((hit && Encoder.tap != null && !Stands.has(veh) && !Mobs.isAbsorbedStand(veh)) || Encoder.all || adm.kit.Bus.wants(Riders::class.java)) {
            Encoder.emit(Riders(veh, p.getPassengers()))
        }
    }
    override fun handleEntityLinkPacket(p: ClientboundSetEntityLinkPacket) = raw { Leash(p.getSourceId(), p.getDestId()) }
    override fun handleEntityEvent(p: ClientboundEntityEventPacket) {
        val id = Peek.id(p)
        val code = p.getEventId().toInt() and 255
        if (You.entityId < 0 && code in 24..28) You.entityId = id
        val hit = Mobs.entityEvent(p) || Projectiles.entityEvent(p) || MiscEntities.entityEvent(p) || You.entityEvent(p)
        if (hit) Encoder.claim()
        else if (Rooms.on && You.hasKnownSelf() && !isKnownEntity(id)) Encoder.drop()
        if ((hit && Encoder.tap != null) || Encoder.all || adm.kit.Bus.wants(EntityEvent::class.java)) Encoder.emit(EntityEvent(id, p.getEventId().toInt()))
    }
    override fun handleHurtAnimation(p: ClientboundHurtAnimationPacket) {
        val id = p.id()
        if (Mobs.hurt(p) || You.hurt(p)) {
            Encoder.claim()
            if (Encoder.tap != null || Encoder.all || adm.kit.Bus.wants(Hurt::class.java)) Encoder.emit(Hurt(id, p.yaw()))
        } else if (Mates.has(id)) {
            both(id, Mates::hurt) { Hurt(id, p.yaw()) }
        } else {
            if (Rooms.on && You.hasKnownSelf() && !isKnownEntity(id)) Encoder.drop()
            raw { Hurt(id, p.yaw()) }
        }
    }
    override fun handleDamageEvent(p: ClientboundDamageEventPacket) = raw { Damage(p.entityId(), key(p.sourceType()), p.sourceCauseId(), p.sourceDirectId(), p.sourcePosition().map(::xyz).orElse(null)) }
    override fun handleAnimate(p: ClientboundAnimatePacket) = raw { Animate(p.getId(), p.getAction()) }
    override fun handleSwingAnimation(p: ClientboundSwingAnimationPacket) {
        val id = p.entityId()
        if (Mobs.swing(p)) {
            Encoder.claim()
            if (Encoder.tap != null || Encoder.all || adm.kit.Bus.wants(Swing::class.java)) Encoder.emit(Swing(id, p.hand().name, p.animation().toString()))
        } else if (Mates.has(id)) {
            both(id, Mates::swing) { Swing(id, p.hand().name, p.animation().toString()) }
        } else {
            if (Rooms.on && !isKnownEntity(id)) Encoder.drop()
            raw { Swing(id, p.hand().name, p.animation().toString()) }
        }
    }
    override fun handleUpdateAttributes(p: ClientboundUpdateAttributesPacket) {
        val id = p.getEntityId()
        if (Mobs.standAttributes(id) || Stands.attributesPacket(p)) {
            Encoder.claim()
            raw {
                Attributes(id, p.getValues().map { a ->
                    Attribute(key(a.attribute()), a.base(), a.modifiers().map { "${it.id()} ${it.amount()} ${it.operation().name}" })
                })
            }
        } else if (You.attributesPacket(p)) {
            Encoder.claim()
            if (Encoder.tap != null || Encoder.all || adm.kit.Bus.wants(Attributes::class.java)) {
                Encoder.emit(Attributes(id, p.getValues().map { a ->
                    Attribute(key(a.attribute()), a.base(), a.modifiers().map { "${it.id()} ${it.amount()} ${it.operation().name}" })
                }))
            }
        } else if (Mates.has(id) || Mobs.hasMob(id)) {
            entity(id, Mates::attributes, Mobs::attributes) {
                Attributes(id, p.getValues().map { a ->
                    Attribute(key(a.attribute()), a.base(), a.modifiers().map { "${it.id()} ${it.amount()} ${it.operation().name}" })
                })
            }
        } else {
            if (Rooms.on && You.hasKnownSelf() && !isKnownEntity(id)) Encoder.drop()
            raw {
                Attributes(id, p.getValues().map { a ->
                    Attribute(key(a.attribute()), a.base(), a.modifiers().map { "${it.id()} ${it.amount()} ${it.operation().name}" })
                })
            }
        }
    }
    override fun handleUpdateMobEffect(p: ClientboundUpdateMobEffectPacket) {
        val id = p.getEntityId()
        if (Mobs.effect(p) || You.effect(p)) {
            Encoder.claim()
            if (Encoder.tap != null || Encoder.all || adm.kit.Bus.wants(Effect::class.java)) {
                val f = (if (p.isEffectVisible()) 1 else 0) or (if (p.isEffectAmbient()) 2 else 0) or (if (p.effectShowsIcon()) 4 else 0) or (if (p.shouldBlend()) 8 else 0)
                Encoder.emit(Effect(id, key(p.getEffect()), p.getEffectAmplifier(), p.getEffectDurationTicks(), f))
            }
        } else if (Mates.has(id)) {
            both(id, Mates::effect) {
                val f = (if (p.isEffectVisible()) 1 else 0) or (if (p.isEffectAmbient()) 2 else 0) or (if (p.effectShowsIcon()) 4 else 0) or (if (p.shouldBlend()) 8 else 0)
                Effect(id, key(p.getEffect()), p.getEffectAmplifier(), p.getEffectDurationTicks(), f)
            }
        } else {
            if (Rooms.on && You.hasKnownSelf() && !isKnownEntity(id)) Encoder.drop()
            raw {
                val f = (if (p.isEffectVisible()) 1 else 0) or (if (p.isEffectAmbient()) 2 else 0) or (if (p.effectShowsIcon()) 4 else 0) or (if (p.shouldBlend()) 8 else 0)
                Effect(id, key(p.getEffect()), p.getEffectAmplifier(), p.getEffectDurationTicks(), f)
            }
        }
    }
    override fun handleRemoveMobEffect(p: ClientboundRemoveMobEffectPacket) {
        val id = p.entityId()
        val hit = Mobs.noEffect(p) || You.noEffect(p)
        if (hit) Encoder.claim()
        else if (Rooms.on && You.hasKnownSelf() && !isKnownEntity(id)) Encoder.drop()
        if ((hit && Encoder.tap != null) || Encoder.all || adm.kit.Bus.wants(NoEffect::class.java)) Encoder.emit(NoEffect(id, key(p.effect())))
    }
    override fun handleTakeItemEntity(p: ClientboundTakeItemEntityPacket) {
        if (MiscEntities.take(p)) Encoder.claim()
        raw { Pickup(p.getItemId(), p.getPlayerId(), p.getAmount()) }
    }
    override fun handleProjectilePowerPacket(p: ClientboundProjectilePowerPacket) {
        val hit = Projectiles.power(p)
        if (hit) Encoder.claim()
        if ((hit && Encoder.tap != null) || Encoder.all || adm.kit.Bus.wants(Power::class.java)) Encoder.emit(Power(p.getId(), p.getAccelerationPower()))
    }
    override fun handleMinecartAlongTrack(p: ClientboundMoveMinecartPacket) = raw { Cart(p.entityId(), p.lerpSteps().toString()) }
    override fun handleMoveVehicle(p: ClientboundMoveVehiclePacket) = raw { p.movingTo().let { Vehicle(it.position().x, it.position().y, it.position().z, it.yRot(), it.xRot()) } }
    override fun handleLookAt(p: ClientboundPlayerLookAtPacket) = raw { Peek.lookAt(p) }

    private fun isKnownEntity(id: Int): Boolean =
        You.isSelf(id) || Mates.has(id) || Mobs.hasMob(id) || Mobs.isAbsorbedStand(id) ||
        Projectiles.has(id) || Stands.has(id) || Displays.has(id) || MiscEntities.has(id)

    private fun move(p: ClientboundMoveEntityPacket): Move {
        val id = Peek.id(p)
        return when (val d = p.getPositionDelta()) {
            is VecDelta.Linear -> Move(id, shortArrayOf(d.xa(), d.ya(), d.za()), null, p.getYRot(), p.getXRot(), p.hasRotation(), p.isOnGround())
            is VecDelta.Stepped -> {
                val s = d.steps()
                val xyz = ShortArray(s.size * 3)
                s.forEachIndexed { i, t -> xyz[i * 3] = t.xa(); xyz[i * 3 + 1] = t.ya(); xyz[i * 3 + 2] = t.za() }
                Move(id, xyz, IntArray(s.size) { s[it].ticks() }, p.getYRot(), p.getXRot(), p.hasRotation(), p.isOnGround())
            }
        }
    }

    private fun sync(p: ClientboundEntityPositionSyncPacket): Sync {
        val path = p.position()
        val end = path.endPosition()
        var steps: DoubleArray? = null
        var ticks: IntArray? = null
        if (path is PositionPath.Stepped) {
            val s = path.steps()
            steps = DoubleArray(s.size * 3)
            s.forEachIndexed { i, t -> steps[i * 3] = t.position().x; steps[i * 3 + 1] = t.position().y; steps[i * 3 + 2] = t.position().z }
            ticks = IntArray(s.size) { s[it].tickOffset() }
        }
        return Sync(p.id(), end.x, end.y, end.z, steps, ticks, p.yRot(), p.xRot(), p.hasPosition(), p.hasRotation(), p.onGround())
    }
}


// An entity event made once, for a teammate's template and for whatever listens for its kind.
internal inline fun <reified E : Event> both(id: Int, mate: (E) -> Boolean, make: () -> E) {
    val m = Mates.has(id)
    val want = Encoder.all || adm.kit.Bus.wants(E::class.java)
    if (!m && !want) return
    val e = make()
    if (m && mate(e)) Encoder.claim()
    if (want || (m && Encoder.tap != null)) Encoder.emit(e)
}

internal inline fun <reified E : Event> entity(id: Int, mate: (E) -> Boolean, mob: (E) -> Boolean, make: () -> E) {
    val m = Mates.has(id)
    val b = !m && Mobs.hasMob(id)
    val want = Encoder.all || adm.kit.Bus.wants(E::class.java)
    if (!m && !b && !want) return
    val e = make()
    if ((m && mate(e)) || (b && mob(e))) Encoder.claim()
    if (want || ((m || b) && Encoder.tap != null)) Encoder.emit(e)
}

internal inline fun <reified E : Event> entity3(id: Int, mate: (E) -> Boolean, mob: (E) -> Boolean, proj: (E) -> Boolean, make: () -> E) {
    val m = Mates.has(id)
    val b = !m && Mobs.hasMob(id)
    val pr = !m && !b && Projectiles.has(id)
    val want = Encoder.all || adm.kit.Bus.wants(E::class.java)
    if (!m && !b && !pr && !want) return
    val e = make()
    if ((m && mate(e)) || (b && mob(e)) || (pr && proj(e))) Encoder.claim()
    if (want || ((m || b || pr) && Encoder.tap != null)) Encoder.emit(e)
}
