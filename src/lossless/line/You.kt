package adm.line

import adm.line.Encoder.raw
import adm.line.Values.item
import adm.line.Values.text
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.network.protocol.common.*
import net.minecraft.network.protocol.game.*
import net.minecraft.world.entity.Pose as McPose

data class Placed(val id: Int, val x: Double, val y: Double, val z: Double, val vx: Double, val vy: Double, val vz: Double, val yRot: Float, val xRot: Float, val relative: Set<String>) : Event
data class Turned(val yRot: Float, val relY: Boolean, val xRot: Float, val relX: Boolean) : Event
data class Health(val health: Float, val food: Int, val saturation: Float) : Event
data class Xp(val progress: Float, val total: Int, val level: Int) : Event
data class Abilities(val invulnerable: Boolean, val flying: Boolean, val canFly: Boolean, val instabuild: Boolean, val flySpeed: Float, val walkSpeed: Float) : Event
data class Held(val slot: Int) : Event
data class Inventory(val slot: Int, val item: Item?) : Event
data class Cursor(val item: Item?) : Event
data class Cooldown(val group: String, val ticks: Int) : Event
data class Combat(val kind: String, val id: Int, val message: Text?) : Event
data class Me(val x: Double, val y: Double, val z: Double, val yRot: Float, val xRot: Float, val moved: Boolean, val turned: Boolean, val ground: Boolean, val wall: Boolean) : Event
data class Eye(val yRot: Float, val xRot: Float, val ns: Long) : Event
data class Keys(val forward: Boolean, val back: Boolean, val left: Boolean, val right: Boolean, val jump: Boolean, val sneak: Boolean, val sprint: Boolean) : Event
data class Command(val text: String) : Event
data class Say(val text: String) : Event
data class Use(val hand: String, val seq: Int, val yRot: Float, val xRot: Float) : Event
data class UseOn(val hand: String, val seq: Int, val x: Int, val y: Int, val z: Int, val face: String, val hx: Double, val hy: Double, val hz: Double, val inside: Boolean, val border: Boolean) : Event
data class Hit(val id: Int) : Event
data class Interact(val id: Int, val hand: String, val x: Double, val y: Double, val z: Double, val sneaking: Boolean) : Event
data object Punch : Event
data class Dig(val action: String, val x: Int, val y: Int, val z: Int, val face: String, val seq: Int) : Event
data class Act(val id: Int, val action: String, val data: Int) : Event
data class Select(val slot: Int) : Event
data class Accepted(val id: Int) : Event
data class Respawn(val action: String) : Event
data class Pick(val x: Int, val y: Int, val z: Int, val entity: Int, val data: Boolean) : Event
data object Loaded : Event
data class Sign(val x: Int, val y: Int, val z: Int, val front: Boolean, val lines: List<String>) : Event
data class Rename(val name: String) : Event
data class Steer(val x: Double, val y: Double, val z: Double, val yRot: Float, val xRot: Float, val ground: Boolean) : Event
data class Flying(val flying: Boolean) : Event
data class Spectate(val id: Int) : Event
data class DialogClick(val id: String, val payload: String?) : Event
data class BookEdit(val slot: Int, val pages: List<String>, val title: String?) : Event
data class BundlePick(val slot: Int, val index: Int) : Event

