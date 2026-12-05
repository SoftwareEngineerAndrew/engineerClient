package com.devgineerclient.recorder

import com.devgineerclient.DevgineerClient
import com.mojang.renderpearl.api.buffers.GpuBuffer
import com.mojang.blaze3d.systems.RenderSystem
import com.adm.events.core.EventBus
import com.adm.events.core.onReceive
import net.minecraft.network.protocol.game.ClientboundSetSubtitleTextPacket
import net.minecraft.network.protocol.game.ClientboundSetTitleTextPacket
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicInteger
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageWriteParam

// Opt-in JPEG of full screen few/s + on screen open/title. Only record of what other mods drew (HUDs, ESP, custom term GUIs); can't be
// redacted -> none taken while typing (chat/sign/book/text field) with Typed Chat off. Render thread (onFrameEnd via RecThumbFrameMixin):
// async GPU copy only; callback = 1 bulk memcpy + `thumb` line. Flip/RGB order/scale/JPEG/write on 1 daemon thread ->
// <recording>/thumbs/partNNNN/<seq>.jpg. Skipped frames (GPU busy, encoder behind, typing) counted -> next thumb line "skipped".
object ThumbCapture {

    // Pushed by DungeonRecorder settings each tick.
    @Volatile var on = false
    @Volatile var fps = 1.0

    // 1/4 screen -> ~15-40 KB/frame.
    const val QUALITY = 0.75f

    private const val MAX_IN_FLIGHT = 3
    // Lost device / resize mid-copy: stop waiting after this.
    private const val IN_FLIGHT_TIMEOUT_MS = 5_000L
    // Full-size frames (8 MB @1080p) -> few.
    private const val QUEUE_FRAMES = 4

    private val requests: MutableSet<String> = ConcurrentHashMap.newKeySet()

    private var lastNs = 0L
    private val inFlight = AtomicInteger()
    @Volatile private var inFlightSinceMs = 0L

    private val skippedGpu = AtomicInteger()
    private val skippedQueue = AtomicInteger()
    private val skippedTyping = AtomicInteger()

    private class Job(
        val session: RecorderSession, val seq: Long, val rel: String,
        val abgr: IntArray, val w: Int, val h: Int, val ow: Int, val oh: Int,
    )

    private val queue = LinkedBlockingQueue<Job>(QUEUE_FRAMES)
    private val pool = java.util.concurrent.ConcurrentLinkedQueue<IntArray>()
    @Volatile private var encoder: Thread? = null

    fun install() {
        onReceive<ClientboundSetTitleTextPacket>(priority = Int.MIN_VALUE) { request("title") }
        onReceive<ClientboundSetSubtitleTextPacket>(priority = Int.MIN_VALUE) { request("subtitle") }
        EventBus.subscribe(this)
    }

    // Any thread (ScreenCapture: "screen"). Served at end of next whole frame: current one may predate change.
    fun request(why: String) {
        if (!on || !Rec.active) return
        requests += why
    }

    fun onFrameEnd() {
        if (!on) { if (requests.isNotEmpty()) requests.clear(); pool.clear(); return }
        if (!Rec.active) { pool.clear(); return }
        DevgineerClient.safely("recorder thumb") { capture() }
    }

