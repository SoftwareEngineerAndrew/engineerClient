package adm.line

import com.google.common.collect.ImmutableMultimap
import com.google.gson.JsonParser
import com.mojang.authlib.GameProfile
import com.mojang.authlib.properties.Property
import com.mojang.authlib.properties.PropertyMap
import io.netty.buffer.Unpooled
import net.minecraft.network.RegistryFriendlyByteBuf
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.ComponentSerialization
import net.minecraft.network.chat.RemoteChatSession
import net.minecraft.network.codec.ByteBufCodecs
import net.minecraft.network.protocol.Packet
import net.minecraft.network.protocol.game.ClientboundPlayerInfoRemovePacket
import net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket
import net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket.Action
import net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket.Entry
import net.minecraft.network.protocol.game.ClientboundTabListPacket
import net.minecraft.world.level.GameType
import java.util.Base64
import java.util.EnumSet
import java.util.UUID

// Stateful 100%-lossless encoder and lockstep Reader for tablist and player-info packets:
//   - ClientboundPlayerInfoUpdatePacket (static skin catalogue from skins.txt + heads.txt with per-run binary-decoded
//     fallback for uncatalogued player skins, dense append-only UUID index table, 1-entry ADD_PLAYER + all immediate
//     single-action follow-ups folded into 1 line with 1-byte canonical tail, same-name/skin re-add fast path tab.readd0,
//     UPDATE_DISPLAY_NAME noop suppression, and compact tab.upd fallback)
//   - ClientboundPlayerInfoRemovePacket (dense tabIdx list tab.rem, with unknown-UUID tab.remu fallback)
//   - ClientboundTabListPacket (header/footer change suppression tab.hf)
object TabLog {
    var stats: HashMap<String, Int>? = null
    // Verification tap for TabCheck (null during ADM_TIME / live play -> zero overhead).
    var rawTap: ((Packet<*>) -> Unit)? = null

    private val EMPTY_BYTES = ByteArray(0)
    private val ACTIONS = Action.entries.toTypedArray()
    private val B64_ENC = Base64.getEncoder()
    private val B64_DEC = Base64.getDecoder()
    private val write = Encoder.write

    private class SkinKey(val value: String, val sig: String?) {
        private val h = value.hashCode() * 31 + (sig?.hashCode() ?: 0)
        override fun hashCode() = h
        override fun equals(other: Any?) = other is SkinKey && value == other.value && sig == other.sig
    }

    private class CatSkins(
        val list: List<PropertyMap>,
        val index: Map<SkinKey, Int>,
    )

    fun warmUp() {
        catSkins.list.size
    }

    // Static skin catalogue loaded lazily from catalogue/skins.txt (universal tab/NPC skins, 1-byte varint IDs)
    // followed by all (value, sig) pairs extracted from catalogue/heads.txt.
    private val catSkins: CatSkins by lazy {
        val list = ArrayList<PropertyMap>(768)
        val index = HashMap<SkinKey, Int>(1024)
        fun add(value: String, sig: String?) {
            val key = SkinKey(value, sig)
            if (key in index) return
            index[key] = list.size
            list += PropertyMap(ImmutableMultimap.of("textures", Property("textures", value, sig)))
        }
        for (line in Catalogue.text("skins.txt")) {
            if (line.startsWith("#")) continue
            when {
                line.startsWith("0:") -> add(line.substring(2), null)
                line.startsWith("1:") -> {
                    val tab = line.indexOf('\t', 2)
                    require(tab >= 2) { "bad skins.txt line" }
                    add(line.substring(2, tab), line.substring(tab + 1))
                }
                else -> error("bad skins.txt prefix: ${line.take(16)}")
            }
        }
        for (line in Items.heads) {
            val obj = runCatching { JsonParser.parseString(line).asJsonObject }.getOrNull() ?: continue
            val props = obj.getAsJsonArray("properties") ?: continue
            if (props.size() != 1) continue
            val p = props[0].asJsonObject
            if (p.get("name")?.asString != "textures") continue
            val value = p.get("value")?.asString ?: continue
            val sigEl = p.get("signature")
            val sig = if (sigEl == null || sigEl.isJsonNull) null else sigEl.asString
            add(value, sig)
        }
        CatSkins(list, index)
    }

    private class Followup(
        val action: Action,
        val intVal: Int,
        val chat: RemoteChatSession.Data?,
        val dispBytes: ByteArray?,
    )

    // Per-run interned skin table: index 0..N-1 (encoded as 1..N; 0 means PropertyMap.EMPTY)
    private val skinMap = HashMap<SkinKey, Int>()
    private var nextSkinId = 0

