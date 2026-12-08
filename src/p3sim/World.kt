package com.engineerclient.p3sim

import com.engineerclient.EngineerClient
import com.engineerclient.EngineerClient.mc
import com.google.common.collect.ImmutableMultimap
import com.google.gson.*
import com.mojang.authlib.GameProfile
import com.mojang.authlib.properties.*
import it.unimi.dsi.fastutil.shorts.ShortOpenHashSet
import net.minecraft.SharedConstants
import net.minecraft.client.gui.screens.*
import net.minecraft.commands.arguments.blocks.BlockStateParser
import net.minecraft.core.*
import net.minecraft.core.component.DataComponents
import net.minecraft.core.registries.*
import net.minecraft.network.chat.Component
import net.minecraft.network.protocol.game.ClientboundSectionBlocksUpdatePacket
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.packs.PackType
import net.minecraft.sounds.*
import net.minecraft.world.Difficulty
import net.minecraft.world.effect.*
import net.minecraft.world.entity.*
import net.minecraft.world.entity.ambient.Bat
import net.minecraft.world.entity.item.*
import net.minecraft.world.item.*
import net.minecraft.world.item.component.ResolvableProfile
import net.minecraft.world.level.*
import net.minecraft.world.level.biome.Biomes
import net.minecraft.world.level.block.*
import net.minecraft.world.level.block.Blocks as B
import net.minecraft.world.level.block.entity.SkullBlockEntity
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.chunk.ChunkAccess
import net.minecraft.world.level.levelgen.*
import net.minecraft.world.level.levelgen.flat.FlatLevelGeneratorSettings
import net.minecraft.world.level.levelgen.presets.WorldPresets
import net.minecraft.world.level.levelgen.structure.StructureSet
import net.minecraft.world.phys.Vec3
import java.io.DataInputStream
import java.nio.file.*
import java.util.*
import java.util.zip.*
import kotlin.random.Random

