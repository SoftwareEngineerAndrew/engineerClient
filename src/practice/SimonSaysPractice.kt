package com.engineerclient.practice

import com.adm.clickgui.settings.impl.BooleanSetting
import com.adm.events.*
import com.adm.events.core.*
import com.adm.utils.Color.Companion.withAlpha
import com.adm.utils.Colors
import com.adm.utils.playSoundSettings
import com.adm.utils.render.BoxStyle
import com.adm.utils.render.drawStyledBox
import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.adm.utils.skyblock.dungeon.M7Phases
import com.engineerclient.EngineerClient
import com.engineerclient.EngineerClient.mc
import com.engineerclient.devices.DevSimonSays
import com.engineerclient.devices.Devices
import com.engineerclient.mixin.MinecraftAccessor
import com.mojang.blaze3d.vertex.PoseStack
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.renderer.block.MovingBlockRenderState
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState
import net.minecraft.client.renderer.rendertype.RenderTypes
import net.minecraft.commands.arguments.blocks.BlockStateParser
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.network.chat.Component
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket
import net.minecraft.sounds.SoundEvents
import net.minecraft.sounds.SoundSource
import net.minecraft.util.ARGB
import net.minecraft.util.LightCoordsUtil
import net.minecraft.util.Mth
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.player.Player
import net.minecraft.world.level.EmptyBlockGetter
import net.minecraft.world.level.LightLayer
import net.minecraft.world.level.block.*
import net.minecraft.world.level.block.entity.SignBlockEntity
import net.minecraft.world.level.block.entity.SignText
import net.minecraft.world.level.block.entity.SignTextSlot
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.block.state.properties.BlockStateProperties
import net.minecraft.world.phys.*
import org.joml.Matrix4f
import java.util.Locale
import java.util.Random
import kotlin.collections.ArrayDeque
import kotlin.math.*

object SimonSaysPractice {
    private val CORRECT_SOUND = Triple("entity.experience_orb.pickup", 1f, 1f)
    private val WRONG_SOUND = Triple("entity.blaze.hurt", 1f, 1f)
    private const val AX = 108; private const val AY = 120; private const val AZ = 94
    private val START = BlockPos(110, 121, 91); private val EXTRA = BlockPos(110, 120, 91)
    private fun fromButton(n: Int) = BlockPos(110, 119 + n, 91)
    private fun rngButton(level: Int) = BlockPos(110, 121 + level, 96)
    private fun buttonAt(c: Int) = BlockPos(110, 123 - c / 4, 92 + c % 4)
    private fun lampAt(c: Int) = BlockPos(111, 123 - c / 4, 92 + c % 4)
    private val TOP_ROUNDS = doubleArrayOf(1.10, 0.80, 1.05)
    private val FIRST = Colors.MINECRAFT_GREEN.withAlpha(0.5f); private val SECOND = Colors.MINECRAFT_GOLD.withAlpha(0.5f); private val THIRD = Colors.MINECRAFT_RED.withAlpha(0.5f)
    private val BUTTON: BlockState by lazy { BlockStateParser.parseForBlock(BuiltInRegistries.BLOCK, "minecraft:stone_button[face=wall,facing=west,powered=false]", false).blockState() }

    private class Placement(val level: ClientLevel, val origin: BlockPos, val forward: Direction, val eye: Vec3) {
        val right: Direction = forward.clockWise
        val rotation = when (forward) { Direction.SOUTH -> Rotation.CLOCKWISE_90; Direction.WEST -> Rotation.CLOCKWISE_180; Direction.NORTH -> Rotation.COUNTERCLOCKWISE_90; else -> Rotation.NONE }
        fun at(dx: Int, dy: Int, dz: Int) = origin.offset(forward.stepX * dx + right.stepX * dz, dy, forward.stepZ * dx + right.stepZ * dz)
        fun at(real: BlockPos) = at(real.x - AX, real.y - AY, real.z - AZ)
        val blocks = LinkedHashMap<BlockPos, BlockState>(); val signs = LinkedHashMap<BlockPos, SignBlockEntity>()
        val lightPos: BlockPos = origin.above(); val renders = HashMap<BlockPos, DeviceBlock>()
        val biome = level.getBiome(origin); var bounds: AABB? = null
        fun setWorld(pos: BlockPos, state: BlockState) {
            if (state.isAir) { blocks.remove(pos); return }
            blocks[pos.immutable()] = state.rotate(rotation)
            bounds = bounds?.minmax(AABB(pos)) ?: AABB(pos)
        }
        fun set(real: BlockPos, state: BlockState) = setWorld(at(real), state)
        fun box(x0: Double, y0: Double, z0: Double, x1: Double, y1: Double, z1: Double): AABB {
            fun wx(x: Double, z: Double) = origin.x + 0.5 + forward.stepX * (x - AX - 0.5) + right.stepX * (z - AZ - 0.5)
            fun wz(x: Double, z: Double) = origin.z + 0.5 + forward.stepZ * (x - AX - 0.5) + right.stepZ * (z - AZ - 0.5)
            val y = origin.y - AY
            return AABB(wx(x0, z0), y0 + y, wz(x0, z0), wx(x1, z1), y1 + y, wz(x1, z1))
        }
    }