    // Per-run dense append-only UUID table
    private val uuidToIdx = HashMap<UUID, Int>()
    private var nextUuidIdx = 0
    private val lastName = ArrayList<String?>()
    private val lastSkin = ArrayList<Int>()
    private val hasLastDisplay = ArrayList<Boolean>()
    private val lastDisplay = ArrayList<ByteArray>()

    // 1-entry ADD_PLAYER + immediate follow-up single-action burst buffer
    private var hasPending = false
    private var pendingUuid: UUID? = null
    private var pendingName = ""
    private var pendingSkinIdx = 0
    private val pendingFollowups = ArrayList<Followup>(8)
    private var flushing = false

    // TabList header/footer state
    private var lastHeader: ByteArray? = null
    private var lastFooter: ByteArray? = null

    // Scratch buffers
    private val encBuf = Unpooled.buffer(1024)
    private val blobOut = LogOut()

    fun reset() {
        skinMap.clear()
        nextSkinId = 0
        uuidToIdx.clear()
        nextUuidIdx = 0
        lastName.clear()
        lastSkin.clear()
        hasLastDisplay.clear()
        lastDisplay.clear()
        hasPending = false
        pendingUuid = null
        pendingName = ""
        pendingSkinIdx = 0
        pendingFollowups.clear()
        flushing = false
        lastHeader = null
        lastFooter = null
    }

    fun away() {
        flush()
    }

    fun flush() {
        if (flushing || !hasPending) return
        flushing = true
        try {
            val uuid = pendingUuid!!
            val name = pendingName
            val skinIdx = pendingSkinIdx
            val followups = ArrayList(pendingFollowups)
            hasPending = false
            pendingUuid = null
            pendingName = ""
            pendingSkinIdx = 0
            pendingFollowups.clear()

            val existing = uuidToIdx[uuid]
            val idx: Int
            val sameProfile: Boolean
            if (existing != null) {
                idx = existing
                sameProfile = lastName[idx] == name && lastSkin[idx] == skinIdx
                lastName[idx] = name
                lastSkin[idx] = skinIdx
            } else {
                idx = registerUuid(uuid)
                sameProfile = false
                lastName[idx] = name
                lastSkin[idx] = skinIdx
            }

            val tail = encodeFollowups(idx, followups)
            when {
                existing == null -> {
                    write(TabAdd(uuid, name, skinIdx, tail))
                    stats?.merge("tab: add", 1, Int::plus)
                }
                sameProfile -> {
                    write(TabReadd0(idx, tail))
                    stats?.merge("tab: readd0", 1, Int::plus)
                }
                else -> {
                    write(TabReadd(idx, name, skinIdx, tail))
                    stats?.merge("tab: readd", 1, Int::plus)
                }
            }
            if (followups.isNotEmpty()) stats?.merge("tab: burst.${followups.size}", 1, Int::plus)
        } finally {
            flushing = false
        }
    }

    private fun registerUuid(uuid: UUID): Int {
        val idx = nextUuidIdx++
        uuidToIdx[uuid] = idx
        lastName += null
        lastSkin += -1
        hasLastDisplay += false
        lastDisplay += EMPTY_BYTES
        return idx
    }

    private fun canEncode(actions: EnumSet<Action>, entries: List<Entry>): Boolean {
        val hasAdd = actions.contains(Action.ADD_PLAYER)
        val hasDisp = actions.contains(Action.UPDATE_DISPLAY_NAME)
        val hasGm = actions.contains(Action.UPDATE_GAME_MODE)
        for (e in entries) {
            if (hasAdd) {
                val g = e.profile() ?: return false
                if (g.id() != e.profileId()) return false
            }
            if (hasDisp && e.displayName() != null && Values.registries == null) return false
            if (hasGm && GameType.byId(e.gameMode().id) !== e.gameMode()) return false
        }
        return true
    }

    private fun tryDecodeB64(s: String): ByteArray? {
        val raw = try {
            B64_DEC.decode(s)
        } catch (_: IllegalArgumentException) {
            return null
        }
        return if (B64_ENC.encodeToString(raw) == s) raw else null
    }

    private fun emitSkin(value: String, sig: String?) {
        var flags = 0
        val valB64 = tryDecodeB64(value)
        val valBytes = if (valB64 != null) {
            flags = flags or 1
            valB64
        } else {
            value.toByteArray(Charsets.UTF_8)
        }
        val sigBytes = if (sig == null) {
            EMPTY_BYTES
        } else {
            flags = flags or 2
            val sigB64 = tryDecodeB64(sig)
            if (sigB64 != null) {
                flags = flags or 4
                sigB64
            } else {
                sig.toByteArray(Charsets.UTF_8)
            }
        }
        write(TabSkin(flags, valBytes, sigBytes))
        stats?.merge("tab: skin", 1, Int::plus)
    }