object Arena {
    class Data(val x0: Int, val y0: Int, val z0: Int, val w: Int, val h: Int, val d: Int, val states: Array<BlockState>, val cells: ShortArray) {
        fun get(x: Int, y: Int, z: Int) = if (x < x0 || y < y0 || z < z0 || x >= x0 + w || y >= y0 + h || z >= z0 + d) B.AIR.defaultBlockState() else states[cells[((y - y0) * d + (z - z0)) * w + (x - x0)].toInt()]
        private val sx0 = x0 shr 4; private val sy0 = y0 shr 4; private val sz0 = z0 shr 4; private val sw = ((x0 + w - 1) shr 4) - sx0 + 1; private val sh = ((y0 + h - 1) shr 4) - sy0 + 1; private val sd = ((z0 + d - 1) shr 4) - sz0 + 1
        private val solid: BooleanArray by lazy { val air = BooleanArray(states.size) { states[it].isAir }; val out = BooleanArray(sw * sh * sd); var i = 0; for (y in 0 until h) for (z in 0 until d) for (x in 0 until w) if (!air[cells[i++].toInt()]) out[((((z0 + z) shr 4) - sz0) * sh + ((y0 + y) shr 4) - sy0) * sw + ((x0 + x) shr 4) - sx0] = true; out }
        fun solidSection(sx: Int, sy: Int, sz: Int) = sx in sx0 until sx0 + sw && sy in sy0 until sy0 + sh && sz in sz0 until sz0 + sd && solid[((sz - sz0) * sh + sy - sy0) * sw + sx - sx0]
    }
    @Volatile private var loaded: Data? = null; val data: Data get() = loaded ?: synchronized(this) { loaded ?: ArenaFixes.patch(readBin("arena.bin")).also { loaded = it } }; fun unload() { loaded = null }
    internal fun readBin(name: String): Data {
        val stream = Arena::class.java.getResourceAsStream("/assets/engineerclient/p3sim/$name") ?: error("$name missing from the jar")
        DataInputStream(GZIPInputStream(stream.buffered(), 65536).buffered()).use { inp ->
            require(String(ByteArray(4).also { inp.readFully(it) }) == "P3A1") { "bad arena.bin" }
            val x0 = inp.readInt(); val y0 = inp.readInt(); val z0 = inp.readInt(); val w = inp.readInt(); val h = inp.readInt(); val d = inp.readInt()
            val states = Array(inp.readInt()) { parse(ByteArray(inp.readUnsignedShort()).also { b -> inp.readFully(b) }.toString(Charsets.UTF_8)) }
            val cells = ShortArray(w * h * d); var i = 0; fun varint(): Int { var v = 0; var s = 0; while (true) { val b = inp.readUnsignedByte(); v = v or ((b and 0x7f) shl s); if (b and 0x80 == 0) return v; s += 7 } }
            while (i < cells.size) { val n = varint(); val v = varint().toShort(); cells.fill(v, i, minOf(cells.size, i + n)); i += n }; return Data(x0, y0, z0, w, h, d, states, cells)
        }
    }
    fun parse(s: String): BlockState = try { BlockStateParser.parseForBlock(BuiltInRegistries.BLOCK, s, false).blockState() } catch (_: Throwable) { EngineerClient.logger.warn("[p3sim] unknown block state {}", s); B.AIR.defaultBlockState() }
    fun fill(chunk: ChunkAccess) { if (fillBlocks(chunk)) Heightmap.primeHeightmaps(chunk, EnumSet.of(Heightmap.Types.WORLD_SURFACE_WG, Heightmap.Types.OCEAN_FLOOR_WG)) }
    internal fun fillBlocks(chunk: ChunkAccess): Boolean {
        val a = data; val cx = chunk.pos.minBlockX; val cz = chunk.pos.minBlockZ; if (cx + 16 <= a.x0 || cz + 16 <= a.z0 || cx >= a.x0 + a.w || cz >= a.z0 + a.d) return false
        val air = B.AIR.defaultBlockState(); for (y in a.y0 until a.y0 + a.h) { val si = chunk.getSectionIndex(y); if (si !in chunk.sections.indices) continue; val sec = chunk.getSection(si); for (z in 0 until 16) for (x in 0 until 16) { val s = a.get(cx + x, y, cz + z); if (s !== air) sec.setBlockState(x, y and 15, z, s, false) } }
        ArenaFixes.skulls(chunk); return true
    }
    fun restore(level: ServerLevel, pos: BlockPos) { val s = data.get(pos.x, pos.y, pos.z); if (level.getBlockState(pos) != s) { level.setBlock(pos, s, FLAGS); ArenaFixes.reskull(level, pos) } }
    fun resync(level: ServerLevel): Int {
        val a = data; var fixed = 0; val mpos = BlockPos.MutableBlockPos()
        for (cx in (a.x0 shr 4)..((a.x0 + a.w - 1) shr 4)) for (cz in (a.z0 shr 4)..((a.z0 + a.d - 1) shr 4)) {
            val chunk = level.getChunk(cx, cz); val xs = maxOf(a.x0, cx shl 4) until minOf(a.x0 + a.w, (cx shl 4) + 16); val zs = maxOf(a.z0, cz shl 4) until minOf(a.z0 + a.d, (cz shl 4) + 16)
            for (sy in (a.y0 shr 4)..((a.y0 + a.h - 1) shr 4)) {
                val si = chunk.getSectionIndex(sy shl 4); if (si !in chunk.sections.indices) continue; val sec = chunk.getSection(si); if (sec.hasOnlyAir() && !a.solidSection(cx, sy, cz)) continue
                for (y in maxOf(a.y0, sy shl 4) until minOf(a.y0 + a.h, (sy shl 4) + 16)) for (z in zs) for (x in xs) { val want = a.get(x, y, z); if (sec.getBlockState(x and 15, y and 15, z and 15) == want) continue; val pos = mpos.set(x, y, z).immutable(); level.setBlock(pos, want, FLAGS); ArenaFixes.reskull(level, pos); fixed++ }
            }
        }; return fixed
    }
    fun set(level: ServerLevel, pos: BlockPos, state: BlockState) { if (level.getBlockState(pos) != state) level.setBlock(pos, state, FLAGS) }; const val FLAGS = Block.UPDATE_CLIENTS or Block.UPDATE_KNOWN_SHAPE
}