interface You : Family {
    override fun handleMovePlayer(p: ClientboundPlayerPositionPacket) {
        if (MiscLog.position(p)) Encoder.claim()
        raw {
            p.change().let { c ->
                Placed(p.id(), c.position().x, c.position().y, c.position().z, c.deltaMovement().x, c.deltaMovement().y, c.deltaMovement().z,
                    c.yRot(), c.xRot(), p.relatives().map { it.name }.toSet())
            }
        }
    }
    override fun handleRotatePlayer(p: ClientboundPlayerRotationPacket) = raw { Turned(p.yRot(), p.relativeY(), p.xRot(), p.relativeX()) }
    override fun handleSetHealth(p: ClientboundSetHealthPacket) {
        if (MiscLog.health(p)) Encoder.claim()
        raw { Health(p.getHealth(), p.getFood(), p.getSaturation()) }
    }
    override fun handleSetExperience(p: ClientboundSetExperiencePacket) {
        if (MiscLog.xp(p)) Encoder.claim()
        raw { Xp(p.getExperienceProgress(), p.getTotalExperience(), p.getExperienceLevel()) }
    }
    override fun handlePlayerAbilities(p: ClientboundPlayerAbilitiesPacket) {
        if (MiscLog.abilities(p)) Encoder.claim()
        raw { Abilities(p.isInvulnerable(), p.isFlying(), p.canFly(), p.canInstabuild(), p.getFlyingSpeed(), p.getWalkingSpeed()) }
    }
    override fun handleSetHeldSlot(p: ClientboundSetHeldSlotPacket) {
        if (MenuLog.setHeldSlot(p)) Encoder.claim()
        raw { Held(p.slot()) }
    }
    override fun handleSetPlayerInventory(p: ClientboundSetPlayerInventoryPacket) = raw { Inventory(p.slot(), item(p.contents())) }
    override fun handleSetCursorItem(p: ClientboundSetCursorItemPacket) {
        if (MenuLog.setCursor(p)) Encoder.claim()
        raw { Cursor(item(p.contents())) }
    }
    override fun handleItemCooldown(p: ClientboundCooldownPacket) {
        if (MenuLog.cooldown(p)) Encoder.claim()
        raw { Cooldown(p.cooldownGroup().toString(), p.duration()) }
    }
    override fun handlePlayerCombatEnter(p: ClientboundPlayerCombatEnterPacket) = raw { Combat("enter", -1, null) }
    override fun handlePlayerCombatEnd(p: ClientboundPlayerCombatEndPacket) = raw { Combat("end", -1, null) }
    override fun handlePlayerCombatKill(p: ClientboundPlayerCombatKillPacket) {
        if (p.playerId() >= 0) entityId = p.playerId()
        raw { Combat("kill", p.playerId(), text(p.message())) }
    }