    private fun capture() {
        val now = System.nanoTime()
        val due = now - lastNs >= (1e9 / fps.coerceIn(0.1, 60.0)).toLong()
        if (!due && requests.isEmpty()) return
        if (inFlight.get() >= MAX_IN_FLIGHT) {
            if (System.currentTimeMillis() - inFlightSinceMs < IN_FLIGHT_TIMEOUT_MS) {
                // Requests stay pending; timer frame is the skipped one.
                if (due) { lastNs = now; skippedGpu.incrementAndGet() }
                return
            }
            inFlight.set(0)
        }
        val whys = ArrayList<String>(2)
        requests.toList().forEach { if (requests.remove(it)) whys += it }
        if (due) whys += "fps"
        lastNs = now
        // Typed Chat off: picture of typed text would leak what's redacted elsewhere.
        if (InputCapture.redactKeys(DevgineerClient.mc.gui.screen())) { skippedTyping.incrementAndGet(); return }

        val session = Rec.session ?: return
        val target = DevgineerClient.mc.gameRenderer.mainRenderTarget()
        val fw = target.width
        val fh = target.height
        val tex = target.colorTexture ?: return
        if (fw <= 0 || fh <= 0 || tex.format.blockSize() != 4) return
        val (ow, oh) = ThumbMath.outSize(fw, fh)
        val seq = Rec.nextSeq()
        val env = Rec.envelope("thumb", seq)
        val ms = System.currentTimeMillis()
        val rel = ThumbMath.relPath(maxOf(1, session.currentPart), seq)
        val why = whys.sorted().joinToString("+")

        if (inFlight.getAndIncrement() == 0) inFlightSinceMs = System.currentTimeMillis()
        try {
            // = Screenshot.takeScreenshot minus its per-pixel loop on render thread.
            val device = RenderSystem.getDevice()
            val buf = device.createBuffer({ "Recorder thumbnail" }, GpuBuffer.USAGE_MAP_READ or GpuBuffer.USAGE_COPY_DST, fw.toLong() * fh * 4)
            try {
                device.createCommandEncoder().copyTextureToBuffer(tex, buf, 0L, Runnable { delivered(buf, session, seq, env, ms, rel, why, fw, fh, ow, oh) }, 0)
            } catch (t: Throwable) {
                runCatching { buf.close() }
                throw t
            }
        } catch (t: Throwable) {
            inFlight.decrementAndGet()
            throw t
        }
    }

    // Readback is ABGR, bottom row first; per-pixel work left to encoder.
    private fun delivered(buf: GpuBuffer, session: RecorderSession, seq: Long, env: String, ms: Long,
                          rel: String, why: String, fw: Int, fh: Int, ow: Int, oh: Int) {
        inFlight.updateAndGet { if (it > 0) it - 1 else 0 }
        var abgr: IntArray? = null
        try {
            if (Rec.session === session && session.running) {
                buf.map(true, false).use { view -> abgr = pixels(fw * fh).also { view.data().asIntBuffer().get(it) } }
            }
        } catch (t: Throwable) {
            DevgineerClient.logger.error("[dc] recorder thumb read failed", t)
        } finally {
            runCatching { buf.close() }
        }
        val px = abgr ?: return
        if (Rec.session !== session || !session.running) { recycle(px); return }
        val job = Job(session, seq, rel, px, fw, fh, ow, oh)
        val queued = queue.offer(job)
        if (queued) ensureEncoder() else skippedQueue.incrementAndGet()
        if (!queued) { recycle(px); return }
        val sg = skippedGpu.getAndSet(0)
        val sq = skippedQueue.getAndSet(0)
        val st = skippedTyping.getAndSet(0)
        val skipped = if (sg + sq + st > 0) ",\"skipped\":{\"gpu\":$sg,\"queue\":$sq,\"typing\":$st}" else ""
        val body = ",\"file\":${RecorderFiles.q(rel)},\"w\":$ow,\"h\":$oh,\"why\":${RecorderFiles.q(why)},\"fw\":$fw,\"fh\":$fh,\"q\":$QUALITY$skipped}"
        Rec.emitLine(seq, env.length + body.length, "thumb", ms) { env + body }
    }

    private fun pixels(n: Int): IntArray {
        while (true) {
            val a = pool.poll() ?: return IntArray(n)
            if (a.size == n) return a
        }
    }

    private fun recycle(a: IntArray) {
        if (on && Rec.active && pool.size < 2) pool.offer(a)
    }

    private fun ensureEncoder() {
        if (encoder?.isAlive == true) return
        synchronized(this) {
            if (encoder?.isAlive == true) return
            encoder = Thread(::encodeLoop, "dc-recorder-thumbs").apply { isDaemon = true; priority = Thread.MIN_PRIORITY; start() }
        }
    }

    private fun encodeLoop() {
        while (true) {
            val job = try { queue.take() } catch (_: InterruptedException) { return }
            if (job.session.isAbandoned) { recycle(job.abgr); continue }
            try {
                val bytes = try {
                    val px = ThumbMath.downscale(ThumbMath.fromGl(job.abgr, job.w, job.h), job.w, job.h, job.ow, job.oh)
                    ThumbMath.jpeg(px, job.ow, job.oh, QUALITY)
                } finally {
                    recycle(job.abgr)
                }
                write(job, bytes)
            } catch (t: Throwable) {
                DevgineerClient.logger.warn("[dc] recorder thumb ${job.rel} failed", t)
                if (Rec.session === job.session) Rec.emit("error", "\"p\":\"thumb\",\"of\":${job.seq},\"file\":${RecorderFiles.q(job.rel)},\"err\":${RecorderFiles.q(t.toString())}")
            }
        }
    }

