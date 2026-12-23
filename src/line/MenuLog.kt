package adm.line

import io.netty.buffer.Unpooled
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap
import net.minecraft.core.RegistryAccess
import net.minecraft.core.component.DataComponentMap
import net.minecraft.core.component.DataComponents
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.network.HashedPatchMap
import net.minecraft.network.HashedStack
import net.minecraft.network.RegistryFriendlyByteBuf
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.ComponentSerialization
import net.minecraft.network.protocol.Packet
import net.minecraft.network.protocol.game.*
import net.minecraft.resources.Identifier
import net.minecraft.util.HashOps
import net.minecraft.world.inventory.ContainerInput
import net.minecraft.world.inventory.MenuType
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.component.DyedItemColor

// Stateful 100%-lossless encoder and lockstep Reader for GUI and inventory packets:
//   - OpenScreen (per-run title interning + bottom-36 player inventory pre-fill from inv0[9..44])
//   - ContainerSetContent (sparse diff against tracked window/inv0 + cursor)
//   - ContainerSetSlot (same-tick contiguous burst mode+overrides, plus snoop/sclr/scnt/sdye/shead fast paths)
//   - ContainerClose (S2C & C2S), SetCursorItem, ContainerClick (slot-ref HashedStack matching), SetHeldSlot, Cooldown.
object MenuLog {
    var stats: HashMap<String, Int>? = null
    // Verification tap for MenuCheck (null during ADM_TIME / live play -> zero overhead).
    var rawTap: ((Packet<*>) -> Unit)? = null

    private class BytesKey(val b: ByteArray) {
        private val h = b.contentHashCode()
        override fun hashCode() = h
        override fun equals(other: Any?) = other is BytesKey && b.contentEquals(other.b)
    }

    private val write = Encoder.write

    private var inv0: Array<ItemStack> = Array(46) { ItemStack.EMPTY }
    private var cursor: ItemStack = ItemStack.EMPTY
    private val wins = Int2ObjectOpenHashMap<Array<ItemStack>>()
    private val lastState = Int2IntOpenHashMap().apply { defaultReturnValue(0) }

    private val titleByComp = HashMap<Component, Int>()
    private val titleByBytes = HashMap<BytesKey, Int>()
    private var nextTitleId = 0

    // Same-tick contiguous cid > 0 ContainerSetSlot burst buffer (dstate = 1 per slot).
    private var burstCid = -1
    private var burstStart = 0
    private var burstStartState = 0
    private val burstItems = ArrayList<ItemStack>(64)
    private var flushing = false

    private val encBuf = Unpooled.buffer(1024)
    private var cachedHashReg: RegistryAccess? = null
    private var cachedHashGen: HashedPatchMap.HashGenerator? = null

    fun reset() {
        burstItems.clear()
        burstCid = -1
        flushing = false
        inv0 = Array(46) { ItemStack.EMPTY }
        cursor = ItemStack.EMPTY
        wins.clear()
        lastState.clear()
        titleByComp.clear()
        titleByBytes.clear()
        nextTitleId = 0
    }

    fun away() {
        flush()
    }

    fun flush() {
        if (flushing || burstItems.isEmpty()) return
        flushing = true
        try {
            val cid = burstCid
            val start = burstStart
            val startState = burstStartState
            val count = burstItems.size
            val items = burstItems.toTypedArray()
            burstItems.clear()
            burstCid = -1

            if (count == 1) {
                emitSingleSlot(cid, start, startState, items[0])
            } else {
                val bins = Array(count) { k -> BinItems.encode(items[k], write) }
                val freq = HashMap<BinItem, Int>(count)
                var mode = bins[0]
                var best = 0
                for (b in bins) {
                    val c = (freq[b] ?: 0) + 1
                    freq[b] = c
                    if (c > best) { best = c; mode = b }
                }
                val ovCount = count - best
                val relSlots = IntArray(ovCount)
                val overrides = Array(ovCount) { BinItem.EMPTY }
                var j = 0
                for (k in 0 until count) {
                    if (!bins[k].same(mode)) {
                        relSlots[j] = k
                        overrides[j] = bins[k]
                        j++
                    }
                }
                val dstate = startState - lastState.get(cid)
                lastState.put(cid, startState + count - 1)
                for (k in 0 until count) storeSlot(inv0, wins, cid, start + k, items[k])
                write(MenuSburst(cid, start, count, dstate, MenuSlotBurst(mode, relSlots, overrides)))
                stats?.merge("menus: sburst", 1, Int::plus)
                stats?.merge("menus: sburst slots", count, Int::plus)
            }
        } finally {
            flushing = false
        }
    }

