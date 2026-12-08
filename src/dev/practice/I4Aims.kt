package com.devgineerclient.practice

import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency; import com.adm.clickgui.settings.impl.*
import com.adm.events.*; import com.adm.events.core.*; import com.adm.features.*; import com.adm.utils.itemId
import com.devgineerclient.DevgineerClient; import com.devgineerclient.DevgineerClient.mc
import com.devgineerclient.practice.I4Geometry.Aim; import com.devgineerclient.practice.I4Geometry.Board; import com.devgineerclient.practice.I4Geometry.CELLS
import com.devgineerclient.practice.I4Geometry.DEFAULT; import com.devgineerclient.practice.I4Geometry.FACE; import com.devgineerclient.practice.I4Geometry.Flight; import com.devgineerclient.practice.I4Geometry.IntArrayList
import com.devgineerclient.practice.I4Geometry.Lattice; import com.devgineerclient.practice.I4Geometry.Shooter; import com.devgineerclient.practice.I4Geometry.StanceGeometry
import com.devgineerclient.practice.I4Geometry.fly; import com.devgineerclient.practice.I4Geometry.hit; import com.devgineerclient.practice.I4Geometry.landing
import com.devgineerclient.practice.I4Geometry.lookAt; import com.devgineerclient.practice.I4Geometry.mouseStep; import com.devgineerclient.practice.I4Geometry.stance
import com.engineerclient.p3sim.*; import com.mojang.blaze3d.systems.RenderSystem; import com.mojang.blaze3d.vertex.*
import com.mojang.renderpearl.api.buffers.GpuBuffer; import com.mojang.renderpearl.api.commands.RenderPassDescriptor; import com.mojang.renderpearl.api.pipeline.*
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents; import net.minecraft.client.renderer.RenderPipelines
import net.minecraft.core.BlockPos; import net.minecraft.network.protocol.game.*; import net.minecraft.resources.Identifier; import net.minecraft.util.Mth
import net.minecraft.world.entity.EntityTypes; import net.minecraft.world.level.block.Blocks; import net.minecraft.world.phys.*
import org.joml.*; import java.util.Optional; import java.util.concurrent.*; import kotlin.math.*

object I4Aims : Module(name = "i4 Aim", category = Category.custom("Devgineer Client", 860, 10), description = "i4: paints where to aim now (green) and next (cyan), from a simulated best strategy.", key = null) {
    private val minChance by NumberSetting("Min Hit Chance", 90, 50..100, 1, unit = "%", desc = "Spots are drawn when every arrow of the aim lands on its cell at least this often (1.8's aim noise on the main arrow, which Hydra Strike's inherit).")
    private val showNext by BooleanSetting("Show Next Aim", true, desc = "Also paint (cyan) where to move while the cooldown runs: the aim after the one you fire now.")
    private val autoZoom by BooleanSetting("Auto Zoom", true, desc = "Narrow your FOV while you look at the board from the plate, so each mouse count is a bigger step on screen. Mouse speed in degrees doesn't change.")
    private val zoom by NumberSetting("Zoom", 2.0, 1.25..4.0, 0.25, unit = "x", desc = "How far Auto Zoom magnifies.").withDependency { autoZoom }
    private val BOWS = setOf("TERMINATOR", "MOSQUITO_BOW", "ITEM_SPIRIT_BOW", "JUJU_SHORTBOW", "ARTISANAL_SHORTBOW", "LAST_BREATH")
    private val PLATE = Vec3(63.5, 127.0, 35.5); private val PLATE_BLOCK = BlockPos(63, 127, 35); private val STACKS = Regex("(\\d+)⁑"); private val CODES = Regex("§."); private val DEVICE_LINE = Regex("^(.{1,16}) completed a device! \\(\\d/\\d\\)$")
    private var stacks = 0; private var stacksAt = Int.MIN_VALUE / 2; private var lastBow = "TERMINATOR"; private val solver = I4Solver(); private val arrows = I4Arrows(solver)
    private val tracked = ConcurrentHashMap<Int, Int>(); private var ticks = 0; private var awayTicks = 0; private var board: Board? = null; private var clock = 0; private var pingAt = Int.MIN_VALUE / 2
    private inline fun onClient(crossinline f: () -> Unit) { if (mc.isSameThread) f() else mc.execute { f() } }
    @JvmStatic fun replacesOdinAims() = enabled
    private fun bow(): String { val p = mc.player ?: return lastBow; (p.mainHandItem.itemId.takeIf { it in BOWS } ?: (0 until 9).firstNotNullOfOrNull { p.inventory.getItem(it).itemId.takeIf { id -> id in BOWS } })?.let { lastBow = it }; return lastBow }

