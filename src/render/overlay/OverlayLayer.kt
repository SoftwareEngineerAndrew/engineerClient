package com.engineerclient.render.overlay

import com.adm.events.RenderExtractEvent
import com.adm.utils.Color
import com.adm.utils.render.BoxBatch
import com.adm.utils.render.drawBoxes
import io.github.aeterna.gpu.OverlayGpuBatchManager
import net.minecraft.world.phys.Vec3

// Features drawing world overlays: one A/B switch each (World Overlays > Owners) and one row of counters.
enum class OverlayOwner(val label: String, val instanced: Boolean = false) {
    DOOR_HIGHLIGHT("Door Highlight"),
    BR_WAYPOINTS("BR Waypoints"),
    SECRET_BOXES("Secret Boxes"),
    MIMIC("Mimic Chests"),
    ROOM_WAYPOINTS("Room Waypoints"),
    TEAM_TP_MAZE("Team TP Maze"),
    PUZZLES("Puzzle Solvers"),
    WITHER_DRAGONS("Wither Dragons"),
    BLOCK_OVERLAY("Block Overlay"),
    ETHERWARP("Etherwarp"),
    MAGE_BEAM("Mage Beam"),
    MOB_HIGHLIGHT("Mob Highlight", instanced = true),
    BLOOD_CAMP("Blood Camp", instanced = true),
    KEY_BOX("Key Box", instanced = true),
    TEAMMATE_BOX("Teammate Box", instanced = true),
    SECRET_WAYPOINTS("Secret Waypoints"),
    BOSS_WAYPOINTS("Boss Waypoints"),
    CHAT_WAYPOINTS("Chat Waypoints"),
    M4("M4 (Thorn)"),
    LIVID("Livid Solver", instanced = true),
    RELICS("Relics"),
    TERMINAL_HITBOXES("Terminal Hitboxes"),
    WATER_BOARD("Water Board"),
    DEV_ARROWS("Device Arrows"),
    DEV_SIMON_SAYS("Device Simon Says"),
    GYRO_WAND("Gyro Wand"),
    SPRING_BOOTS("Spring Boots", instanced = true),
    MAP_INFO("Map Info Portal"),
    CRIT_HIGHLIGHTS("Crit Highlights", instanced = true),
    POSITIONAL_MESSAGES("Positional Messages"),
    TIC_TAC_TOE("Tic Tac Toe"),
    ITEM_HIGHLIGHT("Item Highlight"),
    EE_HIGHLIGHT("EE Spots"),
    SS_PRACTICE("SS Practice"),
    ARROW_HITBOXES("Arrow Hitboxes", instanced = true),
    STORM_CRUSH("Storm Crush View"),
    TERM_STATUS("Terminal Waypoints"),
}

/**
 * A retained overlay: the owner fills a BoxBatch only when its zero-alloc [key] changes (hash primitives, like a HUD stateHash);
 * the batch is tessellated + uploaded once and drawn every frame by OverlayGpuBatchManager with one transform write. Same key = no
 * CPU work at all. When the GPU path is off/unavailable (switches, classic transparency, missing pipeline, ...) the cached batch is
 * drawn on the old per-frame path (drawBoxes), so the key logic is exercised either way. Shadow verify periodically rebuilds into a
 * scratch batch and compares: a mismatch means the key misses an input (logged, counted, fixed by rebuilding).
 */
class OverlayLayer(val owner: OverlayOwner, val name: String, @PublishedApi internal val tracerLayer: Boolean = false) {
    val cache = RetainedBatch()
    @PublishedApi internal var shadowFrames = 0
    internal val gpu: OverlayGpuBatchManager.Layer = OverlayGpuBatchManager.createLayer(owner.ordinal, "${owner.name}/$name")
    internal var uploadedHash = 0L
    internal var uploadedEpoch = -1
    internal var everUploaded = false
    // content + epoch whose upload failed: drawn on the old path until either changes, not re-uploaded every frame
    internal var failedHash = 0L
    internal var failedEpoch = -1
    // consecutive draws whose content changed (key/shadow/content rebuild); >= WorldOverlays volatile streak = per-frame content -> old path
    @PublishedApi internal var changeStreak = 0
    // drawContent's per-frame fill target (lazy: key-driven layers never need it)
    @PublishedApi internal var content: BoxBatch? = null

    val batch: BoxBatch get() = cache.batch

    /** Forces a rebuild on the next draw (owners whose inputs change without a key change). */
    fun invalidate() = cache.invalidate()

    inline fun draw(event: RenderExtractEvent, key: Long, tint: Int = -1, build: (BoxBatch) -> Unit) {
        val t0 = WorldOverlays.coldBegin(owner)
        val tb = if (WorldOverlays.timeBuilds) System.nanoTime() else 0L
        val r = cache.update(key, if (WorldOverlays.shadowDue(this)) WorldOverlays.shadowScratch else null, build)
        if (r != RetainedBatch.NONE) noteUpdate(r, if (tb != 0L) System.nanoTime() - tb else 0L)
        changeStreak = RetainedBatch.nextStreak(changeStreak, r)
        val path = submit(event, tint)
        if (t0 != 0L) WorldOverlays.coldEnd(this, t0, path, r)
    }