    private var placed: Placement? = null
    val practicing get() = placed != null
    private class Job(val at: Long, val gen: Int, val run: () -> Unit)
    private var tick = 0L; private var gen = 0; private val jobs = ArrayList<Job>()
    private fun after(ticks: Int, run: () -> Unit) { jobs += Job(tick + ticks, gen, run) }
    private val rng = Random(); private val buttonUp = BooleanArray(16); private val downUntil = LongArray(16)
    private var firstLight = 0L; private var roundUp = 0L; private val rounds = ArrayList<Double>()
    private val splits = ArrayList<List<Double>>(); private val roundClicks = ArrayList<Double>(); private var lastClickMs = 0L
    private var shownFaster = 0L; private var fails = 0; private var running = false; private var runStart = 0L
    private val accepted = ArrayList<Long>(); private var rngLevel = 0; private var gridCells: Set<BlockPos> = emptySet()
    private var lastStart: List<Long> = listOf(0L, 2L, 4L); private var fromRound = 0; private var turned = 0
    private var hit: BlockHitResult? = null; private var wasOn = false
    private val TURNS = Array(4) { Matrix4f().rotateY(Math.toRadians(-90.0 * it).toFloat()) }

    private val device = SimonSaysDevice(object : SimonSaysDevice.Io {
        override fun newSequence() = drawSequence()
        override fun lamp(cell: Int, on: Boolean) { placed?.set(lampAt(cell), if (on) Blocks.SEA_LANTERN.defaultBlockState() else Blocks.OBSIDIAN.defaultBlockState()); if (on && firstLight == 0L) firstLight = tick }
        override fun button(cell: Int, up: Boolean, pressed: Boolean) = setButton(cell, up, pressed)
        override fun lampTick(j: Int) = showTick(j)
        override fun opened(round: Int) { roundUp = tick; roundClicks.clear(); lastClickMs = System.currentTimeMillis(); if (accepted.isNotEmpty()) lastStart = accepted.toList() }
        override fun completed(by: String) = onDone()
    })

    private fun showTick(j: Int) = if (Devices.instantShow) 0 else round(8 * j / Devices.showSpeed).toInt()
    private fun setButton(c: Int, up: Boolean, pressed: Boolean = false) {
        val p = placed ?: return; buttonUp[c] = up
        p.set(buttonAt(c), if (up) BUTTON.setValue(ButtonBlock.POWERED, pressed) else Blocks.AIR.defaultBlockState())
    }
    private fun flashButton(p: Placement, real: BlockPos) {
        click(p.at(real)); p.set(real, BUTTON.setValue(ButtonBlock.POWERED, true)); after(2) { placed?.set(real, BUTTON) }
    }