object ArenaFixes {
    internal class Run(val init: IntArray, val events: IntArray); private class Table(val states: Array<BlockState>, val runs: List<Run>, val root: JsonObject)
    private val table: Table? by lazy {
        runCatching {
            val root = Sim.jsonRes("arena-fixes.json") ?: return@lazy null
            val states = root.getAsJsonArray("states").map { Arena.parse(it.asString) }.toTypedArray()
            fun flat(a: JsonArray) = IntArray(a.sumOf { it.asJsonArray.size() }).also { out -> var k = 0; a.forEach { e -> e.asJsonArray.forEach { out[k++] = it.asInt } } }
            Table(states, root.getAsJsonArray("runs").map { it.asJsonObject.let { o -> Run(flat(o.getAsJsonArray("init")), flat(o.getAsJsonArray("events"))) } }, root)
        }.onFailure { EngineerClient.logger.warn("[p3sim] arena-fixes.json unreadable", it) }.getOrNull()
    }
    @Volatile private var pick = 0
    fun patch(base: Arena.Data): Arena.Data {
        val t = table; val ext = runCatching { Arena.readBin("arena-ext.bin") }.onFailure { EngineerClient.logger.warn("[p3sim] arena-ext.bin unreadable", it) }.getOrNull()
        val x0 = minOf(base.x0, ext?.x0 ?: base.x0); val y0 = minOf(base.y0, ext?.y0 ?: base.y0); val z0 = minOf(base.z0, ext?.z0 ?: base.z0)
        val x1 = maxOf(base.x0 + base.w, ext?.let { it.x0 + it.w } ?: 0); val y1 = maxOf(base.y0 + base.h, ext?.let { it.y0 + it.h } ?: 0); val z1 = maxOf(base.z0 + base.d, ext?.let { it.z0 + it.d } ?: 0)
        val w = x1 - x0; val h = y1 - y0; val d = z1 - z0; val states = ArrayList(base.states.toList()); val index = HashMap<BlockState, Int>().apply { states.forEachIndexed { i, s -> putIfAbsent(s, i) } }
        fun idx(s: BlockState) = index.getOrPut(s) { states += s; states.size - 1 }
        val airIdx = idx(B.AIR.defaultBlockState()).toShort(); val cells = ShortArray(w * h * d) { airIdx }
        for (y in 0 until base.h) for (z in 0 until base.d) System.arraycopy(base.cells, (y * base.d + z) * base.w, cells, (((y + base.y0 - y0) * d) + (z + base.z0 - z0)) * w + (base.x0 - x0), base.w)
        fun put(x: Int, y: Int, z: Int, s: BlockState) { if (x in x0 until x1 && y in y0 until y1 && z in z0 until z1) cells[(((y - y0) * d) + (z - z0)) * w + (x - x0)] = idx(s).toShort() }
        if (ext != null) for (y in 0 until ext.h) for (z in 0 until ext.d) for (x in 0 until ext.w) { val s = ext.states[ext.cells[(y * ext.d + z) * ext.w + x].toInt()]; if (!s.`is`(B.STRUCTURE_VOID)) put(ext.x0 + x, ext.y0 + y, ext.z0 + z, s) }
        if (t != null) { val st = t.states; for (e in t.root.getAsJsonArray("y63")) { val a = e.asJsonArray; val best = a[2].asJsonArray.map { it.asJsonArray }.filter { !st[it[0].asInt].isAir }.maxByOrNull { it[1].asInt } ?: continue; put(a[0].asInt, 63, a[1].asInt, st[best[0].asInt]) }; pick = Random.nextInt(t.runs.size) }
        return Arena.Data(x0, y0, z0, w, h, d, states.toTypedArray(), cells)
    }
    private class Skull(val x: Int, val y: Int, val z: Int, val profile: ResolvableProfile); private fun chunkKey(cx: Int, cz: Int) = (cx.toLong() shl 32) or (cz.toLong() and 0xffffffffL)
    private val skulls: Map<Long, List<Skull>> by lazy {
        val out = HashMap<Long, MutableList<Skull>>()
        EngineerClient.safely("p3sim skulls") {
            val root = table?.root ?: return@safely; val tex = root.getAsJsonArray("skullTex").map { it.asString }
            for (e in root.getAsJsonArray("skulls")) { val a = e.asJsonArray; val id = a[5].asJsonArray.map { it.asInt }; val uuid = UUID((id[0].toLong() shl 32) or (id[1].toLong() and 0xffffffffL), (id[2].toLong() shl 32) or (id[3].toLong() and 0xffffffffL)); val gp = GameProfile(uuid, a[4].asString, PropertyMap(ImmutableMultimap.of("textures", Property("textures", tex[a[3].asInt])))); val x = a[0].asInt; val z = a[2].asInt; out.getOrPut(chunkKey(x shr 4, z shr 4)) { ArrayList() } += Skull(x, a[1].asInt, z, ResolvableProfile.createResolved(gp)) }
        }; out
    }
    private fun applySkull(be: SkullBlockEntity, profile: ResolvableProfile) = be.applyComponentsFromItemStack(ItemStack(Items.PLAYER_HEAD).apply { set(DataComponents.PROFILE, profile) })
    fun reskull(level: ServerLevel, pos: BlockPos) { val state = level.getBlockState(pos); if (state.block !is SkullBlock) return; val s = skulls[chunkKey(pos.x shr 4, pos.z shr 4)]?.firstOrNull { it.x == pos.x && it.y == pos.y && it.z == pos.z } ?: return; val be = level.getBlockEntity(pos) as? SkullBlockEntity ?: return; applySkull(be, s.profile); be.setChanged(); level.sendBlockUpdated(pos, state, state, 3) }
    fun skulls(chunk: ChunkAccess) { for (s in skulls[chunkKey(chunk.pos.minBlockX shr 4, chunk.pos.minBlockZ shr 4)] ?: return) { val pos = BlockPos(s.x, s.y, s.z); val state = chunk.getBlockState(pos); if (state.block is SkullBlock) chunk.setBlockEntity(SkullBlockEntity(pos, state).apply { applySkull(this, s.profile) }) } }
    private class Crusher(val back: Int, val front: Int, val z: IntRange, val cycle: IntArray? = null) { fun has(x: Int, y: Int, z: Int) = x in minOf(back, front)..maxOf(back, front) && z in this.z && y in 116..124 }
    private val CRUSHER_YS = intArrayOf(117, 118, 119, 121, 122, 123); private val CRUSHERS = listOf(Crusher(14, 12, 101..102), Crusher(2, 3, 82..84, intArrayOf(1, 0, 1, 2))); private fun crusherAt(x: Int, y: Int, z: Int) = CRUSHERS.firstOrNull { it.has(x, y, z) }
    class Replay internal constructor(private val run: Run, private val states: Array<BlockState>) {
        private var ptr = 0; private var crushBase = 0; private val crushOut = IntArray(CRUSHERS.size) { -1 }; private var catchUp = false; private val placed = HashSet<BlockPos>()
        private fun driveCrushers(n: Int) {
            CRUSHERS.forEachIndexed { ci, c -> val cyc = c.cycle ?: return@forEachIndexed; val want = cyc[(if (n <= crushBase) 0 else (n - crushBase) / 35) % cyc.size]; if (crushOut[ci] == want) return@forEachIndexed; crushOut[ci] = want; val step = if (c.front < c.back) -1 else 1; for (i in 0..kotlin.math.abs(c.front - c.back)) { val x = c.back + i * step; for (y in CRUSHER_YS) for (z in c.z) Blocks.set(x, y, z, if (i < want) B.POLISHED_GRANITE.defaultBlockState() else Arena.data.get(x, y, z)) } }
        }
        fun begin(n0: Int) { crushBase = n0; crushOut.fill(-1); driveCrushers(n0); val a = run.init; for (i in a.indices step 4) if (a[i] != -3 && crusherAt(a[i], a[i + 1], a[i + 2]) == null) place(a[i], a[i + 1], a[i + 2], states[a[i + 3]]); catchUp = true; try { tick(n0 - 1) } finally { catchUp = false } }
        fun tick(n: Int) {
            if (!catchUp) driveCrushers(n); val e = run.events
            while (ptr * 5 < e.size && e[ptr * 5] <= n) {
                val i = ptr * 5; ptr++; val x = e[i + 1]; val y = e[i + 2]; val z = e[i + 3]; val s = e[i + 4]; if (x == -3) continue; val crusher = crusherAt(x, y, z); if (crusher != null && (crusher.cycle != null || e[i] < 40)) continue
                if (crusher != null && s >= 0 && states[s].`is`(B.POLISHED_GRANITE)) { val step = if (crusher.front < crusher.back) -1 else 1; var cx = crusher.back; while (cx != x) { if (Blocks.get(BlockPos(cx, y, z))?.`is`(B.POLISHED_GRANITE) != true) place(cx, y, z, states[s]); cx += step } }
                if (s < 0) { val p = BlockPos(x, y, z); if (Blocks.get(p)?.`is`(B.POLISHED_GRANITE) == true) Blocks.set(p, Arena.data.get(x, y, z)) } else place(x, y, z, states[s])
            }
        }
        private fun place(x: Int, y: Int, z: Int, s: BlockState) { val pos = BlockPos(x, y, z); val cur = Blocks.get(pos) ?: return; if (s.isAir) { if (!placed.remove(pos)) return; val built = Arena.data.get(x, y, z); if (built.isAir && cur.`is`(B.TNT) && !catchUp) primeCube(pos) else Blocks.set(pos, built); return }; if (!cur.hasBlockEntity()) { placed += pos; Blocks.set(pos, s) } }
        private fun primeCube(pos: BlockPos) { val tnt = object : PrimedTnt(Sim.level, pos.x + 0.5, pos.y.toDouble(), pos.z + 0.5, null) { override fun shouldBeSaved() = false }.apply { fuse = 80 }; Sim.spawn(tnt); Sim.sound(SoundEvents.TNT_PRIMED, 1f, 1f, tnt.position(), SoundSource.BLOCKS); Fight.later(1, "tnt cube block") { if (Blocks.get(pos)?.`is`(B.TNT) == true) Blocks.set(pos, B.AIR.defaultBlockState()) }; Fight.later(21, "tnt cube gone") { tnt.discard() } }
    }
    fun replay(): Replay? = table?.let { Replay(it.runs[pick.coerceIn(0, it.runs.size - 1)], it.states) }
}

