package com.engineerclient.adr

import adm.line.BlockBreak
import adm.line.Encoder
import adm.line.Line
import adm.line.Location
import adm.line.Log
import adm.line.LogPack
import adm.line.Rooms
import adm.line.SessBend
import adm.line.SessBstart
import adm.line.SessClock
import adm.line.SessDt
import adm.line.SessPing1
import adm.line.SessRtt
import adm.line.SessionLocation
import adm.line.YouAt
import com.google.gson.JsonParser
import net.minecraft.SharedConstants
import net.minecraft.server.Bootstrap
import net.minecraft.network.protocol.common.ClientboundPingPacket
import net.minecraft.network.protocol.ping.ClientboundPongResponsePacket
import org.junit.jupiter.api.io.TempDir
import org.tukaani.xz.XZInputStream
import java.io.ByteArrayInputStream
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LosslessLogTest {

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    @Test
    fun hypixelHostFilter() {
        val accepted = listOf(
            "hypixel.net",
            "mc.hypixel.net",
            "MC.HYPIXEL.NET:25565",
            "hypixel.io",
            "stuck.hypixel.net",
        )
        for (h in accepted) {
            assertTrue(Log.isHypixelHost(h), "expected Hypixel host to be accepted: $h")
        }

        val rejected = listOf(
            "alpha.hypixel.net",
            "sub.alpha.hypixel.net",
            "localhost",
            "127.0.0.1",
            "",
            null,
            "example.com",
        )
        for (h in rejected) {
            assertFalse(Log.isHypixelHost(h), "expected non-Hypixel host to be rejected: $h")
        }
    }

    @Test
    fun disabledEncoderNoOpsWithoutTouchingLog(@TempDir tempDir: Path) {
        SharedConstants.tryDetectVersion()
        Bootstrap.bootStrap()
        val prevEnabled = Encoder.enabled
        val prevLive = Encoder.live
        val prevDir = Log.dir
        val prevTap = Log.tap
        var tapped = 0
        try {
            Encoder.enabled = false
            Encoder.live = false
            Log.dir = tempDir
            Log.tap = { _, _ -> tapped++ }

            Encoder.hypixel(Location("mini99A", "SKYBLOCK", null, "dungeon", "Dungeon"))
            Encoder.told(ClientboundPingPacket(1))
            Encoder.sent(ClientboundPingPacket(2))
            Encoder.netty(ClientboundPongResponsePacket(1234L), 1250L)
            Encoder.frame()

            assertTrue(Log.awaitIdle(5_000L))
            assertEquals(0, tapped, "Log.tap should not be invoked when Encoder.enabled is false")
            val files = Files.list(tempDir).use { it.toList() }
            assertEquals(0, files.size, "No log files should be created when Encoder.enabled is false")
        } finally {
            Log.tap = prevTap
            Log.dir = prevDir
            Encoder.live = prevLive
            Encoder.enabled = prevEnabled
        }
    }

    @Test
    fun endToEndPackCompressAndRoundTrip(@TempDir tempDir: Path) {
        SharedConstants.tryDetectVersion()
        Bootstrap.bootStrap()
        val prevDir = Log.dir
        val prevPack = Log.packAndCompress
        val prevKeepRaw = Log.keepRaw
        val prevOnSaved = Log.onSaved
        val prevLive = Encoder.live
        val prevEnabled = Encoder.enabled
        val prevRooms = Rooms.on
        try {
            Log.dir = tempDir
            Log.packAndCompress = true
            Log.keepRaw = true
            Encoder.live = false
            Encoder.reset()

            var savedCallbackPath: Path? = null
            var savedCallbackRaw = -1L
            var savedCallbackPacked = -1L
            Log.onSaved = { p, raw, packed ->
                savedCallbackPath = p
                savedCallbackRaw = raw
                savedCallbackPacked = packed
            }

            val expected: List<Pair<Int, Line>> = listOf(
                0 to SessionLocation("mini42B", "SKYBLOCK", null, "dungeon", "Dungeon"),
                1 to YouAt(12.5, 69.0, -34.25, 1),
                2 to SessPing1,
                2 to SessBstart,
                2 to SessBend,
                3 to SessRtt(47),
                3 to SessDt(50_123),
                4 to SessClock(1_735_000_000_000L, 987_654_321L),
                5 to BlockBreak(10, 70, -20),
            )

            for ((tick, line) in expected) {
                Log.write(tick, line)
            }
            Log.end()
            assertTrue(Log.awaitIdle(10_000L), "ec-lossless-io worker did not finish in time")

            val files = Files.list(tempDir).use { it.toList() }
            val xzFiles = files.filter { it.fileName.toString().endsWith(".admp.xz") }
            val manifestFiles = files.filter { it.fileName.toString().endsWith(".manifest.json") }
            val partFiles = files.filter { it.fileName.toString().endsWith(".admlog.part") }

            assertEquals(1, xzFiles.size, "Expected 1 .admp.xz file, found: $files")
            assertEquals(1, manifestFiles.size, "Expected 1 .manifest.json file, found: $files")
            assertEquals(0, partFiles.size, "Expected .admlog.part to be deleted, found: $partFiles")

            val xzPath = xzFiles.single()
            val manifestPath = manifestFiles.single()
            val baseXz = xzPath.fileName.toString().removeSuffix(".admp.xz")
            val baseManifest = manifestPath.fileName.toString().removeSuffix(".manifest.json")
            assertEquals(baseXz, baseManifest)

            val xzBytes = Files.readAllBytes(xzPath)
            val packedBytes = XZInputStream(ByteArrayInputStream(xzBytes)).use { it.readBytes() }
            val rawBytes = LogPack.unpack(packedBytes)

            val manifest = JsonParser.parseString(Files.readString(manifestPath)).asJsonObject
            assertEquals("admp+xz4", manifest["compression"].asString)
            assertEquals(xzBytes.size.toLong(), manifest["packed_bytes"].asLong)
            assertEquals(rawBytes.size.toLong(), manifest["raw_bytes"].asLong)
            assertEquals(sha256Hex(xzBytes), manifest["sha256"].asString)
            assertEquals(sha256Hex(rawBytes), manifest["raw_sha256"].asString)

            assertEquals(xzPath, savedCallbackPath)
            assertEquals(rawBytes.size.toLong(), savedCallbackRaw)
            assertEquals(xzBytes.size.toLong(), savedCallbackPacked)

            val actual = ArrayList<Pair<Int, Line>>()
            Log.read(rawBytes) { tick, line -> actual += tick to line }

            assertEquals(expected.size, actual.size, "Line count mismatch: actual=$actual")
            for (i in expected.indices) {
                assertEquals(expected[i].first, actual[i].first, "Tick mismatch at line $i (${expected[i].second})")
                assertTrue(
                    expected[i].second.same(actual[i].second),
                    "Line mismatch at index $i: expected=${expected[i].second}, actual=${actual[i].second}",
                )
            }
        } finally {
            Log.end()
            Log.awaitIdle(5_000L)
            Log.dir = prevDir
            Log.packAndCompress = prevPack
            Log.keepRaw = prevKeepRaw
            Log.onSaved = prevOnSaved
            Encoder.live = prevLive
            Encoder.enabled = prevEnabled
            Rooms.on = prevRooms
        }
    }
}