    private data class StanceKey(val board: Int, val bow: String, val stacks: Int, val crouch: Boolean, val x: Long, val y: Long, val z: Long, val step: Double, val min: Double, val yaw0: Double, val pitch0: Double)
    private val cache = object : LinkedHashMap<StanceKey, StanceGeometry>(8, 0.75f, true) { override fun removeEldestEntry(eldest: MutableMap.MutableEntry<StanceKey, StanceGeometry>) = size > 6 }
    private var geo: StanceGeometry? = null; private class Job(val key: StanceKey?, val ahead: Boolean) { @Volatile var cancelled = false }; private var job: Job? = null; private val finished = ConcurrentLinkedQueue<Pair<Job, StanceGeometry>>()
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "ec-i4-geometry").apply { isDaemon = true; priority = Thread.NORM_PRIORITY - 1 } }; private val parts = Executors.newFixedThreadPool(6) { Thread(it, "ec-i4-geometry-part").apply { isDaemon = true; priority = Thread.NORM_PRIORITY - 1 } }
    private var lattice: Lattice? = null; private var lastPos: Triple<Long, Long, Long>? = null; private var stillTicks = 0; private var stablePos: Triple<Long, Long, Long>? = null; private var offPlateTicks = 0
    private fun onPlate() = mc.player?.boundingBox?.let { b -> b.maxX > PLATE_BLOCK.x && b.minX < PLATE_BLOCK.x + 1 && b.maxZ > PLATE_BLOCK.z && b.minZ < PLATE_BLOCK.z + 1 && b.minY >= PLATE_BLOCK.y - 0.01 && b.minY < PLATE_BLOCK.y + 0.25 } == true
    private fun offLattice(l: Lattice, yaw: Float, pitch: Float) = maxOf(abs(Mth.wrapDegrees(yaw - l.yaw0) / l.step - java.lang.Math.rint(Mth.wrapDegrees(yaw - l.yaw0) / l.step)), abs((pitch - l.pitch0) / l.step - java.lang.Math.rint((pitch - l.pitch0) / l.step)))
    private fun drain() { while (true) { val (j, g) = finished.poll() ?: break; if (job === j) job = null; val k = j.key ?: continue; if (j.cancelled && g.evaluated == 0) continue; cache[k] = g; DevgineerClient.logger.info("[dc] i4 stance %.0fms%s %s %d stacks %s, %d volleys flown: %s".format(g.millis, if (j.ahead) " (ahead)" else "", k.bow, k.stacks, if (k.crouch) "sneaking" else "standing", g.evaluated, g.aims.joinToString(" ") { "${it}=${it.spots}@%.2f".format(it.bestChance) })) } }
    private fun updateStance() {
        val p = mc.player ?: return; val b = board ?: return; val step = mouseStep(mc.options.sensitivity().get()); var l = lattice
        if (l == null || l.step != step || offLattice(l, p.yRot, p.xRot) > 0.3) { l = Lattice(Mth.wrapDegrees(p.yRot.toDouble()), p.xRot.toDouble(), step); lattice = l }
        val pos = p.position(); val q = Triple(Math.round(pos.x * 1000), Math.round(pos.y * 1000), Math.round(pos.z * 1000)); if (q == lastPos) stillTicks++ else { stillTicks = 0; lastPos = q }; if (stillTicks >= 2) stablePos = q; val sp = stablePos ?: return
        val key = StanceKey(System.identityHashCode(b), bow(), stacks, p.isShiftKeyDown, sp.first, sp.second, sp.third, step, minChance / 100.0, l.yaw0, l.pitch0); cache[key]?.let { if (geo !== it) { geo = it; replan() } }
        val running = job; if (running != null) { if (running.key != key && key !in cache && (running.ahead || running.key != key.copy(crouch = !key.crouch))) running.cancelled = true; return }
        val want = if (key !in cache) key else key.copy(crouch = !key.crouch).takeIf { it !in cache } ?: return
        start(Job(want, ahead = want != key), b, Shooter(want.bow, Vec3(want.x / 1000.0, want.y / 1000.0, want.z / 1000.0), want.crouch, want.stacks), Lattice(want.yaw0, want.pitch0, want.step), want.min)
    }
    private fun start(j: Job, b: Board, shooter: Shooter, lat: Lattice, min: Double) { job = j; worker.execute { val g = try { stance(b, shooter, lat, min, parts, 6) { j.cancelled } } catch (t: Throwable) { DevgineerClient.logger.error("[dc] i4 stance failed", t); StanceGeometry(b, shooter, lat, min, emptyList(), 0, 0.0) }; finished += j to g } }
    private fun warm() { drain(); if (job != null) return; val shooter = Shooter(bow(), PLATE, false, 10); val look = lookAt(shooter.eye, Vec3(66.5, 128.5, FACE)); start(Job(null, ahead = true), DEFAULT, shooter, Lattice(look.first, look.second, mouseStep(mc.options.sensitivity().get())), minChance / 100.0) }

    private var pick = I4Solver.Pick(null, null); private var mesh: Paint.Mesh? = null; private var meshGeo: StanceGeometry? = null; private var meshNow: Aim? = null; private var meshNext: Aim? = null
    private fun replan() { val t0 = System.nanoTime(); val g = geo; val p = solver.plan(g, showNext); val ns = System.nanoTime() - t0; attempt.plan(ns); rolling.plan(ns); pick = p; val drawn = if (g != null && atBoardCached()) g else null; if (p.now === meshNow && p.next === meshNext && meshGeo === drawn) return; meshNow = p.now; meshNext = p.next; meshGeo = drawn; mesh = drawn?.let { Paint.build(it.lattice, p.now, p.next) } }
    private class Timings { var since = 0; var frames = 0; var drawNs = 0L; var drawMax = 0L; var plans = 0; var planNs = 0L; var planMax = 0L; var volleys = 0; fun frame(ns: Long) { frames++; drawNs += ns; if (ns > drawMax) drawMax = ns }; fun plan(ns: Long) { plans++; planNs += ns; if (ns > planMax) planMax = ns }; fun clear() { frames = 0; drawNs = 0; drawMax = 0; plans = 0; planNs = 0; planMax = 0; volleys = 0; since = ticks }; override fun toString() = "draw %d frames max %.3f ms mean %.3f ms; pick max %d us mean %d us".format(frames, drawMax / 1e6, if (frames > 0) drawNs / 1e6 / frames else 0.0, planMax / 1000, if (plans > 0) planNs / 1000 / plans else 0) }
    private val attempt = Timings(); private val rolling = Timings()
    private fun summary(why: String, c: I4Solver.Counts) { if (c.lights > 0 || attempt.volleys > 0) DevgineerClient.logger.info("[dc] i4 attempt %s: %.1fs, %d lights %d blues, %d volleys %d strikes %d missed; %s; stance %s".format(why, (ticks - attempt.since) / 20.0, c.lights, c.blues, attempt.volleys, c.strikes, c.rollbacks, attempt, geo?.let { "%.0fms".format(it.millis) } ?: "none")); attempt.clear() }
    private fun reset() { if (solver.started && !solver.complete) summary("reset", solver.counts); solver.reset(); arrows.clear(); tracked.clear(); pick = I4Solver.Pick(null, null); mesh = null; meshGeo = null; meshNow = null; meshNext = null }
    private fun forget() { reset(); board = null; geo = null; cache.clear(); lattice = null; stablePos = null; lastPos = null; stillTicks = 0; job?.cancelled = true; Paint.release() }
    override fun onEnable() { forget(); super.onEnable() }; override fun onDisable() { super.onDisable(); forget() }
    private fun atBoard() = mc.player?.let { p -> mc.level?.let { l -> p.position().distanceTo(PLATE) <= 3.0 && CELLS.all { val s = l.getBlockState(it); s.`is`(Blocks.DYED_TERRACOTTA.blue()) || s.`is`(Blocks.EMERALD_BLOCK) } } } == true
    private fun readBoard(): Board { val level = mc.level ?: return DEFAULT; val boxes = ArrayList<AABB>(); val cellOf = ArrayList<Int>(); for (x in 62..70) for (y in 124..132) for (z in 49..51) { val pos = BlockPos(x, y, z); val cell = CELLS.indexOf(pos); for (b in level.getBlockState(pos).getCollisionShape(level, pos).toAabbs()) { boxes += b.move(pos); cellOf += cell } }; if (CELLS.indices.any { it !in cellOf }) return DEFAULT; DevgineerClient.logger.info("[dc] i4 board: ${boxes.size} boxes: " + boxes.indices.joinToString(" ") { i -> val b = boxes[i]; "${cellOf[i]}:[%.4f %.4f %.4f %.4f %.4f %.4f]".format(b.minX, b.minY, b.minZ, b.maxX, b.maxY, b.maxZ) }); return Board(boxes, cellOf.toIntArray()) }
    private fun onArrow(id: Int, x: Double, y: Double, z: Double, v: Vec3, data: Int) { val b = board ?: return; val me = mc.player?.id ?: return; val t0 = System.nanoTime(); val strikes = solver.counts.strikes; arrows.added(id, x, y, z, v.x, v.y, v.z, data, me, clock, b, bow(), stacks, P3Sim.inSim); replan(); val volley = arrows.lastVolley; if (volley != null) { arrows.lastVolley = null; attempt.volleys++; DevgineerClient.logger.info("[dc] i4 volley $volley (%d us) -> now=${pick.now} next=${pick.next} ${solver.describe()}".format((System.nanoTime() - t0) / 1000)) } else if (solver.counts.strikes != strikes) logOther(id) }
    private fun logOther(id: Int) = DevgineerClient.logger.info("[dc] i4 arrow id=$id t=$clock -> now=${pick.now} next=${pick.next} ${solver.describe()}")

    init {
        on<LevelEvent.Load> { forget() }; Paint.init(); on<TickEvent.Server> { onClient { clock++; pingAt = ticks } }
        onReceive<ClientboundSystemChatPacket>(priority = 1000, ignoreCancelled = true) { if (!overlay) return@onReceive; val text = content.string.replace(CODES, ""); val n = STACKS.find(text)?.groupValues?.get(1)?.toIntOrNull(); if (n != null) onClient { stacks = n.coerceIn(0, 10); stacksAt = ticks } else if (text.isBlank()) onClient { if (P3Sim.inSim) stacks = 0 } }
        onReceive<ClientboundSystemChatPacket>(ignoreCancelled = true) { if (overlay) return@onReceive; val msg = content.string.replace(CODES, ""); if (msg == "[BOSS] Goldor: Who dares trespass into my domain?") onClient { reset(); warm() }; DEVICE_LINE.matchEntire(msg)?.let { m -> onClient { if (m.groupValues[1] == mc.player?.gameProfile?.name && atBoard()) { solver.completed(clock); replan(); summary("complete", solver.counts) } } } }
        onReceive<ClientboundAddEntityPacket>(ignoreCancelled = true) { if ((type == EntityTypes.ARROW || type == EntityTypes.SPECTRAL_ARROW) && I4Arrows.watched(x, y, z)) { val arrow = id; val px = x; val py = y; val pz = z; val v = movement; val owner = data; tracked[arrow] = ticks; onClient { if (enabled) DevgineerClient.safely("i4 arrow") { onArrow(arrow, px, py, pz, v, owner) } } } }
        onReceive<ClientboundSetEntityMotionPacket>(ignoreCancelled = true) { val id = id(); if (!tracked.containsKey(id)) return@onReceive; val v = movement(); onClient { val b = board ?: return@onClient; if (enabled) DevgineerClient.safely("i4 arrow") { val s = solver.counts.strikes; arrows.motion(id, v.x, v.y, v.z, b, P3Sim.inSim); replan(); if (solver.counts.strikes != s) logOther(id) } } }
        on<BlockUpdateEvent> { if (!mc.isSameThread) return@on; val i = CELLS.indexOf(pos); if (i < 0) return@on; DevgineerClient.safely("i4 block") { if (updated.`is`(Blocks.EMERALD_BLOCK)) solver.emerald(i, clock) else if (old.`is`(Blocks.EMERALD_BLOCK) && updated.`is`(Blocks.DYED_TERRACOTTA.blue())) solver.blue(i, clock) else return@safely; solver.ended?.let { solver.ended = null; summary("ended (a new one started)", it) }; if (solver.counts.lights == 1 && solver.counts.blues == 0 && updated.`is`(Blocks.EMERALD_BLOCK)) attempt.clear(); replan() } }
        on<TickEvent.End> {
            ticks++; if (ticks - pingAt > 100) clock++; drain(); if (tracked.isNotEmpty()) tracked.entries.removeIf { ticks - it.value > 60 }
            if (!atBoard()) { mesh = null; meshGeo = null; Paint.release(); if (++awayTicks > 40 && solver.started) reset(); return@on }; awayTicks = 0
            DevgineerClient.safely("i4 aims") { if (board == null) { board = readBoard(); attempt.clear(); rolling.clear() }; if (stacks > 0 && ticks - stacksAt > 40) stacks = 0; offPlateTicks = if (onPlate()) 0 else offPlateTicks + 1; solver.offPlate = offPlateTicks in 1..15; updateStance(); solver.tick(clock); replan(); if (ticks - rolling.since >= 200) { DevgineerClient.logger.info("[dc] i4 at the board: %s; stance %s".format(rolling, geo?.let { "%.0fms".format(it.millis) } ?: "none")); rolling.clear() } }
        }
        LevelRenderEvents.END_MAIN.register { val m = mesh ?: return@register; if (!enabled || !mc.options.cameraType.isFirstPerson || mc.cameraEntity !== mc.player) return@register; val t0 = System.nanoTime(); DevgineerClient.safely("i4 paint") { Paint.draw(m) }; val ns = System.nanoTime() - t0; attempt.frame(ns); rolling.frame(ns) }
    }

    private fun atBoardCached() = board != null && (mc.player?.position()?.distanceTo(PLATE) ?: 99.0) <= 3.0; private var zoomT = 0f; private var zoomAt = 0L; private var zoomed = false
    @JvmStatic fun zoomFov(fov: Float): Float { val now = System.nanoTime(); val dt = if (zoomAt == 0L) 0f else ((now - zoomAt) / 1e9f).coerceAtMost(0.1f); zoomAt = now; zoomed = enabled && autoZoom && atBoardCached() && lookingAtBoard(if (zoomed) 1.5 else 0.75); zoomT = (zoomT + (if (zoomed) dt else -dt) / 0.12f).coerceIn(0f, 1f); if (zoomT <= 0f) return fov; val k = 1.0 + (zoom - 1.0) * zoomT * zoomT * (3 - 2 * zoomT); return Math.toDegrees(2 * atan(tan(Math.toRadians(fov / 2.0)) / k)).toFloat() }
    private fun lookingAtBoard(margin: Double): Boolean { val p = mc.player ?: return false; val eye = p.eyePosition; val look = p.lookAngle; if (look.z <= 1e-3) return false; val t = (FACE - eye.z) / look.z; return eye.x + look.x * t in 64.0 - margin..69.0 + margin && eye.y + look.y * t in 126.0 - margin..131.0 + margin }

    private object Paint {
        private val PIPELINE: RenderPipeline = RenderPipelines.register(RenderPipeline.builder(RenderPipelines.DEBUG_FILLED_SNIPPET).withLocation(Identifier.fromNamespaceAndPath("devgineerclient", "pipeline/i4_paint")).withCull(false).withDepthStencilState(Optional.empty()).build())
        fun init() {}; class Mesh(val xyz: FloatArray, val argb: IntArray, val vertices: Int)
        private class FloatList { private var a = FloatArray(1024); private var n = 0; fun add(x: Float) { if (n == a.size) a = a.copyOf(n * 2); a[n++] = x }; fun toArray() = a.copyOf(n) }
        fun build(l: Lattice, now: Aim?, next: Aim?): Mesh? {
            if (now == null && next == null) return null; val xyz = FloatList(); val argb = IntArrayList()
            fun emit(aim: Aim, color: Int) { for (k in 0 until aim.rowStart.size - 1) { val j = aim.jMin + k; val top = Math.toRadians(l.pitch0 + (j - 0.51) * l.step); val bottom = Math.toRadians(l.pitch0 + (j + 0.51) * l.step); val cT = cos(top); val sT = sin(top); val cB = cos(bottom); val sB = sin(bottom); for (r in aim.rowStart[k] until aim.rowStart[k + 1]) { var lo = aim.runs[2 * r]; val b = aim.runs[2 * r + 1]; while (lo <= b) { val hi = minOf((java.lang.Math.floorDiv(lo, 16) + 1) * 16, b + 1); val y0 = Math.toRadians(l.yaw0 + (lo - 0.5) * l.step); val y1 = Math.toRadians(l.yaw0 + (hi - 0.5) * l.step); val s0 = sin(y0); val c0 = cos(y0); val s1 = sin(y1); val c1 = cos(y1); fun v(x: Double, y: Double, z: Double) { xyz.add((x * 2.0).toFloat()); xyz.add((y * 2.0).toFloat()); xyz.add((z * 2.0).toFloat()); argb.add(color) }; v(-s0 * cT, -sT, c0 * cT); v(-s1 * cT, -sT, c1 * cT); v(-s1 * cB, -sB, c1 * cB); v(-s0 * cB, -sB, c0 * cB); lo = hi } } } }
            next?.let { emit(it, 0xFF00FFFF.toInt()) }; now?.let { emit(it, 0xFF00FF00.toInt()) }; return Mesh(xyz.toArray(), argb.toArray(), argb.size)
        }
        private val pose = Matrix4f(); private val turn = Quaternionf(); private val to = Vector3f(); private var gpuMesh: Mesh? = null; private var gpuVertices: GpuBuffer? = null; private var gpuIndexCount = 0
        fun release() { if (gpuMesh != null) { gpuVertices?.close(); gpuVertices = null; gpuIndexCount = 0; gpuMesh = null } }
        fun draw(m: Mesh) {
            val cam = mc.gameRenderer.mainCamera(); val win = mc.window; val gs = win.guiScale; val dx = ((win.guiScaledWidth - 15) / 2 + 7.5) * gs - win.width / 2.0; val dy = ((win.guiScaledHeight - 15) / 2 + 7.5) * gs - win.height / 2.0; pose.identity()
            if (dx != 0.0 || dy != 0.0) { val focal = win.height / 2.0 / tan(Math.toRadians(cam.fov / 2.0)); val f = cam.forwardVector(); val left = cam.leftVector(); val up = cam.upVector(); to.set(f).sub(left.x() * (dx / focal).toFloat(), left.y() * (dx / focal).toFloat(), left.z() * (dx / focal).toFloat()).sub(up.x() * (dy / focal).toFloat(), up.y() * (dy / focal).toFloat(), up.z() * (dy / focal).toFloat()).normalize(); pose.rotation(turn.rotationTo(f, to)) }
            if (gpuMesh !== m) { release(); gpuMesh = m; if (m.vertices > 0) ByteBufferBuilder.exactlySized(DefaultVertexFormat.POSITION_COLOR.vertexSize * m.vertices).use { bytes -> val bb = BufferBuilder(bytes, PrimitiveTopology.QUADS, DefaultVertexFormat.POSITION_COLOR); for (k in 0 until m.vertices) bb.addVertex(m.xyz[3 * k], m.xyz[3 * k + 1], m.xyz[3 * k + 2]).setColor(m.argb[k]); bb.buildOrThrow().use { data -> gpuVertices = RenderSystem.getDevice().createBuffer({ "devgineerclient i4 paint" }, GpuBuffer.USAGE_VERTEX, data.vertexBuffer()); gpuIndexCount = data.drawState().indexCount() } } }
            val vertices = gpuVertices ?: return; if (gpuIndexCount <= 0) return; val quadIndices = RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS); val indices = quadIndices.getBuffer(gpuIndexCount)
            val transforms = RenderSystem.getDynamicUniforms().writeTransform(RenderSystem.getModelViewMatrixCopy().mul(pose)); val color = mc.gameRenderer.mainRenderTarget().colorTextureView ?: return
            RenderSystem.getDevice().createCommandEncoder().createRenderPass(RenderPassDescriptor.builder { "devgineerclient i4 paint" }.withColorAttachment(color).build()).use { RenderSystem.bindDefaultUniforms(it); it.setPipeline(RenderSystem.getCompiledPipeline(PIPELINE)); it.setUniform("DynamicTransforms", transforms); it.setVertexBuffer(0, vertices.slice()); it.setIndexBuffer(indices, quadIndices.type()); it.drawIndexed(gpuIndexCount, 1, 0, 0, 0) }
        }
    }

    private class I4Solver {
        private val u = DoubleArray(9) { 1.0 }; private val pi = DoubleArray(9); var started = false; private set; var lit = -1; private set; var complete = false; private set
        private var completedAt = 0; private var marked = 0; private var lastBoard = Int.MIN_VALUE / 2; var offPlate = false
        class Strike(val key: Long, var cell: Int, var impact: Int, val seq: Int) { var verify = -1; var deadline = 0 }
        private val pending = ArrayList<Strike>(); private var seq = 0; private val vu = DoubleArray(9); private val vpi = DoubleArray(9); private var dirty = true; private var lastNowRow = -1
        class Counts { var lights = 0; var blues = 0; var strikes = 0; var rollbacks = 0 }; var counts = Counts(); private set; var ended: Counts? = null
        fun reset() { u.fill(1.0); pi.fill(0.0); started = false; lit = -1; complete = false; marked = 0; lastBoard = Int.MIN_VALUE / 2; pending.clear(); dirty = true; lastNowRow = -1; counts = Counts(); ended = null; planned = null }
        fun completed(now: Int) { complete = true; completedAt = now; dirty = true }
        fun emerald(i: Int, now: Int) {
            if (complete && !((marked shr i) and 1 == 1 && now - completedAt > 20)) { lit = i; lastBoard = now; return }
            val view = view(); val restart = !started || complete || (marked shr i) and 1 == 1 || (view.first[i] <= 0.05 && pending.none { it.cell == i }) || (lit < 0 && now - lastBoard > 20)
            if (restart) { if (started) { ended = counts; counts = Counts() }; started = true; complete = false; u.fill(1.0); marked = 0; pending.removeAll { it.impact < now } } else commitWhere { it.impact < now && !(it.cell == i && it.impact >= now - 1) }
            counts.lights++; lit = i; lastBoard = now; pi.fill(0.0); pi[i] = 1.0; u[i] = 1.0; for (p in pending) if (p.cell == i) { p.verify = i; p.deadline = maxOf(p.deadline, maxOf(p.impact, now) + 5) }; dirty = true
        }
        fun blue(i: Int, now: Int) {
            counts.blues++; if (lit == i) lit = -1; lastBoard = now; if (!started) return
            if (offPlate && !complete && pending.none { it.cell == i }) { ended = counts; counts = Counts().also { it.blues = 1 }; started = false; u.fill(1.0); pi.fill(0.0); marked = 0; pending.clear(); dirty = true; return }
            marked = marked or (1 shl i); if (complete) return; val hit = pending.filter { it.cell == i }.minWithOrNull(ORDER); pending.removeAll { it.cell == i }
            if (hit != null) commitWhere { ORDER.compare(it, hit) < 0 } else commitWhere { it.verify < 0 && it.impact < now - 1 }; u[i] = 0.0; if (lit >= 0) { normalize(u); pi.fill(0.0); pi[lit] = 1.0 } else redraw(u, pi); if (marked == 0x1ff) marked = 0; dirty = true
        }
        fun tick(now: Int) { if (pending.isEmpty()) return; val it = pending.iterator(); var changed = false; val done = ArrayList<Strike>(0); while (it.hasNext()) { val p = it.next(); if (p.verify >= 0) { if (lit == p.verify && now > p.deadline) { it.remove(); counts.rollbacks++; changed = true } else if (lit != p.verify && now > p.impact + 1) { it.remove(); done += p; changed = true } } else if (now > p.impact + 2) { it.remove(); done += p; changed = true } }; for (p in done) commit(p); if (changed) dirty = true }
        fun strike(key: Long, cell: Int, impact: Int) { val p = pending.firstOrNull { it.key == key } ?: Strike(key, cell, impact, seq++).also { pending += it; counts.strikes++ }; p.cell = cell; p.impact = impact; p.verify = if (started && !complete && lit >= 0 && cell == lit) lit else -1; p.deadline = impact + 5; pending.sortWith(ORDER); dirty = true }
        private inline fun commitWhere(cond: (Strike) -> Boolean) { val due = pending.filter(cond); pending.removeAll(due.toSet()); for (p in due) commit(p) }
        private fun commit(p: Strike) { if (started && p.cell >= 0) strike(u, pi, p.cell, 1.0) }
        private fun view(): Pair<DoubleArray, DoubleArray> { if (dirty) { u.copyInto(vu); pi.copyInto(vpi); if (started) for (p in pending) if (p.cell >= 0) strike(vu, vpi, p.cell, 1.0); dirty = false }; return vu to vpi }
        class Pick(val now: Aim?, val next: Aim?)
        private var planned: Pick? = null; private var plannedGeo: StanceGeometry? = null; private var plannedNext = false; private var plannedLit = -2; private var plannedStarted = false; private val plannedU = DoubleArray(9); private val plannedPi = DoubleArray(9)
        fun plan(geo: StanceGeometry?, showNext: Boolean): Pick {
            if (geo == null || complete) return Pick(null, null); val (vu, vpi) = view(); val last = planned; if (last != null && geo === plannedGeo && showNext == plannedNext && lit == plannedLit && started == plannedStarted && vu.contentEquals(plannedU) && vpi.contentEquals(plannedPi)) return last
            val p = choose(geo, showNext, vu, vpi); planned = p; plannedGeo = geo; plannedNext = showNext; plannedLit = lit; plannedStarted = started; vu.copyInto(plannedU); vpi.copyInto(plannedPi); return p
        }
        private fun choose(geo: StanceGeometry, showNext: Boolean, vu: DoubleArray, vpi: DoubleArray): Pick {
            val all = candidates(geo.aims, vu); if (all.isEmpty()) return Pick(null, null)
            if (!started) { val mid = all.maxWithOrNull(compareBy({ Math.round(1000 * it.bestChance * it.cells.count { c -> c / 3 == 1 }) }, { it.spots })); lastNowRow = mid?.row ?: -1; return Pick(mid, null) }
            val shown = lit >= 0 && vpi[lit] > 0.5
            val now = if (shown) { val target = lit; val rest = (0 until 9).filter { it != target && vu[it] > 0.5 }; fun expected(cells: List<Int>): Double { var e = 0.0; for (k in cells.indices) if (rest.size - k > 0) e += 1.0 / (rest.size - k); return e }; all.filter { it.has(target) }.maxWithOrNull(compareBy({ a -> Math.round(1000 * a.bestChance * (1 + expected(a.order.toList().dropWhile { c -> c != target }.drop(1).filter { c -> c in rest }))) }, { it.spots })) } else guess(all, vpi, lastNowRow)
            if (now != null) lastNowRow = now.row; if (now == null || !showNext) return Pick(now, null)
            val u2 = vu.copyOf(); val pi2 = vpi.copyOf(); for (c in now.order) strike(u2, pi2, c, if (shown && c == lit) 1.0 else if (now.size == 3) ROW_Q[c % 3] else now.bestChance)
            return Pick(now, guess(candidates(geo.aims, u2), pi2, now.row)?.takeIf { it.mask != now.mask })
        }
        private fun candidates(all: List<Aim>, u: DoubleArray) = all.filter { it.size == 3 && it.row >= 0 }.let { rows -> if (rows.size < 3 || (0 until 3).all { r -> (0 until 3).count { c -> u[r * 3 + c] > 0.05 } <= 1 }) all else rows }
        private fun guess(all: List<Aim>, pi: DoubleArray, row: Int) = all.maxWithOrNull(compareBy({ a -> val r = a.row; Math.round(1000 * (a.bestChance * a.cells.sumOf { pi[it] } + (if (r >= 0 && r == row) 0.03 else 0.0) + (if (r == 1) 0.03 else 0.0))) }, { it.spots }))?.takeIf { a -> a.cells.sumOf { pi[it] } > 1e-6 }
        fun describe() = view().let { (vu, vpi) -> "lit=$lit pi=${vpi.joinToString(",") { "%.2f".format(it) }} u=${vu.joinToString(",") { "%.2f".format(it) }} pending=${pending.size}" }
        companion object {
            private val ROW_Q = doubleArrayOf(0.67, 0.73, 0.54); private val ORDER = compareBy<Strike>({ it.impact }, { it.seq })
            fun strike(u: DoubleArray, pi: DoubleArray, c: Int, q: Double) { val h = q * pi[c]; if (h <= 0.0) return; pi[c] -= h; u[c] -= h; var rest = 0.0; for (o in 0 until 9) if (o != c) rest += u[o]; if (rest > 0) for (o in 0 until 9) if (o != c) pi[o] += h * u[o] / rest; normalize(u) }
            private fun normalize(u: DoubleArray) { val s = u.sum(); if (s in 1e-9..1.0 && s < 1.0) for (o in 0 until 9) u[o] /= s }
            fun redraw(u: DoubleArray, pi: DoubleArray) { normalize(u); val s = u.sum(); for (o in 0 until 9) pi[o] = if (s > 0) u[o] / s else 0.0 }
        }
    }

    private class I4Arrows(private val solver: I4Solver) {
        private class Tracked(val id: Int, val x: Double, val y: Double, val z: Double, val vx: Double, val vy: Double, val vz: Double, val tick: Int, val volley: Volley?) { var known = false }
        private class Volley(val mainId: Int, val x: Double, val y: Double, val z: Double, val tick: Int) { val keys = ArrayList<Long>(); val crossX = ArrayList<Double>(); val crossY = ArrayList<Double>(); val refined = ArrayList<Boolean>() }
        private val arrows = HashMap<Int, Tracked>(); private val volleys = ArrayList<Volley>(); var lastVolley: String? = null
        fun clear() { arrows.clear(); volleys.clear() }
        fun added(id: Int, x: Double, y: Double, z: Double, vx: Double, vy: Double, vz: Double, data: Int, me: Int, now: Int, board: Board, bow: String, stacks: Int, sim: Boolean) {
            if (!watched(x, y, z)) return; val q = if (sim) 0.0 else 1.0 / 64; val px = x + q; val py = y + q; val pz = z + q; arrows.entries.removeIf { now - it.value.tick > 40 }; volleys.removeIf { now - it.tick > 40 }
            if (data == me) {
                val k = 1 + 0.01 * stacks; val mx = if (sim) vx else k * vx; val my = if (sim) vy else k * vy; val mz = if (sim) vz else k * vz; val v = Volley(id, px, py, pz, now); volleys += v; arrows[id] = Tracked(id, px, py, pz, vx, vy, vz, now, v).also { it.known = true }; val parts = ArrayList<String>()
                fun slot(name: String, fx: Double, fy: Double, fz: Double, ax: Double, ay: Double, az: Double) { val key = id.toLong() * 16 + v.keys.size; val f = fly(Vec3(fx, fy, fz), Vec3(fx, fy, fz), Vec3(ax, ay, az)); val (cell, ticks) = land(board, f); v.keys += key; v.crossX += f?.crossing?.x ?: Double.NaN; v.crossY += f?.crossing?.y ?: Double.NaN; v.refined += false; solver.strike(key, cell, now + ticks); parts += "$name:$cell@+$ticks" }
                slot("main", px, py, pz, mx, my, mz); if (stacks >= 10) for ((name, deg) in listOf("h+x" to -8.0, "h-x" to 8.0)) { val c = cos(Math.toRadians(deg)); val s = sin(Math.toRadians(deg)); slot(name, px, py, pz, mx * c - mz * s, my, mx * s + mz * c) }
                if (bow == Bows.TERMINATOR) { val ux = mx / k / 0.99; val uy = (my / k + 0.05) / 0.99; val uz = mz / k / 0.99; val ul = sqrt(ux * ux + uy * uy + uz * uz); val ml = sqrt(mx * mx + my * my + mz * mz); for ((name, deg) in listOf("t-x" to 5.5, "t+x" to -5.5)) { val c = cos(Math.toRadians(deg)); val s = sin(Math.toRadians(deg)); val dx = ux / ul * ml; val dy = uy / ul * ml; val dz = uz / ul * ml; slot(name, px, py - 0.5, pz, dx * c - dz * s, dy + 0.05, dx * s + dz * c) } }
                lastVolley = "id=$id t=$now ${parts.joinToString(" ")}"; return
            }
            val t = Tracked(id, px, py, pz, vx, vy, vz, now, volleys.lastOrNull { now - it.tick in 0..1 && id > it.mainId && abs(px - it.x) < 0.3 && abs(pz - it.z) < 0.3 && py - it.y in -0.8..0.3 }); arrows[id] = t; if (sim && (vx != 0.0 || vy != 0.0 || vz != 0.0)) known(t, px, py, pz, vx, vy, vz, board)
        }
        fun motion(id: Int, vx: Double, vy: Double, vz: Double, board: Board, sim: Boolean) { val t = arrows[id] ?: return; if (sim || t.known) { if (!sim && t.volley?.mainId == id && t.volley.refined.isNotEmpty() && !t.volley.refined[0] && !same(vx, vy, vz, t.vx, t.vy, t.vz)) refine(t.volley, 0, t.x, t.y, t.z, vx / 0.99, (vy + 0.05) / 0.99, vz / 0.99, board); return }; if (!same(vx, vy, vz, t.vx, t.vy, t.vz) && (vx != 0.0 || vy != 0.0 || vz != 0.0)) known(t, t.x, t.y, t.z, vx / 0.99, (vy + 0.05) / 0.99, vz / 0.99, board) }
        private fun same(ax: Double, ay: Double, az: Double, bx: Double, by: Double, bz: Double) = abs(ax - bx) < 1e-6 && abs(ay - by) < 1e-6 && abs(az - bz) < 1e-6
        private fun known(t: Tracked, x: Double, y: Double, z: Double, mx: Double, my: Double, mz: Double, board: Board) { t.known = true; val f = fly(Vec3(x, y, z), Vec3(x, y, z), Vec3(mx, my, mz)); val v = t.volley; if (v != null && f != null) { var best = -1; var dist = 0.6; for (s in 1 until v.keys.size) if (!v.refined[s]) { val d = hypot(v.crossX[s] - f.crossing.x, v.crossY[s] - f.crossing.y); if (d < dist) { dist = d; best = s } }; if (best >= 0) { refine(v, best, x, y, z, mx, my, mz, board); return } }; val (cell, ticks) = land(board, f); solver.strike(t.id.toLong() * 16 + 15, cell, t.tick + ticks) }
        private fun refine(v: Volley, s: Int, x: Double, y: Double, z: Double, mx: Double, my: Double, mz: Double, board: Board) { val f = fly(Vec3(x, y, z), Vec3(x, y, z), Vec3(mx, my, mz)); val (cell, ticks) = land(board, f); v.refined[s] = true; if (f != null) { v.crossX[s] = f.crossing.x; v.crossY[s] = f.crossing.y }; solver.strike(v.keys[s], cell, v.tick + ticks) }
        private fun land(board: Board, f: Flight?) = if (f == null) -1 to 20 else landing(board, f.crossing).let { it.cell to f.ticksTo(if (it.depth.isNaN()) 0.5 else it.depth) }
        companion object { fun watched(x: Double, y: Double, z: Double) = x in 50.0..80.0 && y in 110.0..142.0 && z in 28.0..49.5 && !(z < 34 && x - floor(x) == 0.5 && y - floor(y) == 0.5) }
    }
}