object Blocks {
    private val touched = LinkedHashSet<BlockPos>(); private var clientHits: HashSet<BlockPos>? = null
    fun set(pos: BlockPos, state: BlockState) { val l = SimServer.level ?: return; touched += pos.immutable(); Arena.set(l, pos, state) }; fun set(x: Int, y: Int, z: Int, state: BlockState) = set(BlockPos(x, y, z), state); fun get(pos: BlockPos): BlockState? = SimServer.level?.getBlockState(pos)
    fun restoreAll() {
        val level = SimServer.level ?: return; anims.clear(); done.clear(); conveyorNext = -1; val hits: Set<BlockPos> = clientHits ?: emptySet(); val sync = HashSet(touched).apply { addAll(hits) }; clientHits = null
        touched.forEach { Arena.restore(level, it) }; touched.clear(); Arena.resync(level).let { if (it > 0) EngineerClient.logger.info("[p3sim] restore: {} more arena blocks put back", it) }
        resend(hits); Fight.later(10, "ghost block sync") { resend(sync) }; Fight.later(40, "ghost block sync") { resend(hits) }
    }
    fun clientHit(pos: BlockPos) { (clientHits ?: HashSet<BlockPos>().also { clientHits = it }) += pos.immutable() }
    fun resend(positions: Collection<BlockPos>) {
        val level = SimServer.level ?: return; if (positions.isEmpty()) return
        val packets = positions.groupBy { SectionPos.of(it) }.mapNotNull { (sp, ps) -> val chunk = level.getChunkSource().getChunkNow(sp.x(), sp.z()) ?: return@mapNotNull null; val si = chunk.getSectionIndexFromSectionY(sp.y()); if (si !in chunk.sections.indices) return@mapNotNull null; ClientboundSectionBlocksUpdatePacket(sp, ShortOpenHashSet(ps.size).apply { ps.forEach { add(SectionPos.sectionRelativePos(it)) } }, chunk.getSection(si)) }
        for (p in Sim.players()) packets.forEach { p.connection.send(it) }
    }
    class Frame(val dt: Int, val pos: BlockPos, val state: BlockState, val chance: Float = 1f)
    class Anim(val name: String, val event: String, val frames: List<Frame>) { val positions: Set<BlockPos> by lazy { frames.mapTo(HashSet()) { it.pos } }; val length: Int get() = frames.lastOrNull()?.dt ?: 0 }
    private val library: Map<String, Anim> by lazy {
        val out = HashMap<String, Anim>()
        for (file in listOf("anims-p3.json", "anims-p124.json")) EngineerClient.safely("p3sim $file") {
            val root = Sim.jsonRes(file) ?: return@safely; val states = HashMap<String, BlockState>()
            for ((name, v) in root.entrySet()) { if (name.startsWith("_") || !v.isJsonObject) continue; val o = v.asJsonObject; val fr = o.getAsJsonArray("frames") ?: continue; out[name] = Anim(name, o.get("event")?.asString ?: "", fr.map { it.asJsonArray.let { a -> val s = a[4].asString; Frame(a[0].asInt, BlockPos(a[1].asInt, a[2].asInt, a[3].asInt), states.getOrPut(s) { Arena.parse(if (':' in s) s else "minecraft:$s") }, if (a.size() > 5) a[5].asFloat else 1f) } }.sortedBy { it.dt }) }
        }; out
    }
    fun anim(name: String): Anim? = library[name]; fun extra(file: String, key: String): JsonObject? = Sim.jsonRes(file)?.getAsJsonObject(key)
    private class Playing(val anim: Anim, val start: Int, var next: Int = 0) { val skip = BooleanArray(anim.frames.size) { anim.frames[it].chance < 1f && Random.nextFloat() >= anim.frames[it].chance }; val debris = anim.name.startsWith("gate") || anim.name.startsWith("door") || anim.name == "core"; var debrisNext = 0 }
    private val anims = ArrayList<Playing>(); private val done = HashSet<String>()
    fun play(name: String, skip: Int = 0, exclude: Set<BlockPos> = emptySet(), delay: Int = 0) { val a = library[name] ?: return EngineerClient.logger.warn("[p3sim] no animation {}", name); done += name; if (name == "core") Fight.later(maxOf(delay, 1), "core bats") { coreBats() }; val p = Playing(a, Fight.serverTick - skip + delay); if (exclude.isNotEmpty()) a.frames.forEachIndexed { i, f -> if (f.pos in exclude) p.skip[i] = true }; anims += p; advance(p); if (name == STRIP) conveyorNext = p.start + a.length + STRIP_PERIOD }
    private fun coreBats() {
        val gold = B.GOLD_BLOCK.defaultBlockState()
        repeat(35) { val x = 52.0 + Random.nextDouble() * 4.0; val y = 114.0 + Random.nextDouble() * 6.0; val b = Sim.spawn(Bat(EntityTypes.BAT, Sim.level).apply { isSilent = true; isPermanentlyInvulnerable = true; isInvisible = true; setNoAi(true); setNoGravity(true); addEffect(MobEffectInstance(MobEffects.INVISIBILITY, -1, 0, false, false)); snapTo(x, y, 54.5, Random.nextFloat() * 360f, 0f) }); val block = Sim.spawn(CarriedBlock(Sim.level, gold).apply { snapTo(x, y, 54.5, 0f, 0f) }); Fight.later(1, "core bat carry") { if (!b.isRemoved && !block.isRemoved) block.startRiding(b, true, false) }; for (k in 7..30) Fight.later(k, "core bat fall") { if (!b.isRemoved) b.snapTo(x, y - 0.5 * (k - 6), 54.5, b.yRot, 0f) }; Fight.later(31, "core bat gone") { block.discard(); b.discard() } }
    }
    fun finish(name: String, exclude: Set<BlockPos> = emptySet()) { val a = library[name] ?: return; if (!done.add(name)) return; val p = Playing(a, 0); a.frames.forEachIndexed { i, f -> if (!p.skip[i] && f.pos !in exclude) set(f.pos, f.state) } }
    fun stop(name: String) { anims.removeAll { it.anim.name == name }; if (name == STRIP) conveyorNext = -1 }; fun isPlaying(name: String) = anims.any { it.anim.name == name }
    fun tick() { if (anims.isNotEmpty()) { anims.toList().forEach(::advance); anims.removeAll { it.next >= it.anim.frames.size } }; EngineerClient.safely("p3sim strip") { conveyorTick() } }
    private fun advance(p: Playing) { val now = Fight.serverTick - p.start; val f = p.anim.frames; if (p.debris) while (p.debrisNext < f.size && f[p.debrisNext].dt <= now + 1) { val fr = f[p.debrisNext++]; if (!p.skip[p.debrisNext - 1] && fr.state.isAir) debris(fr.pos) }; while (p.next < f.size && f[p.next].dt <= now) { if (!p.skip[p.next]) set(f[p.next].pos, f[p.next].state); p.next++ } }
    private var debrisTick = -1; private var debrisCount = 0
    private fun debris(pos: BlockPos) { val level = SimServer.level ?: return; val s = level.getBlockState(pos); if (s.isAir || !s.fluidState.isEmpty) return; if (debrisTick != Fight.serverTick) { debrisTick = Fight.serverTick; debrisCount = 0 }; if (debrisCount++ >= 48) return; Sim.spawn(Debris(level, s).apply { snapTo(pos.x + 0.5, pos.y.toDouble(), pos.z + 0.5, 0f, 0f); deltaMovement = Vec3.ZERO }) }
    fun prepare(start: Fight.Start) {
        if (start == Fight.Start.P1) return; finish(STRIP); set(73, 221, 73, B.BEDROCK.defaultBlockState()); for (y in 222..224) set(73, y, 73, B.STAINED_GLASS.red().defaultBlockState()); finish("p1end"); if (start == Fight.Start.P2) return
        extra("anims-p124.json", "pillars")?.let { p -> val origins = p.getAsJsonObject("origins"); val fp = p.getAsJsonArray("footprint").map { it.asJsonArray.let { a -> a[0].asInt to a[1].asInt } }; for (name in listOf("Purple", "Yellow")) { val o = origins.getAsJsonObject(name); val x0 = o["x"].asInt; val z0 = o["z"].asInt; for ((dx, dz) in fp) { for (y in 175 until PILLAR_BOTTOM) set(x0 + dx, y, z0 + dz, B.AIR.defaultBlockState()); for (y in PILLAR_BOTTOM..189) set(x0 + dx, y, z0 + dz, B.POLISHED_DIORITE.defaultBlockState()) } } }
        if (start == Fight.Start.P4) for (a in listOf("p3start", "gate12", "door1", "ss_s1done", "gate23", "door2", "gate34", "door3", "core")) finish(a)
    }
    private var conveyorNext = -1; private val stripRows: List<List<BlockPos>> by lazy { val pos = library[STRIP]?.positions ?: emptySet(); ((70..76).map { 224 to it } + (225..226).flatMap { y -> (72..74).map { y to it } }).map { (y, z) -> (34..112).map { BlockPos(it, y, z) }.filter { it in pos && !(it.x == 73 && it.z == 73) } } }
    private fun conveyorTick() {
        if (conveyorNext < 0) return; val maxor = Fight.phase as? P1Maxor; if (maxor == null || maxor.status() == "Maxor dead") { stop(STRIP); return }; if (Fight.serverTick < conveyorNext || isPlaying(STRIP)) return; conveyorNext = Fight.serverTick + STRIP_PERIOD
        val level = SimServer.level ?: return; val air = B.AIR.defaultBlockState(); val gray = B.WOOL.gray().defaultBlockState(); for (row in stripRows) { val inRow = row.toHashSet(); val old = row.associateWith { level.getBlockState(it) }; for (p in row) set(p, when { p.west() in inRow -> old.getValue(p.west()); p.y != 224 -> air; p.x == row.first().x -> old[p.offset(6, 0, 0)] ?: gray; else -> gray }) }
    }
    private const val STRIP = "p1strip"; private const val STRIP_PERIOD = 10; private const val PILLAR_BOTTOM = 183
}

