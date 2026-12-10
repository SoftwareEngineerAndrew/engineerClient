package com.engineerclient.visual

import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency
import com.adm.clickgui.settings.impl.BooleanSetting
import com.adm.clickgui.settings.impl.ColorSetting
import com.adm.clickgui.settings.impl.SelectorSetting
import com.adm.events.LevelEvent
import com.adm.events.core.SubscribeWhile
import com.adm.events.core.on
import com.adm.features.Category
import com.adm.features.Module
import com.adm.features.ModuleManager
import com.adm.utils.Color
import com.adm.utils.Colors
import com.adm.utils.ServerUtils
import com.adm.utils.render.text
import com.adm.utils.FormatCache
import com.adm.utils.toFixed
import com.engineerclient.hud.EngineerHudCache
import io.github.aeterna.FrameStats
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.network.chat.Component
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale

object Performance : Module(
    name = "Performance",
    category = Category.custom("Performance", 10, 230),
    description = "FPS, 1% low, 0.1% low, TPS, ping, clock and CPS HUDs, and a performance recorder.",
    key = null,
) {
    enum class Direction { HORIZONTAL, VERTICAL }

    private enum class LabelPosition(private val label: String) {
        RIGHT("Right"), LEFT("Left"), HIDDEN("Hidden");
        override fun toString() = label
    }

    private val nameColor by ColorSetting("Name Color", Color(50, 150, 220), desc = "The color of the stat information.")
    private val valueColor by ColorSetting("Value Color", Colors.WHITE, desc = "The color of the stat values.")
    private val direction by SelectorSetting("Direction", Direction.HORIZONTAL, "Direction the information is displayed.")
    private val showFPS by BooleanSetting("Show FPS", true, desc = "Shows the FPS in the HUD.")
    private val show1Low by BooleanSetting("Show 1% Low", true, desc = "Shows 1% low FPS (average of the slowest 1% of frames over the last 5 seconds).")
    private val show01Low by BooleanSetting("Show 0.1% Low", true, desc = "Shows 0.1% low FPS (average of the slowest 0.1% of frames over the last 5 seconds).")
    private val showTPS by BooleanSetting("Show TPS", true, desc = "Shows the TPS in the HUD.")
    private val colorTps by BooleanSetting("Color TPS", false, desc = "Colors the TPS green, yellow or red by how close it is to 20.")
    private val showPing by BooleanSetting("Show Ping", true, desc = "Shows the ping in the HUD.")
    private val colorPing by BooleanSetting("Color Ping", false, desc = "Colors the ping green, yellow or red by how high it is.")

    private val seconds by BooleanSetting("Show Seconds", false, desc = "Adds seconds to the clock.")
    private val twelveHour by BooleanSetting("12 Hour Clock", false, desc = "Shows the clock as 12-hour time with AM/PM.")
    private val clockColor by ColorSetting("Clock Color", Color(255, 134, 0, 1f), false, desc = "Colour of the clock.")
    private val cpsLabelPosition by SelectorSetting("CPS Label Position", LabelPosition.RIGHT, desc = "Where the CPS label goes.")
    private val cpsNumberColor by ColorSetting("CPS Number Color", Color(255, 255, 255, 1f), false, desc = "Colour of the click counts.")
    private val cpsSeparatorColor by ColorSetting("CPS Separator Color", Color(170, 170, 170, 1f), false, desc = "Colour of the separator.")
    private val cpsLabelColor by ColorSetting("CPS Label Color", Color(85, 255, 255, 1f), false, desc = "Colour of the CPS label.")

    private var record by BooleanSetting("Record Performance", false, desc = "Logs frame times and hitches to logs/perf.")
    private val sampleStacks by BooleanSetting("Sample Stacks", false, desc = "Also records where the game thread is, 100 times a second.").withDependency { record }
    private var switchedOn by BooleanSetting("Switched On", false, desc = "").hide()

    val recording get() = enabled && record
    val sampling get() = recording && sampleStacks

    fun enableMonitorByDefault() {
        if (switchedOn) return
        switchedOn = true
        record = true
        if (!enabled) toggle()
        ModuleManager.saveConfigurations()
    }

    private val clockFormat = DateTimeFormatter.ofPattern("HH:mm")
    private val clockFormatSeconds = DateTimeFormatter.ofPattern("HH:mm:ss")
    private val clockFormat12 = DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH)
    private val clockFormat12Seconds = DateTimeFormatter.ofPattern("h:mm:ss a", Locale.ENGLISH)

    private val leftClicks = ClickWindow()
    private val rightClicks = ClickWindow()

    private val hud by HUD("Performance HUD", "Shows performance information on the screen.", true) { example ->
        if (!showFPS && !show1Low && !show01Low && !showTPS && !showPing) return@HUD 0 to 0
        refreshPerfHud(example)
        val font = mc.font
        if (direction == Direction.VERTICAL) {
            val lineHeight = font.lineHeight
            var y = 1
            for (i in 0 until perfLineCount) {
                text(font, perfLines[i]!!, 1, y, -1)
                y += lineHeight
            }
        } else {
            text(font, perfLine, 1, 1, -1)
        }
        lastHudSize
    }.withStateHash { hudFingerprint("Performance HUD") }

    private val clockHud by HUD("Clock HUD", "The system time.", true, 10, 10, 1f) {
        refreshClock()
        text(mc.font, clockLine, 0, 0, clockColor.rgba)
        clockSize
    }.withStateHash { hudFingerprint("Clock HUD") }

    private val cpsHud by HUD("CPS HUD", "Left and right clicks in the last second.", true, 10, 22, 1f) {
        refreshCps()
        text(mc.font, cpsLine, 0, 0, -1)
        cpsSize
    }.withStateHash { hudFingerprint("CPS HUD") }

    init {
        SubscribeWhile.watch {
            PerfMonitor.on = recording
            FrameStats.trackingActive = enabled && (show1Low || show01Low)
        }
        on<LevelEvent.Load> {
            leftClicks.clear()
            rightClicks.clear()
            FrameStats.clear()
            sampledTpsTenths = 200
            sampledBucket = Long.MIN_VALUE
            perfRenderedBucket = Long.MIN_VALUE
            lastPerfFpBucket = Long.MIN_VALUE
            PerfMonitor.mark("world load")
        }
        ScreenEvents.AFTER_INIT.register { _, screen, _, _ -> PerfMonitor.mark("screen " + screen.javaClass.simpleName) }
    }

    override fun onDisable() {
        super.onDisable()
        FrameStats.trackingActive = false
        FrameStats.clear()
    }

    private val metricLabels = arrayOf("TPS: ", "FPS: ", "1%: ", "0.1%: ", "Ping: ")
    private val perfLines = arrayOfNulls<Component>(5)
    private var perfLineCount = 0
    private var perfLine: Component = Component.empty()
    private var perfTpsTenths = Int.MIN_VALUE
    private var perfFps = Int.MIN_VALUE
    private var perfLow1 = Int.MIN_VALUE
    private var perfLow01 = Int.MIN_VALUE
    private var perfPing = Int.MIN_VALUE
    private var perfMask = -1
    private var perfNameRgba = 0
    private var perfValueRgba = 0
    private var perfTpsRgba = 0
    private var perfPingRgba = 0
    private var perfVertical = false
    private var perfFont: Font? = null
    private var sampledBucket = Long.MIN_VALUE
    private var sampledTpsTenths = 200
    private var sampledFps = -1
    private var sampledLow1 = -1
    private var sampledLow01 = -1
    private var sampledPing = -1
    private var perfRenderedBucket = Long.MIN_VALUE

    // Strict 2 Hz aligned snapshot (every 10 ticks) so neighbor HUD redraws never leak live FPS/ping into the draw pass.
    private fun ensurePerfSampled(bucket: Long) {
        if (bucket == sampledBucket) return
        sampledBucket = bucket
        if (show1Low || show01Low) {
            FrameStats.trackingActive = true
            FrameStats.updateIfDue()
        }
        sampledTpsTenths = if (showTPS) Math.round(ServerUtils.averageTps * 10f).coerceIn(0, 200) else -1
        sampledFps = if (showFPS) mc.fps else -1
        sampledLow1 = if (show1Low) FrameStats.getLow1Fps() else -1
        sampledLow01 = if (show01Low) FrameStats.getLow01Fps() else -1
        sampledPing = if (showPing) ServerUtils.averagePing else -1
    }

    private fun tpsColor(tpsTenths: Int): Color = when {
        tpsTenths >= 190 -> Colors.MINECRAFT_GREEN
        tpsTenths >= 150 -> Colors.MINECRAFT_YELLOW
        else -> Colors.MINECRAFT_RED
    }

    private fun pingColor(ping: Int): Color = when {
        ping < 100 -> Colors.MINECRAFT_GREEN
        ping < 200 -> Colors.MINECRAFT_YELLOW
        else -> Colors.MINECRAFT_RED
    }

    private fun refreshPerfHud(example: Boolean = false) {
        val bucket = EngineerHudCache.tickToken() / 10L
        if (!example || perfRenderedBucket == Long.MIN_VALUE) {
            ensurePerfSampled(bucket)
        }
        val tpsTenths = sampledTpsTenths
        val fps = sampledFps
        val low1 = sampledLow1
        val low01 = sampledLow01
        val ping = sampledPing
        val mask = (if (showTPS) 1 else 0) or
            (if (showFPS) 2 else 0) or
            (if (show1Low) 4 else 0) or
            (if (show01Low) 8 else 0) or
            (if (showPing) 16 else 0)
        val nRgba = nameColor.rgba
        val vRgba = valueColor.rgba
        val tRgba = if (showTPS && colorTps) tpsColor(tpsTenths).rgba else vRgba
        val pRgba = if (showPing && colorPing) pingColor(ping).rgba else vRgba
        val vertical = direction == Direction.VERTICAL
        val font = mc.font
        if (bucket == perfRenderedBucket && tpsTenths == perfTpsTenths && fps == perfFps && low1 == perfLow1 && low01 == perfLow01 && ping == perfPing
            && mask == perfMask && nRgba == perfNameRgba && vRgba == perfValueRgba && tRgba == perfTpsRgba && pRgba == perfPingRgba
            && vertical == perfVertical && font === perfFont) {
            return
        }
        perfRenderedBucket = bucket
        perfTpsTenths = tpsTenths
        perfFps = fps
        perfLow1 = low1
        perfLow01 = low01
        perfPing = ping
        perfMask = mask
        perfNameRgba = nRgba
        perfValueRgba = vRgba
        perfTpsRgba = tRgba
        perfPingRgba = pRgba
        perfVertical = vertical
        perfFont = font

        val lineHeight = font.lineHeight
        if (vertical) {
            var count = 0
            var widest = 1
            for (i in 0..4) {
                val value = when (i) {
                    0 -> if (showTPS) tpsText(tpsTenths / 10.0) else continue
                    1 -> if (showFPS) fpsText(fps.toDouble()) else continue
                    2 -> if (show1Low) low1Text(low1.toDouble()) else continue
                    3 -> if (show01Low) low01Text(low01.toDouble()) else continue
                    else -> if (showPing) pingText(ping.toDouble()) else continue
                }
                val line = Component.empty()
                line.append(Component.literal(metricLabels[i]).withColor(nRgba))
                val valRgba = when (i) { 0 -> tRgba; 4 -> pRgba; else -> vRgba }
                line.append(Component.literal(value).withColor(valRgba))
                perfLines[count++] = line
                val w = font.width(line)
                if (w > widest) widest = w
            }
            perfLineCount = count
            hudSize(widest, 1 + count * lineHeight)
        } else {
            val line = Component.empty()
            for (i in 0..4) {
                val value = when (i) {
                    0 -> if (showTPS) tpsText(tpsTenths / 10.0) else continue
                    1 -> if (showFPS) fpsText(fps.toDouble()) else continue
                    2 -> if (show1Low) low1Text(low1.toDouble()) else continue
                    3 -> if (show01Low) low01Text(low01.toDouble()) else continue
                    else -> if (showPing) pingText(ping.toDouble()) else continue
                }
                line.append(Component.literal(metricLabels[i]).withColor(nRgba))
                val valRgba = when (i) { 0 -> tRgba; 4 -> pRgba; else -> vRgba }
                line.append(Component.literal(value).withColor(valRgba))
            }
            perfLine = line
            hudSize(1 + font.width(line), lineHeight)
        }
    }

    private val tpsText = FormatCache(1) { it.toFloat().toFixed(1) + " " }
    private val fpsText = FormatCache(1) { "${it.toInt()} " }
    private val low1Text = FormatCache(1) { "${it.toInt()} " }
    private val low01Text = FormatCache(1) { "${it.toInt()} " }
    private val pingText = FormatCache(1) { "${it.toInt()}ms " }

    private var lastHudSize = 0 to 0

    private fun hudSize(width: Int, height: Int): Pair<Int, Int> {
        val size = lastHudSize
        if (size.first != width || size.second != height) lastHudSize = width to height
        return lastHudSize
    }

    private var clockSecond = Long.MIN_VALUE
    private var clockWithSeconds = false
    private var clockTwelveHour = false
    private var clockLine = ""
    private var clockSize = 0 to 9

    private fun refreshClock() {
        val second = Math.floorDiv(System.currentTimeMillis(), 1000L)
        val withSeconds = seconds
        val twelve = twelveHour
        if (second == clockSecond && withSeconds == clockWithSeconds && twelve == clockTwelveHour) return
        clockSecond = second
        clockWithSeconds = withSeconds
        clockTwelveHour = twelve
        val format = if (twelve) (if (withSeconds) clockFormat12Seconds else clockFormat12) else if (withSeconds) clockFormatSeconds else clockFormat
        val line = LocalTime.now().format(format)
        if (line == clockLine) return
        clockLine = line
        clockSize = mc.font.width(line) to 9
    }

    private var cpsKey = Long.MIN_VALUE
    private val cpsColors = IntArray(3)
    private var cpsLine: Component = Component.empty()
    private var cpsSize = 0 to 9

    private fun refreshCps() {
        val now = System.currentTimeMillis()
        val left = leftClicks.count(now)
        val right = rightClicks.count(now)
        val label = cpsLabelColor.rgba
        val number = cpsNumberColor.rgba
        val separator = cpsSeparatorColor.rgba
        val position = cpsLabelPosition
        val key = left.toLong() shl 32 or (right.toLong() shl 2) or position.ordinal.toLong()
        val colors = cpsColors
        if (key == cpsKey && colors[0] == label && colors[1] == number && colors[2] == separator) return
        cpsKey = key
        colors[0] = label
        colors[1] = number
        colors[2] = separator
        val line = Component.empty()
        if (position == LabelPosition.LEFT) line.append(Component.literal("CPS ").withColor(label))
        line.append(Component.literal(left.toString()).withColor(number))
        line.append(Component.literal(" | ").withColor(separator))
        line.append(Component.literal(right.toString()).withColor(number))
        if (position == LabelPosition.RIGHT) line.append(Component.literal(" CPS").withColor(label))
        cpsLine = line
        cpsSize = mc.font.width(line) to 9
    }

    // Last-second click times, oldest first; trimmed per add (small even with HUD off).
    private class ClickWindow {
        private var times = LongArray(16)
        private var head = 0
        private var size = 0

        fun add(now: Long) {
            drop(now)
            if (size == times.size) {
                val grown = LongArray(size * 2)
                for (i in 0 until size) grown[i] = times[(head + i) % times.size]
                times = grown
                head = 0
            }
            times[(head + size) % times.size] = now
            size++
        }

        fun count(now: Long): Int {
            drop(now)
            return size
        }

        fun clear() {
            head = 0
            size = 0
        }

        private fun drop(now: Long) {
            while (size > 0 && now - times[head] > 1000) {
                head = (head + 1) % times.size
                size--
            }
        }
    }

    @JvmStatic
    fun addLeftClick() {
        if (enabled) leftClicks.add(System.currentTimeMillis())
    }

    @JvmStatic
    fun addRightClick() {
        if (enabled) rightClicks.add(System.currentTimeMillis())
    }

    private var lastPerfFpBucket = Long.MIN_VALUE
    private var lastPerfFpColors = 0L
    private var cachedPerfFp = 0L

    fun hudFingerprint(hudName: String): Long = when (hudName) {
        "Performance HUD" -> {
            val mask = (if (showTPS) 1 else 0) or
                (if (showFPS) 2 else 0) or
                (if (show1Low) 4 else 0) or
                (if (show01Low) 8 else 0) or
                (if (showPing) 16 else 0)
            // nothing shown: idle, no sampling
            if (mask == 0) return 0L
            val bucket = EngineerHudCache.tickToken() / 10L
            ensurePerfSampled(bucket)
            val nRgba = nameColor.rgba
            val vRgba = valueColor.rgba
            val tRgba = if (showTPS && colorTps) tpsColor(sampledTpsTenths).rgba else vRgba
            val pRgba = if (showPing && colorPing) pingColor(sampledPing).rgba else vRgba
            val cfgSig = ((nRgba.toLong() * 31L + vRgba) * 31L + tRgba) * 31L + pRgba + (direction.ordinal.toLong() shl 48) + (mask.toLong() shl 52)
            if (bucket == lastPerfFpBucket && cfgSig == lastPerfFpColors && cachedPerfFp != 0L) {
                cachedPerfFp
            } else {
                lastPerfFpBucket = bucket
                lastPerfFpColors = cfgSig
                var h = 0x517CC1B727220A95L
                h = mixFp(h, sampledTpsTenths)
                h = mixFp(h, sampledFps)
                h = mixFp(h, sampledLow1)
                h = mixFp(h, sampledLow01)
                h = mixFp(h, sampledPing)
                h = mixFp(h, mask)
                h = mixFp(h, nRgba)
                h = mixFp(h, vRgba)
                h = mixFp(h, tRgba)
                h = mixFp(h, pRgba)
                h = mixFp(h, direction.ordinal)
                cachedPerfFp = if (h == 0L) 1L else h
                cachedPerfFp
            }
        }
        "Clock HUD" -> {
            val bucket = Math.floorDiv(EngineerHudCache.wallMillis(), if (seconds) 1000L else 60_000L)
            var h = 0x6A09E667F3BCC909L
            h = mixFp(h, (bucket xor (bucket ushr 32)).toInt())
            h = mixFp(h, if (seconds) 1 else 0)
            h = mixFp(h, if (twelveHour) 1 else 0)
            h = mixFp(h, clockColor.rgba)
            h
        }
        "CPS HUD" -> {
            val now = EngineerHudCache.wallMillis()
            val left = leftClicks.count(now)
            val right = rightClicks.count(now)
            var h = 0x517CC1B727220A95L
            h = mixFp(h, left)
            h = mixFp(h, right)
            h = mixFp(h, cpsLabelPosition.ordinal)
            h = mixFp(h, cpsLabelColor.rgba)
            h = mixFp(h, cpsNumberColor.rgba)
            h = mixFp(h, cpsSeparatorColor.rgba)
            h
        }
        else -> 0L
    }

    private fun mixFp(h: Long, v: Int): Long = (h xor (v.toLong() and 0xFFFFFFFFL)) * 0x100000001B3L
}
