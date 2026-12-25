package adm.features.animations

import adm.kit.Feature
import adm.line.Login
import adm.line.World
import com.mojang.blaze3d.vertex.PoseStack
import net.minecraft.client.Minecraft
import net.minecraft.core.component.DataComponents
import net.minecraft.tags.ItemTags
import net.minecraft.util.Mth
import net.minecraft.world.InteractionHand
import net.minecraft.world.effect.MobEffectUtil
import net.minecraft.world.effect.MobEffects
import net.minecraft.world.entity.HumanoidArm
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.component.SwingAnimation
import org.joml.Quaternionf
import kotlin.math.pow

object Animations : Feature("animations") {
    val xOffset = numVal("xOffset", "X Offset", 0.0, -1.0, 1.0, 0.005, visible = true)
    val yOffset = numVal("yOffset", "Y Offset", 0.0, -1.0, 1.0, 0.005, visible = true)
    val zOffset = numVal("zOffset", "Z Offset", 0.0, -1.0, 1.0, 0.005, visible = true)
    val yaw = numVal("yaw", "Yaw", 0.0, -180.0, 180.0, 0.5, visible = true)
    val pitch = numVal("pitch", "Pitch", 0.0, -180.0, 180.0, 0.5, visible = true)
    val roll = numVal("roll", "Roll", 0.0, -180.0, 180.0, 0.5, visible = true)
    val size = numVal("size", "Item Size", 0.0, -4.0, 4.0, 0.01, visible = true)
    val changeEmptyHand by toggle("Change empty hand", true)
    val changeMap by toggle("Change holding map", true)
    val swingSpeed = numVal("swingSpeed", "Swing Speed", 0.0, -4.0, 4.0, 0.05, visible = true)
    val swingX = numVal("swingX", "Swing X", 1.0, -2.0, 2.0, 0.05, visible = true)
    val swingY = numVal("swingY", "Swing Y", 1.0, -2.0, 2.0, 0.05, visible = true)
    val swingZ = numVal("swingZ", "Swing Z", 1.0, -2.0, 2.0, 0.05, visible = true)
    val ignoreEffects by toggle("Ignore effects", false)
    val inPlaceSwing by toggle("In place swing", false)
    val disableSwing by toggle("Disable swing", false)
    val disableTermSwing by toggle("Disable Terminator swing", false)
    val noHandSway by toggle("No hand sway", false)
    val noItemReset by toggle("No item reset on swap", false)
    val oldBlocking by toggle("Old blocking", false)
    val blockHit by toggle("Block hitting", true)

    private val snapshot = DoubleArray(8) { Double.NaN }
    private val heldTurn = Quaternionf()
    private var turnsHeld = false
    private var shiftX = 0f
    private var shiftY = 0f
    private var shiftZ = 0f
    private var shiftsHeld = false
    private var sizeFactor = 1f
    private var swingRate = 1.0

    private var moveHeld = false
    private var resizeItem = false
    private var resizeHand = false
    private var resizeMap = false
    private var swayAllowed = true
    private var swingStill = false
    private var blockingNow = false

    private var swingAge = 0
    private var swinging = false
    private var phase = 0f
    private var lastPhase = 0f
    private var checkedStack: ItemStack? = null
    private var checkedTerminator = false

    private val blockTurnRight = Quaternionf().rotationXYZ(rad(-102.252937), rad(13.238396), rad(77.747063))
    private val blockTurnLeft = Quaternionf().rotationXYZ(rad(-102.252937), rad(-13.238396), rad(-77.747063))
    private const val BLOCK_X = 0.061659386f
    private const val BLOCK_Y = 0.038074652f
    private const val BLOCK_Z = 0.20751365f

    private val mc get() = Minecraft.getInstance()

    init {
        on<Login> {
            swinging = false
            swingAge = 0
            checkedStack = null
        }
        on<World> {
            swinging = false
            swingAge = 0
            checkedStack = null
        }
    }

    private fun rad(degrees: Double) = Math.toRadians(degrees).toFloat()

    private fun syncSliders() {
        val p = pitch.value; val yw = yaw.value; val r = roll.value
        val x = xOffset.value; val y = yOffset.value; val z = zOffset.value
        val s = size.value; val sp = swingSpeed.value
        val seen = snapshot
        if (p == seen[0] && yw == seen[1] && r == seen[2] && x == seen[3] && y == seen[4] && z == seen[5] && s == seen[6] && sp == seen[7]) return
        seen[0] = p; seen[1] = yw; seen[2] = r; seen[3] = x; seen[4] = y; seen[5] = z; seen[6] = s; seen[7] = sp
        turnsHeld = p != 0.0 || yw != 0.0 || r != 0.0
        heldTurn.rotationXYZ(rad(p), rad(yw), rad(r))
        shiftX = x.toFloat(); shiftY = y.toFloat(); shiftZ = z.toFloat()
        shiftsHeld = x != 0.0 || y != 0.0 || z != 0.0
        sizeFactor = 2.0.pow(s).toFloat()
        swingRate = 2.0.pow(sp)
    }

