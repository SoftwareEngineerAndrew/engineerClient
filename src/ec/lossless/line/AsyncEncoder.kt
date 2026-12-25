package adm.line

import com.mojang.datafixers.util.Pair
import net.minecraft.core.RegistryAccess
import net.minecraft.network.protocol.Packet
import net.minecraft.network.protocol.common.ClientboundDisconnectPacket
import net.minecraft.network.protocol.common.ClientboundPingPacket
import net.minecraft.network.protocol.game.*
import net.minecraft.network.syncher.SynchedEntityData
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.item.ItemStack
import org.slf4j.LoggerFactory
import java.lang.invoke.VarHandle
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.LockSupport

// Single-producer (MC game thread), single-consumer (ec-lossless-enc MIN_PRIORITY daemon) lock-free ring buffer.
// Moves all packet encoding, room/block verification, entity delta-encoding, and log serialization off the game thread
// with zero per-packet wrapper allocations, zero locks, and coalesced wakeups.
object AsyncEncoder {
    private val LOGGER = LoggerFactory.getLogger("ec-lossless-enc")

    // 32,768 slots (power of 2): absorbs massive warp-in/tab/chunk bursts without blocking.
    private const val CAP = 1 shl 15
    private const val MASK = (CAP - 1).toLong()
    // backstop for writes that don't wake the worker (fewer than 512 buffered, no tick end)
    private const val PARK_NS = 50_000_000L

    private const val K_TOLD: Byte = 0
    private const val K_SENT: Byte = 1
    private const val K_EYE: Byte = 2
    private const val K_FACTOR: Byte = 3
    private const val K_HYPIXEL: Byte = 4
    private const val K_PONG: Byte = 5
    private const val K_ENV: Byte = 6
    private const val K_END_RUN: Byte = 7
    private const val K_FENCE: Byte = 8
    private const val K_WARMUP: Byte = 9

    private val kinds = ByteArray(CAP)
    private val objs = arrayOfNulls<Any>(CAP)
    private val longs = LongArray(CAP)
    private val ints1 = IntArray(CAP)
    private val ints2 = IntArray(CAP)

    // Producer-owned head & consumer-owned tail. Separate AtomicLong instances avoid false sharing on hot paths.
    private val head = AtomicLong(0L)
    private val tail = AtomicLong(0L)
    private var tailCache = 0L

    @Volatile
    private var parked = false
    @Volatile
    private var workerThread: Thread? = null
    // worker gone: nothing drains the ring, so producing stops for the session
    @Volatile
    var dead = false
        private set
    private var deadSeen = false
    private val workerStarted = AtomicBoolean(false)
    private val warmedUp = AtomicBoolean(false)

    // Timestamp captured on the game thread for the current worker-side packet; used by Encoder.clockUs.
    internal var currentTsUs: Long = 0L
    // wall clock read with currentTsUs, so sess.clock pairs two readings of one instant
    internal var currentWallMs: Long = 0L

    class EnvSnapshot(
        val registries: RegistryAccess?,
        val serverIp: String?,
        val playerId: Int,
        val playerUuid: UUID?,
        val playerName: String?,
        val enabledSettings: Map<String, Map<String, Any>>?,
    )

    private fun ensureWorker() {
        if (workerStarted.compareAndSet(false, true)) {
            val t = Thread(::workerLoop, "ec-lossless-enc").apply {
                isDaemon = true
                priority = Thread.MIN_PRIORITY
            }
            workerThread = t
            t.start()
        }
    }

    fun requestWarmUp() {
        if (warmedUp.compareAndSet(false, true)) {
            ensureWorker()
            offer(K_WARMUP, null, 0L, 0, 0, wakeNow = true)
        }
    }

    // Fast pre-dungeon filter: outside a dungeon, only session/identity packets matter.
    fun needsPreDungeon(p: Packet<*>): Boolean = when (p) {
        is ClientboundLoginPacket,
        is ClientboundRespawnPacket,
        is ClientboundDisconnectPacket -> true
        is ClientboundPlayerInfoUpdatePacket -> p.actions().contains(ClientboundPlayerInfoUpdatePacket.Action.ADD_PLAYER)
        else -> false
    }