    override fun handleMovePlayer(p: ServerboundMovePlayerPacket) {
        val flags = (if (p.isOnGround()) 1 else 0) or (if (p.horizontalCollision()) 2 else 0)
        if (Rooms.on) {
            val hasPos = p.hasPosition()
            val hasRot = p.hasRotation()
            val rotMatchesEye = hasRot && !eyeY.isNaN() && !eyeX.isNaN() &&
                p.getYRot(0f).toRawBits() == eyeY.toRawBits() &&
                p.getXRot(0f).toRawBits() == eyeX.toRawBits()
            val mFlags = (if (hasPos) 1 else 0) or (if (hasRot) 2 else 0) or (flags shl 2) or (if (rotMatchesEye) 16 else 0)
            Encoder.write(YouMove(mFlags))
            if (hasRot && !rotMatchesEye) Encoder.write(YouRot(p.getYRot(0f), p.getXRot(0f)))
        }
        if (p.hasPosition()) moved(p.getX(0.0), p.getY(0.0), p.getZ(0.0), flags)
        else if (Rooms.on && posSent && flags != lflags) {
            lflags = flags
            emitAt(lx, ly, lz, flags)
        }
        if (Rooms.on) Encoder.claim()
        raw { Me(p.getX(0.0), p.getY(0.0), p.getZ(0.0), p.getYRot(0f), p.getXRot(0f), p.hasPosition(), p.hasRotation(), p.isOnGround(), p.horizontalCollision()) }
    }
    override fun handlePlayerInput(p: ServerboundPlayerInputPacket) {
        val i = p.input()
        if (Rooms.on) {
            val m = (if (i.forward()) 1 else 0) or (if (i.backward()) 2 else 0) or (if (i.left()) 4 else 0) or
                (if (i.right()) 8 else 0) or (if (i.jump()) 16 else 0) or (if (i.shift()) 32 else 0) or (if (i.sprint()) 64 else 0)
            Encoder.write(YouKeys(m))
            Encoder.claim()
        }
        raw { Keys(i.forward(), i.backward(), i.left(), i.right(), i.jump(), i.shift(), i.sprint()) }
    }
    // what the player types or writes never goes on the log
    override fun handleChatCommand(p: ServerboundChatCommandPacket) { Encoder.drop(); raw { Command(p.command()) } }
    override fun handleSignedChatCommand(p: ServerboundChatCommandSignedPacket) { Encoder.drop(); raw { Command(p.command()) } }
    override fun handleChat(p: ServerboundChatPacket) { Encoder.drop(); raw { Say(p.message()) } }
    override fun handleUseItem(p: ServerboundUseItemPacket) {
        if (Rooms.on && p.sequence() >= 0) {
            Encoder.emitTs()
            Encoder.write(YouUse(p.hand().ordinal, p.sequence(), p.yRot(), p.xRot()))
            Encoder.claim()
        }
        raw { Use(p.hand().name, p.sequence(), p.yRot(), p.xRot()) }
    }
    override fun handleUseItemOn(p: ServerboundUseItemOnPacket) {
        val h = p.hitResult()
        val b = h.getBlockPos()
        val l = h.getLocation()
        if (Rooms.on && p.sequence() >= 0) {
            val f = (if (h.isInside()) 1 else 0) or (if (h.isWorldBorderHit()) 2 else 0)
            val fx = (l.x - b.x).toFloat(); val fy = (l.y - b.y).toFloat(); val fz = (l.z - b.z).toFloat()
            if (java.lang.Double.doubleToRawLongBits(b.x + fx.toDouble()) == java.lang.Double.doubleToRawLongBits(l.x) &&
                java.lang.Double.doubleToRawLongBits(b.y + fy.toDouble()) == java.lang.Double.doubleToRawLongBits(l.y) &&
                java.lang.Double.doubleToRawLongBits(b.z + fz.toDouble()) == java.lang.Double.doubleToRawLongBits(l.z)
            ) {
                Encoder.write(YouUseonf(p.hand().ordinal, p.sequence(), b.x, b.y, b.z, h.getDirection().ordinal, fx, fy, fz, f))
            } else {
                Encoder.write(YouUseon(p.hand().ordinal, p.sequence(), b.x, b.y, b.z, h.getDirection().ordinal, l.x, l.y, l.z, f))
            }
            Encoder.claim()
        }
        raw { UseOn(p.hand().name, p.sequence(), b.x, b.y, b.z, h.getDirection().name, l.x, l.y, l.z, h.isInside(), h.isWorldBorderHit()) }
    }
    override fun handleAttack(p: ServerboundAttackPacket) {
        if (Rooms.on && p.entityId() >= 0) {
            Encoder.write(YouHit(p.entityId()))
            Encoder.claim()
        }
        raw { Hit(p.entityId()) }
    }
    override fun handleInteract(p: ServerboundInteractPacket) {
        val l = p.location()
        if (Rooms.on && p.entityId() >= 0) {
            Encoder.write(YouInteract(p.entityId(), p.hand().ordinal, l.x, l.y, l.z, if (p.usingSecondaryAction()) 1 else 0))
            Encoder.claim()
        }
        raw { Interact(p.entityId(), p.hand().name, l.x, l.y, l.z, p.usingSecondaryAction()) }
    }
    override fun handlePunch(p: ServerboundPunchPacket) {
        if (Rooms.on) { Encoder.write(YouPunch); Encoder.claim() }
        raw { Punch }
    }
    override fun handlePlayerAction(p: ServerboundPlayerActionPacket) {
        val b = p.getPos()
        if (Rooms.on && p.getSequence() >= 0) {
            Encoder.write(YouDig(p.getAction().ordinal, b.x, b.y, b.z, p.getDirection().ordinal, p.getSequence()))
            Encoder.claim()
        }
        raw { Dig(p.getAction().name, b.x, b.y, b.z, p.getDirection().name, p.getSequence()) }
    }
    override fun handlePlayerCommand(p: ServerboundPlayerCommandPacket) {
        if (p.getId() >= 0) entityId = p.getId()
        if (Rooms.on && p.getId() >= 0) {
            Encoder.write(YouAct(p.getId(), p.getAction().ordinal, p.getData()))
            Encoder.claim()
        }
        raw { Act(p.getId(), p.getAction().name, p.getData()) }
    }
    override fun handleSetCarriedItem(p: ServerboundSetCarriedItemPacket) {
        if (Rooms.on && p.getSlot() in 0..255) {
            Encoder.write(YouSlot(p.getSlot()))
            Encoder.claim()
        }
        raw { Select(p.getSlot()) }
    }
    override fun handleAcceptTeleportPacket(p: ServerboundAcceptTeleportationPacket) {
        if (Rooms.on && p.id() >= 0) {
            Encoder.write(YouAccept(p.id()))
            Encoder.claim()
        }
        raw { Accepted(p.id()) }
    }
    override fun handleClientCommand(p: ServerboundClientCommandPacket) = raw { Respawn(p.getAction().name) }
    override fun handlePickItemFromBlock(p: ServerboundPickItemFromBlockPacket) = raw { p.pos().let { Pick(it.x, it.y, it.z, -1, p.includeData()) } }
    override fun handlePickItemFromEntity(p: ServerboundPickItemFromEntityPacket) = raw { Pick(0, 0, 0, p.id(), p.includeData()) }
    override fun handleAcceptPlayerLoad(p: ServerboundPlayerLoadedPacket) = raw { Loaded }
    override fun handleSignUpdate(p: ServerboundSignUpdatePacket) { Encoder.drop(); raw { p.pos().let { Sign(it.x, it.y, it.z, p.slot().name == "FRONT", p.lines()) } } }
    override fun handleRenameItem(p: ServerboundRenameItemPacket) = raw { Rename(p.getName()) }
    override fun handleMoveVehicle(p: ServerboundMoveVehiclePacket) = raw { p.movingTo().let { Steer(it.position().x, it.position().y, it.position().z, it.yRot(), it.xRot(), p.onGround()) } }
    override fun handlePlayerAbilities(p: ServerboundPlayerAbilitiesPacket) = raw { Flying(p.isFlying()) }
    override fun handleSpectatorAction(p: ServerboundSpectatorActionPacket) = raw { Spectate(p.spectateEntityId().orElse(-1)) }
    override fun handleCustomClickAction(p: ServerboundCustomClickActionPacket) = raw { DialogClick(p.id().toString(), p.payload().map { x -> x.toString() }.orElse(null)) }
    override fun handleEditBook(p: ServerboundEditBookPacket) { Encoder.drop(); raw { BookEdit(p.slot(), p.pages(), p.title().orElse(null)) } }
    override fun handleBundleItemSelectedPacket(p: ServerboundSelectBundleItemPacket) = raw { BundlePick(p.slotId(), p.selectedItemIndex()) }