    /**
     * Content-keyed retained layer, for owners whose drawn set is derived every frame (raycasts, distances, entity reads, timers) but
     * rarely changes: [fill] runs every frame into a scratch batch (array writes only, no tessellation / no GPU work) and the batch's
     * content hash is the key, so the GPU copy is rebuilt exactly when the geometry changes and the key can never miss an input
     * (no shadow verify: it would compare the batch with itself). Content that changes on many consecutive frames is routed to the
     * old path by the volatile-streak rule (World Overlays > Tuning) instead of re-uploading every frame.
     */
    inline fun drawContent(event: RenderExtractEvent, tint: Int = -1, fill: (BoxBatch) -> Unit) {
        val t0 = WorldOverlays.coldBegin(owner)
        val tb = if (WorldOverlays.timeBuilds) System.nanoTime() else 0L
        val r = cache.updateContent(contentBatch(), fill)
        if (r != RetainedBatch.NONE) noteUpdate(r, if (tb != 0L) System.nanoTime() - tb else 0L)
        changeStreak = RetainedBatch.nextStreak(changeStreak, r)
        WorldOverlays.noteContentDraw(owner, r >= 0)
        val path = submit(event, tint)
        if (t0 != 0L) WorldOverlays.coldEnd(this, t0, path, r)
    }

    @PublishedApi internal fun contentBatch(): BoxBatch = content ?: BoxBatch().also { content = it }

    @PublishedApi internal fun noteUpdate(r: Int, ns: Long) {
        if (r == RetainedBatch.NONE) return
        if (r == RetainedBatch.SHADOW_OK || r == RetainedBatch.RB_SHADOW) WorldOverlays.noteShadow(this, r == RetainedBatch.RB_SHADOW, cache.lastShadowItems)
        if (r >= 0) WorldOverlays.noteBuild(this, r, ns)
    }

    // returns 0 (R_NONE) when drawn by the GPU path, else the fallback reason it was drawn on the old path for
    @PublishedApi internal fun submit(event: RenderExtractEvent, tint: Int): Int {
        if (cache.batch.count == 0) {
            // nothing to draw: free the GPU copy now rather than at the next world swap
            if (everUploaded) {
                OverlayGpuBatchManager.release(gpu)
                everUploaded = false
                uploadedHash = 0L
            }
            return OverlayGpuBatchManager.R_NONE
        }
        var r = WorldOverlays.route(owner, tracerLayer)
        if (r == OverlayGpuBatchManager.R_NONE && WorldOverlays.isVolatile(changeStreak)) r = WorldOverlays.C_VOLATILE
        if (r == OverlayGpuBatchManager.R_NONE) {
            r = OverlayGpuBatchManager.variantRefusal(cache.mask)
            if (r == OverlayGpuBatchManager.R_NONE && (uploadedHash != cache.hash || !everUploaded || !OverlayGpuBatchManager.isLive(gpu)))
                r = if (failedEpoch == OverlayGpuBatchManager.epoch() && failedHash == cache.hash) OverlayGpuBatchManager.R_UPLOAD_FAIL else upload()
            if (r == OverlayGpuBatchManager.R_NONE) r = OverlayGpuBatchManager.queue(gpu, tint)
        }
        if (r == OverlayGpuBatchManager.R_NONE) {
            WorldOverlays.noteGpu(owner)
            return r
        }
        WorldOverlays.noteCpu(this, r)
        event.drawBoxes(cache.batch, tint)
        return r
    }

    private fun upload(): Int {
        // why the GPU copy is (re)built: content changed (first/key/shadow), or same content but the copy was freed
        val rb = when {
            !everUploaded || uploadedHash != cache.hash -> cache.reason
            uploadedEpoch != OverlayGpuBatchManager.epoch() -> WorldOverlays.RB_WORLD_SWAP
            else -> WorldOverlays.RB_EVICTED
        }
        val t0 = System.nanoTime()
        val res = OverlayTessellator.tessellate(cache.batch)
        val tessNs = System.nanoTime() - t0
        val r = OverlayGpuBatchManager.upload(
            gpu, OverlayTessellator.buffer, res.totalBytes, res.offsets, res.counts, res.order, res.orderLen,
            res.runVariant, res.runStart, res.runCount, res.runLen,
            res.originX, res.originY, res.originZ, res.hasTracer,
        )
        val ns = System.nanoTime() - t0
        if (r == OverlayGpuBatchManager.R_NONE) {
            uploadedHash = cache.hash
            uploadedEpoch = OverlayGpuBatchManager.epoch()
            everUploaded = true
        } else if (r == OverlayGpuBatchManager.R_UPLOAD_FAIL) {
            failedHash = cache.hash
            failedEpoch = OverlayGpuBatchManager.epoch()
        }
        WorldOverlays.noteUpload(this, rb, res, tessNs, ns, r)
        return r
    }
}