    private fun decodeSkinLine(l: TabSkin): PropertyMap {
        val value = if ((l.flags and 1) != 0) B64_ENC.encodeToString(l.value) else String(l.value, Charsets.UTF_8)
        val sig = if ((l.flags and 2) == 0) {
            null
        } else if ((l.flags and 4) != 0) {
            B64_ENC.encodeToString(l.sig)
        } else {
            String(l.sig, Charsets.UTF_8)
        }
        return PropertyMap(ImmutableMultimap.of("textures", Property("textures", value, sig)))
    }

    // Returns 0 for empty PropertyMap, 1..catCount for static catalogue skin (skins.txt + heads.txt),
    // catCount + 1 + runId for per-run tab.skin, or -1 for complex properties.
    private fun tryInternSimpleSkin(props: PropertyMap): Int {
        if (props.isEmpty) return 0
        if (props.size() != 1) return -1
        val prop = props.get("textures").firstOrNull() ?: return -1
        if (prop.name() != "textures") return -1
        val key = SkinKey(prop.value(), prop.signature())
        val cat = catSkins
        val catIdx = cat.index[key]
        if (catIdx != null) {
            stats?.merge("tab: skin.cat", 1, Int::plus)
            return catIdx + 1
        }
        val existing = skinMap[key]
        if (existing != null) return cat.list.size + existing + 1
        val id = nextSkinId++
        skinMap[key] = id
        emitSkin(prop.value(), prop.signature())
        return cat.list.size + id + 1
    }

    fun update(p: ClientboundPlayerInfoUpdatePacket): Boolean {
        if (!Rooms.on) return false
        val actions = p.actions()
        val entries = p.entries()

        // Fold immediate single-action follow-ups (including UPDATE_DISPLAY_NAME) for the buffered ADD_PLAYER UUID
        if (hasPending && actions.size == 1 && entries.size == 1 && pendingFollowups.size < 127) {
            val e = entries[0]
            if (e.profileId() == pendingUuid) {
                val a = actions.first()
                if (a != Action.ADD_PLAYER) {
                    if (a == Action.UPDATE_GAME_MODE && GameType.byId(e.gameMode().id) !== e.gameMode()) return false
                    if (a == Action.UPDATE_DISPLAY_NAME && e.displayName() != null && Values.registries == null) return false
                    rawTap?.invoke(p)
                    pendingFollowups += when (a) {
                        Action.INITIALIZE_CHAT -> Followup(a, 0, e.chatSession(), null)
                        Action.UPDATE_GAME_MODE -> Followup(a, e.gameMode().id, null, null)
                        Action.UPDATE_LISTED -> Followup(a, if (e.listed()) 1 else 0, null, null)
                        Action.UPDATE_LATENCY -> Followup(a, e.latency(), null, null)
                        Action.UPDATE_DISPLAY_NAME -> Followup(a, 0, null, encodeNullableComponent(e.displayName()))
                        Action.UPDATE_LIST_ORDER -> Followup(a, e.listOrder(), null, null)
                        Action.UPDATE_HAT -> Followup(a, if (e.showHat()) 1 else 0, null, null)
                        Action.ADD_PLAYER -> error("unreachable")
                    }
                    stats?.merge("tab: folded", 1, Int::plus)
                    return true
                }
            }
        }

        if (!canEncode(actions, entries)) return false
        flush()

        // Fast path 1: 1-entry ADD_PLAYER with empty or single-"textures" properties -> buffer for burst folding
        if (actions.size == 1 && actions.contains(Action.ADD_PLAYER) && entries.size == 1) {
            val e = entries[0]
            val g = e.profile()!!
            val skinIdx = tryInternSimpleSkin(g.properties())
            if (skinIdx >= 0) {
                rawTap?.invoke(p)
                hasPending = true
                pendingUuid = e.profileId()
                pendingName = g.name()
                pendingSkinIdx = skinIdx
                pendingFollowups.clear()
                return true
            }
        }

        // Fast path 2: 1-entry UPDATE_DISPLAY_NAME for known UUID -> tab.dnoop / tab.disp
        if (actions.size == 1 && actions.contains(Action.UPDATE_DISPLAY_NAME) && entries.size == 1) {
            val e = entries[0]
            val idx = uuidToIdx[e.profileId()]
            if (idx != null) {
                rawTap?.invoke(p)
                val bytes = encodeNullableComponent(e.displayName())
                if (hasLastDisplay[idx] && lastDisplay[idx].contentEquals(bytes)) {
                    write(TabDnoop(idx))
                    stats?.merge("tab: dnoop", 1, Int::plus)
                } else {
                    hasLastDisplay[idx] = true
                    lastDisplay[idx] = bytes
                    write(TabDisp(idx, bytes))
                    stats?.merge("tab: disp", 1, Int::plus)
                }
                return true
            }
        }

        // General path: tab.upd (pre-intern any ADD_PLAYER skins before building the blob)
        val hasAdd = actions.contains(Action.ADD_PLAYER)
        val skinIndices = if (hasAdd) IntArray(entries.size) { i -> tryInternSimpleSkin(entries[i].profile()!!.properties()) } else null
        rawTap?.invoke(p)

        var mask = 0
        for (a in actions) mask = mask or (1 shl a.ordinal)
        blobOut.clear()
        blobOut.u8(mask)
        blobOut.varint(entries.size)
        for (i in entries.indices) {
            val e = entries[i]
            val uuid = e.profileId()
            val existing = uuidToIdx[uuid]
            val idx: Int
            if (existing != null) {
                blobOut.varint(existing shl 1)
                idx = existing
            } else {
                idx = registerUuid(uuid)
                blobOut.varint(1)
                blobOut.uuid(uuid)
            }
            for (a in ACTIONS) {
                if ((mask and (1 shl a.ordinal)) == 0) continue
                when (a) {
                    Action.ADD_PLAYER -> {
                        val g = e.profile()!!
                        blobOut.str(g.name())
                        val si = skinIndices!![i]
                        when {
                            si == 0 -> {
                                lastName[idx] = g.name()
                                lastSkin[idx] = 0
                                blobOut.varint(0)
                            }
                            si > 0 -> {
                                lastName[idx] = g.name()
                                lastSkin[idx] = si
                                blobOut.varint(si + 1)
                            }
                            else -> {
                                lastName[idx] = null
                                lastSkin[idx] = -1
                                blobOut.varint(1)
                                blobOut.blob(encodeProperties(g.properties()))
                            }
                        }
                    }
                    Action.INITIALIZE_CHAT -> {
                        val cs = e.chatSession()
                        if (cs == null) blobOut.u8(0) else {
                            blobOut.u8(1)
                            blobOut.blob(encodeChatSession(cs))
                        }
                    }
                    Action.UPDATE_GAME_MODE -> blobOut.u8(e.gameMode().id)
                    Action.UPDATE_LISTED -> blobOut.u8(if (e.listed()) 1 else 0)
                    Action.UPDATE_LATENCY -> blobOut.zz(e.latency())
                    Action.UPDATE_DISPLAY_NAME -> {
                        val bytes = encodeNullableComponent(e.displayName())
                        if (hasLastDisplay[idx] && lastDisplay[idx].contentEquals(bytes)) {
                            blobOut.u8(0)
                        } else {
                            hasLastDisplay[idx] = true
                            lastDisplay[idx] = bytes
                            blobOut.u8(1)
                            blobOut.blob(bytes)
                        }
                    }
                    Action.UPDATE_LIST_ORDER -> blobOut.zz(e.listOrder())
                    Action.UPDATE_HAT -> blobOut.u8(if (e.showHat()) 1 else 0)
                }
            }
        }
        write(TabUpd(blobOut.b.copyOf(blobOut.size)))
        stats?.merge("tab: upd", 1, Int::plus)
        return true
    }