    private fun summonOrRemove() {
        if (placed != null) { placed = null; hit = null; reset(); EngineerClient.msg("§7SS Practice: removed."); return }
        val player = mc.player ?: return; val level = mc.level ?: return
        val p = Placement(level, player.blockPosition(), player.direction, player.getEyePosition(1f))
        EngineerClient.safely("ss practice summon") {
            for (y in 119..124) for (z in 91..96) p.set(BlockPos(111, y, z), (if (y in 120..123 && z in 92..95) Blocks.OBSIDIAN else Blocks.WOOL.black()).defaultBlockState())
            p.set(START, BUTTON); p.set(EXTRA, BUTTON); for (n in 3..4) p.set(fromButton(n), BUTTON)
            sign(p, EXTRA, "Inf", ""); sign(p, START, "Start", "3x for the skip")
            for (n in 3..4) sign(p, fromButton(n), "Start on r$n", "on repeat")
            for (lv in -1..2) {
                p.set(rngButton(lv), BUTTON)
                val (a, b) = when (lv) { -1 -> "Harder" to "spread out"; 0 -> "Normal RNG" to "random"; 1 -> "Easier" to "tighter"; else -> "Easiest" to "tightest" }
                sign(p, rngButton(lv), a, b, Direction.SOUTH)
            }
        }
        placed = p; turned = 0; gridCells = (0..15).map { p.at(buttonAt(it)) }.toSet()
        reset(); markMode(0); markRng()
        EngineerClient.msg("§7SS Practice: summoned. Press the start button §8(left of the grid)§7 to begin, 3 times for the skip. The others are signed. The keybind again takes it away.")
    }

    private fun sign(p: Placement, button: BlockPos, l1: String, l2: String, side: Direction = Direction.NORTH) {
        val real = button.east().relative(side)
        p.set(real, Blocks.OAK_WALL_SIGN.defaultBlockState().setValue(WallSignBlock.FACING, side))
        val pos = p.at(real); val be = SignBlockEntity(pos, p.blocks[pos] ?: return)
        be.setLevel(p.level); p.signs[pos] = be
        be.setText(SignText.EMPTY.asMutable().setLine(1, Component.literal(l1)).setLine(2, Component.literal(l2)).asImmutable(), SignTextSlot.FRONT)
    }

    private fun reset() {
        stopInf(); fromRound = 0; gen++; jobs.clear(); device.clear(); running = false
        placed?.let { p -> for (c in 0..15) { p.set(lampAt(c), Blocks.OBSIDIAN.defaultBlockState()); setButton(c, false) } }
    }

    private fun drawSequence(): IntArray {
        if (rngLevel == 0) return (0..15).shuffled(rng).take(4).toIntArray()
        val k = when (rngLevel) { -1 -> -1.0; 1 -> 1.0; else -> 2.0 }
        val out = ArrayList<Int>(4).apply { add(rng.nextInt(16)) }
        while (out.size < 4) {
            val last = out.last(); val left = (0..15).filter { it !in out }
            val w = left.map { c -> exp(-k * hypot((c / 4 - last / 4).toDouble(), (c % 4 - last % 4).toDouble())) }
            var r = rng.nextDouble() * w.sum(); var pick = left.last()
            for (i in left.indices) { r -= w[i]; if (r <= 0) { pick = left[i]; break } }
            out += pick
        }
        return out.toIntArray()
    }

    private fun shapeOf(pos: BlockPos, state: BlockState): net.minecraft.world.phys.shapes.VoxelShape {
        if (Devices.fullBlockHitboxes && state.block is ButtonBlock && pos in gridCells) {
            val d = if (state.getValue(ButtonBlock.POWERED)) 1.0 else 2.0
            return when (state.getValue(BlockStateProperties.HORIZONTAL_FACING)) {
                Direction.WEST -> Block.box(16 - d, 0.0, 0.0, 16.0, 16.0, 16.0); Direction.EAST -> Block.box(0.0, 0.0, 0.0, d, 16.0, 16.0)
                Direction.NORTH -> Block.box(0.0, 0.0, 16 - d, 16.0, 16.0, 16.0); else -> Block.box(0.0, 0.0, 0.0, 16.0, 16.0, d)
            }
        }
        return state.getShape(EmptyBlockGetter.INSTANCE, pos)
    }

    private fun markRng() {
        val p = placed ?: return
        for (lv in -1..2) p.set(rngButton(lv).east(), (if (lv == rngLevel) Blocks.WOOL.lightGray() else Blocks.WOOL.black()).defaultBlockState())
    }
    private fun markMode(mode: Int) {
        val p = placed ?: return; val g = Blocks.WOOL.lightGray().defaultBlockState(); val b = Blocks.WOOL.black().defaultBlockState()
        p.set(START.east(), if (mode == 0) g else b); p.set(EXTRA.east(), if (mode == 1) g else b)
        for (n in 3..4) p.set(fromButton(n).east(), if (mode == n) g else b)
    }