open class SimFallingBlock(level: Level, state: BlockState) : FallingBlockEntity(EntityTypes.FALLING_BLOCK, level) { override fun shouldBeSaved() = false; init { runCatching { blockStateField?.set(this, state) } }; private companion object { val blockStateField = runCatching { FallingBlockEntity::class.java.getDeclaredField("blockState").apply { isAccessible = true } }.getOrNull() } }
class Debris(level: Level, state: BlockState) : SimFallingBlock(level, state) { override fun tick() { if (++time > 200) return discard(); applyGravity(); move(MoverType.SELF, deltaMovement); if (onGround()) discard() else deltaMovement = deltaMovement.scale(0.98) } }
class CarriedBlock(level: Level, state: BlockState) : SimFallingBlock(level, state) { init { setNoGravity(true) }; override fun tick() {} }

object SimWorld {
    const val NAME = "p3sim"; private const val MARKER = "p3sim-arena.txt"; private const val WORLD_VERSION = 3; @Volatile var opening = false
    val arenaVersion: String by lazy { val crc = CRC32(); for (f in listOf("arena.bin", "arena-ext.bin", "arena-fixes.json")) Arena::class.java.getResourceAsStream("/assets/engineerclient/p3sim/$f")?.use { crc.update(it.readAllBytes()) }; java.lang.Long.toHexString(crc.value) + "-" + WORLD_VERSION }
    fun open() = launch("open", false); fun rebuild() = launch("rebuild", true)
    private fun launch(what: String, isRebuild: Boolean) = mc.execute {
        if (isRebuild) { if (P3Sim.inSim && !P3Sim.localSim) return@execute mc.player?.sendSystemMessage(Component.literal("§8[§6ADS§8] §7Only the host can rebuild the world.")) ?: Unit } else if (P3Sim.inSim) return@execute
        if (mc.level != null) mc.disconnectFromWorld(Component.literal(if (isRebuild) "Rebuilding ADS" else "Opening ADS")); opening = true
        try {
            val source = mc.levelSource; if (isRebuild || Files.isDirectory(source.baseDir.resolve(NAME))) source.createAccess(NAME).use { it.deleteLevel() }
            mc.gui.setScreen(GenericMessageScreen(Component.literal("Building the F7 boss...")))
            val cfg = if (!installEnvPack()) WorldDataConfiguration.DEFAULT else WorldDataConfiguration(DataPackConfig(listOf("vanilla", WorldEnv.PACK_ID), emptyList()), WorldDataConfiguration.DEFAULT.enabledFeatures())
            val settings = LevelSettings(NAME, GameType.SURVIVAL, LevelSettings.DifficultySettings(Difficulty.PEACEFUL, false, true), true, cfg)
            mc.createWorldOpenFlows().createFreshLevel(NAME, settings, WorldOptions(0L, false, false), { provider -> val flat = FlatLevelGeneratorSettings(Optional.of<HolderSet<StructureSet>>(HolderSet.empty()), provider.lookupOrThrow(Registries.BIOME).getOrThrow(Biomes.PLAINS), emptyList()); provider.lookupOrThrow(Registries.WORLD_PRESET).getOrThrow(WorldPresets.FLAT).value().createWorldDimensions().replaceOverworldGenerator(provider, FlatLevelSource(flat)) }, TitleScreen())
        } catch (t: Throwable) { EngineerClient.logger.error("[ec] p3sim $what failed", t); opening = false; mc.gui.setScreen(TitleScreen()) }
    }
    fun leave() = mc.execute { if (P3Sim.inSim) { mc.disconnectFromWorld(Component.literal("Leaving ADS")); mc.gui.setScreen(TitleScreen()) } }
    private fun installEnvPack(): Boolean = try { val vanilla = SimWorld::class.java.getResourceAsStream("/data/minecraft/dimension_type/overworld.json")?.use { it.readAllBytes().toString(Charsets.UTF_8) } ?: error("overworld dimension type not found"); val fmt = SharedConstants.getCurrentVersion().packVersion(PackType.SERVER_DATA); WorldEnv.installPack(mc.levelSource.baseDir.resolve(NAME), vanilla, fmt.major(), fmt.minor()); true } catch (t: Throwable) { EngineerClient.logger.warn("[ec] ADS world data pack not written; the world keeps the vanilla sky", t); false }
    fun isBuilt(worldDir: Path) = runCatching { Files.readString(worldDir.resolve(MARKER)).trim() == arenaVersion }.getOrDefault(false); fun markBuilt(worldDir: Path) = EngineerClient.safely("p3sim marker") { Files.writeString(worldDir.resolve(MARKER), arenaVersion) }
}