    fun remove(p: ClientboundPlayerInfoRemovePacket): Boolean {
        if (!Rooms.on) return false
        flush()
        rawTap?.invoke(p)
        val ids = p.profileIds()
        var allKnown = true
        val mapped = IntArray(ids.size)
        for (i in ids.indices) {
            val idx = uuidToIdx[ids[i]]
            if (idx == null) {
                allKnown = false
                break
            }
            mapped[i] = idx
        }
        if (allKnown) {
            write(TabRem(mapped))
            stats?.merge("tab: rem", 1, Int::plus)
        } else {
            blobOut.clear()
            blobOut.varint(ids.size)
            for (u in ids) {
                val idx = uuidToIdx[u]
                if (idx != null) {
                    blobOut.varint(idx shl 1)
                } else {
                    blobOut.varint(1)
                    blobOut.uuid(u)
                }
            }
            write(TabRemu(blobOut.b.copyOf(blobOut.size)))
            stats?.merge("tab: remu", 1, Int::plus)
        }
        return true
    }

    fun tabList(p: ClientboundTabListPacket): Boolean {
        if (!Rooms.on) return false
        if (Values.registries == null) return false
        flush()
        rawTap?.invoke(p)
        val hb = encodeComponent(p.header())
        val fb = encodeComponent(p.footer())
        var flags = 0
        val hOut = if (lastHeader != null && lastHeader!!.contentEquals(hb)) {
            EMPTY_BYTES
        } else {
            flags = flags or 1
            lastHeader = hb
            hb
        }
        val fOut = if (lastFooter != null && lastFooter!!.contentEquals(fb)) {
            EMPTY_BYTES
        } else {
            flags = flags or 2
            lastFooter = fb
            fb
        }
        write(TabHf(flags, hOut, fOut))
        stats?.merge("tab: hf.$flags", 1, Int::plus)
        return true
    }