    private fun restart(sound: Boolean = true) {
        if (placed == null) return
        if (Inf.on) { startInf(); return }
        if (fromRound > 0) { startFrom(fromRound, sound); return }
        val presses = lastStart; reset(); running = true; runStart = tick; accepted.clear(); firstLight = 0L; shownFaster = 0L; rounds.clear(); splits.clear(); fails = 0
        if (sound) playSoundSettings(CORRECT_SOUND)
        for (t in presses) after(t.toInt()) { accepted += t; device.start("you", 0.0, false) }
    }

    private object Inf {
        var on = false; val queue = ArrayList<Int>(); val bag = ArrayDeque<Int>()
        var lastPressed = -1; var lastMs = 0L; val gaps = ArrayList<Long>()
    }
    private fun startInf() {
        placed ?: return; reset(); markMode(1); Inf.on = true
        Inf.queue.clear(); Inf.bag.clear(); Inf.gaps.clear(); Inf.lastPressed = -1; Inf.lastMs = 0L
        while (Inf.queue.size < 3) Inf.queue += infPick()
        for (c in 0..15) setButton(c, true); playSoundSettings(CORRECT_SOUND)
    }
    private fun stopInf() {
        if (!Inf.on) return; Inf.on = false; if (Inf.gaps.isEmpty()) return
        EngineerClient.msg("§7Inf SS: §f${Inf.gaps.size + 1}§7 presses §8· §f${String.format(Locale.ROOT, "%.3f", Inf.gaps.average() / 1000.0)}s§7 between")
    }
    private fun infPick(): Int {
        if (Inf.bag.isEmpty()) {
            val fresh = (0..15).filter { it !in Inf.queue && it != Inf.lastPressed }.shuffled(rng).take(6)
            Inf.bag += fresh; Inf.bag += (0..15).filter { it !in fresh }.shuffled(rng)
        }
        return Inf.bag.removeFirst()
    }

    private fun startFrom(n: Int, sound: Boolean = true) {
        reset(); fromRound = n; markMode(n); if (sound) playSoundSettings(CORRECT_SOUND)
        after(6) { device.clear(); firstLight = 0L; shownFaster = 0L; rounds.clear(); splits.clear(); fails = 0; device.showRound(fromRound) }
    }

    private fun press(cell: Int) {
        val p = placed ?: return
        if (Inf.on) {
            if (!buttonUp[cell] || downUntil[cell] > tick) return
            click(p.at(buttonAt(cell))); setButton(cell, true, true); downUntil[cell] = tick + 3; after(3) { if (buttonUp[cell]) setButton(cell, true) }
            if (cell != Inf.queue.firstOrNull()) { playSoundSettings(WRONG_SOUND); return }
            playSoundSettings(CORRECT_SOUND); val now = System.currentTimeMillis(); if (Inf.lastMs != 0L) Inf.gaps += now - Inf.lastMs
            Inf.lastMs = now; Inf.lastPressed = cell; Inf.queue.removeAt(0); Inf.queue += infPick(); return
        }
        val r = device.press(cell, "you"); if (r == SimonSaysDevice.Press.NONE) return
        click(p.at(buttonAt(cell)))
        when (r) {
            SimonSaysDevice.Press.RIGHT, SimonSaysDevice.Press.ROUND -> {
                playSoundSettings(CORRECT_SOUND); val now = System.currentTimeMillis()
                roundClicks += (now - lastClickMs) / 1000.0; lastClickMs = now; if (r == SimonSaysDevice.Press.RIGHT) return
                val n = device.round; rounds += (tick + 6 - roundUp) / 20.0; splits += roundClicks.toList(); shownFaster += 8 * n - showTick(n)
            }
            SimonSaysDevice.Press.WRONG -> { playSoundSettings(WRONG_SOUND); val f = ++fails; restart(false); fails = f }
            else -> {}
        }
    }