    fun openScreen(p: ClientboundOpenScreenPacket): Boolean {
        if (!Rooms.on) return false
        val cid = p.getContainerId()
        if (cid < 0) return false
        val typeId = BuiltInRegistries.MENU.getId(p.getType())
        if (typeId < 0) return false
        rawTap?.invoke(p)
        flush()
        val tid = ensureTitle(p.getTitle())
        initWindow(inv0, wins, cid, p.getType())
        write(MenuOpen(cid, typeId, tid))
        stats?.merge("menus: open", 1, Int::plus)
        return true
    }

    fun close(cid: Int, sent: Boolean, p: Packet<*>): Boolean {
        if (!Rooms.on || cid < 0) return false
        rawTap?.invoke(p)
        flush()
        write(MenuClose(cid * 2 + (if (sent) 1 else 0)))
        stats?.merge("menus: close", 1, Int::plus)
        return true
    }

    fun setContent(p: ClientboundContainerSetContentPacket): Boolean {
        if (!Rooms.on) return false
        val cid = p.containerId()
        if (cid < 0) return false
        rawTap?.invoke(p)
        flush()
        val items = p.items()
        val oldArr = if (cid == 0) inv0 else wins.get(cid)
        val diffSlots = ArrayList<Int>()
        val diffItems = ArrayList<BinItem>()
        for (i in items.indices) {
            val cur = items[i]
            val old = if (oldArr != null && i < oldArr.size) oldArr[i] else ItemStack.EMPTY
            if (!ItemStack.matches(old, cur)) {
                diffSlots += i
                diffItems += BinItems.encode(cur, write)
            }
        }
        val newCarried = p.carriedItem()
        val carriedChanged = !ItemStack.matches(cursor, newCarried)
        val carriedBin = if (carriedChanged) BinItems.encode(newCarried, write) else BinItem.EMPTY

        val newArr = Array(items.size) { i -> items[i].let { if (it.isEmpty) ItemStack.EMPTY else it.copy() } }
        if (cid == 0) inv0 = newArr else wins.put(cid, newArr)
        if (carriedChanged) cursor = if (newCarried.isEmpty) ItemStack.EMPTY else newCarried.copy()

        val dstate = p.stateId() - lastState.get(cid)
        lastState.put(cid, p.stateId())
        write(MenuCont(cid, items.size, dstate, MenuContDiff(carriedChanged, carriedBin, diffSlots.toIntArray(), diffItems.toTypedArray())))
        stats?.merge("menus: cont", 1, Int::plus)
        stats?.merge("menus: cont diffs", diffSlots.size, Int::plus)
        return true
    }

    fun setSlot(p: ClientboundContainerSetSlotPacket): Boolean {
        if (!Rooms.on) return false
        rawTap?.invoke(p)
        val cid = p.getContainerId()
        val slot = p.getSlot()
        val st = p.getStateId()
        val item = p.getItem()
        if (cid > 0 && slot >= 0) {
            if (burstItems.isNotEmpty() && cid == burstCid && slot == burstStart + burstItems.size && st == burstStartState + burstItems.size) {
                burstItems += if (item.isEmpty) ItemStack.EMPTY else item.copy()
                return true
            }
            flush()
            burstCid = cid
            burstStart = slot
            burstStartState = st
            burstItems += if (item.isEmpty) ItemStack.EMPTY else item.copy()
            return true
        }
        flush()
        emitSingleSlot(cid, slot, st, item)
        return true
    }