    companion object {
        private var turned = false
        private var second = 0
        var stats: HashMap<String, Int>? = null
        var entityId = -1
        private var lastData: Datas? = null
        private val POSES = McPose.entries
        // your sensitivity as the game multiplies mouse counts by it; live it's read from the options every frame
        var factor = Double.NaN
        private var written = Double.NaN
        var eyeY = Float.NaN
            private set
        var eyeX = Float.NaN
            private set
        private var ms = 0L
        private var frames = IntArray(64)
        private var n = 0
        private var fresh = true
        private var lx = 0.0
        private var ly = 0.0
        private var lz = 0.0
        val lastX get() = lx
        val lastY get() = ly
        val lastZ get() = lz
        private var lflags = -1
        val lastFlags get() = lflags
        private var posSent = false
        val hasPosSent get() = posSent
        private val posTracker = YouPosTracker()
        private val posTmp = DoubleArray(3)
        private var prevCy = 0
        private var prevCx = 0

        private fun emitAt(px: Double, py: Double, pz: Double, flags: Int) {
            Encoder.write(posTracker.encode(px, py, pz, flags, posTmp))
            SoundLog.youAt(px, py, pz)
        }

        private var liveLastY = Float.NaN
        private var liveLastX = Float.NaN
        private var liveLastSens = Double.NaN

        fun resetLiveFrameCache() {
            liveLastY = Float.NaN
            liveLastX = Float.NaN
            liveLastSens = Double.NaN
        }

        fun pollSensitivity(force: Boolean = false) {
            if (!Encoder.live) return
            val s = Encoder.mc.options.sensitivity().get()
            if (!force && s == liveLastSens) return
            liveLastSens = s
            val d = s * 0.6000000238418579 + 0.20000000298023224
            val f = d * d * d * 8.0
            if (Encoder.async) AsyncEncoder.enqueueFactor(f) else factor = f
        }

        fun frame() {
            val p = Encoder.mc.player ?: return
            val y = p.getYRot()
            val x = p.getXRot()
            if (Encoder.async) {
                if (y == liveLastY && x == liveLastX) return
                liveLastY = y
                liveLastX = x
                AsyncEncoder.enqueueEye(System.nanoTime(), y, x)
                return
            }
            if (y == eyeY && x == eyeX) return
            val d = Encoder.mc.options.sensitivity().get() * 0.6000000238418579 + 0.20000000298023224
            factor = d * d * d * 8.0
            eye(y, x, System.nanoTime())
        }

        // A look that the game's own turn of whole mouse counts gives exactly is written as the counts; any other (a
        // teleport, pitch at its end, cinematic camera, a zoom) as the angles.
        fun eye(y: Float, x: Float, ns: Long) {
            if (y == eyeY && x == eyeX) return
            raw { Eye(y, x, ns) }
            val t = ns / 1_000_000
            val dt = (t - ms).coerceIn(0, 1 shl 20).toInt()
            ms = t
            val cy = count(y - eyeY)
            val cx = count(x - eyeX)
            val counts = !fresh && !eyeY.isNaN() && turn(eyeY, cy) == y && turn(eyeX, cx).coerceIn(-90f, 90f) == x
            push(dt, if (counts) 0 else 1, if (counts) cy else y.toRawBits(), if (counts) cx else x.toRawBits())
            stats?.merge(if (counts) "look counts" else "look angles", 1, Int::plus)
            eyeY = y
            eyeX = x
        }

        fun turn(a: Float, c: Int) = a + (c * factor).toFloat() * 0.15f
        private fun count(d: Float) = if (factor.isNaN() || d.isNaN()) 0 else Math.round(d / (factor * 0.15)).toInt()

        private fun push(dt: Int, abs: Int, a: Int, b: Int) {
            if (n + 4 > frames.size) frames = frames.copyOf(frames.size * 2)
            frames[n++] = dt; frames[n++] = abs; frames[n++] = a; frames[n++] = b
        }

        fun moved(px: Double, py: Double, pz: Double, flags: Int) {
            if (!Rooms.on) { lx = px; ly = py; lz = pz; lflags = flags; return }
            if (!posSent || px.toRawBits() != lx.toRawBits() || py.toRawBits() != ly.toRawBits() || pz.toRawBits() != lz.toRawBits() || flags != lflags) {
                lx = px; ly = py; lz = pz; lflags = flags; posSent = true
                emitAt(px, py, pz, flags)
            }
        }

        // The tick's end: sensitivity and every frame's look since the last tick.
        fun tick() {
            if (!Rooms.on) { n = 0; return }
            if (fresh && n == 0 && !eyeY.isNaN()) push(0, 1, eyeY.toRawBits(), eyeX.toRawBits())
            if (!factor.isNaN() && factor != written) { Encoder.write(YouSense(factor)); written = factor }
            if (!posSent && lflags >= 0) { posSent = true; emitAt(lx, ly, lz, lflags) }
            if (n > 0) {
                val out = IntArray(n)
                var k = 0
                while (k < n) {
                    out[k] = frames[k]
                    val abs = frames[k + 1]
                    out[k + 1] = abs
                    if (abs == 1) {
                        out[k + 2] = frames[k + 2]
                        out[k + 3] = frames[k + 3]
                        prevCy = 0
                        prevCx = 0
                    } else {
                        val cy = frames[k + 2]
                        val cx = frames[k + 3]
                        out[k + 2] = cy - prevCy
                        out[k + 3] = cx - prevCx
                        prevCy = cy
                        prevCx = cx
                    }
                    k += 4
                }
                Encoder.write(YouLookd(out))
                n = 0; fresh = false; turned = true
            }
            if (++second >= 20 && turned) { Encoder.write(YouAngle(eyeY, eyeX)); second = 0; turned = false }
        }

        fun isSelf(id: Int): Boolean {
            if (!Rooms.on) return false
            if (entityId < 0 && Encoder.live && !Encoder.async) Encoder.mc.player?.let { entityId = it.id }
            return entityId >= 0 && id == entityId
        }

        fun hasKnownSelf(): Boolean {
            if (entityId < 0 && Encoder.live && !Encoder.async) Encoder.mc.player?.let { entityId = it.id }
            return entityId >= 0
        }

        fun dataPacket(p: ClientboundSetEntityDataPacket): Boolean {
            if (!isSelf(p.id())) return false
            val items = p.packedItems()
            if (items.size == 1) {
                val d = Values.datum(items[0])
                when {
                    d.index == 0 && d.type == 0 && d.value is Byte -> { write(YouFlags(d.value.toInt() and 255)); return true }
                    d.index == 6 && d.type == 20 && d.value is String -> {
                        val idx = POSES.indexOfFirst { it.name == d.value }
                        if (idx >= 0) { write(YouPose(idx)); return true }
                    }
                    d.index == 9 && d.type == 3 && d.value is Float -> { write(YouHp(d.value)); return true }
                    d.index == 17 && d.type == 3 && d.value is Float -> { write(YouAbs(d.value)); return true }
                }
            }
            val n = items.size
            val idx = IntArray(n); val types = IntArray(n); val vals = arrayOfNulls<Any?>(n)
            for (i in 0 until n) {
                val d = Values.datum(items[i])
                if (d.index !in 0..255 || d.type !in 0..255) return false
                if (d.value is Item) Items.ensure(d.value, ::write)
                idx[i] = d.index; types[i] = d.type; vals[i] = d.value
            }
            val cur = Datas(idx, types, vals)
            val prev = lastData
            if (prev != null) {
                if (prev.same(cur)) {
                    write(YouDatar)
                    return true
                }
                if (prev.idx.contentEquals(cur.idx) && prev.types.contentEquals(cur.types)) {
                    var diff = 0
                    for (i in cur.vals.indices) if (!sameVal(prev.vals[i], cur.vals[i])) diff++
                    if (diff in 1..4) {
                        val pi = IntArray(diff); val pt = IntArray(diff); val pv = arrayOfNulls<Any?>(diff)
                        var k = 0
                        for (i in cur.vals.indices) if (!sameVal(prev.vals[i], cur.vals[i])) {
                            pi[k] = cur.idx[i]; pt[k] = cur.types[i]; pv[k] = cur.vals[i]; k++
                        }
                        lastData = cur
                        write(YouDatap(Datas(pi, pt, pv)))
                        return true
                    }
                }
            }
            lastData = cur
            val def = DataDefs.ensure(cur, ::write)
            if (def != null) write(YouDatad(def))
            else write(YouData(cur))
            return true
        }

        fun attributesPacket(p: ClientboundUpdateAttributesPacket): Boolean {
            if (!isSelf(p.getEntityId())) return false
            val vs = p.getValues()
            val attrs = Attrs(
                Array(vs.size) { Values.key(vs[it].attribute()) },
                DoubleArray(vs.size) { vs[it].base() },
                Array(vs.size) { vs[it].modifiers().map { m -> "${m.id()} ${m.amount()} ${m.operation().name}" } }
            )
            val def = AttrDefs.ensure(attrs, ::write)
            if (def != null) write(YouAttrd(def))
            else write(YouAttributes(attrs))
            return true
        }

        fun hurt(p: ClientboundHurtAnimationPacket): Boolean {
            if (!isSelf(p.id()) || p.yaw().toRawBits() != 0) return false
            write(YouHurt)
            return true
        }

        fun effect(p: ClientboundUpdateMobEffectPacket): Boolean {
            if (!isSelf(p.getEntityId())) return false
            val effId = BuiltInRegistries.MOB_EFFECT.getId(p.getEffect().value())
            val f = (if (p.isEffectVisible()) 1 else 0) or (if (p.isEffectAmbient()) 2 else 0) or
                (if (p.effectShowsIcon()) 4 else 0) or (if (p.shouldBlend()) 8 else 0)
            if (effId < 0 || p.getEffectAmplifier() < 0) return false
            write(YouEffect(effId, p.getEffectAmplifier(), p.getEffectDurationTicks(), f))
            return true
        }

        fun noEffect(p: ClientboundRemoveMobEffectPacket): Boolean {
            if (!isSelf(p.entityId())) return false
            val effId = BuiltInRegistries.MOB_EFFECT.getId(p.effect().value())
            if (effId < 0) return false
            write(YouNoeffect(effId))
            return true
        }

        fun entityEvent(p: ClientboundEntityEventPacket): Boolean {
            if (!isSelf(Peek.id(p))) return false
            write(YouEvent(p.getEventId().toInt() and 255))
            return true
        }

        fun motion(p: ClientboundSetEntityMotionPacket): Boolean {
            if (!isSelf(p.id())) return false
            val m = p.movement()
            if (m.x == 0.0 && m.y == 0.0 && m.z == 0.0) write(YouStill)
            else write(YouMotion(doubleArrayOf(m.x, m.y, m.z)))
            return true
        }

        private fun write(l: Line) {
            Encoder.write(l)
            stats?.let { s ->
                s.merge("lines " + l.formName, 1, Int::plus)
                s.merge("bytes " + l.formName, Log.bytes, Int::plus)
                s.merge("bytes", Log.bytes, Int::plus)
            }
        }

        fun resetEntityData() {
            lastData = null
        }

        // A new log: everything written again from scratch.
        fun restart() {
            fresh = true
            written = Double.NaN
            posSent = false
            posTracker.reset()
            prevCy = 0
            prevCx = 0
            n = 0
            lastData = null
        }

        fun reset() {
            entityId = -1
            eyeY = Float.NaN
            eyeX = Float.NaN
            lflags = -1
            restart()
        }
    }