    private fun onDone() {
        if (fromRound > 0) {
            for (i in rounds.indices) {
                val r = fromRound + i; val t = rounds[i]; val top = TOP_ROUNDS.getOrNull(r - 2) ?: continue
                val c = if (t <= top) "§a" else if (t <= top + 0.3) "§e" else "§c"
                EngineerClient.msg("§8 r$r   $c${fmt(t)}§8/${fmt(top)} §8| " + splits.getOrNull(i).orEmpty().withIndex().joinToString(" §8› ") { (j, x) -> pressColour(false, j, x) + fmt(x) })
            }
            if (rounds.size > 1) EngineerClient.msg("§7 r$fromRound-r4 clicking: §f${fmt(rounds.sum())}s")
            device.clear(); firstLight = 0L; shownFaster = 0L; rounds.clear(); splits.clear(); fails = 0; device.showRound(fromRound); return
        }
        running = false; if (firstLight == 0L) return
        val speed = if (Devices.instantShow) " §8(instant, as at 1x)" else if (Devices.showSpeed != 1.0) " §8(${fmt(Devices.showSpeed).trimEnd('0').trimEnd('.')}x, as at 1x)" else ""
        report((tick + shownFaster - firstLight) / 20.0, rounds, splits, (if (fails > 0) " §c$fails wrong" else "") + speed)
    }

    private fun report(total: Double, rounds: List<Double>, splits: List<List<Double>>, suffix: String) {
        val colour = when { total <= 11.6 -> "§a"; total <= 11.95 -> "§2"; total <= 12.6 -> "§e"; total <= 13.5 -> "§c"; else -> "§4" }
        EngineerClient.msg("§7SS took: $colour${fmt(total)}s$suffix")
        for (i in rounds.indices) {
            val presses = splits.getOrNull(i).orEmpty(); val skip = i == 0 && presses.size >= 2
            val name = if (skip) "skip" else "r${presses.size}"; val top = TOP_ROUNDS.getOrNull(presses.size - 2)
            val c = if (top == null) "§f" else if (rounds[i] <= top) "§a" else if (rounds[i] <= top + 0.3) "§e" else "§c"
            EngineerClient.msg("§8 ${name.padEnd(4)} $c${fmt(rounds[i])}${if (top == null) "" else "§8/${fmt(top)}"} §8| " + presses.withIndex().joinToString(" §8› ") { (j, t) -> pressColour(skip, j, t) + fmt(t) })
        }
    }

    private fun pressColour(skip: Boolean, i: Int, t: Double) = when { skip -> "§7"; i == 0 -> if (t <= 0.10) "§a" else if (t <= 0.20) "§e" else "§c"; else -> if (t <= 0.25) "§2" else if (t <= 0.35) "§e" else "§c" }
    private fun fmt(v: Double) = String.format(Locale.ROOT, "%.2f", v)
    private fun click(pos: BlockPos) {
        val w = placed?.let { view(it, 1f).toWorld(Vec3(pos.x + 0.5, pos.y + 0.5, pos.z + 0.5)) } ?: Vec3(pos.x + 0.5, pos.y + 0.5, pos.z + 0.5)
        mc.level?.playLocalSound(w.x, w.y, w.z, SoundEvents.STONE_BUTTON_CLICK_ON, SoundSource.BLOCKS, 0.3f, 0.6f, false)
    }

    private class View(val p: Placement, val eye: Vec3, val k: Int, val s: Double) {
        private fun turn(x: Double, z: Double, steps: Int): Pair<Double, Double> { var a = x; var b = z; repeat(steps) { val t = a; a = -b; b = t }; return a to b }
        fun toWorld(v: Vec3) = turn(v.x - p.eye.x, v.z - p.eye.z, k).let { (x, z) -> Vec3(eye.x + x * s, eye.y + (v.y - p.eye.y) * s, eye.z + z * s) }
        fun toDevice(v: Vec3) = turn(v.x - eye.x, v.z - eye.z, (4 - k) % 4).let { (x, z) -> Vec3(p.eye.x + x / s, p.eye.y + (v.y - eye.y) / s, p.eye.z + z / s) }
        fun dirToDevice(v: Vec3) = turn(v.x, v.z, (4 - k) % 4).let { (x, z) -> Vec3(x, v.y, z) }
        fun box(b: AABB) = AABB(toWorld(Vec3(b.minX, b.minY, b.minZ)), toWorld(Vec3(b.maxX, b.maxY, b.maxZ)))
    }

    private fun view(p: Placement, pt: Float, eye: Vec3? = null): View {
        val pl = mc.player; if (!Devices.followYou || pl == null) return View(p, p.eye, 0, Devices.practiceSize)
        val facing = Direction.from2DDataValue(p.forward.get2DDataValue() + turned)
        if (abs(Mth.wrapDegrees(pl.yRot - facing.toYRot())) > 100.0) turned = (turned + 2) % 4
        return View(p, eye ?: pl.getEyePosition(pt), turned, Devices.practiceSize)
    }