    private fun emitSingleSlot(cid: Int, slot: Int, stateId: Int, item: ItemStack) {
        val prev = currentSlot(inv0, cursor, wins, cid, slot)
        val dstate = stateId - lastState.get(cid)
        lastState.put(cid, stateId)

        if (ItemStack.matches(prev, item)) {
            write(MenuSnoop(cid, slot, dstate))
            stats?.merge("menus: snoop", 1, Int::plus)
            return
        }
        if (item.isEmpty) {
            setSlotState(cid, slot, ItemStack.EMPTY)
            write(MenuSclr(cid, slot, dstate))
            stats?.merge("menus: sclr", 1, Int::plus)
            return
        }
        if (!prev.isEmpty && ItemStack.isSameItemSameComponents(prev, item)) {
            val dcnt = item.count - prev.count
            setSlotState(cid, slot, item)
            write(MenuScnt(cid, slot, dstate, dcnt))
            stats?.merge("menus: scnt", 1, Int::plus)
            return
        }
        var cachedItemPatch: net.minecraft.core.component.DataComponentPatch? = null
        if (!prev.isEmpty && prev.item === item.item && prev.count == item.count) {
            val maybeDye = item.has(DataComponents.DYED_COLOR)
            val maybeProf = item.has(DataComponents.PROFILE)
            if (maybeDye || maybeProf) {
                val pPatch = prev.componentsPatch
                val iPatch = item.componentsPatch
                cachedItemPatch = iPatch
                if (maybeDye) {
                    val newDye = iPatch.get(DataComponentMap.EMPTY, DataComponents.DYED_COLOR)
                    if (newDye != null && (newDye.rgb and 0xFFFFFF.inv()) == 0 &&
                        pPatch.forget { it === DataComponents.DYED_COLOR } == iPatch.forget { it === DataComponents.DYED_COLOR }
                    ) {
                        setSlotState(cid, slot, item)
                        write(MenuSdye(cid, slot, dstate, newDye.rgb))
                        stats?.merge("menus: sdye", 1, Int::plus)
                        return
                    }
                }
                if (maybeProf) {
                    val newProf = iPatch.get(DataComponentMap.EMPTY, DataComponents.PROFILE)
                    if (newProf != null &&
                        pPatch.forget { it === DataComponents.PROFILE } == iPatch.forget { it === DataComponents.PROFILE }
                    ) {
                        val headIdx = BinItems.ensureHead(newProf, write)
                        if (headIdx != null) {
                            setSlotState(cid, slot, item)
                            write(MenuShead(cid, slot, dstate, headIdx))
                            stats?.merge("menus: shead", 1, Int::plus)
                            return
                        }
                    }
                }
            }
        }
        val bi = BinItems.encode(item, write, cachedItemPatch)
        setSlotState(cid, slot, item)
        write(MenuSlot(cid, slot, dstate, bi))
        stats?.merge("menus: slot", 1, Int::plus)
    }

    private fun setSlotState(cid: Int, slot: Int, item: ItemStack) {
        val copy = if (item.isEmpty) ItemStack.EMPTY else item.copy()
        when {
            cid == -1 -> cursor = copy
            cid == 0 || cid == -2 -> {
                if (slot >= 0) {
                    if (slot >= inv0.size) inv0 = grow(inv0, slot + 1)
                    inv0[slot] = copy
                }
            }
            cid > 0 -> storeSlot(inv0, wins, cid, slot, copy)
        }
    }

    fun setCursor(p: ClientboundSetCursorItemPacket): Boolean {
        if (!Rooms.on) return false
        rawTap?.invoke(p)
        flush()
        val item = p.contents()
        if (item.isEmpty) {
            cursor = ItemStack.EMPTY
            write(MenuCur0)
            stats?.merge("menus: cur0", 1, Int::plus)
        } else {
            val bi = BinItems.encode(item, write)
            cursor = item.copy()
            write(MenuCur(bi))
            stats?.merge("menus: cur", 1, Int::plus)
        }
        return true
    }