/** A camera-anchored line (old drawTracer) as a retained layer: rebuilt only when target/colour change; the camera end is resolved in the shader. */
class OverlayTracer(val owner: OverlayOwner, name: String) {
    @PublishedApi internal val layer = OverlayLayer(owner, name, tracerLayer = true)

    fun draw(event: RenderExtractEvent, x: Double, y: Double, z: Double, rgba: Int, depth: Boolean, thickness: Float = 3f) {
        var k = BoxBatchKeys.mix(x.toRawBits(), y.toRawBits())
        k = BoxBatchKeys.mix(k, z.toRawBits())
        k = BoxBatchKeys.mix(k, (rgba.toLong() shl 32) or (thickness.toRawBits().toLong() and 0xFFFFFFFFL))
        k = BoxBatchKeys.mix(k, if (depth) 1L else 2L)
        layer.draw(event, k) { it.tracer(x, y, z, rgba, thickness, depth) }
    }

    fun draw(event: RenderExtractEvent, to: Vec3, color: Color, depth: Boolean, thickness: Float = 3f) =
        draw(event, to.x, to.y, to.z, color.rgba, depth, thickness)
}

/**
 * Boxes that follow entities (positions change every frame): one 32-byte instance record per box per frame against a retained unit
 * cube instead of tessellating 24-48 vertices each. Non-box items (segments, tracers) and variants that can't be instanced this
 * frame go through the old path.
 */
class OverlayDynamic(val owner: OverlayOwner, val name: String) {
    private val leftover = BoxBatch()

    fun draw(event: RenderExtractEvent, batch: BoxBatch) {
        val n = batch.count
        if (n == 0) return
        val t0 = WorldOverlays.coldBegin(owner)
        val route = WorldOverlays.routeInstanced(owner)
        if (route != OverlayGpuBatchManager.R_NONE) {
            WorldOverlays.noteInstanceCpu(owner, route, n)
            event.drawBoxes(batch)
            if (t0 != 0L) WorldOverlays.coldEndDynamic(owner, name, t0, route, n)
            return
        }
        leftover.clear()
        var gpu = 0
        val b = batch.bounds
        for (i in 0 until n) {
            val k = batch.kinds[i].toInt()
            val r = if (k and (BoxBatch.KIND_SEGMENT or BoxBatch.KIND_TRACER) != 0) WorldOverlays.C_KIND
            else OverlayGpuBatchManager.instanceRefusal(k and BoxBatch.VARIANT_MASK)
            if (r == OverlayGpuBatchManager.R_NONE) {
                val o = i * 6
                OverlayGpuBatchManager.addInstance(k and BoxBatch.VARIANT_MASK, b[o], b[o + 1], b[o + 2], b[o + 3], b[o + 4], b[o + 5], batch.colors[i], batch.widths[i])
                gpu++
            } else {
                leftover.addItem(batch, i)
                WorldOverlays.noteInstanceCpu(owner, r, 1)
            }
        }
        if (gpu > 0) WorldOverlays.noteInstances(owner, gpu)
        if (leftover.count > 0) event.drawBoxes(leftover)
        if (t0 != 0L) WorldOverlays.coldEndDynamic(owner, name, t0, if (leftover.count == 0) OverlayGpuBatchManager.R_NONE else WorldOverlays.C_KIND, n)
    }
}

// zero-alloc key mixing for owners (HUD stateHash style)
object BoxBatchKeys {
    fun mix(h: Long, v: Long): Long {
        val x = (h xor v) * -0x40a7b892e31b1a47L
        return x xor (x ushr 31)
    }

    fun mix(h: Long, v: Int): Long = mix(h, v.toLong())
    fun mix(h: Long, v: Boolean): Long = mix(h, if (v) 0x5DEECE66DL else 0x2545F491L)
    fun mix(h: Long, v: Double): Long = mix(h, v.toRawBits())
    fun mix(h: Long, v: Float): Long = mix(h, v.toRawBits().toLong())
    fun mix(h: Long, c: Color): Long = mix(h, c.rgba.toLong())
}

// Tracks which (owner, reason) pairs already emitted a fallback warning so each cause logs once per session/reset.
internal class FallbackLogGate(owners: Int) {
    private val mask = IntArray(owners)

    fun tryAcquire(ownerOrdinal: Int, reason: Int): Boolean {
        val bit = 1 shl reason
        if ((mask[ownerOrdinal] and bit) != 0) return false
        mask[ownerOrdinal] = mask[ownerOrdinal] or bit
        return true
    }

    fun reset() = mask.fill(0)
}