    private class DeviceBlock(var lightPos: BlockPos) : MovingBlockRenderState() {
        override fun getBrightness(layer: LightLayer, pos: BlockPos) = lightEngine.getLayerListener(layer).getLightValue(lightPos)
        override fun getRawBrightness(pos: BlockPos, darkening: Int) = lightEngine.getRawBrightness(lightPos, darkening)
    }

    private fun draw(p: Placement, v: View, context: LevelRenderContext) {
        val pose = context.poseStack(); val out = context.submitNodeCollector(); val cam = mc.gameRenderer.mainCamera().position()
        val level = p.level; val lightPos = if (Devices.followYou) BlockPos.containing(v.eye) else p.lightPos
        val light = LightCoordsUtil.getLightCoords(level, lightPos); val cardinal = level.cardinalLighting()
        fun push(pos: BlockPos) {
            var a = pos.x - v.p.eye.x; var b = pos.z - v.p.eye.z; repeat(v.k) { val t = a; a = -b; b = t }
            pose.pushPose(); pose.translate(v.eye.x + a * v.s - cam.x, v.eye.y + (pos.y - v.p.eye.y) * v.s - cam.y, v.eye.z + b * v.s - cam.z)
            if (v.k != 0) pose.mulPose(TURNS[v.k]); if (v.s != 1.0) pose.scale(v.s.toFloat(), v.s.toFloat(), v.s.toFloat())
        }
        for ((pos, state) in p.blocks) if (pos !in p.signs) {
            val s = p.renders.getOrPut(pos) { DeviceBlock(lightPos).also { it.randomSeedPos = pos; it.blockPos = pos; it.biome = p.biome } }
            s.blockState = state; s.lightPos = lightPos; s.cardinalLighting = cardinal; s.lightEngine = level.lightEngine
            push(pos); out.submitMovingBlock(pose, s, 0); pose.popPose()
        }
        val signs = mc.blockEntityRenderDispatcher; val camera = context.levelState().cameraRenderState
        for ((pos, be) in p.signs) {
            val s = signs.tryExtractRenderState<SignBlockEntity, BlockEntityRenderState>(be, 0f, null, false) ?: continue
            s.lightCoords = light; push(pos); signs.submit(s, pose, out, camera); pose.popPose()
        }
        val t = target() ?: return; val st = p.blocks[t] ?: return
        push(t); out.submitShapeOutline(pose, shapeOf(t, st), RenderTypes.linesTranslucent(), ARGB.black(102), mc.gameRenderer.gameRenderState().windowRenderState.appropriateLineWidth, false); pose.popPose()
    }

    private fun target() = placed?.let { p -> hit?.blockPos?.takeIf { it in p.blocks } }

    @JvmStatic fun afterPick(partialTicks: Float) {
        hit = null; val p = placed ?: return; if (p.level !== mc.level) return
        val pl = mc.player ?: return; if (mc.cameraEntity !== pl) return
        EngineerClient.safely("ss practice pick") {
            val v = view(p, partialTicks); val worldEye = pl.getEyePosition(partialTicks); val eye = v.toDevice(worldEye)
            val end = eye.add(v.dirToDevice(pl.getViewVector(partialTicks)).scale(pl.blockInteractionRange()))
            val bounds = p.bounds ?: return@safely; if (!bounds.contains(eye) && bounds.clip(eye, end).isEmpty) return@safely
            var best: BlockHitResult? = null; var bestD = Double.MAX_VALUE
            for ((pos, state) in p.blocks) { val r = shapeOf(pos, state).clip(eye, end, pos) ?: continue; val d = r.location.distanceToSqr(eye); if (d < bestD) { bestD = d; best = r } }
            val b = best ?: return@safely; val at = v.toWorld(b.location); val game = mc.hitResult
            if (game is EntityHitResult && game.entity !is Player && game.location.distanceToSqr(worldEye) < at.distanceToSqr(worldEye)) return@safely
            hit = b; mc.hitResult = BlockHitResult.miss(at, b.direction, b.blockPos); mc.crosshairPickEntity = null
        }
    }