    // Dir renamed once recording confirmed -> mid-rename write retries at new path. Never creates recording dir: gone (abandoned) -> frame dropped.
    private fun write(job: Job, bytes: ByteArray) {
        for (attempt in 0 until 20) {
            if (job.session.isAbandoned) return
            val dir = job.session.dir
            if (Files.isDirectory(dir)) {
                try {
                    writeInto(dir, job.rel, bytes)
                    // abandon() set before dir delete: write that raced delete undone here.
                    if (job.session.isAbandoned) runCatching { RecorderFiles.deleteRecursively(dir) }
                    return
                } catch (_: NoSuchFileException) {
                    // Renamed/deleted under us; retry new name.
                }
            } else if (!job.session.running && attempt > 0) return
            Thread.sleep(100)
        }
        throw java.io.IOException("recording directory unavailable: ${job.session.dir}")
    }

    internal fun writeInto(dir: Path, rel: String, bytes: ByteArray) {
        val f = dir.resolve(rel)
        var p = dir
        for (part in dir.relativize(f.parent)) {
            p = p.resolve(part.toString())
            try { Files.createDirectory(p) } catch (_: java.nio.file.FileAlreadyExistsException) {}
        }
        Files.write(f, bytes)
    }
}

object ThumbMath {

    const val SCALE = 4

    fun fromGl(abgr: IntArray, w: Int, h: Int): IntArray {
        for (y in 0 until (h + 1) / 2) {
            val top = y * w
            val bottom = (h - 1 - y) * w
            for (x in 0 until w) {
                val a = argb(abgr[top + x])
                abgr[top + x] = argb(abgr[bottom + x])
                abgr[bottom + x] = a
            }
        }
        return abgr
    }

    private fun argb(p: Int): Int = 0xFF000000.toInt() or ((p and 0xFF) shl 16) or (p and 0xFF00) or ((p ushr 16) and 0xFF)

    fun outSize(w: Int, h: Int): Pair<Int, Int> = maxOf(1, w / SCALE) to maxOf(1, h / SCALE)

    fun relPath(part: Int, seq: Long): String = "thumbs/part%04d/%d.jpg".format(part, seq)

    fun downscale(src: IntArray, w: Int, h: Int, ow: Int, oh: Int): IntArray {
        if (w == ow && h == oh) return src
        val out = IntArray(ow * oh)
        for (y in 0 until oh) {
            val y0 = (y.toLong() * h / oh).toInt()
            val y1 = maxOf(y0 + 1, ((y + 1).toLong() * h / oh).toInt())
            for (x in 0 until ow) {
                val x0 = (x.toLong() * w / ow).toInt()
                val x1 = maxOf(x0 + 1, ((x + 1).toLong() * w / ow).toInt())
                var r = 0L; var g = 0L; var b = 0L; var n = 0
                for (yy in y0 until minOf(y1, h)) {
                    val row = yy * w
                    for (xx in x0 until minOf(x1, w)) {
                        val p = src[row + xx]
                        r += (p ushr 16) and 0xFF; g += (p ushr 8) and 0xFF; b += p and 0xFF; n++
                    }
                }
                if (n == 0) n = 1
                out[y * ow + x] = (0xFF shl 24) or ((r / n).toInt() shl 16) or ((g / n).toInt() shl 8) or (b / n).toInt()
            }
        }
        return out
    }

    fun jpeg(px: IntArray, w: Int, h: Int, quality: Float): ByteArray {
        val img = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
        img.setRGB(0, 0, w, h, px, 0, w)
        val writer = ImageIO.getImageWritersByFormatName("jpeg").next()
        val out = ByteArrayOutputStream(w * h / 4)
        try {
            javax.imageio.stream.MemoryCacheImageOutputStream(out).use { ios ->
                writer.output = ios
                val param = writer.defaultWriteParam.apply { compressionMode = ImageWriteParam.MODE_EXPLICIT; compressionQuality = quality }
                writer.write(null, IIOImage(img, null, null), param)
            }
        } finally {
            writer.dispose()
        }
        return out.toByteArray()
    }
}