    fun click(p: ServerboundContainerClickPacket): Boolean {
        if (!Rooms.on) return false
        val cid = p.containerId()
        if (cid < 0) return false
        rawTap?.invoke(p)
        flush()
        val dstate = p.stateId() - lastState.get(cid)
        val winArr = if (cid > 0) wins.get(cid) else null
        val gen = hashGenerator()

        fun refFor(h: HashedStack): ClickRef {
            if (h === HashedStack.EMPTY) return ClickRef.EMPTY
            if (matchesHashed(cursor, h, gen)) return ClickRef.CURSOR
            if (winArr != null) {
                for (i in winArr.indices) if (matchesHashed(winArr[i], h, gen)) return ClickRef(1, i, null)
            }
            for (i in inv0.indices) if (matchesHashed(inv0[i], h, gen)) return ClickRef(2, i, null)
            stats?.merge("menus: click rawRef", 1, Int::plus)
            return ClickRef(3, -1, encodeHashedStack(h))
        }

        val carriedRef = refFor(p.carriedItem())
        val changed = p.changedSlots()
        val n = changed.size
        val slots = IntArray(n)
        val refs = Array(n) { ClickRef.EMPTY }
        var idx = 0
        for (e in changed.int2ObjectEntrySet()) {
            slots[idx] = e.intKey
            refs[idx] = refFor(e.value)
            idx++
        }
        write(MenuClick(cid, dstate, p.slotNum().toInt(), p.buttonNum().toInt(), p.containerInput().ordinal, MenuClickData(carriedRef, slots, refs)))
        stats?.merge("menus: click", 1, Int::plus)
        return true
    }

    fun setHeldSlot(p: ClientboundSetHeldSlotPacket): Boolean {
        if (!Rooms.on || p.slot() !in 0..255) return false
        rawTap?.invoke(p)
        flush()
        write(YouHeld(p.slot()))
        stats?.merge("menus: held", 1, Int::plus)
        return true
    }

    fun cooldown(p: ClientboundCooldownPacket): Boolean {
        if (!Rooms.on || p.duration() < 0) return false
        rawTap?.invoke(p)
        flush()
        write(YouCd(p.cooldownGroup().toString(), p.duration()))
        stats?.merge("menus: cd", 1, Int::plus)
        return true
    }

    private fun ensureTitle(c: Component): Int {
        titleByComp[c]?.let { return it }
        val bytes = encodeTitle(c)
        val bk = BytesKey(bytes)
        titleByBytes[bk]?.let {
            if (titleByComp.size > 4096) titleByComp.clear()
            titleByComp[c] = it
            return it
        }
        val id = nextTitleId++
        titleByBytes[bk] = id
        if (titleByComp.size > 4096) titleByComp.clear()
        titleByComp[c] = id
        write(MenuTitle(bytes))
        return id
    }

    internal fun encodeTitle(c: Component): ByteArray {
        val reg = Values.registries ?: error("MenuLog.encodeTitle without registries")
        encBuf.clear()
        ComponentSerialization.TRUSTED_STREAM_CODEC.encode(RegistryFriendlyByteBuf(encBuf, reg), c)
        return ByteArray(encBuf.readableBytes()).also { encBuf.readBytes(it) }
    }

    internal fun decodeTitle(bytes: ByteArray): Component {
        val reg = Values.registries ?: error("MenuLog.decodeTitle without registries")
        return ComponentSerialization.TRUSTED_STREAM_CODEC.decode(RegistryFriendlyByteBuf(Unpooled.wrappedBuffer(bytes), reg))
    }

    internal fun encodeHashedStack(h: HashedStack): ByteArray {
        val reg = Values.registries ?: error("MenuLog.encodeHashedStack without registries")
        encBuf.clear()
        HashedStack.STREAM_CODEC.encode(RegistryFriendlyByteBuf(encBuf, reg), h)
        return ByteArray(encBuf.readableBytes()).also { encBuf.readBytes(it) }
    }

    internal fun decodeHashedStack(bytes: ByteArray): HashedStack {
        val reg = Values.registries ?: error("MenuLog.decodeHashedStack without registries")
        return HashedStack.STREAM_CODEC.decode(RegistryFriendlyByteBuf(Unpooled.wrappedBuffer(bytes), reg))
    }

    fun hashGenerator(): HashedPatchMap.HashGenerator {
        val reg = Values.registries ?: error("MenuLog.hashGenerator without registries")
        if (cachedHashReg === reg) cachedHashGen?.let { return it }
        val ops = reg.createSerializationContext(HashOps.CRC32C_INSTANCE)
        val gen = HashedPatchMap.HashGenerator { typed ->
            typed.encodeValue(ops).getOrThrow { msg -> IllegalArgumentException("Failed to hash $typed: $msg") }.asInt()
        }
        cachedHashReg = reg
        cachedHashGen = gen
        return gen
    }

