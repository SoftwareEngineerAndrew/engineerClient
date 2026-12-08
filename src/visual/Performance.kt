package com.engineerclient.visual

import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency; import com.adm.clickgui.settings.impl.*
import com.adm.events.LevelEvent; import com.adm.events.core.*; import com.adm.features.*; import com.adm.utils.*
import com.adm.utils.render.*; import com.engineerclient.hud.EngineerHudCache; import io.github.aeterna.FrameStats
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents; import net.minecraft.client.gui.*; import net.minecraft.network.chat.Component
import java.time.LocalTime; import java.time.format.DateTimeFormatter; import java.util.Locale

object Performance : Module(name = "Performance", category = Category.custom("Performance", 10, 230), description = "FPS, 1% low, 0.1% low, TPS, ping, clock and CPS HUDs, and a performance recorder.", key = null) {
    enum class Direction { HORIZONTAL, VERTICAL }
    private enum class LabelPosition(private val label: String) { RIGHT("Right"), LEFT("Left"), HIDDEN("Hidden"); override fun toString() = label }

    private val nameColor by ColorSetting("Name Color", Color(50, 150, 220), desc = "The color of the stat information.")
    private val valueColor by ColorSetting("Value Color", Colors.WHITE, desc = "The color of the stat values."); private val direction by SelectorSetting("Direction", Direction.HORIZONTAL, "Direction the information is displayed.")
    private val showFPS by BooleanSetting("Show FPS", true, desc = "Shows the FPS in the HUD."); private val show1Low by BooleanSetting("Show 1% Low", true, desc = "Shows 1% low FPS (average of the slowest 1% of frames over the last 5 seconds).")
    private val show01Low by BooleanSetting("Show 0.1% Low", true, desc = "Shows 0.1% low FPS (average of the slowest 0.1% of frames over the last 5 seconds)."); private val showTPS by BooleanSetting("Show TPS", true, desc = "Shows the TPS in the HUD.")
    private val colorTps by BooleanSetting("Color TPS", false, desc = "Colors the TPS green, yellow or red by how close it is to 20."); private val showPing by BooleanSetting("Show Ping", true, desc = "Shows the ping in the HUD.")
    private val colorPing by BooleanSetting("Color Ping", false, desc = "Colors the ping green, yellow or red by how high it is."); private val seconds by BooleanSetting("Show Seconds", false, desc = "Adds seconds to the clock.")
    private val twelveHour by BooleanSetting("12 Hour Clock", false, desc = "Shows the clock as 12-hour time with AM/PM."); private val clockColor by ColorSetting("Clock Color", Color(255, 134, 0, 1f), false, desc = "Colour of the clock.")
    private val cpsLabelPosition by SelectorSetting("CPS Label Position", LabelPosition.RIGHT, desc = "Where the CPS label goes."); private val cpsNumberColor by ColorSetting("CPS Number Color", Color(255, 255, 255, 1f), false, desc = "Colour of the click counts.")
    private val cpsSeparatorColor by ColorSetting("CPS Separator Color", Color(170, 170, 170, 1f), false, desc = "Colour of the separator."); private val cpsLabelColor by ColorSetting("CPS Label Color", Color(85, 255, 255, 1f), false, desc = "Colour of the CPS label.")
    private var record by BooleanSetting("Record Performance", false, desc = "Logs frame times and hitches to logs/perf."); private val sampleStacks by BooleanSetting("Sample Stacks", false, desc = "Also records where the game thread is, 100 times a second.").withDependency { record }
    private var switchedOn by BooleanSetting("Switched On", false, desc = "").hide()

    val recording get() = enabled && record; val sampling get() = recording && sampleStacks
    fun enableMonitorByDefault() { if (switchedOn) return; switchedOn = true; record = true; if (!enabled) toggle(); ModuleManager.saveConfigurations() }