    // Canonical 6-packet Hypixel burst following ADD_PLAYER:
    //   UPDATE_GAME_MODE(gm in 0..3), UPDATE_LATENCY(0|1), UPDATE_DISPLAY_NAME(any),
    //   INITIALIZE_CHAT(null), UPDATE_LISTED(listed), UPDATE_LIST_ORDER(0)
    // Header byte: low nibble = bit0(listed) | bits1..2(gm.id) | bit3(lat==0 ? 1 : 0):
    //   0x00..0x0f (1B): displayName == null
    //   0x10..0x1f (1B): displayName == lastDisplay[idx] (dnoop)
    //   0x20..0x2f (1B + raw component bytes): new non-null displayName
    private fun encodeFollowups(idx: Int, list: List<Followup>): ByteArray {
        if (list.isEmpty()) return EMPTY_BYTES
        if (list.size == 6 &&
            list[0].action == Action.UPDATE_GAME_MODE && list[0].intVal in 0..3 &&
            list[1].action == Action.UPDATE_LATENCY && (list[1].intVal == 0 || list[1].intVal == 1) &&
            list[2].action == Action.UPDATE_DISPLAY_NAME &&
            list[3].action == Action.INITIALIZE_CHAT && list[3].chat == null &&
            list[4].action == Action.UPDATE_LISTED &&
            list[5].action == Action.UPDATE_LIST_ORDER && list[5].intVal == 0
        ) {
            val base = (list[4].intVal and 1) or ((list[0].intVal and 3) shl 1) or (if (list[1].intVal == 0) 8 else 0)
            val dnBytes = list[2].dispBytes!!
            return when {
                dnBytes.isEmpty() -> {
                    hasLastDisplay[idx] = true
                    lastDisplay[idx] = EMPTY_BYTES
                    byteArrayOf(base.toByte())
                }
                hasLastDisplay[idx] && lastDisplay[idx].contentEquals(dnBytes) -> {
                    byteArrayOf((0x10 or base).toByte())
                }
                else -> {
                    hasLastDisplay[idx] = true
                    lastDisplay[idx] = dnBytes
                    ByteArray(1 + dnBytes.size).also { out ->
                        out[0] = (0x20 or base).toByte()
                        System.arraycopy(dnBytes, 0, out, 1, dnBytes.size)
                    }
                }
            }
        }
        blobOut.clear()
        blobOut.u8(0x80 or list.size)
        for (f in list) {
            val ord = f.action.ordinal
            when (f.action) {
                Action.UPDATE_LISTED, Action.UPDATE_HAT -> blobOut.u8((ord shl 4) or (f.intVal and 1))
                Action.UPDATE_GAME_MODE -> blobOut.u8((ord shl 4) or (f.intVal and 0xf))
                Action.INITIALIZE_CHAT -> {
                    if (f.chat == null) {
                        blobOut.u8(ord shl 4)
                    } else {
                        blobOut.u8((ord shl 4) or 1)
                        blobOut.blob(encodeChatSession(f.chat))
                    }
                }
                Action.UPDATE_LATENCY, Action.UPDATE_LIST_ORDER -> {
                    if (f.intVal in 0..14) {
                        blobOut.u8((ord shl 4) or f.intVal)
                    } else {
                        blobOut.u8((ord shl 4) or 15)
                        blobOut.zz(f.intVal)
                    }
                }
                Action.UPDATE_DISPLAY_NAME -> {
                    val bytes = f.dispBytes!!
                    when {
                        bytes.isEmpty() -> {
                            hasLastDisplay[idx] = true
                            lastDisplay[idx] = EMPTY_BYTES
                            blobOut.u8(ord shl 4)
                        }
                        hasLastDisplay[idx] && lastDisplay[idx].contentEquals(bytes) -> {
                            blobOut.u8((ord shl 4) or 1)
                        }
                        else -> {
                            hasLastDisplay[idx] = true
                            lastDisplay[idx] = bytes
                            blobOut.u8((ord shl 4) or 2)
                            blobOut.blob(bytes)
                        }
                    }
                }
                Action.ADD_PLAYER -> error("non-foldable followup ADD_PLAYER")
            }
        }
        return blobOut.b.copyOf(blobOut.size)
    }

    private fun encodeComponent(c: Component): ByteArray {
        val reg = Values.registries ?: error("TabLog.encodeComponent without registries")
        encBuf.clear()
        ComponentSerialization.TRUSTED_STREAM_CODEC.encode(RegistryFriendlyByteBuf(encBuf, reg), c)
        return ByteArray(encBuf.readableBytes()).also { encBuf.readBytes(it) }
    }