    private object Real {
        var firstLight = 0L; var roundUp = 0L; var buttonsUp = false; var lastPress = 0L; var fails = 0
        val rounds = ArrayList<Double>(); val splits = ArrayList<List<Double>>(); val presses = ArrayList<Double>()
        fun reset() { firstLight = 0L; roundUp = 0L; buttonsUp = false; lastPress = 0L; fails = 0; rounds.clear(); splits.clear(); presses.clear() }
        fun block(pos: BlockPos, old: BlockState, new: BlockState) {
            if (pos.y !in 120..123 || pos.z !in 92..95) return; val now = System.currentTimeMillis()
            if (pos.x == 111 && new.block == Blocks.SEA_LANTERN && old.block != Blocks.SEA_LANTERN && (firstLight == 0L || now - firstLight > 30_000)) { reset(); firstLight = now }
            else if (pos.x == 110) {
                if (new.block is ButtonBlock && old.block !is ButtonBlock && !buttonsUp) { buttonsUp = true; roundUp = now; lastPress = now; presses.clear() }
                else if (new.isAir && old.block is ButtonBlock) buttonsUp = false
            }
        }
        fun press(right: Boolean, last: Boolean, now: Long) {
            if (firstLight == 0L || roundUp == 0L) return
            if (!right) { fails++; rounds.clear(); splits.clear(); presses.clear(); return }
            presses += (now - lastPress) / 1000.0; lastPress = now; if (!last) return
            rounds += (now - roundUp) / 1000.0 + 0.3; splits += presses.toList()
            if (presses.size == 4) { report((now + 300 - firstLight) / 1000.0, rounds, splits, (if (fails > 0) " §c$fails wrong" else "") + " §8(real)"); reset() }
            presses.clear()
        }
    }

    @JvmStatic fun onUse(): Boolean {
        val pos = target() ?: return false; val p = placed ?: return false; val button = p.blocks[pos]?.block is ButtonBlock
        EngineerClient.safely("ss practice use") {
            val from = (3..4).firstOrNull { pos == p.at(fromButton(it)) }; val rngPick = (-1..2).firstOrNull { pos == p.at(rngButton(it)) }
            when {
                pos == p.at(START) -> {
                    if (Inf.on || fromRound > 0 || device.done) reset()
                    if (!running) { running = true; runStart = tick; accepted.clear(); firstLight = 0L; shownFaster = 0L; rounds.clear(); splits.clear(); fails = 0 }
                    val r = device.start("you", System.nanoTime() / 1e6)
                    if (r == SimonSaysDevice.Start.STARTED || r == SimonSaysDevice.Start.RESET) accepted += tick - runStart
                    markMode(0); playSoundSettings(CORRECT_SOUND); flashButton(p, START)
                }
                rngPick != null -> { rngLevel = rngPick; markRng(); playSoundSettings(CORRECT_SOUND); flashButton(p, rngButton(rngPick)) }
                pos == p.at(EXTRA) -> { startInf(); flashButton(p, EXTRA) }
                from != null -> { startFrom(from); flashButton(p, fromButton(from)) }
                else -> (0..15).firstOrNull { p.at(buttonAt(it)) == pos }?.let { press(it) }
            }
        }
        if (button) mc.player?.let { it.swing(InteractionHand.MAIN_HAND, it.mainHandItem.interactAnimation, false) }
        (mc as MinecraftAccessor).`ec$setRightClickDelay`(4); return true
    }

    @JvmStatic fun onAttack(): Boolean {
        val pos = target() ?: return false; val p = placed ?: return false
        if ((0..15).any { p.at(lampAt(it)) == pos || p.at(buttonAt(it)) == pos }) EngineerClient.safely("ss practice restart") { restart() }
        mc.player?.let { it.swing(InteractionHand.MAIN_HAND, it.mainHandItem.attackAnimation, false) }; return true
    }
    @JvmStatic fun blocksContinueAttack() = target() != null
    fun summonKey() { if (Devices.ssPracticeOn && !InfNumbersSim.openFromLeap()) summonOrRemove() }