    // Only packet types that emit sess.ts / sess.dt capture System.nanoTime() on the game thread.
    private fun needsClientboundTs(p: Packet<*>): Boolean =
        p is ClientboundPingPacket || p is ClientboundBundlePacket || (p is ClientboundSystemChatPacket && p.overlay())

    private fun needsServerboundTs(p: Packet<*>): Boolean =
        p is ServerboundClientTickEndPacket || p is ServerboundContainerClickPacket || p is ServerboundUseItemPacket

    fun enqueueTold(p: Packet<*>) {
        if (dead) return
        val snap = snapshotClientbound(p)
        if (needsClientboundTs(p)) offerTimed(K_TOLD, snap, wakeNow = false) else offer(K_TOLD, snap, -1L, 0, 0, wakeNow = false)
    }

    fun enqueueSent(p: Packet<*>) {
        val tickEnd = p is ServerboundClientTickEndPacket
        if (needsServerboundTs(p)) offerTimed(K_SENT, p, wakeNow = tickEnd) else offer(K_SENT, p, -1L, 0, 0, wakeNow = tickEnd)
    }

    private fun offerTimed(kind: Byte, obj: Any?, wakeNow: Boolean) {
        val us = System.nanoTime() / 1000L
        val ms = System.currentTimeMillis()
        offer(kind, obj, us, (ms ushr 32).toInt(), ms.toInt(), wakeNow)
    }

    fun enqueueEye(ns: Long, yaw: Float, pitch: Float) {
        offer(K_EYE, null, ns, yaw.toRawBits(), pitch.toRawBits(), wakeNow = false)
    }

    fun enqueueFactor(factor: Double) {
        offer(K_FACTOR, null, factor.toRawBits(), 0, 0, wakeNow = false)
    }

    fun enqueueHypixel(e: Event) {
        offerTimed(K_HYPIXEL, e, wakeNow = true)
    }

    fun enqueuePong(rttMs: Int) {
        offer(K_PONG, null, rttMs.toLong(), 0, 0, wakeNow = false)
    }

    fun enqueueEnv(env: EnvSnapshot) {
        offer(K_ENV, env, 0L, 0, 0, wakeNow = true)
    }

    // pack = false: close the run as a raw .admlog and leave packing to the next launch (game closing)
    fun enqueueEndRun(pack: Boolean = true) {
        if (!workerStarted.get()) return
        offer(K_END_RUN, null, if (pack) 1L else 0L, 0, 0, wakeNow = true)
    }

    fun awaitIdle(timeoutMs: Long = 10_000L): Boolean {
        if (!workerStarted.get()) return true
        if (dead) return false
        val latch = CountDownLatch(1)
        if (!offer(K_FENCE, latch, 0L, 0, 0, wakeNow = true)) return false
        return latch.await(timeoutMs, TimeUnit.MILLISECONDS)
    }

    private fun offer(kind: Byte, obj: Any?, l: Long, i1: Int, i2: Int, wakeNow: Boolean): Boolean {
        if (dead) return stopProducing()
        ensureWorker()
        val h = head.getPlain()
        var buffered = h - tailCache
        if (buffered >= CAP - 1L) {
            tailCache = tail.getAcquire()
            buffered = h - tailCache
            if (buffered >= CAP - 1L) {
                unparkWorker()
                var spins = 0
                while (h - tailCache >= CAP - 1L) {
                    if (dead || workerThread?.isAlive == false) return stopProducing()
                    if (++spins < 64) Thread.onSpinWait() else LockSupport.parkNanos(50_000L)
                    tailCache = tail.getAcquire()
                }
            }
        }
        val idx = (h and MASK).toInt()
        kinds[idx] = kind
        objs[idx] = obj
        longs[idx] = l
        ints1[idx] = i1
        ints2[idx] = i2
        head.setRelease(h + 1L)
        if (wakeNow || buffered >= 512L) {
            // StoreLoad: the worker sets parked then rereads head, so one of the two sides sees the other
            VarHandle.fullFence()
            if (parked) unparkWorker()
        }
        return true
    }