    private val clockFmts = arrayOf(DateTimeFormatter.ofPattern("HH:mm"), DateTimeFormatter.ofPattern("HH:mm:ss"), DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH), DateTimeFormatter.ofPattern("h:mm:ss a", Locale.ENGLISH))
    private val leftClicks = ClickWindow(); private val rightClicks = ClickWindow()
    private val hud by HUD("Performance HUD", "Shows performance information on the screen.", true) { example ->
        if (!showFPS && !show1Low && !show01Low && !showTPS && !showPing) return@HUD 0 to 0
        refreshPerfHud(example)
        if (direction == Direction.VERTICAL) for (i in 0 until perfLineCount) text(mc.font, perfLines[i]!!, 1, 1 + i * mc.font.lineHeight, -1) else text(mc.font, perfLine, 1, 1, -1)
        lastHudSize
    }.withStateHash { hudFingerprint("Performance HUD") }
    private val clockHud by HUD("Clock HUD", "The system time.", true, 10, 10, 1f) { refreshClock(); text(mc.font, clockLine, 0, 0, clockColor.rgba); clockSize }.withStateHash { hudFingerprint("Clock HUD") }
    private val cpsHud by HUD("CPS HUD", "Left and right clicks in the last second.", true, 10, 22, 1f) { refreshCps(); text(mc.font, cpsLine, 0, 0, -1); cpsSize }.withStateHash { hudFingerprint("CPS HUD") }

    init {
        SubscribeWhile.watch { PerfMonitor.on = recording; FrameStats.trackingActive = enabled && (show1Low || show01Low) }
        on<LevelEvent.Load> {
            leftClicks.clear(); rightClicks.clear(); FrameStats.clear(); sampledTpsTenths = 200
            sampledBucket = Long.MIN_VALUE; perfRenderedBucket = Long.MIN_VALUE; lastPerfFpBucket = Long.MIN_VALUE; PerfMonitor.mark("world load")
        }
        ScreenEvents.AFTER_INIT.register { _, screen, _, _ -> PerfMonitor.mark("screen " + screen.javaClass.simpleName) }
    }
    override fun onDisable() { super.onDisable(); FrameStats.trackingActive = false; FrameStats.clear() }

    private val metricLabels = arrayOf("TPS: ", "FPS: ", "1%: ", "0.1%: ", "Ping: ")
    private val perfLines = arrayOfNulls<Component>(5); private var perfLineCount = 0; private var perfLine: Component = Component.empty()
    private val prevMetrics = IntArray(10) { Int.MIN_VALUE }; private var prevVertical = false; private var prevFont: Font? = null
    private var sampledBucket = Long.MIN_VALUE; private var perfRenderedBucket = Long.MIN_VALUE
    private var sampledTpsTenths = 200; private var sampledFps = -1; private var sampledLow1 = -1; private var sampledLow01 = -1; private var sampledPing = -1
    private val tpsBare = FormatCache(1) { it.toFloat().toFixed(1) }; private val intBare = FormatCache(1) { it.toInt().toString() }
    private fun fmtPlain(i: Int, v: Int) = when (i) { 0 -> tpsBare(v / 10.0) + " "; 4 -> intBare(v.toDouble()) + "ms "; else -> intBare(v.toDouble()) + " " }
    private fun tpsColor(t: Int) = when { t >= 190 -> Colors.MINECRAFT_GREEN; t >= 150 -> Colors.MINECRAFT_YELLOW; else -> Colors.MINECRAFT_RED }
    private fun pingColor(p: Int) = when { p < 100 -> Colors.MINECRAFT_GREEN; p < 200 -> Colors.MINECRAFT_YELLOW; else -> Colors.MINECRAFT_RED }
    private fun metricMask() = (if (showTPS) 1 else 0) or (if (showFPS) 2 else 0) or (if (show1Low) 4 else 0) or (if (show01Low) 8 else 0) or (if (showPing) 16 else 0)

    private fun ensurePerfSampled(bucket: Long) {
        if (bucket == sampledBucket) return; sampledBucket = bucket
        if (show1Low || show01Low) { FrameStats.trackingActive = true; FrameStats.updateIfDue() }
        sampledTpsTenths = if (showTPS) Math.round(ServerUtils.averageTps * 10f).coerceIn(0, 200) else -1
        sampledFps = if (showFPS) mc.fps else -1; sampledLow1 = if (show1Low) FrameStats.getLow1Fps() else -1
        sampledLow01 = if (show01Low) FrameStats.getLow01Fps() else -1; sampledPing = if (showPing) ServerUtils.averagePing else -1
    }

    private fun refreshPerfHud(example: Boolean = false) {
        val bucket = EngineerHudCache.tickToken() / 10L
        if (!example || perfRenderedBucket == Long.MIN_VALUE) ensurePerfSampled(bucket)
        val nRgba = nameColor.rgba; val vRgba = valueColor.rgba
        val tRgba = if (showTPS && colorTps) tpsColor(sampledTpsTenths).rgba else vRgba
        val pRgba = if (showPing && colorPing) pingColor(sampledPing).rgba else vRgba
        val vertical = direction == Direction.VERTICAL; val font = mc.font
        val cur = intArrayOf(sampledTpsTenths, sampledFps, sampledLow1, sampledLow01, sampledPing, metricMask(), nRgba, vRgba, tRgba, pRgba)
        if (bucket == perfRenderedBucket && cur.contentEquals(prevMetrics) && vertical == prevVertical && font === prevFont) return
        perfRenderedBucket = bucket; cur.copyInto(prevMetrics); prevVertical = vertical; prevFont = font
        var count = 0; var widest = 1; val single = if (vertical) null else Component.empty()
        for (i in 0..4) {
            val v = cur[i]; if (v < 0) continue; val line = single ?: Component.empty()
            line.append(Component.literal(metricLabels[i]).withColor(nRgba)).append(Component.literal(fmtPlain(i, v)).withColor(when (i) { 0 -> tRgba; 4 -> pRgba; else -> vRgba }))
            if (vertical) { perfLines[count++] = line; widest = maxOf(widest, font.width(line)) }
        }
        if (vertical) { perfLineCount = count; hudSize(widest, 1 + count * font.lineHeight) } else { perfLine = single!!; hudSize(1 + font.width(single), font.lineHeight) }
    }

    private var lastHudSize = 0 to 0; private fun hudSize(w: Int, h: Int): Pair<Int, Int> { if (lastHudSize.first != w || lastHudSize.second != h) lastHudSize = w to h; return lastHudSize }
    private var clockSecond = Long.MIN_VALUE; private var clockWithSeconds = false; private var clockTwelveHour = false; private var clockLine = ""; private var clockSize = 0 to 9
    private fun refreshClock() {
        val sec = Math.floorDiv(System.currentTimeMillis(), 1000L); if (sec == clockSecond && seconds == clockWithSeconds && twelveHour == clockTwelveHour) return
        clockSecond = sec; clockWithSeconds = seconds; clockTwelveHour = twelveHour
        val line = LocalTime.now().format(clockFmts[(if (twelveHour) 2 else 0) + (if (seconds) 1 else 0)]); if (line != clockLine) { clockLine = line; clockSize = mc.font.width(line) to 9 }
    }

    private var cpsKey = Long.MIN_VALUE; private val cpsColors = IntArray(3); private var cpsLine: Component = Component.empty(); private var cpsSize = 0 to 9
    private fun refreshCps() {
        val now = System.currentTimeMillis(); val left = leftClicks.count(now); val right = rightClicks.count(now)
        val lbl = cpsLabelColor.rgba; val num = cpsNumberColor.rgba; val sep = cpsSeparatorColor.rgba; val pos = cpsLabelPosition
        val key = left.toLong() shl 32 or (right.toLong() shl 2) or pos.ordinal.toLong(); if (key == cpsKey && cpsColors[0] == lbl && cpsColors[1] == num && cpsColors[2] == sep) return
        cpsKey = key; cpsColors[0] = lbl; cpsColors[1] = num; cpsColors[2] = sep; val line = Component.empty()
        if (pos == LabelPosition.LEFT) line.append(Component.literal("CPS ").withColor(lbl))
        line.append(Component.literal(left.toString()).withColor(num)).append(Component.literal(" | ").withColor(sep)).append(Component.literal(right.toString()).withColor(num))
        if (pos == LabelPosition.RIGHT) line.append(Component.literal(" CPS").withColor(lbl)); cpsLine = line; cpsSize = mc.font.width(line) to 9
    }

    private class ClickWindow {
        private var times = LongArray(16); private var head = 0; private var size = 0
        fun add(now: Long) { drop(now); if (size == times.size) { val g = LongArray(size * 2); for (i in 0 until size) g[i] = times[(head + i) % times.size]; times = g; head = 0 }; times[(head + size++) % times.size] = now }
        fun count(now: Long): Int { drop(now); return size }; fun clear() { head = 0; size = 0 }
        private fun drop(now: Long) { while (size > 0 && now - times[head] > 1000) { head = (head + 1) % times.size; size-- } }
    }
    @JvmStatic fun addLeftClick() { if (enabled) leftClicks.add(System.currentTimeMillis()) }; @JvmStatic fun addRightClick() { if (enabled) rightClicks.add(System.currentTimeMillis()) }

    private var lastPerfFpBucket = Long.MIN_VALUE
    private var lastPerfFpColors = 0L
    private var cachedPerfFp = 0L

    fun hudFingerprint(hudName: String): Long = when (hudName) {
        "Performance HUD" -> {
            val bucket = EngineerHudCache.tickToken() / 10L; ensurePerfSampled(bucket)
            val mask = metricMask(); val nRgba = nameColor.rgba; val vRgba = valueColor.rgba
            val tRgba = if (showTPS && colorTps) tpsColor(sampledTpsTenths).rgba else vRgba
            val pRgba = if (showPing && colorPing) pingColor(sampledPing).rgba else vRgba
            val cfgSig = ((nRgba.toLong() * 31L + vRgba) * 31L + tRgba) * 31L + pRgba + (direction.ordinal.toLong() shl 48) + (mask.toLong() shl 52)
            if (bucket == lastPerfFpBucket && cfgSig == lastPerfFpColors && cachedPerfFp != 0L) cachedPerfFp else {
                lastPerfFpBucket = bucket; lastPerfFpColors = cfgSig
                var h = 0x517CC1B727220A95L
                h = mixFp(mixFp(mixFp(mixFp(mixFp(h, sampledTpsTenths), sampledFps), sampledLow1), sampledLow01), sampledPing)
                h = mixFp(mixFp(mixFp(mixFp(mixFp(mixFp(h, mask), nRgba), vRgba), tRgba), pRgba), direction.ordinal)
                cachedPerfFp = if (h == 0L) 1L else h; cachedPerfFp
            }
        }
        "Clock HUD" -> Math.floorDiv(System.currentTimeMillis(), if (seconds) 1000L else 60_000L).let { b ->
            mixFp(mixFp(mixFp(mixFp(0x6A09E667F3BCC909L, (b xor (b ushr 32)).toInt()), if (seconds) 1 else 0), if (twelveHour) 1 else 0), clockColor.rgba)
        }
        "CPS HUD" -> System.currentTimeMillis().let { now -> mixFp(mixFp(mixFp(mixFp(mixFp(mixFp(0x517CC1B727220A95L, leftClicks.count(now)), rightClicks.count(now)), cpsLabelPosition.ordinal), cpsLabelColor.rgba), cpsNumberColor.rgba), cpsSeparatorColor.rgba) }
        else -> 0L
    }
    private fun mixFp(h: Long, v: Int): Long = (h xor (v.toLong() and 0xFFFFFFFFL)) * 0x100000001B3L
}