    // Symmetric HashedStack equality avoiding IdentityHashMap.equals boxed-Integer == bug in HashedPatchMap.
    fun sameHashedStack(a: HashedStack, b: HashedStack): Boolean {
        if (a === b) return true
        if (a === HashedStack.EMPTY || b === HashedStack.EMPTY) return false
        if (a !is HashedStack.ActualItem || b !is HashedStack.ActualItem) return a == b
        if (a.count != b.count || a.item != b.item) return false
        val pa = a.components
        val pb = b.components
        if (pa.removedComponents != pb.removedComponents) return false
        val ma = pa.addedComponents
        val mb = pb.addedComponents
        if (ma.size != mb.size) return false
        for ((k, v) in ma) {
            val ov = mb[k] ?: return false
            if (v != ov) return false
        }
        return true
    }

    private fun matchesHashed(stack: ItemStack, target: HashedStack, gen: HashedPatchMap.HashGenerator): Boolean {
        if (stack.isEmpty) return target === HashedStack.EMPTY
        if (target !is HashedStack.ActualItem) return false
        if (stack.count != target.count || stack.item !== target.item.value()) return false
        return sameHashedStack(target, HashedStack.create(stack, gen))
    }

    private fun topSize(type: MenuType<*>): Int = when (type) {
        MenuType.GENERIC_9x1 -> 9
        MenuType.GENERIC_9x2 -> 18
        MenuType.GENERIC_9x3 -> 27
        MenuType.GENERIC_9x4 -> 36
        MenuType.GENERIC_9x5 -> 45
        MenuType.GENERIC_9x6 -> 54
        MenuType.GENERIC_3x3 -> 9
        MenuType.CRAFTER_3x3 -> 9
        MenuType.HOPPER -> 5
        MenuType.CRAFTING -> 10
        MenuType.ANVIL -> 3
        MenuType.FURNACE, MenuType.BLAST_FURNACE, MenuType.SMOKER -> 3
        MenuType.BREWING_STAND -> 5
        MenuType.ENCHANTMENT -> 2
        MenuType.GRINDSTONE -> 3
        MenuType.LOOM -> 4
        MenuType.CARTOGRAPHY_TABLE -> 3
        MenuType.SMITHING -> 4
        MenuType.STONECUTTER -> 2
        MenuType.BEACON -> 1
        MenuType.SHULKER_BOX -> 27
        MenuType.MERCHANT -> 3
        MenuType.LECTERN -> 1
        else -> -1
    }

    private fun initWindow(inv0: Array<ItemStack>, wins: Int2ObjectOpenHashMap<Array<ItemStack>>, cid: Int, type: MenuType<*>) {
        val top = topSize(type)
        if (top >= 0) {
            val arr = Array(top + 36) { ItemStack.EMPTY }
            for (k in 0 until 36) {
                val src = 9 + k
                if (src < inv0.size && !inv0[src].isEmpty) arr[top + k] = inv0[src].copy()
            }
            wins.put(cid, arr)
        } else {
            wins.put(cid, emptyArray())
        }
    }

    private fun grow(arr: Array<ItemStack>, minSize: Int): Array<ItemStack> =
        Array(minSize) { i -> if (i < arr.size) arr[i] else ItemStack.EMPTY }

    private fun currentSlot(inv0: Array<ItemStack>, cursor: ItemStack, wins: Int2ObjectOpenHashMap<Array<ItemStack>>, cid: Int, slot: Int): ItemStack = when {
        cid == -1 -> cursor
        cid == 0 || cid == -2 -> if (slot in inv0.indices) inv0[slot] else ItemStack.EMPTY
        cid > 0 -> wins.get(cid)?.let { if (slot in it.indices) it[slot] else ItemStack.EMPTY } ?: ItemStack.EMPTY
        else -> ItemStack.EMPTY
    }

    private fun storeSlot(inv0: Array<ItemStack>, wins: Int2ObjectOpenHashMap<Array<ItemStack>>, cid: Int, slot: Int, item: ItemStack) {
        if (cid <= 0 || slot < 0) return
        val copy = if (item.isEmpty) ItemStack.EMPTY else item.copy()
        var arr = wins.get(cid)
        if (arr == null) {
            arr = Array(slot + 1) { ItemStack.EMPTY }
            wins.put(cid, arr)
        } else if (slot >= arr.size) {
            arr = grow(arr, slot + 1)
            wins.put(cid, arr)
        }
        arr[slot] = copy
    }