object WorldEnv {
    const val PACK_NAME = "ads-env"; const val PACK_ID = "file/$PACK_NAME"; const val MIN_Y = 0; const val HEIGHT = 256; private val GSON = GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create()
    fun dimensionTypeJson(vanilla: String): String = JsonParser.parseString(vanilla).asJsonObject.apply { addProperty("has_skylight", false); addProperty("has_ceiling", false); addProperty("min_y", MIN_Y); addProperty("height", HEIGHT); addProperty("logical_height", HEIGHT); addProperty("ambient_light", 0.0); (get("attributes") as? JsonObject)?.remove("minecraft:audio/ambient_sounds") }.let(GSON::toJson)
    fun packMetaJson(major: Int, minor: Int): String = JsonObject().apply { add("pack", JsonObject().apply { addProperty("description", "ADS world settings"); add("min_format", GSON.toJsonTree(intArrayOf(major, minor))); addProperty("max_format", major) }) }.let(GSON::toJson)
    fun installPack(worldDir: Path, vanillaDimensionJson: String, packMajor: Int, packMinor: Int): Path { val root = worldDir.resolve("datapacks").resolve(PACK_NAME); val dimFile = root.resolve("data/minecraft/dimension_type/overworld.json"); Files.createDirectories(dimFile.parent); Files.writeString(root.resolve("pack.mcmeta"), packMetaJson(packMajor, packMinor)); Files.writeString(dimFile, dimensionTypeJson(vanillaDimensionJson)); return root }
}