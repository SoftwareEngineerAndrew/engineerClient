package com.engineerclient.adr

import adm.line.AsyncEncoder
import adm.line.BlockBreak
import adm.line.ChunkForget
import adm.line.Encoder
import adm.line.EntUuid
import adm.line.EntUuids
import adm.line.Line
import adm.line.Location
import adm.line.Log
import adm.line.LogPack
import adm.line.MenuSlot
import adm.line.Rooms
import adm.line.SessBend
import adm.line.SessBstart
import adm.line.SessClock
import adm.line.SessDt
import adm.line.SessPing1
import adm.line.SessPong
import adm.line.SessPong1
import adm.line.SessRtt
import adm.line.SessionLocation
import adm.line.SoundSeed
import adm.line.SoundSeedCodec
import adm.line.UuidCodec
import adm.line.Values
import adm.line.YouAt
import adm.line.YouMove
import adm.line.YouRot
import com.google.gson.JsonParser
import net.minecraft.SharedConstants
import net.minecraft.client.multiplayer.ClientRegistryLayer
import net.minecraft.server.Bootstrap
import net.minecraft.network.protocol.common.ClientboundPingPacket
import net.minecraft.network.protocol.game.ClientboundBundlePacket
import net.minecraft.network.protocol.game.ClientboundContainerSetSlotPacket
import net.minecraft.network.protocol.game.ServerboundClientTickEndPacket
import net.minecraft.network.protocol.ping.ClientboundPongResponsePacket
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items as McItems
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
            "www.hypixel.fast",
        )
        for (h in accepted) {
            assertTrue(Log.isHypixelHost(h), "expected remote host to be accepted: $h")
        }

        val rejected = listOf(
            "alpha.hypixel.net",
            "sub.alpha.hypixel.net",
            "localhost",
            "127.0.0.1",
            "[::1]:25565",
            "",
            null,
        )
        for (h in rejected) {
            assertFalse(Log.isHypixelHost(h), "expected local/alpha host to be rejected: $h")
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
        net.minecraft.core.registries.BuiltInRegistries.DATA_COMPONENT_INITIALIZERS
            .build(net.minecraft.data.registries.VanillaRegistries.createWorldLookup())
            .forEach { it.apply() }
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

    @Test
    fun asyncEncoderSnapshotsMutableItemsAndRoundTrips(@TempDir tempDir: Path) {
        SharedConstants.tryDetectVersion()
        Bootstrap.bootStrap()
        net.minecraft.core.registries.BuiltInRegistries.DATA_COMPONENT_INITIALIZERS
            .build(net.minecraft.data.registries.VanillaRegistries.createWorldLookup())
            .forEach { it.apply() }
        val prevDir = Log.dir
        val prevPack = Log.packAndCompress
        val prevKeepRaw = Log.keepRaw
        val prevReadBack = Log.readBackToCore
        val prevLive = Encoder.live
        val prevAsync = Encoder.async
        val prevEnabled = Encoder.enabled
        val prevInDungeon = Encoder.inDungeon
        val prevRegs = Values.registries
        try {
            Log.dir = tempDir
            Log.packAndCompress = true
            Log.keepRaw = true
            Log.readBackToCore = false
            Encoder.live = false
            Encoder.async = true
            Encoder.enabled = true
            Encoder.inDungeon = false
            val reg = ClientRegistryLayer.createRegistryAccess().compositeAccess()
            AsyncEncoder.enqueueEnv(AsyncEncoder.EnvSnapshot(reg, "hypixel.net", 1, null, null, null))

            // Outside dungeon: non-session packets must be fast-skipped.
            assertFalse(AsyncEncoder.needsPreDungeon(ClientboundPingPacket(99)))

            // Enter dungeon and send bundle + mutable ItemStack slot update + tick end.
            Encoder.hypixel(Location("mini77Q", "SKYBLOCK", null, "dungeon", "Dungeon"))
            assertTrue(Encoder.inDungeon)

            val mutableStack = ItemStack(McItems.DIAMOND_SWORD, 3)
            val slotPkt = ClientboundContainerSetSlotPacket(0, 1, 36, mutableStack)
            val bundle = ClientboundBundlePacket(listOf<net.minecraft.network.protocol.Packet<in net.minecraft.network.protocol.game.ClientGamePacketListener>>(ClientboundPingPacket(10), slotPkt))
            Encoder.told(bundle)
            // Mutate original stack immediately on game thread right after enqueueing:
            mutableStack.count = 64

            Encoder.netty(ClientboundPongResponsePacket(1000L), 1042L)
            Encoder.sent(ServerboundClientTickEndPacket.INSTANCE)
            Encoder.hypixel(Location("hub1", "SKYBLOCK", "hub", "hub", "Hub"))
            assertFalse(Encoder.inDungeon)

            assertTrue(AsyncEncoder.awaitIdle(10_000L), "ec-lossless-enc did not drain in time")
            assertTrue(Log.awaitIdle(10_000L), "ec-lossless-io did not finish in time")

            val xzPath = Files.list(tempDir).use { s -> s.filter { it.fileName.toString().endsWith(".admp.xz") }.toList() }.single()
            val packed = XZInputStream(ByteArrayInputStream(Files.readAllBytes(xzPath))).use { it.readBytes() }
            val raw = LogPack.unpack(packed)

            val lines = ArrayList<Line>()
            Log.read(raw) { _, l -> lines += l }

            assertTrue(lines.any { it is SessionLocation && it.server == "mini77Q" })
            assertTrue(lines.any { it is SessBstart })
            assertTrue(lines.any { it is SessBend })
            assertTrue(lines.any { it is adm.line.SessPing })
            assertTrue(lines.any { it is SessRtt && it.ms == 42 })
            assertTrue(lines.any { it is SessDt })
            val slotLine = lines.filterIsInstance<MenuSlot>().single()
            assertEquals(3, slotLine.item.count, "Async snapshot must preserve count=3 before game-thread mutation to 64")
        } finally {
            Encoder.inDungeon = false
            AsyncEncoder.enqueueEndRun()
            AsyncEncoder.awaitIdle(5_000L)
            Log.awaitIdle(5_000L)
            Log.dir = prevDir
            Log.packAndCompress = prevPack
            Log.keepRaw = prevKeepRaw
            Log.readBackToCore = prevReadBack
            Encoder.live = prevLive
            Encoder.async = prevAsync
            Encoder.enabled = prevEnabled
            Encoder.inDungeon = prevInDungeon
            Values.registries = prevRegs
        }
    }

    @Test
    fun prunesLogsOlderThan30DaysAndStaleParts(@TempDir tempDir: Path) {
        val now = 1_800_000_000_000L
        val dayMs = 86_400_000L
        fun touch(name: String, ageMs: Long): Path {
            val p = tempDir.resolve(name)
            Files.writeString(p, "x")
            Files.setLastModifiedTime(p, java.nio.file.attribute.FileTime.fromMillis(now - ageMs))
            return p
        }

        val oldXz = touch("old.admp.xz", 31 * dayMs)
        val oldManifest = touch("old.manifest.json", 31 * dayMs)
        val oldRaw = touch("old.admlog", 31 * dayMs)
        val stalePart = touch("crashed.admlog.part", 2 * dayMs)
        val staleTmp = touch("crashed.admp.xz.tmp", 2 * dayMs)

        val recentXz = touch("recent.admp.xz", 29 * dayMs)
        val recentManifest = touch("recent.manifest.json", 29 * dayMs)
        val livePart = touch("live.admlog.part", 60_000L)
        val unrelated = touch("notes.txt", 90 * dayMs)

        val deleted = LosslessUploader.pruneOldLogs(tempDir, now)
        assertEquals(4, deleted)

        assertFalse(Files.exists(oldXz))
        assertFalse(Files.exists(oldManifest))
        assertFalse(Files.exists(oldRaw))
        assertFalse(Files.exists(staleTmp))

        assertTrue(Files.exists(recentXz))
        assertTrue(Files.exists(recentManifest))
        assertTrue(Files.exists(livePart))
        // a .part is the next launch's to salvage (Log.salvage), never pruned
        assertTrue(Files.exists(stalePart))
        assertTrue(Files.exists(unrelated))
    }

    @Test
    fun uuidCodecAndEntUuidRoundTrip(@TempDir tempDir: Path) {
        SharedConstants.tryDetectVersion()
        Bootstrap.bootStrap()
        // Synthetic Hypixel 1.8 java.util.Random UUID stream: LCG seeds + k>0 jumps + genuine v4 UUIDs + unsorted eids.
        val mask48 = (1L shl 48) - 1L
        val uniq = 1181783497276652981L
        val n = 200
        val eids = IntArray(n)
        val raw = ByteArray(n * 16)
        var u = 8682522807148012L and mask48
        var t = 0x94bd1fb90000L and mask48
        var eid = 100_000
        val rng = java.util.Random(42L)
        for (i in 0 until n) {
            if (i % 25 == 7) {
                // Non-LCG UUID v4 fallback
                val v4 = java.util.UUID.randomUUID()
                eids[i] = ++eid
                var msb = v4.mostSignificantBits
                var lsb = v4.leastSignificantBits
                for (b in 0..7) raw[i * 16 + b] = (msb ushr (56 - b * 8)).toByte()
                for (b in 0..7) raw[i * 16 + 8 + b] = (lsb ushr (56 - b * 8)).toByte()
                continue
            }
            val stepEid = if (i % 19 == 0) 3 else 1
            val extraK = if (i == 60) 17 else if (i == 120) 250 else 0
            eid += stepEid
            for (s in 0 until stepEid + extraK) u = (u * uniq) and mask48
            t = (t + 25_000L + (rng.nextInt(40_000).toLong()) + if (extraK > 0) 50_000_000L else 0L) and mask48
            val seed48 = (u xor t) and mask48
            eids[i] = eid
            UuidCodec.uuidOfSeed(seed48, raw, i * 16)
            val msb = java.nio.ByteBuffer.wrap(raw, i * 16, 8).long
            val lsb = java.nio.ByteBuffer.wrap(raw, i * 16 + 8, 8).long
            assertEquals(seed48, UuidCodec.seedOfUuid(msb, lsb), "seedOfUuid mismatch at $i")
        }
        // Shuffle row order to verify eid-sorted codec preserves original row order exactly.
        val perm = (0 until n).shuffled(java.util.Random(7L))
        val shufEids = IntArray(n) { eids[perm[it]] }
        val shufRaw = ByteArray(n * 16)
        for (i in 0 until n) System.arraycopy(raw, perm[i] * 16, shufRaw, i * 16, 16)

        val encoded = UuidCodec.encode(shufEids, shufRaw, shufRaw.size)
        assertTrue(encoded.size < shufRaw.size / 2, "Expected >2x compression on LCG UUIDs, got ${encoded.size} vs ${shufRaw.size}")
        val decoded = UuidCodec.decode(shufEids, encoded, 0, encoded.size)
        assertTrue(shufRaw.contentEquals(decoded), "UuidCodec round-trip mismatch")

        // Also test full ADML v16 LogPack round-trip with EntUuid lines.
        val prevDir = Log.dir
        val prevPack = Log.packAndCompress
        val prevKeepRaw = Log.keepRaw
        val prevLive = Encoder.live
        val prevEnabled = Encoder.enabled
        val prevRooms = Rooms.on
        try {
            Log.dir = tempDir
            Log.packAndCompress = true
            Log.keepRaw = true
            Encoder.live = false
            Encoder.enabled = true
            Rooms.on = true
            Log.write(0, SessionLocation("mini16V", "SKYBLOCK", null, "dungeon", "Dungeon"))
            for (i in 0 until n) {
                val bb = java.nio.ByteBuffer.wrap(shufRaw, i * 16, 16)
                EntUuids.record(shufEids[i], java.util.UUID(bb.long, bb.long))
            }
            // Duplicate record of first entity must be deduplicated cleanly.
            val bb0 = java.nio.ByteBuffer.wrap(shufRaw, 0, 16)
            EntUuids.record(shufEids[0], java.util.UUID(bb0.long, bb0.long))
            Log.write(1, YouAt(1.0, 70.0, 2.0, 1))
            Log.end()
            assertTrue(Log.awaitIdle(10_000L))

            val xzPath = Files.list(tempDir).use { s -> s.filter { it.fileName.toString().endsWith(".admp.xz") }.toList() }.single()
            val manifestPath = Files.list(tempDir).use { s -> s.filter { it.fileName.toString().endsWith(".manifest.json") }.toList() }.single()
            val manifest = JsonParser.parseString(Files.readString(manifestPath)).asJsonObject
            assertEquals(17, manifest["format_version"].asInt)

            val packed = XZInputStream(ByteArrayInputStream(Files.readAllBytes(xzPath))).use { it.readBytes() }
            val unpacked = LogPack.unpack(packed)
            val gotUuids = ArrayList<EntUuid>()
            Log.read(unpacked) { _, l -> if (l is EntUuid) gotUuids += l }
            assertEquals(n, gotUuids.size)
            for (i in 0 until n) {
                val bb = java.nio.ByteBuffer.wrap(shufRaw, i * 16, 16)
                assertEquals(shufEids[i], gotUuids[i].id)
                assertEquals(java.util.UUID(bb.long, bb.long), gotUuids[i].uuid)
            }
        } finally {
            Log.end()
            Log.awaitIdle(5_000L)
            Log.dir = prevDir
            Log.packAndCompress = prevPack
            Log.keepRaw = prevKeepRaw
            Encoder.live = prevLive
            Encoder.enabled = prevEnabled
            Rooms.on = prevRooms
        }
    }

    @Test
    fun soundSeedCodecAndV17LinesRoundTrip(@TempDir tempDir: Path) {
        SharedConstants.tryDetectVersion()
        Bootstrap.bootStrap()
        // Synthetic 2-thread JDK 17+ ThreadLocalRandom sound seed stream + reset + LogPack round-trip.
        val goldenGamma = -7046029254386353131L
        val tidA = 54
        val tidB = 127
        val gammaA = goldenGamma + 2L * tidA
        val gammaB = goldenGamma + 2L * tidB
        var stA = 0x1234_5678_9abc_def0L
        var stB = -0x0fed_cba9_8765_4321L
        val seeds = LongArray(120)
        for (i in seeds.indices) {
            when {
                i == 70 -> {
                    // Sudden reset to an unrelated stream
                    stA = 0x7777_6666_5555_4444L
                    seeds[i] = SoundSeedCodec.mix64(stA)
                }
                i % 7 == 3 -> {
                    stB += gammaB * (1L + (i % 5))
                    seeds[i] = SoundSeedCodec.mix64(stB)
                }
                else -> {
                    stA += gammaA * (1L + (i % 11))
                    seeds[i] = SoundSeedCodec.mix64(stA)
                }
            }
            assertEquals(if (i % 7 == 3) stB else stA, SoundSeedCodec.unmix64(seeds[i]))
        }

        val prevDir = Log.dir
        val prevPack = Log.packAndCompress
        val prevKeepRaw = Log.keepRaw
        val prevLive = Encoder.live
        val prevEnabled = Encoder.enabled
        val prevRooms = Rooms.on
        try {
            Log.dir = tempDir
            Log.packAndCompress = true
            Log.keepRaw = true
            Encoder.live = false
            Encoder.enabled = true
            Rooms.on = true
            Log.write(0, SessionLocation("mini17V", "SKYBLOCK", null, "dungeon", "Dungeon"))
            for (s in seeds) Log.write(1, SoundSeed(s))
            Log.write(1, ChunkForget(3, -2))
            Log.write(1, SessPong1)
            Log.write(1, SessPong(-4))
            Log.write(2, YouMove(3))
            Log.write(2, YouRot(123.5f, -12.25f))
            Log.end()
            assertTrue(Log.awaitIdle(10_000L))

            val xzPath = Files.list(tempDir).use { s -> s.filter { it.fileName.toString().endsWith(".admp.xz") }.toList() }.single()
            val packed = XZInputStream(ByteArrayInputStream(Files.readAllBytes(xzPath))).use { it.readBytes() }
            val unpacked = LogPack.unpack(packed)
            val lines = ArrayList<Line>()
            Log.read(unpacked) { _, l -> lines += l }

            val gotSeeds = lines.filterIsInstance<SoundSeed>()
            assertEquals(seeds.size, gotSeeds.size)
            for (i in seeds.indices) assertEquals(seeds[i], gotSeeds[i].seed, "SoundSeed mismatch at $i")
            assertTrue(ChunkForget(3, -2).same(lines.filterIsInstance<ChunkForget>().single()))
            assertEquals(1, lines.filterIsInstance<SessPong1>().size)
            assertTrue(SessPong(-4).same(lines.filterIsInstance<SessPong>().single()))
            assertTrue(YouMove(3).same(lines.filterIsInstance<YouMove>().single()))
            assertTrue(YouRot(123.5f, -12.25f).same(lines.filterIsInstance<YouRot>().single()))
        } finally {
            Log.end()
            Log.awaitIdle(5_000L)
            Log.dir = prevDir
            Log.packAndCompress = prevPack
            Log.keepRaw = prevKeepRaw
            Encoder.live = prevLive
            Encoder.enabled = prevEnabled
            Rooms.on = prevRooms
        }
    }
}