    private fun decodeComponent(bytes: ByteArray): Component {
        val reg = Values.registries ?: error("TabLog.decodeComponent without registries")
        return ComponentSerialization.TRUSTED_STREAM_CODEC.decode(RegistryFriendlyByteBuf(Unpooled.wrappedBuffer(bytes), reg))
    }

    private fun encodeNullableComponent(c: Component?): ByteArray = if (c == null) EMPTY_BYTES else encodeComponent(c)

    private fun decodeNullableComponent(bytes: ByteArray): Component? = if (bytes.isEmpty()) null else decodeComponent(bytes)

    private fun encodeProperties(props: PropertyMap): ByteArray {
        encBuf.clear()
        ByteBufCodecs.GAME_PROFILE_PROPERTIES.encode(encBuf, props)
        return ByteArray(encBuf.readableBytes()).also { encBuf.readBytes(it) }
    }

    private fun decodeProperties(bytes: ByteArray): PropertyMap =
        ByteBufCodecs.GAME_PROFILE_PROPERTIES.decode(Unpooled.wrappedBuffer(bytes))

    private fun encodeChatSession(cs: RemoteChatSession.Data): ByteArray {
        encBuf.clear()
        RemoteChatSession.Data.STREAM_CODEC.encode(encBuf, cs)
        return ByteArray(encBuf.readableBytes()).also { encBuf.readBytes(it) }
    }

    private fun decodeChatSession(bytes: ByteArray): RemoteChatSession.Data =
        RemoteChatSession.Data.STREAM_CODEC.decode(Unpooled.wrappedBuffer(bytes))

    // Lockstep decoder mirroring TabLog's state machine to reconstruct exact MC packets.
    class Reader {
        private val skins = ArrayList<PropertyMap>()
        private val idxToUuid = ArrayList<UUID>()
        private val lastName = ArrayList<String?>()
        private val lastSkin = ArrayList<Int>()
        private val hasLastDisplay = ArrayList<Boolean>()
        private val lastDisplayComp = ArrayList<Component?>()
        private var lastHeader: Component? = null
        private var lastFooter: Component? = null

        fun reset() {
            skins.clear()
            idxToUuid.clear()
            lastName.clear()
            lastSkin.clear()
            hasLastDisplay.clear()
            lastDisplayComp.clear()
            lastHeader = null
            lastFooter = null
        }

        private fun skinProps(skinIdx: Int): PropertyMap {
            if (skinIdx == 0) return PropertyMap.EMPTY
            val cat = catSkins.list
            val idx = skinIdx - 1
            return if (idx < cat.size) cat[idx] else skins[idx - cat.size]
        }

        private fun registerUuid(uuid: UUID): Int {
            val idx = idxToUuid.size
            idxToUuid += uuid
            lastName += null
            lastSkin += -1
            hasLastDisplay += false
            lastDisplayComp += null
            return idx
        }

