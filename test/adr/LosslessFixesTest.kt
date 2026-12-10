package com.engineerclient.adr

import adm.line.AsyncEncoder
import adm.line.ChatPlain
import adm.line.Encoder
import adm.line.Line
import adm.line.Location
import adm.line.Log
import adm.line.LogReader
import adm.line.LogPack
import adm.line.RawPacket
import adm.line.Rooms
import adm.line.SessionLocation
import adm.line.Values
import adm.line.YouAt
import com.google.gson.JsonParser
import net.minecraft.SharedConstants
import net.minecraft.client.multiplayer.ClientRegistryLayer
import net.minecraft.core.BlockPos
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.LastSeenMessages
import net.minecraft.network.protocol.common.ClientboundPingPacket
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket
import net.minecraft.network.protocol.game.ServerboundChatCommandPacket
import net.minecraft.network.protocol.game.ServerboundChatPacket
import net.minecraft.network.protocol.game.ServerboundEditBookPacket
import net.minecraft.network.protocol.game.ServerboundSignUpdatePacket
import net.minecraft.server.Bootstrap
import net.minecraft.world.level.block.entity.SignTextSlot
import org.junit.jupiter.api.io.TempDir
import org.objectweb.asm.ClassReader
import org.objectweb.asm.tree.ClassNode
import org.tukaani.xz.XZInputStream
import java.io.ByteArrayInputStream
import java.io.EOFException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.security.MessageDigest
import java.time.Instant
import java.util.BitSet
import java.util.Optional
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LosslessFixesTest {
    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun boot() {
        SharedConstants.tryDetectVersion()
        Bootstrap.bootStrap()
    }

    // Drives the sync encoder through one dungeon run and returns every line of the saved log.
    private fun record(dir: Path, body: () -> Unit): List<Line> {
        val prev = arrayOf<Any?>(Log.dir, Log.packAndCompress, Log.keepRaw, Log.readBackToCore, Encoder.live, Encoder.async,
            Encoder.enabled, Encoder.inDungeon, Values.registries, Encoder.hideChat, Rooms.on)
        try {
            Log.dir = dir
            Log.packAndCompress = true
            Log.keepRaw = true
            Log.readBackToCore = false
            Encoder.live = false
            Encoder.async = false
            Encoder.enabled = true
            Encoder.reset()
            Values.registries = ClientRegistryLayer.createRegistryAccess().compositeAccess()
            Encoder.hypixel(Location("mini55P", "SKYBLOCK", null, "dungeon", "Dungeon"))
            body()
            Encoder.hypixel(Location("hub1", "SKYBLOCK", "hub", "hub", "Hub"))
            assertTrue(Log.awaitIdle(10_000L))
            val xz = Files.list(dir).use { s -> s.filter { it.fileName.toString().endsWith(".admp.xz") }.toList() }.single()
            val raw = LogPack.unpack(XZInputStream(ByteArrayInputStream(Files.readAllBytes(xz))).use { it.readBytes() })
            val lines = ArrayList<Line>()
            Log.read(raw) { _, l -> lines += l }
            return lines
        } finally {
            Log.end()
            Log.awaitIdle(5_000L)
            Log.dir = prev[0] as Path?
            Log.packAndCompress = prev[1] as Boolean
            Log.keepRaw = prev[2] as Boolean
            Log.readBackToCore = prev[3] as Boolean
            Encoder.live = prev[4] as Boolean
            Encoder.async = prev[5] as Boolean
            Encoder.enabled = prev[6] as Boolean
            Encoder.inDungeon = prev[7] as Boolean
            Values.registries = prev[8] as net.minecraft.core.RegistryAccess?
            @Suppress("UNCHECKED_CAST")
            Encoder.hideChat = prev[9] as ((String) -> Boolean)?
            Rooms.on = prev[10] as Boolean
        }
    }

    private fun chat(s: String) = ClientboundSystemChatPacket(Component.literal(s), false)

    @Test
    fun privateChatAndPlayerInputNeverReachTheLog(@TempDir dir: Path) {
        boot()
        val mort = "[NPC] Mort: Here, I found this map when I first entered the dungeon."
        val lines = record(dir) {
            Encoder.hideChat = UploadPacker::losslessHides
            Encoder.told(chat("From [MVP+] Bob: secret one"))
            Encoder.told(chat("To Bob: secret two"))
            Encoder.told(chat("Party > [VIP] Al: secret three"))
            Encoder.told(chat("Guild > Cy: secret four"))
            Encoder.told(chat(mort))
            Encoder.sent(ServerboundChatPacket("secret five", Instant.EPOCH, 0L, Optional.empty(), LastSeenMessages.Update(0, BitSet(), 0)))
            Encoder.sent(ServerboundChatCommandPacket("msg bob secret six"))
            Encoder.sent(ServerboundSignUpdatePacket(BlockPos(1, 2, 3), listOf("secret", "", "", ""), SignTextSlot.FRONT))
            Encoder.sent(ServerboundEditBookPacket(0, listOf("secret page"), Optional.of("secret title")))
        }
        val texts = lines.filterIsInstance<ChatPlain>().map { it.text }
        assertEquals(listOf(mort), texts)
        assertTrue(lines.none { it is RawPacket && it.dir == 1 }, "outgoing chat, commands, signs and books must not be logged")
        assertTrue(lines.none { it is RawPacket && String(it.data, Charsets.UTF_8).contains("secret") })
    }

    @Test
    fun encoderFailureKeepsThePacketRaw(@TempDir dir: Path) {
        boot()
        val lines = record(dir) {
            Encoder.hideChat = { error("boom") }
            Encoder.told(chat("hello there"))
        }
        val raw = lines.filterIsInstance<RawPacket>().single { it.dir == 0 }
        val prevRegs = Values.registries
        val back = try {
            Values.registries = ClientRegistryLayer.createRegistryAccess().compositeAccess()
            Values.decodePacket(raw.dir, raw.data)
        } finally {
            Values.registries = prevRegs
        }
        assertEquals("hello there", (back as ClientboundSystemChatPacket).content().string)
    }

    @Test
    fun deadWorkerStopsProducingInsteadOfSpinning() {
        boot()
        val f = AsyncEncoder::class.java.getDeclaredField("dead").apply { isAccessible = true }
        val seen = AsyncEncoder::class.java.getDeclaredField("deadSeen").apply { isAccessible = true }
        val prevEnabled = Encoder.enabled
        val prevAsync = Encoder.async
        val prevLive = Encoder.live
        val prevIn = Encoder.inDungeon
        AsyncEncoder.requestWarmUp()
        assertTrue(AsyncEncoder.awaitIdle(10_000L))
        try {
            Encoder.live = false
            Encoder.async = true
            Encoder.enabled = true
            Encoder.inDungeon = true
            f.setBoolean(null, true)
            val t0 = System.nanoTime()
            repeat(100_000) { Encoder.told(ClientboundPingPacket(it)) }
            assertTrue(System.nanoTime() - t0 < 5_000_000_000L, "a full ring with no worker must not block the game thread")
            assertFalse(AsyncEncoder.awaitIdle(1_000L))
        } finally {
            f.setBoolean(null, false)
            seen.setBoolean(null, false)
            Encoder.inDungeon = prevIn
            Encoder.enabled = prevEnabled
            Encoder.async = prevAsync
            Encoder.live = prevLive
        }
        assertTrue(AsyncEncoder.awaitIdle(10_000L))
    }

    @Test
    fun closedGameLeavesRawLogThatNextLaunchPacks(@TempDir dir: Path) {
        boot()
        val prev = arrayOf<Any?>(Log.dir, Log.packAndCompress, Log.keepRaw, Encoder.live, Encoder.enabled, Rooms.on)
        try {
            Log.dir = dir
            Log.packAndCompress = true
            Log.keepRaw = true
            Encoder.live = false
            Encoder.enabled = true
            Rooms.on = true
            Log.write(0, SessionLocation("mini18X", "SKYBLOCK", null, "dungeon", "Dungeon"))
            Log.write(1, YouAt(1.0, 70.0, 2.0, 1))
            Log.end(pack = false)
            assertTrue(Log.awaitIdle(10_000L))
        } finally {
            Log.dir = prev[0] as Path?
            Log.packAndCompress = prev[1] as Boolean
            Log.keepRaw = prev[2] as Boolean
            Encoder.live = prev[3] as Boolean
            Encoder.enabled = prev[4] as Boolean
            Rooms.on = prev[5] as Boolean
        }
        fun names() = Files.list(dir).use { s -> s.map { it.fileName.toString() }.toList() }.sorted()
        val admlog = Files.list(dir).use { s -> s.filter { it.fileName.toString().endsWith(".admlog") }.toList() }.single()
        val base = admlog.fileName.toString().removeSuffix(".admlog")
        val raw = Files.readAllBytes(admlog)
        val m0 = JsonParser.parseString(Files.readString(dir.resolve("$base.manifest.json"))).asJsonObject
        assertTrue(m0["compression"].isJsonNull)
        assertEquals(sha256Hex(raw), m0["raw_sha256"].asString)

        // a crash leaves a .part from an older launch; the live one of this launch stays
        val crashed = dir.resolve("2020-01-01_00-00-00_mini1.admlog.part")
        Files.write(crashed, raw)
        Files.setLastModifiedTime(crashed, FileTime.fromMillis(1_000L))
        val old = System.currentTimeMillis() - 60_000L
        Files.setLastModifiedTime(admlog, FileTime.fromMillis(old))
        Files.setLastModifiedTime(dir.resolve("$base.manifest.json"), FileTime.fromMillis(old))
        val live = dir.resolve("live.admlog.part")
        Files.write(live, raw)

        assertEquals(2, Log.salvage(dir, System.currentTimeMillis() - 1_000L))
        assertEquals(listOf("$base.admp.xz", "$base.manifest.json", "2020-01-01_00-00-00_mini1.admlog", "live.admlog.part").sorted(), names())
        val xz = Files.readAllBytes(dir.resolve("$base.admp.xz"))
        val m = JsonParser.parseString(Files.readString(dir.resolve("$base.manifest.json"))).asJsonObject
        assertEquals("admp+xz4", m["compression"].asString)
        assertEquals(sha256Hex(xz), m["sha256"].asString)
        assertEquals(xz.size.toLong(), m["packed_bytes"].asLong)
        val unpacked = LogPack.unpack(XZInputStream(ByteArrayInputStream(xz)).use { it.readBytes() })
        assertTrue(raw.contentEquals(unpacked))
    }

    @Test
    fun sizeCapDropsOldestRunsWhole(@TempDir dir: Path) {
        val now = 1_800_000_000_000L
        fun run(base: String, ageMs: Long, size: Int) {
            for (ext in listOf(".admp.xz", ".manifest.json")) {
                val p = dir.resolve(base + ext)
                Files.write(p, ByteArray(size))
                Files.setLastModifiedTime(p, FileTime.fromMillis(now - ageMs))
            }
        }
        run("a", 3_000L, 100)
        run("b", 2_000L, 100)
        run("c", 1_000L, 100)
        assertEquals(2, LosslessUploader.pruneOldLogs(dir, now, maxBytes = 450L))
        assertFalse(Files.exists(dir.resolve("a.admp.xz")))
        assertFalse(Files.exists(dir.resolve("a.manifest.json")))
        assertTrue(Files.exists(dir.resolve("b.admp.xz")))
        assertTrue(Files.exists(dir.resolve("c.manifest.json")))
    }

    @Test
    fun catchUpOnlySignsRunsThisAccountPlayed() {
        val m = JsonParser.parseString("""{"party_roster":[{"uuid":null,"username":"Alpha","dungeon_class":"Mage","class_level":null},{"username":"Beta"}]}""").asJsonObject
        assertTrue(LosslessUploader.playedBy(m, "alpha"))
        assertTrue(LosslessUploader.playedBy(m, "Beta"))
        assertFalse(LosslessUploader.playedBy(m, "Gamma"))
        assertFalse(LosslessUploader.playedBy(JsonParser.parseString("{}").asJsonObject, "Alpha"))
    }

    @Test
    fun readerRejectsLengthsPastTheEnd() {
        val big = byteArrayOf(0xff.toByte(), 0xff.toByte(), 0xff.toByte(), 0xff.toByte(), 0x07, 1, 2, 3)
        for (read in listOf<(LogReader) -> Any?>({ it.bytes() }, { it.uints() }, { it.blob() }, { it.frames() }, { it.str() })) {
            val r = LogReader().apply { of(big, big.size) }
            assertFailsWith<EOFException> { read(r) }
        }
        val neg = byteArrayOf(0xff.toByte(), 0xff.toByte(), 0xff.toByte(), 0xff.toByte(), 0x0f)
        assertFailsWith<EOFException> { LogReader().apply { of(neg, neg.size) }.blob() }
    }

    @Test
    fun losslessSendHookTargetsSendPacket() {
        val c = ClassNode().also {
            val bytes = javaClass.classLoader.getResourceAsStream("net/minecraft/network/Connection.class")!!.readBytes()
            ClassReader(bytes).accept(it, ClassReader.SKIP_CODE)
        }
        assertTrue(c.methods.any { it.name == "sendPacket" && it.desc == "(Lnet/minecraft/network/protocol/Packet;Lio/netty/channel/ChannelFutureListener;Z)V" })
    }
}