    class Reader {
        private var lastData: Datas? = null

        fun reset() { lastData = null }

        fun expand(l: Line, into: MutableList<Event>) {
            val id = EntityRefs.SELF_READER_ID
            when (l) {
                is YouFlags -> into += Data(id, listOf(Datum(0, 0, l.flags.toByte())))
                is YouPose -> into += Data(id, listOf(Datum(6, 20, POSES[l.pose].name)))
                is YouHp -> into += Data(id, listOf(Datum(9, 3, l.hp)))
                is YouAbs -> into += Data(id, listOf(Datum(17, 3, l.abs)))
                is YouDatad -> {
                    val d = DataDefs.byIndex(l.def)
                    lastData = d
                    into += Data(id, d.idx.indices.map { Datum(d.idx[it], d.types[it], d.vals[it]) })
                }
                is YouDatar -> {
                    val d = lastData!!
                    into += Data(id, d.idx.indices.map { Datum(d.idx[it], d.types[it], d.vals[it]) })
                }
                is YouDatap -> {
                    val prev = lastData!!
                    val p = l.values
                    val nv = prev.vals.copyOf()
                    for (k in p.idx.indices) nv[prev.idx.indexOf(p.idx[k])] = p.vals[k]
                    val cur = Datas(prev.idx, prev.types, nv)
                    lastData = cur
                    into += Data(id, cur.idx.indices.map { Datum(cur.idx[it], cur.types[it], cur.vals[it]) })
                }
                is YouData -> {
                    val d = l.values
                    lastData = d
                    into += Data(id, d.idx.indices.map { Datum(d.idx[it], d.types[it], d.vals[it]) })
                }
                is YouAttrd -> {
                    val a = AttrDefs.byIndex(l.def)
                    into += Attributes(id, a.names.indices.map { Attribute(a.names[it], a.bases[it], a.mods[it]) })
                }
                is YouAttributes -> {
                    val a = l.values
                    into += Attributes(id, a.names.indices.map { Attribute(a.names[it], a.bases[it], a.mods[it]) })
                }
                is YouHurt -> into += Hurt(id, 0f)
                is YouEffect -> {
                    val key = BuiltInRegistries.MOB_EFFECT.getKey(BuiltInRegistries.MOB_EFFECT.byId(l.effect)!!).toString()
                    into += Effect(id, key, l.amplifier, l.ticks, l.flags)
                }
                is YouNoeffect -> {
                    val key = BuiltInRegistries.MOB_EFFECT.getKey(BuiltInRegistries.MOB_EFFECT.byId(l.effect)!!).toString()
                    into += NoEffect(id, key)
                }
                is YouEvent -> into += EntityEvent(id, l.code)
                is YouStill -> into += Motion(id, 0.0, 0.0, 0.0)
                is YouMotion -> into += Motion(id, l.v[0], l.v[1], l.v[2])
                else -> {}
            }
        }
    }
}