        private fun emitAddAndTail(idx: Int, uuid: UUID, name: String, skinIdx: Int, tail: ByteArray, out: MutableList<Packet<*>>) {
            val profile = GameProfile(uuid, name, skinProps(skinIdx))
            val addEntry = Entry(uuid, profile, false, 0, GameType.DEFAULT_MODE, null, false, 0, null)
            out += Peek.playerInfoUpdate(EnumSet.of(Action.ADD_PLAYER), listOf(addEntry))
            if (tail.isEmpty()) return
            val hdr = tail[0].toInt() and 0xff
            if ((hdr and 0x80) == 0) {
                val mode = hdr ushr 4
                val listed = (hdr and 1) != 0
                val gm = GameType.byId((hdr ushr 1) and 3)
                val lat = if ((hdr and 8) != 0) 0 else 1
                val dn: Component? = when (mode) {
                    0 -> {
                        require(tail.size == 1) { "bad canonical tab tail mode 0 len=${tail.size}" }
                        hasLastDisplay[idx] = true
                        lastDisplayComp[idx] = null
                        null
                    }
                    1 -> {
                        require(tail.size == 1 && hasLastDisplay[idx]) { "bad canonical tab tail mode 1 len=${tail.size}" }
                        lastDisplayComp[idx]
                    }
                    2 -> {
                        require(tail.size > 1) { "bad canonical tab tail mode 2 len=${tail.size}" }
                        val c = decodeComponent(tail.copyOfRange(1, tail.size))
                        hasLastDisplay[idx] = true
                        lastDisplayComp[idx] = c
                        c
                    }
                    else -> error("bad canonical tab tail $hdr len=${tail.size}")
                }
                out += Peek.playerInfoUpdate(EnumSet.of(Action.UPDATE_GAME_MODE), listOf(Entry(uuid, null, false, 0, gm, null, false, 0, null)))
                out += Peek.playerInfoUpdate(EnumSet.of(Action.UPDATE_LATENCY), listOf(Entry(uuid, null, false, lat, GameType.DEFAULT_MODE, null, false, 0, null)))
                out += Peek.playerInfoUpdate(EnumSet.of(Action.UPDATE_DISPLAY_NAME), listOf(Entry(uuid, null, false, 0, GameType.DEFAULT_MODE, dn, false, 0, null)))
                out += Peek.playerInfoUpdate(EnumSet.of(Action.INITIALIZE_CHAT), listOf(Entry(uuid, null, false, 0, GameType.DEFAULT_MODE, null, false, 0, null)))
                out += Peek.playerInfoUpdate(EnumSet.of(Action.UPDATE_LISTED), listOf(Entry(uuid, null, listed, 0, GameType.DEFAULT_MODE, null, false, 0, null)))
                out += Peek.playerInfoUpdate(EnumSet.of(Action.UPDATE_LIST_ORDER), listOf(Entry(uuid, null, false, 0, GameType.DEFAULT_MODE, null, false, 0, null)))
                return
            }
            val r = LogReader().apply { of(tail, tail.size, 1) }
            val count = hdr and 0x7f
            repeat(count) {
                val tag = r.u8()
                val ord = tag ushr 4
                val v = tag and 0xf
                val a = ACTIONS[ord]
                val e = when (a) {
                    Action.INITIALIZE_CHAT -> {
                        val cs = if (v == 0) null else decodeChatSession(r.blob())
                        Entry(uuid, null, false, 0, GameType.DEFAULT_MODE, null, false, 0, cs)
                    }
                    Action.UPDATE_GAME_MODE ->
                        Entry(uuid, null, false, 0, GameType.byId(v), null, false, 0, null)
                    Action.UPDATE_LISTED ->
                        Entry(uuid, null, v != 0, 0, GameType.DEFAULT_MODE, null, false, 0, null)
                    Action.UPDATE_LATENCY -> {
                        val lat = if (v == 15) r.zz() else v
                        Entry(uuid, null, false, lat, GameType.DEFAULT_MODE, null, false, 0, null)
                    }
                    Action.UPDATE_DISPLAY_NAME -> {
                        val dn = when (v) {
                            0 -> {
                                hasLastDisplay[idx] = true
                                lastDisplayComp[idx] = null
                                null
                            }
                            1 -> {
                                require(hasLastDisplay[idx]) { "tab tail display noop without prior for $idx" }
                                lastDisplayComp[idx]
                            }
                            2 -> {
                                val c = decodeNullableComponent(r.blob())
                                hasLastDisplay[idx] = true
                                lastDisplayComp[idx] = c
                                c
                            }
                            else -> error("bad tab tail display tag $v")
                        }
                        Entry(uuid, null, false, 0, GameType.DEFAULT_MODE, dn, false, 0, null)
                    }
                    Action.UPDATE_LIST_ORDER -> {
                        val lo = if (v == 15) r.zz() else v
                        Entry(uuid, null, false, 0, GameType.DEFAULT_MODE, null, false, lo, null)
                    }
                    Action.UPDATE_HAT ->
                        Entry(uuid, null, false, 0, GameType.DEFAULT_MODE, null, v != 0, 0, null)
                    else -> error("unexpected followup action $a")
                }
                out += Peek.playerInfoUpdate(EnumSet.of(a), listOf(e))
            }
        }