    private fun stopProducing(): Boolean {
        dead = true
        if (!deadSeen) {
            deadSeen = true
            LOGGER.error("Lossless encoder thread stopped; lossless logging is off until the game restarts")
            java.util.Arrays.fill(objs, null)
        }
        return false
    }

    private fun unparkWorker() {
        parked = false
        workerThread?.let { LockSupport.unpark(it) }
    }

    // Shallow-copy mutable ItemStack references on the few clientbound packets whose ItemStacks MC stores and may
    // later mutate on the game thread. Every other packet type is immutable and returns p with zero allocation.
    @Suppress("UNCHECKED_CAST")
    private fun snapshotClientbound(p: Packet<*>): Packet<*> = when (p) {
        is ClientboundContainerSetSlotPacket -> {
            val st = p.item
            if (st.isEmpty) p else ClientboundContainerSetSlotPacket(p.containerId, p.stateId, p.slot, st.copy())
        }
        is ClientboundContainerSetContentPacket -> {
            val src = p.items()
            val copy = ArrayList<ItemStack>(src.size)
            for (i in 0 until src.size) {
                val st = src[i]
                copy.add(if (st.isEmpty) ItemStack.EMPTY else st.copy())
            }
            val cur = p.carriedItem()
            ClientboundContainerSetContentPacket(p.containerId(), p.stateId(), copy, if (cur.isEmpty) ItemStack.EMPTY else cur.copy())
        }
        is ClientboundSetCursorItemPacket -> {
            val st = p.contents()
            if (st.isEmpty) p else ClientboundSetCursorItemPacket(st.copy())
        }
        is ClientboundSetPlayerInventoryPacket -> {
            val st = p.contents()
            if (st.isEmpty) p else ClientboundSetPlayerInventoryPacket(p.slot(), st.copy())
        }
        is ClientboundSetEquipmentPacket -> {
            val src = p.slots
            var anyNonEmpty = false
            for (i in 0 until src.size) {
                if (!src[i].second.isEmpty) { anyNonEmpty = true; break }
            }
            if (!anyNonEmpty) p else {
                val copy = ArrayList<Pair<EquipmentSlot, ItemStack>>(src.size)
                for (i in 0 until src.size) {
                    val pair = src[i]
                    val st = pair.second
                    copy.add(if (st.isEmpty) pair else Pair.of(pair.first, st.copy()))
                }
                ClientboundSetEquipmentPacket(p.entity, copy)
            }
        }
        is ClientboundSetEntityDataPacket -> snapshotEntityData(p)
        is ClientboundBundlePacket -> snapshotBundle(p)
        else -> p
    }

    private fun hasItemStackEntityData(p: ClientboundSetEntityDataPacket): Boolean {
        val items = p.packedItems()
        for (i in 0 until items.size) {
            val v = items[i].value()
            if (v is ItemStack && !v.isEmpty) return true
        }
        return false
    }

    @Suppress("UNCHECKED_CAST")
    private fun snapshotEntityData(p: ClientboundSetEntityDataPacket): ClientboundSetEntityDataPacket {
        if (!hasItemStackEntityData(p)) return p
        val items = p.packedItems()
        val copy = ArrayList<SynchedEntityData.DataValue<*>>(items.size)
        for (i in 0 until items.size) {
            val dv = items[i]
            val v = dv.value()
            if (v is ItemStack && !v.isEmpty) {
                copy.add(SynchedEntityData.DataValue(dv.id(), dv.serializer() as net.minecraft.network.syncher.EntityDataSerializer<ItemStack>, v.copy()))
            } else {
                copy.add(dv)
            }
        }
        return ClientboundSetEntityDataPacket(p.id(), copy)
    }