// 3-point MC client physics predictor shared in lockstep by You (encoder), Pose (decoder), and SoundLog.Reader.
internal class YouPosTracker {
    var x1 = 0.0; var y1 = 0.0; var z1 = 0.0
    private var x2 = 0.0; private var y2 = 0.0; private var z2 = 0.0
    private var x3 = 0.0; private var y3 = 0.0; private var z3 = 0.0
    var count = 0
        private set

    fun reset() {
        x1 = 0.0; y1 = 0.0; z1 = 0.0
        x2 = 0.0; y2 = 0.0; z2 = 0.0
        x3 = 0.0; y3 = 0.0; z3 = 0.0
        count = 0
    }

    fun setAbs(x: Double, y: Double, z: Double) {
        x1 = x; y1 = y; z1 = z
        x2 = x; y2 = y; z2 = z
        x3 = x; y3 = y; z3 = z
        count = 1
    }

    private fun push(x: Double, y: Double, z: Double) {
        x3 = x2; y3 = y2; z3 = z2
        x2 = x1; y2 = y1; z2 = z1
        x1 = x; y1 = y; z1 = z
        if (count < 3) count++
    }

    fun predict(ground: Boolean, mode: Int, out: DoubleArray) {
        val vx1 = if (count >= 2) x1 - x2 else 0.0
        val vy1 = if (count >= 2) y1 - y2 else 0.0
        val vz1 = if (count >= 2) z1 - z2 else 0.0
        val vx2 = if (count >= 3) x2 - x3 else 0.0
        val vz2 = if (count >= 3) z2 - z3 else 0.0
        if (ground) {
            when (mode) {
                0 -> { out[0] = x1; out[1] = y1; out[2] = z1 }
                1 -> { out[0] = x1 + vx1 + (vx1 - vx2) * F546; out[1] = y1; out[2] = z1 + vz1 + (vz1 - vz2) * F546 }
                2 -> { out[0] = x1 + vx1 * F546; out[1] = y1; out[2] = z1 + vz1 * F546 }
                3 -> { out[0] = x1 + vx1; out[1] = y1; out[2] = z1 + vz1 }
                4 -> { out[0] = x1 + vx1 * F91; out[1] = kotlin.math.floor(y1); out[2] = z1 + vz1 * F91 }
                5 -> { out[0] = x1 + vx1 + (vx1 - vx2) * F91; out[1] = kotlin.math.floor(y1); out[2] = z1 + vz1 + (vz1 - vz2) * F91 }
                6 -> { out[0] = x1 + vx1 + (vx1 - vx2) * F546; out[1] = y1 + 0.5; out[2] = z1 + vz1 + (vz1 - vz2) * F546 }
                else -> { out[0] = x1 + vx1 * F_ICE; out[1] = y1; out[2] = z1 + vz1 * F_ICE }
            }
        } else {
            when (mode) {
                0 -> { out[0] = x1; out[1] = y1; out[2] = z1 }
                1 -> { out[0] = x1 + vx1 + (vx1 - vx2) * F91; out[1] = y1 + (vy1 - 0.08) * F98; out[2] = z1 + vz1 + (vz1 - vz2) * F91 }
                2 -> { out[0] = x1 + vx1 * F91; out[1] = y1 + (vy1 - 0.08) * F98; out[2] = z1 + vz1 * F91 }
                3 -> { out[0] = x1 + vx1; out[1] = y1 + (vy1 - 0.08) * F98; out[2] = z1 + vz1 }
                4 -> { out[0] = x1 + vx1 + (vx1 - vx2) * F546; out[1] = y1 + FIRST_FALL; out[2] = z1 + vz1 + (vz1 - vz2) * F546 }
                5 -> { out[0] = x1 + vx1 * F546; out[1] = y1 + FIRST_FALL; out[2] = z1 + vz1 * F546 }
                6 -> { out[0] = x1 + vx1 * F91; out[1] = y1 + JUMP_VY; out[2] = z1 + vz1 * F91 }
                else -> { out[0] = x1 + vx1; out[1] = y1 + vy1; out[2] = z1 + vz1 }
            }
        }
    }