        fun expand(l: Line, out: MutableList<Packet<*>>): Boolean {
            when (l) {
                is TabSkin -> {
                    skins += decodeSkinLine(l)
                }
                is TabAdd -> {
                    val idx = registerUuid(l.uuid)
                    val name = l.name!!
                    lastName[idx] = name
                    lastSkin[idx] = l.skin
                    emitAddAndTail(idx, l.uuid, name, l.skin, l.tail, out)
                }
                is TabReadd0 -> {
                    val uuid = idxToUuid[l.id]
                    val name = lastName[l.id] ?: error("tab.readd0 without prior name for ${l.id}")
                    val skin = lastSkin[l.id]
                    require(skin >= 0) { "tab.readd0 without prior skin for ${l.id}" }
                    emitAddAndTail(l.id, uuid, name, skin, l.tail, out)
                }
                is TabReadd -> {
                    val uuid = idxToUuid[l.id]
                    val name = l.name!!
                    lastName[l.id] = name
                    lastSkin[l.id] = l.skin
                    emitAddAndTail(l.id, uuid, name, l.skin, l.tail, out)
                }
                is TabDnoop -> {
                    val uuid = idxToUuid[l.id]
                    require(hasLastDisplay[l.id]) { "tab.dnoop without prior display name for ${l.id}" }
                    val dn = lastDisplayComp[l.id]
                    val e = Entry(uuid, null, false, 0, GameType.DEFAULT_MODE, dn, false, 0, null)
                    out += Peek.playerInfoUpdate(EnumSet.of(Action.UPDATE_DISPLAY_NAME), listOf(e))
                }
                is TabDisp -> {
                    val uuid = idxToUuid[l.id]
                    val dn = decodeNullableComponent(l.text)
                    hasLastDisplay[l.id] = true
                    lastDisplayComp[l.id] = dn
                    val e = Entry(uuid, null, false, 0, GameType.DEFAULT_MODE, dn, false, 0, null)
                    out += Peek.playerInfoUpdate(EnumSet.of(Action.UPDATE_DISPLAY_NAME), listOf(e))
                }
                is TabUpd -> {
                    val r = LogReader().apply { of(l.data, l.data.size) }
                    val mask = r.u8()
                    val actions = EnumSet.noneOf(Action::class.java)
                    for (a in ACTIONS) if ((mask and (1 shl a.ordinal)) != 0) actions.add(a)
                    val n = r.varint()
                    val entries = ArrayList<Entry>(n)
                    repeat(n) {
                        val uTag = r.varint()
                        val idx: Int
                        val uuid: UUID
                        if ((uTag and 1) == 0) {
                            idx = uTag ushr 1
                            uuid = idxToUuid[idx]
                        } else {
                            uuid = r.uuid()
                            idx = registerUuid(uuid)
                        }
                        var profile: GameProfile? = null
                        var listed = false
                        var latency = 0
                        var gameMode = GameType.DEFAULT_MODE
                        var displayName: Component? = null
                        var showHat = false
                        var listOrder = 0
                        var chatSession: RemoteChatSession.Data? = null
                        for (a in ACTIONS) {
                            if ((mask and (1 shl a.ordinal)) == 0) continue
                            when (a) {
                                Action.ADD_PLAYER -> {
                                    val name = r.str()!!
                                    val pt = r.varint()
                                    val props = when {
                                        pt == 0 -> {
                                            lastName[idx] = name
                                            lastSkin[idx] = 0
                                            PropertyMap.EMPTY
                                        }
                                        pt == 1 -> {
                                            lastName[idx] = null
                                            lastSkin[idx] = -1
                                            decodeProperties(r.blob())
                                        }
                                        else -> {
                                            lastName[idx] = name
                                            lastSkin[idx] = pt - 1
                                            skinProps(pt - 1)
                                        }
                                    }
                                    profile = GameProfile(uuid, name, props)
                                }
                                Action.INITIALIZE_CHAT -> {
                                    chatSession = if (r.u8() == 0) null else decodeChatSession(r.blob())
                                }
                                Action.UPDATE_GAME_MODE -> gameMode = GameType.byId(r.u8())
                                Action.UPDATE_LISTED -> listed = r.u8() != 0
                                Action.UPDATE_LATENCY -> latency = r.zz()
                                Action.UPDATE_DISPLAY_NAME -> {
                                    if (r.u8() == 0) {
                                        require(hasLastDisplay[idx]) { "tab.upd display noop without prior for $idx" }
                                        displayName = lastDisplayComp[idx]
                                    } else {
                                        displayName = decodeNullableComponent(r.blob())
                                        hasLastDisplay[idx] = true
                                        lastDisplayComp[idx] = displayName
                                    }
                                }
                                Action.UPDATE_LIST_ORDER -> listOrder = r.zz()
                                Action.UPDATE_HAT -> showHat = r.u8() != 0
                            }
                        }
                        entries += Entry(uuid, profile, listed, latency, gameMode, displayName, showHat, listOrder, chatSession)
                    }
                    out += Peek.playerInfoUpdate(actions, entries)
                }
                is TabRem -> {
                    val uuids = ArrayList<UUID>(l.ids.size)
                    for (id in l.ids) uuids += idxToUuid[id]
                    out += ClientboundPlayerInfoRemovePacket(uuids)
                }
                is TabRemu -> {
                    val r = LogReader().apply { of(l.data, l.data.size) }
                    val n = r.varint()
                    val uuids = ArrayList<UUID>(n)
                    repeat(n) {
                        val tag = r.varint()
                        uuids += if ((tag and 1) == 0) idxToUuid[tag ushr 1] else r.uuid()
                    }
                    out += ClientboundPlayerInfoRemovePacket(uuids)
                }
                is TabHf -> {
                    if ((l.flags and 1) != 0) lastHeader = decodeComponent(l.header)
                    if ((l.flags and 2) != 0) lastFooter = decodeComponent(l.footer)
                    out += ClientboundTabListPacket(
                        lastHeader ?: error("tab.hf without header"),
                        lastFooter ?: error("tab.hf without footer"),
                    )
                }
                else -> return false
            }
            return true
        }
    }
}