    // Lockstep decoder mirroring MenuLog's state machine to reconstruct exact MC GUI/inventory packets.
    class Reader {
        private var inv0: Array<ItemStack> = Array(46) { ItemStack.EMPTY }
        private var cursor: ItemStack = ItemStack.EMPTY
        private val wins = Int2ObjectOpenHashMap<Array<ItemStack>>()
        private val lastState = Int2IntOpenHashMap().apply { defaultReturnValue(0) }
        private val titles = ArrayList<Component>()

        fun reset() {
            inv0 = Array(46) { ItemStack.EMPTY }
            cursor = ItemStack.EMPTY
            wins.clear()
            lastState.clear()
            titles.clear()
        }

        private fun setSlotState(cid: Int, slot: Int, item: ItemStack) {
            val copy = if (item.isEmpty) ItemStack.EMPTY else item.copy()
            when {
                cid == -1 -> cursor = copy
                cid == 0 || cid == -2 -> {
                    if (slot >= 0) {
                        if (slot >= inv0.size) inv0 = grow(inv0, slot + 1)
                        inv0[slot] = copy
                    }
                }
                cid > 0 -> storeSlot(inv0, wins, cid, slot, copy)
            }
        }

        fun expand(l: Line, out: MutableList<Packet<*>>): Boolean {
            when (l) {
                is MenuTitle -> titles += decodeTitle(l.data)
                is MenuOpen -> {
                    val type = BuiltInRegistries.MENU.byId(l.type) ?: error("unknown menu type ${l.type}")
                    initWindow(inv0, wins, l.cid, type)
                    out += ClientboundOpenScreenPacket(l.cid, type, titles[l.tid])
                }
                is MenuClose -> {
                    val cid = l.ciddir ushr 1
                    val sent = (l.ciddir and 1) != 0
                    out += if (sent) ServerboundContainerClosePacket(cid) else ClientboundContainerClosePacket(cid)
                }
                is MenuCont -> {
                    val oldArr = if (l.cid == 0) inv0 else wins.get(l.cid)
                    val newArr = Array(l.size) { i ->
                        if (oldArr != null && i < oldArr.size && !oldArr[i].isEmpty) oldArr[i].copy() else ItemStack.EMPTY
                    }
                    val d = l.diff
                    for (k in d.slots.indices) {
                        val dec = BinItems.decode(d.items[k])
                        newArr[d.slots[k]] = if (dec.isEmpty) ItemStack.EMPTY else dec
                    }
                    if (l.cid == 0) inv0 = newArr else wins.put(l.cid, newArr)
                    if (d.carriedChanged) {
                        val dec = BinItems.decode(d.carried)
                        cursor = if (dec.isEmpty) ItemStack.EMPTY else dec
                    }
                    val st = lastState.get(l.cid) + l.dstate
                    lastState.put(l.cid, st)
                    out += ClientboundContainerSetContentPacket(l.cid, st, newArr.map { if (it.isEmpty) ItemStack.EMPTY else it.copy() }, if (cursor.isEmpty) ItemStack.EMPTY else cursor.copy())
                }
                is MenuSlot -> {
                    val st = lastState.get(l.cid) + l.dstate
                    lastState.put(l.cid, st)
                    val item = BinItems.decode(l.item)
                    setSlotState(l.cid, l.slot, item)
                    out += ClientboundContainerSetSlotPacket(l.cid, st, l.slot, if (item.isEmpty) ItemStack.EMPTY else item.copy())
                }
                is MenuSnoop -> {
                    val st = lastState.get(l.cid) + l.dstate
                    lastState.put(l.cid, st)
                    val cur = currentSlot(inv0, cursor, wins, l.cid, l.slot)
                    out += ClientboundContainerSetSlotPacket(l.cid, st, l.slot, if (cur.isEmpty) ItemStack.EMPTY else cur.copy())
                }
                is MenuSclr -> {
                    val st = lastState.get(l.cid) + l.dstate
                    lastState.put(l.cid, st)
                    setSlotState(l.cid, l.slot, ItemStack.EMPTY)
                    out += ClientboundContainerSetSlotPacket(l.cid, st, l.slot, ItemStack.EMPTY)
                }
                is MenuScnt -> {
                    val st = lastState.get(l.cid) + l.dstate
                    lastState.put(l.cid, st)
                    val prev = currentSlot(inv0, cursor, wins, l.cid, l.slot)
                    val next = prev.copyWithCount(prev.count + l.dcnt)
                    setSlotState(l.cid, l.slot, next)
                    out += ClientboundContainerSetSlotPacket(l.cid, st, l.slot, next.copy())
                }
                is MenuSdye -> {
                    val st = lastState.get(l.cid) + l.dstate
                    lastState.put(l.cid, st)
                    val next = currentSlot(inv0, cursor, wins, l.cid, l.slot).copy()
                    next.set(DataComponents.DYED_COLOR, DyedItemColor(l.rgb))
                    setSlotState(l.cid, l.slot, next)
                    out += ClientboundContainerSetSlotPacket(l.cid, st, l.slot, next.copy())
                }
                is MenuShead -> {
                    val st = lastState.get(l.cid) + l.dstate
                    lastState.put(l.cid, st)
                    val next = currentSlot(inv0, cursor, wins, l.cid, l.slot).copy()
                    next.set(DataComponents.PROFILE, BinItems.headProfile(l.head))
                    setSlotState(l.cid, l.slot, next)
                    out += ClientboundContainerSetSlotPacket(l.cid, st, l.slot, next.copy())
                }
                is MenuSburst -> {
                    val b = l.burst
                    val modeItem = BinItems.decode(b.mode)
                    var st = lastState.get(l.cid) + l.dstate
                    var ovIdx = 0
                    val ovSlots = b.relSlots
                    val ovItems = b.overrides
                    for (k in 0 until l.count) {
                        val item = if (ovIdx < ovSlots.size && ovSlots[ovIdx] == k) {
                            BinItems.decode(ovItems[ovIdx++])
                        } else {
                            if (modeItem.isEmpty) ItemStack.EMPTY else modeItem.copy()
                        }
                        storeSlot(inv0, wins, l.cid, l.start + k, item)
                        out += ClientboundContainerSetSlotPacket(l.cid, st, l.start + k, if (item.isEmpty) ItemStack.EMPTY else item.copy())
                        st++
                    }
                    lastState.put(l.cid, st - 1)
                }
                is MenuCur0 -> {
                    cursor = ItemStack.EMPTY
                    out += ClientboundSetCursorItemPacket(ItemStack.EMPTY)
                }
                is MenuCur -> {
                    val item = BinItems.decode(l.item)
                    cursor = if (item.isEmpty) ItemStack.EMPTY else item.copy()
                    out += ClientboundSetCursorItemPacket(if (item.isEmpty) ItemStack.EMPTY else item.copy())
                }
                is MenuClick -> {
                    val st = lastState.get(l.cid) + l.dstate
                    val winArr = if (l.cid > 0) wins.get(l.cid) else null
                    val gen = hashGenerator()
                    fun resolve(ref: ClickRef): HashedStack = when (ref.tag) {
                        0 -> HashedStack.EMPTY
                        1 -> HashedStack.create(winArr!![ref.slot], gen)
                        2 -> HashedStack.create(inv0[ref.slot], gen)
                        4 -> HashedStack.create(cursor, gen)
                        else -> decodeHashedStack(ref.raw!!)
                    }
                    val map = Int2ObjectOpenHashMap<HashedStack>(l.data.slots.size)
                    for (i in l.data.slots.indices) map.put(l.data.slots[i], resolve(l.data.refs[i]))
                    out += ServerboundContainerClickPacket(l.cid, st, l.slot.toShort(), l.btn.toByte(), ContainerInput.entries[l.input], map, resolve(l.data.carried))
                }
                is YouHeld -> out += ClientboundSetHeldSlotPacket(l.slot)
                is YouCd -> out += ClientboundCooldownPacket(Identifier.parse(l.group!!), l.ticks)
                else -> return false
            }
            return true
        }
    }
}