    fun encode(x: Double, y: Double, z: Double, flags: Int, tmp: DoubleArray): Line {
        if (count == 0) {
            setAbs(x, y, z)
            return YouAt(x, y, z, flags)
        }
        val g = (flags and 1) != 0
        val wall = (flags ushr 1) and 1
        val ax = doubleToOrdered(x)
        val ay = doubleToOrdered(y)
        val az = doubleToOrdered(z)
        var bestM = 0
        var bestC = Int.MAX_VALUE
        var bdx = 0L; var bdy = 0L; var bdz = 0L
        for (m in 0 until 8) {
            predict(g, m, tmp)
            val dx = ax - doubleToOrdered(tmp[0])
            val dy = ay - doubleToOrdered(tmp[1])
            val dz = az - doubleToOrdered(tmp[2])
            val c = leLongLen(dx) + leLongLen(dy) + leLongLen(dz)
            if (c < bestC) {
                bestC = c; bestM = m; bdx = dx; bdy = dy; bdz = dz
                if (c == 0) break
            }
        }
        push(x, y, z)
        val res = YouRes(bdx, bdy, bdz, wall, bestM)
        return if (g) YouAtg(res) else YouAta(res)
    }

    fun decode(ground: Boolean, r: YouRes, tmp: DoubleArray) {
        predict(ground, r.mode, tmp)
        val x = orderedToDouble(doubleToOrdered(tmp[0]) + r.dx)
        val y = orderedToDouble(doubleToOrdered(tmp[1]) + r.dy)
        val z = orderedToDouble(doubleToOrdered(tmp[2]) + r.dz)
        push(x, y, z)
    }

    companion object {
        private val F91 = 0.91f.toDouble()
        private val F546 = (0.6f * 0.91f).toDouble()
        private val F98 = 0.98f.toDouble()
        private val F_ICE = (0.98f * 0.91f).toDouble()
        private val JUMP_VY = 0.42f.toDouble()
        private val FIRST_FALL = (0.0 - 0.08) * F98
    }
}