    private fun holdingTerminator(stack: ItemStack): Boolean {
        if (stack !== checkedStack) {
            checkedStack = stack
            checkedTerminator = !stack.isEmpty && stack.hoverName.string.contains("Terminator", ignoreCase = true)
        }
        return checkedTerminator
    }

    private fun swingHidden(held: ItemStack?): Boolean =
        disableSwing || (disableTermSwing && held != null && holdingTerminator(held))

    private fun swingLength(): Int {
        val base = SwingAnimation.DEFAULT.duration()
        if (ignoreEffects) return base
        val player = mc.player ?: return base
        if (MobEffectUtil.hasDigSpeed(player)) return base - (1 + MobEffectUtil.getDigSpeedAmplification(player))
        val fatigue = player.getEffect(MobEffects.MINING_FATIGUE) ?: return base
        return base + (1 + fatigue.amplifier) * 2
    }

    @JvmStatic
    fun swingStarted() {
        if (!enabled || ecOn("item animations")) return
        syncSliders()
        if (swinging && swingAge >= 0 && swingAge * swingRate < swingLength() / 2) return
        swingAge = -1
        swinging = true
    }

    @JvmStatic
    fun tick() {
        if (!enabled || ecOn("item animations")) return
        syncSliders()
        lastPhase = phase
        val length = swingLength()
        if (!swinging) {
            swingAge = 0
        } else if (++swingAge * swingRate >= length) {
            swingAge = 0
            swinging = false
        }
        phase = (swingAge * swingRate / length).toFloat()
    }

    @JvmStatic
    fun beginFrame(vanillaSwing: Float, partialTicks: Float): Float {
        if (!enabled || ecOn("item animations")) {
            moveHeld = false; resizeItem = false; resizeHand = false; resizeMap = false
            swayAllowed = true; swingStill = false; blockingNow = false
            return vanillaSwing
        }
        syncSliders()
        val player = mc.player
        val held = player?.mainHandItem
        moveHeld = held != null && (changeEmptyHand || !held.isEmpty) && (changeMap || !held.has(DataComponents.MAP_ID)) && (turnsHeld || shiftsHeld)
        resizeItem = sizeFactor != 1f
        resizeHand = resizeItem && changeEmptyHand
        resizeMap = resizeItem && changeMap
        swayAllowed = !noHandSway
        swingStill = inPlaceSwing
        blockingNow = oldBlocking && player != null && mc.gui.screen() == null && mc.options.keyUse.isDown && !player.isUsingItem
        if (swingHidden(held)) return 0f
        return Mth.lerp(partialTicks, lastPhase, if (phase < lastPhase) phase + 1f else phase)
    }

    @JvmStatic fun keepSway() = swayAllowed

    @JvmStatic
    fun placeHeld(pose: PoseStack): PoseStack {
        if (moveHeld) {
            if (turnsHeld) pose.rotate(heldTurn)
            if (shiftsHeld) pose.translate(shiftX, shiftY, shiftZ)
        }
        return pose
    }

    @JvmStatic
    fun sizeItem(pose: PoseStack): PoseStack {
        if (resizeItem) pose.scale(sizeFactor, sizeFactor, sizeFactor)
        return pose
    }

    @JvmStatic
    fun sizeHand(pose: PoseStack): PoseStack {
        if (resizeHand) pose.scale(sizeFactor, sizeFactor, sizeFactor)
        return pose
    }

    @JvmStatic
    fun sizeMapHand(pose: PoseStack): PoseStack {
        if (resizeMap) pose.scale(sizeFactor, sizeFactor, sizeFactor)
        return pose
    }

    @JvmStatic
    fun sizeMap(pose: PoseStack): PoseStack {
        if (resizeMap) {
            pose.translate(64f, 64f, 0f)
            pose.scale(sizeFactor, sizeFactor, sizeFactor)
            pose.translate(-64f, -64f, 0f)
        }
        return pose
    }

    @JvmStatic fun staticSwing() = swingStill
    @JvmStatic fun swingX() = if (enabled && !ecOn("item animations")) swingX.value.toFloat() else 1f
    @JvmStatic fun swingY() = if (enabled && !ecOn("item animations")) swingY.value.toFloat() else 1f
    @JvmStatic fun swingZ() = if (enabled && !ecOn("item animations")) swingZ.value.toFloat() else 1f

    @JvmStatic
    fun blocking(stack: ItemStack, hand: InteractionHand) =
        blockingNow && hand == InteractionHand.MAIN_HAND && stack.`is`(ItemTags.SWORDS)

    @JvmStatic fun blockHit() = enabled && !ecOn("item animations") && blockHit

    @JvmStatic
    fun blockPose(pose: PoseStack, arm: HumanoidArm) {
        val right = arm == HumanoidArm.RIGHT
        pose.translate(if (right) -BLOCK_X else BLOCK_X, BLOCK_Y, BLOCK_Z)
        pose.rotate(if (right) blockTurnRight else blockTurnLeft)
    }

    @JvmStatic
    fun keepsHeight(): Boolean {
        if (!enabled || ecOn("item animations")) return false
        return noItemReset || inPlaceSwing || swingHidden(mc.player?.mainHandItem)
    }

    @JvmStatic fun instantSwap() = enabled && !ecOn("item animations") && noItemReset
}