    fun install() {
        on<TickEvent.End> {
            val on = Devices.ssPracticeOn; if (wasOn && !on) { placed = null; hit = null; reset() }; wasOn = on; if (!on) return@on
            if (Devices.triggerBot && mc.gui.screen() == null) EngineerClient.safely("ss trigger bot") {
                val p = placed ?: return@safely; val pos = target() ?: return@safely
                val cell = (0..15).firstOrNull { p.at(buttonAt(it)) == pos } ?: return@safely
                val ok = if (Inf.on) buttonUp[cell] && downUntil[cell] <= tick && cell == Inf.queue.firstOrNull() else device.pressable(cell) && cell == device.due()
                if (ok) { press(cell); mc.player?.let { it.swing(InteractionHand.MAIN_HAND, it.mainHandItem.interactAnimation, false) } }
            }
            tick++
            if (jobs.isNotEmpty()) { val due = jobs.filter { it.at <= tick }; jobs.removeAll(due.toSet()); for (j in due) if (j.gen == gen) EngineerClient.safely("ss practice") { j.run() } }
            EngineerClient.safely("ss practice device") { device.tick() }
        }
        on<RenderExtractEvent> {
            val p = placed ?: return@on; if (p.level !== mc.level) return@on
            val v = view(p, mc.deltaTracker.getGameTimeDeltaPartialTick(false), mc.gameRenderer.mainCamera().position().takeIf { mc.options.cameraType.isFirstPerson })
            EngineerClient.safely("ss practice draw") { draw(p, v, context) }
            if (!Devices.simonSaysOn) return@on
            fun box(c: Int, color: com.adm.utils.Color) {
                val l = lampAt(c)
                val b = if (Devices.fullBlockHitboxes) p.box(l.x - 0.15, l.y.toDouble(), l.z.toDouble(), l.x + 0.05, l.y + 1.0, l.z + 1.0)
                else p.box(l.x - 0.15, l.y + 0.37, l.z + 0.3, l.x + 0.05, l.y + 0.63, l.z + 0.7)
                drawStyledBox(v.box(b), color, BoxStyle.FILLED_OUTLINE, true)
            }
            if (Inf.on) Inf.queue.forEachIndexed { i, c -> box(c, when (i) { 0 -> FIRST; 1 -> SECOND; else -> THIRD }) }
            else for (i in device.next until device.shown.size) box(device.shown[i], when (i) { device.next -> FIRST; device.next + 1 -> SECOND; else -> THIRD })
        }
        on<BlockInteractEvent>(priority = -1) {
            if (!Devices.ssPracticeOn || placed != null || DungeonUtils.getF7Phase() != M7Phases.P3) return@on
            EngineerClient.safely("ss real sounds") {
                val isStart = pos == START; if (!isStart && (pos.x != 110 || pos.y !in 120..123 || pos.z !in 92..95)) return@safely
                val st = mc.level?.getBlockState(pos) ?: return@safely; if (st.block !is ButtonBlock || st.getValue(BlockStateProperties.POWERED)) return@safely
                (Devices.settings["Custom Click Sounds"] as? BooleanSetting)?.let { if (it.value) it.value = false }
                if (isCancelled) { playSoundSettings(WRONG_SOUND); return@safely }
                if (isStart) { playSoundSettings(CORRECT_SOUND); return@safely }
                val order = DevSimonSays.clickInOrder; val i = DevSimonSays.clickNeeded; val right = order.getOrNull(i) == pos.east()
                playSoundSettings(if (right) CORRECT_SOUND else WRONG_SOUND); Real.press(right, right && i == order.size - 1, System.currentTimeMillis())
            }
        }
        on<BlockUpdateEvent> { if (Devices.ssPracticeOn && placed == null && DungeonUtils.getF7Phase() == M7Phases.P3) EngineerClient.safely("ss real times") { Real.block(pos, old, updated) } }
        on<LevelEvent.Load> { Real.reset() }
        onReceive<ClientboundSystemChatPacket>(priority = 1000, ignoreCancelled = true) {
            if (!overlay && (it.chatText == "[BOSS] Storm: I should have known that I stood no chance." || it.chatText == "[BOSS] Goldor: Who dares trespass into my domain?"))
                mc.execute { if (placed != null) EngineerClient.safely("ss practice countdown") { placed = null; hit = null; reset(); EngineerClient.msg("§7SS Practice: removed (terminals starting).") } }
        }
        on<LevelEvent.Unload> { placed = null; hit = null; gen++; jobs.clear(); device.clear(); running = false }
        SubscribeWhile.add(this, { Real.reset() }, { placed = null; hit = null; reset(); wasOn = false }) { Devices.ssPracticeOn }
    }
}