    @Suppress("UNCHECKED_CAST")
    private fun snapshotBundle(p: ClientboundBundlePacket): ClientboundBundlePacket {
        var needsCopy = false
        for (sub in p.subPackets()) {
            if (sub is ClientboundSetEquipmentPacket || sub is ClientboundContainerSetSlotPacket ||
                sub is ClientboundContainerSetContentPacket || sub is ClientboundSetCursorItemPacket ||
                sub is ClientboundSetPlayerInventoryPacket ||
                (sub is ClientboundSetEntityDataPacket && hasItemStackEntityData(sub))
            ) {
                needsCopy = true; break
            }
        }
        if (!needsCopy) return p
        val copy = ArrayList<Packet<in ClientGamePacketListener>>()
        for (sub in p.subPackets()) {
            copy.add(snapshotClientbound(sub) as Packet<in ClientGamePacketListener>)
        }
        return ClientboundBundlePacket(copy)
    }

    private fun workerLoop() {
        try {
            drain()
        } catch (err: Throwable) {
            LOGGER.error("Lossless encoder worker died", err)
        } finally {
            dead = true
        }
    }

    private fun drain() {
        var t = tail.getPlain()
        while (true) {
            var h = head.getAcquire()
            if (t == h) {
                var spins = 0
                while (spins < 32 && t == h) {
                    Thread.onSpinWait()
                    h = head.getAcquire()
                    spins++
                }
                if (t == h) {
                    parked = true
                    VarHandle.fullFence()
                    h = head.getAcquire()
                    if (t == h) {
                        LockSupport.parkNanos(PARK_NS)
                        parked = false
                        continue
                    }
                    parked = false
                }
            }
            var processed = 0
            while (t != h) {
                val idx = (t and MASK).toInt()
                val k = kinds[idx]
                val obj = objs[idx]
                val l = longs[idx]
                val i1 = ints1[idx]
                val i2 = ints2[idx]
                objs[idx] = null
                t++
                if (++processed and 63 == 0) tail.setRelease(t)
                try {
                    dispatch(k, obj, l, i1, i2)
                } catch (err: Throwable) {
                    LOGGER.error("Lossless encoder worker error (kind={})", k.toInt(), err)
                }
            }
            tail.setRelease(t)
        }
    }

    private fun dispatch(kind: Byte, obj: Any?, l: Long, i1: Int, i2: Int) {
        when (kind) {
            K_TOLD -> {
                if (l >= 0L) stamp(l, i1, i2)
                Encoder.takeDirect(obj as Packet<*>, 0)
            }
            K_SENT -> {
                if (l >= 0L) stamp(l, i1, i2)
                Encoder.takeDirect(obj as Packet<*>, 1)
            }
            K_EYE -> You.eye(Float.fromBits(i1), Float.fromBits(i2), l)
            K_FACTOR -> You.factor = Double.fromBits(l)
            K_HYPIXEL -> {
                stamp(l, i1, i2)
                Session.hypixel(obj as Event)
            }
            K_PONG -> Encoder.recordPongDirect(l.toInt())
            K_ENV -> {
                val env = obj as EnvSnapshot
                if (env.registries != null) Values.registries = env.registries
                Encoder.liveServerIp = env.serverIp
                if (env.playerId >= 0) You.entityId = env.playerId
                Encoder.livePlayerUuid = env.playerUuid?.toString()
                Encoder.livePlayerName = env.playerName
                if (env.enabledSettings != null) Encoder.liveEnabledSettings = env.enabledSettings
            }
            K_END_RUN -> {
                Log.end(pack = l != 0L)
                Rooms.on = false
            }
            K_FENCE -> (obj as CountDownLatch).countDown()
            K_WARMUP -> warmUpCatalogues()
        }
    }

    private fun stamp(us: Long, hi: Int, lo: Int) {
        currentTsUs = us
        currentWallMs = (hi.toLong() shl 32) or (lo.toLong() and 0xffffffffL)
    }

    private fun warmUpCatalogues() {
        try {
            Catalogue.kinds.size
            Lines.hashCode()
            Items.warmUp()
            BinItems.warmUp()
            TabLog.warmUp()
            Blocks.warmUp()
            Rooms.warmUp()
            Grids.warmUp()
        } catch (err: Throwable) {
            LOGGER.warn("Lossless catalogue warm-up error", err)
        }
    }
}
