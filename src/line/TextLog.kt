package adm.line

import io.netty.buffer.Unpooled
import net.minecraft.core.RegistryAccess
import net.minecraft.network.FriendlyByteBuf
import net.minecraft.network.RegistryFriendlyByteBuf
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.ComponentSerialization
import net.minecraft.network.chat.Style
import net.minecraft.network.chat.TextColor
import net.minecraft.network.chat.contents.PlainTextContents
import net.minecraft.network.chat.numbers.NumberFormatTypes
import net.minecraft.network.protocol.Packet
import net.minecraft.network.protocol.game.*
import net.minecraft.world.BossEvent
import net.minecraft.world.scores.DisplaySlot
import net.minecraft.world.scores.Team
import net.minecraft.world.scores.TeamColor
import java.util.Optional
import java.util.UUID

// Stateful 100%-lossless encoder and lockstep Reader for texts, scoreboard, bossbars, and titles:
//   - ClientboundSystemChatPacket: ActionBar repeat suppression (chat.bar0) + plain literal fast path (chat.bar),
//     per-run chat message interning (chat.ref) + compact styled-component tree encoding (chat.msg).
//   - ClientboundSetPlayerTeamPacket: per-run team name interning, exact CHANGE noop (team.noop), exact ADD repeat
//     (team.add0), suffix-only / prefix-only fast paths (team.suffs/suff/prefs/pref), compact Parameters encoding.
//   - ClientboundSetObjectivePacket & ClientboundSetDisplayObjectivePacket: interned objective names and
//     (displayName, renderType, numberFormat) payloads (collapsing animated SKYBLOCK title frames to 3 bytes).
//   - ClientboundSetScorePacket & ClientboundResetScorePacket: interned objective + owner IDs, empty-extra fast path.
//   - ClientboundBossEventPacket: dense bossId per UUID, repeat suppression for progress/style/name/properties,
//     plain-literal fast path for boss bar names.
//   - Titles (Title, Subtitle, Animation, Clear, ActionBarText): repeat suppression + plain-literal fast paths.
object TextLog {
    var stats: HashMap<String, Int>? = null
    // Verification tap for TextCheck (null during ADM_TIME / live play -> zero overhead).
    var rawTap: ((Packet<*>) -> Unit)? = null

    private val write = Encoder.write

    private class BytesKey(val b: ByteArray) {
        private val h = b.contentHashCode()
        override fun hashCode() = h
        override fun equals(other: Any?) = other is BytesKey && b.contentEquals(other.b)
    }

    private class TeamState {
        var lastParams: ClientboundSetPlayerTeamPacket.Parameters? = null
        var lastParamsBytes: ByteArray? = null
        var lastDispBytes: ByteArray? = null
        var lastPrefBytes: ByteArray? = null
        var lastSuffBytes: ByteArray? = null
        var lastAddParamsBytes: ByteArray? = null
        var lastAddPlayers: List<String>? = null
    }

    private class BossState {
        var hasProg = false
        var lastProgBits = 0
        var hasStyle = false
        var lastStyle = 0
        var lastNameBytes: ByteArray? = null
        var hasProp = false
        var lastProp = 0
    }

    private val NAMED_COLORS = arrayOf(
        TextColor.BLACK, TextColor.DARK_BLUE, TextColor.DARK_GREEN, TextColor.DARK_AQUA,
        TextColor.DARK_RED, TextColor.DARK_PURPLE, TextColor.GOLD, TextColor.GRAY,
        TextColor.DARK_GRAY, TextColor.BLUE, TextColor.GREEN, TextColor.AQUA,
        TextColor.RED, TextColor.LIGHT_PURPLE, TextColor.YELLOW, TextColor.WHITE,
    )

    private val ALL_TRUE_STYLE: Style = Style.EMPTY
        .withBold(true).withItalic(true).withUnderlined(true).withStrikethrough(true).withObfuscated(true)

    // SystemChat state
    private var lastBarBytes: ByteArray? = null
    private val chatSeen = HashMap<BytesKey, Int>()
    private var nextChatId = 0

    // Team state
    private val teamIds = HashMap<String, Int>()
    private val teamStates = ArrayList<TeamState>()

    // Objective state
    private val objIds = HashMap<String, Int>()
    private val objValIds = HashMap<BytesKey, Int>()
    private val lastObjVal = ArrayList<Int>()

    // Score owner state
    private val ownerIds = HashMap<String, Int>()

    // BossBar state
    private val bossIds = HashMap<UUID, Int>()
    private val bossStates = ArrayList<BossState>()

    // Title state
    private var lastTitleBytes: ByteArray? = null
    private var lastSubBytes: ByteArray? = null
    private var hasAnim = false
    private var lastFadeIn = 0
    private var lastStay = 0
    private var lastFadeOut = 0

    // Scratch buffers
    private val encBuf = Unpooled.buffer(1024)
    private val blobOut = LogOut()

    fun reset() {
        lastBarBytes = null
        chatSeen.clear()
        nextChatId = 0
        teamIds.clear()
        teamStates.clear()
        objIds.clear()
        objValIds.clear()
        lastObjVal.clear()
        ownerIds.clear()
        bossIds.clear()
        bossStates.clear()
        lastTitleBytes = null
        lastSubBytes = null
        hasAnim = false
        lastFadeIn = 0
        lastStay = 0
        lastFadeOut = 0
    }

    // ---- Compact lossless Component codec ----

    private fun namedColorIdx(c: TextColor): Int {
        for (i in NAMED_COLORS.indices) if (NAMED_COLORS[i] === c) return i
        return -1
    }

    internal fun isPlainLiteral(c: Component): Boolean =
        c.contents is PlainTextContents && c.style.isEmpty && c.siblings.isEmpty()

    private fun isSimpleTree(c: Component): Boolean {
        if (c.contents !is PlainTextContents) return false
        val s = c.style
        if (!s.isEmpty) {
            val col = s.color
            if (col != null && namedColorIdx(col) < 0 && !col.serialize().startsWith("#")) return false
            val stripped = s.withColor(null as TextColor?)
                .withBold(null).withItalic(null).withUnderlined(null).withStrikethrough(null).withObfuscated(null)
            if (!stripped.isEmpty) return false
        }
        val sibs = c.siblings
        for (i in sibs.indices) if (!isSimpleTree(sibs[i])) return false
        return true
    }

    private fun tri(v: Boolean, app: Boolean): Int = if (v) 2 else if (!app) 1 else 0

    private fun writeSimpleNode(out: LogOut, c: Component) {
        val txt = (c.contents as PlainTextContents).text()
        val s = c.style
        val sibs = c.siblings
        val col = s.color
        val colorCode = when {
            col == null -> 0
            else -> {
                val idx = namedColorIdx(col)
                if (idx >= 0) idx + 1 else 17
            }
        }
        val triByte = if (s.isEmpty) 0 else {
            val app = s.applyTo(ALL_TRUE_STYLE)
            val b = tri(s.isBold, app.isBold)
            val i = tri(s.isItalic, app.isItalic)
            val u = tri(s.isUnderlined, app.isUnderlined)
            val st = tri(s.isStrikethrough, app.isStrikethrough)
            val ob = tri(s.isObfuscated, app.isObfuscated)
            b + 3 * (i + 3 * (u + 3 * (st + 3 * ob)))
        }
        val flags = (if (txt.isNotEmpty()) 1 else 0) or
            (if (sibs.isNotEmpty()) 2 else 0) or
            (if (triByte != 0) 4 else 0) or
            (colorCode shl 3)
        out.u8(flags)
        if (triByte != 0) out.u8(triByte)
        if (colorCode == 17) {
            val rgb = col!!.value
            out.u8((rgb ushr 16) and 0xff)
            out.u8((rgb ushr 8) and 0xff)
            out.u8(rgb and 0xff)
        }
        if (txt.isNotEmpty()) out.blob(txt.toByteArray())
        if (sibs.isNotEmpty()) {
            out.varint(sibs.size)
            for (i in sibs.indices) writeSimpleNode(out, sibs[i])
        }
    }

    private fun readSimpleNode(r: LogReader): Component {
        val flags = r.u8()
        val hasText = (flags and 1) != 0
        val hasSibs = (flags and 2) != 0
        val hasTri = (flags and 4) != 0
        val colorCode = flags ushr 3
        var style = Style.EMPTY
        if (hasTri) {
            var t = r.u8()
            val b = t % 3; t /= 3
            val i = t % 3; t /= 3
            val u = t % 3; t /= 3
            val st = t % 3; t /= 3
            val ob = t % 3
            if (b != 0) style = style.withBold(b == 2)
            if (i != 0) style = style.withItalic(i == 2)
            if (u != 0) style = style.withUnderlined(u == 2)
            if (st != 0) style = style.withStrikethrough(st == 2)
            if (ob != 0) style = style.withObfuscated(ob == 2)
        }
        if (colorCode in 1..16) {
            style = style.withColor(NAMED_COLORS[colorCode - 1])
        } else if (colorCode == 17) {
            val rgb = (r.u8() shl 16) or (r.u8() shl 8) or r.u8()
            style = style.withColor(TextColor.fromRgb(rgb))
        }
        val txt = if (hasText) String(r.blob()) else ""
        val comp = if (txt.isEmpty()) Component.empty() else Component.literal(txt)
        if (!style.isEmpty) comp.setStyle(style)
        if (hasSibs) {
            val n = r.varint()
            repeat(n) { comp.append(readSimpleNode(r)) }
        }
        return comp
    }

    private fun encodeCompWire(c: Component, reg: RegistryAccess): ByteArray {
        encBuf.clear()
        ComponentSerialization.TRUSTED_STREAM_CODEC.encode(RegistryFriendlyByteBuf(encBuf, reg), c)
        return ByteArray(encBuf.readableBytes()).also { encBuf.readBytes(it) }
    }

    private fun decodeCompWire(bytes: ByteArray, offset: Int, len: Int, reg: RegistryAccess): Component {
        val buf = RegistryFriendlyByteBuf(Unpooled.wrappedBuffer(bytes, offset, len), reg)
        return ComponentSerialization.TRUSTED_STREAM_CODEC.decode(buf)
    }

    private fun encodeCompBlob(c: Component, reg: RegistryAccess): ByteArray {
        if (isPlainLiteral(c)) {
            val tb = (c.contents as PlainTextContents).text().toByteArray()
            val out = ByteArray(1 + tb.size)
            out[0] = 1
            System.arraycopy(tb, 0, out, 1, tb.size)
            return out
        }
        if (isSimpleTree(c)) {
            blobOut.clear()
            blobOut.u8(2)
            writeSimpleNode(blobOut, c)
            return blobOut.b.copyOf(blobOut.size)
        }
        val raw = encodeCompWire(c, reg)
        val out = ByteArray(1 + raw.size)
        out[0] = 0
        System.arraycopy(raw, 0, out, 1, raw.size)
        return out
    }

    internal fun decodeCompBlob(bytes: ByteArray, reg: RegistryAccess): Component {
        return when (val tag = bytes[0].toInt() and 0xff) {
            0 -> decodeCompWire(bytes, 1, bytes.size - 1, reg)
            1 -> Component.literal(String(bytes, 1, bytes.size - 1))
            2 -> {
                val r = LogReader().apply { of(bytes, bytes.size, 1) }
                readSimpleNode(r)
            }
            else -> error("unknown compact component tag $tag")
        }
    }

    private fun writeCompEmbedded(out: LogOut, c: Component, reg: RegistryAccess) {
        when {
            isPlainLiteral(c) -> {
                out.u8(1)
                out.blob((c.contents as PlainTextContents).text().toByteArray())
            }
            isSimpleTree(c) -> {
                out.u8(2)
                writeSimpleNode(out, c)
            }
            else -> {
                out.u8(0)
                out.blob(encodeCompWire(c, reg))
            }
        }
    }

    private fun readCompEmbedded(r: LogReader, reg: RegistryAccess): Component = when (val tag = r.u8()) {
        0 -> {
            val raw = r.blob()
            decodeCompWire(raw, 0, raw.size, reg)
        }
        1 -> Component.literal(String(r.blob()))
        2 -> readSimpleNode(r)
        else -> error("unknown embedded component tag $tag")
    }

    // ---- 1. SystemChat ----

    fun systemChat(p: ClientboundSystemChatPacket): Boolean {
        if (!Rooms.on) return false
        val reg = Values.registries ?: (if (Encoder.live) Encoder.mc.connection?.registryAccess()?.also { Values.registries = it } else null) ?: return false
        rawTap?.invoke(p)
        val c = p.content()
        val wire = encodeCompWire(c, reg)
        if (p.overlay()) {
            val prev = lastBarBytes
            if (prev != null && wire.contentEquals(prev)) {
                write(ChatBar0)
                stats?.merge("texts: chat.bar0", 1, Int::plus)
            } else {
                lastBarBytes = wire
                if (isPlainLiteral(c)) {
                    write(ChatBar((c.contents as PlainTextContents).text()))
                    stats?.merge("texts: chat.bar", 1, Int::plus)
                } else {
                    write(ChatMsg(1, encodeCompBlob(c, reg)))
                    stats?.merge("texts: chat.msg", 1, Int::plus)
                }
            }
        } else {
            val key = BytesKey(wire)
            val existing = chatSeen[key]
            if (existing != null) {
                write(ChatRef(existing))
                stats?.merge("texts: chat.ref", 1, Int::plus)
            } else {
                chatSeen[key] = nextChatId++
                if (isPlainLiteral(c)) {
                    write(ChatPlain((c.contents as PlainTextContents).text()))
                    stats?.merge("texts: chat.plain", 1, Int::plus)
                } else {
                    write(ChatMsg(0, encodeCompBlob(c, reg)))
                    stats?.merge("texts: chat.msg", 1, Int::plus)
                }
            }
        }
        return true
    }

    // ---- 2. SetPlayerTeam ----

    private fun ensureTeam(name: String): Int {
        teamIds[name]?.let { return it }
        val id = teamStates.size
        teamIds[name] = id
        teamStates += TeamState()
        write(TeamDef(name))
        stats?.merge("texts: team.def", 1, Int::plus)
        return id
    }

    private fun encodeParamsWire(par: ClientboundSetPlayerTeamPacket.Parameters, reg: RegistryAccess): ByteArray {
        encBuf.clear()
        ClientboundSetPlayerTeamPacket.Parameters.STREAM_CODEC.encode(RegistryFriendlyByteBuf(encBuf, reg), par)
        return ByteArray(encBuf.readableBytes()).also { encBuf.readBytes(it) }
    }

    private fun writeParamsCompact(out: LogOut, par: ClientboundSetPlayerTeamPacket.Parameters, reg: RegistryAccess) {
        writeCompEmbedded(out, par.displayName(), reg)
        writeCompEmbedded(out, par.playerPrefix(), reg)
        writeCompEmbedded(out, par.playerSuffix(), reg)
        out.u8(par.options().toInt() and 0xff)
        out.u8((par.nameTagVisibility().ordinal shl 2) or (par.collisionRule().ordinal and 3))
        out.u8(if (par.color().isPresent) par.color().get().ordinal + 1 else 0)
    }

    private fun readParamsCompact(r: LogReader, reg: RegistryAccess): ClientboundSetPlayerTeamPacket.Parameters {
        val disp = readCompEmbedded(r, reg)
        val pref = readCompEmbedded(r, reg)
        val suff = readCompEmbedded(r, reg)
        val opts = r.u8().toByte()
        val vc = r.u8()
        val vis = Team.Visibility.entries[vc ushr 2]
        val col = Team.CollisionRule.entries[vc and 3]
        val clrCode = r.u8()
        val color = if (clrCode == 0) Optional.empty() else Optional.of(TeamColor.entries[clrCode - 1])
        return ClientboundSetPlayerTeamPacket.Parameters(disp, pref, suff, vis, col, color, opts)
    }

    fun playerTeam(p: ClientboundSetPlayerTeamPacket): Boolean {
        if (!Rooms.on) return false
        val reg = Values.registries ?: return false
        val method = when {
            p.getTeamAction() == ClientboundSetPlayerTeamPacket.Action.ADD -> 0
            p.getTeamAction() == ClientboundSetPlayerTeamPacket.Action.REMOVE -> 1
            p.getPlayerAction() == ClientboundSetPlayerTeamPacket.Action.ADD -> 3
            p.getPlayerAction() == ClientboundSetPlayerTeamPacket.Action.REMOVE -> 4
            else -> 2
        }
        rawTap?.invoke(p)
        val id = ensureTeam(p.getName())
        val st = teamStates[id]
        when (method) {
            1 -> {
                write(TeamRem(id))
                stats?.merge("texts: team.rem", 1, Int::plus)
            }
            0 -> {
                val par = p.getParameters().get()
                val parBytes = encodeParamsWire(par, reg)
                val players = p.getPlayers().toList()
                val prevAddBytes = st.lastAddParamsBytes
                if (prevAddBytes != null && parBytes.contentEquals(prevAddBytes) && players == st.lastAddPlayers) {
                    st.lastParams = par
                    st.lastParamsBytes = parBytes
                    st.lastDispBytes = encodeCompWire(par.displayName(), reg)
                    st.lastPrefBytes = encodeCompWire(par.playerPrefix(), reg)
                    st.lastSuffBytes = encodeCompWire(par.playerSuffix(), reg)
                    write(TeamAdd0(id))
                    stats?.merge("texts: team.add0", 1, Int::plus)
                } else {
                    st.lastParams = par
                    st.lastParamsBytes = parBytes
                    st.lastDispBytes = encodeCompWire(par.displayName(), reg)
                    st.lastPrefBytes = encodeCompWire(par.playerPrefix(), reg)
                    st.lastSuffBytes = encodeCompWire(par.playerSuffix(), reg)
                    st.lastAddParamsBytes = parBytes
                    st.lastAddPlayers = players
                    blobOut.clear()
                    writeParamsCompact(blobOut, par, reg)
                    blobOut.varint(players.size)
                    for (pl in players) blobOut.str(pl)
                    write(TeamSet(id, 0, blobOut.b.copyOf(blobOut.size)))
                    stats?.merge("texts: team.set0", 1, Int::plus)
                }
            }
            2 -> {
                val par = p.getParameters().get()
                val parBytes = encodeParamsWire(par, reg)
                val prevBytes = st.lastParamsBytes
                if (prevBytes != null && parBytes.contentEquals(prevBytes)) {
                    write(TeamNoop(id))
                    stats?.merge("texts: team.noop", 1, Int::plus)
                    return true
                }
                val prev = st.lastParams
                val dispBytes = encodeCompWire(par.displayName(), reg)
                val prefBytes = encodeCompWire(par.playerPrefix(), reg)
                val suffBytes = encodeCompWire(par.playerSuffix(), reg)
                val metaSame = prev != null &&
                    st.lastDispBytes != null && dispBytes.contentEquals(st.lastDispBytes) &&
                    par.nameTagVisibility() === prev.nameTagVisibility() &&
                    par.collisionRule() === prev.collisionRule() &&
                    par.color() == prev.color() &&
                    par.options() == prev.options()
                val prefSame = metaSame && st.lastPrefBytes != null && prefBytes.contentEquals(st.lastPrefBytes)
                val suffSame = metaSame && st.lastSuffBytes != null && suffBytes.contentEquals(st.lastSuffBytes)

                st.lastParams = par
                st.lastParamsBytes = parBytes
                st.lastDispBytes = dispBytes
                st.lastPrefBytes = prefBytes
                st.lastSuffBytes = suffBytes

                when {
                    prefSame && !suffSame -> {
                        val s = par.playerSuffix()
                        if (isPlainLiteral(s)) {
                            write(TeamSuffs(id, (s.contents as PlainTextContents).text()))
                            stats?.merge("texts: team.suffs", 1, Int::plus)
                        } else {
                            write(TeamSuff(id, encodeCompBlob(s, reg)))
                            stats?.merge("texts: team.suff", 1, Int::plus)
                        }
                    }
                    !prefSame && suffSame -> {
                        val pr = par.playerPrefix()
                        if (isPlainLiteral(pr)) {
                            write(TeamPrefs(id, (pr.contents as PlainTextContents).text()))
                            stats?.merge("texts: team.prefs", 1, Int::plus)
                        } else {
                            write(TeamPref(id, encodeCompBlob(pr, reg)))
                            stats?.merge("texts: team.pref", 1, Int::plus)
                        }
                    }
                    else -> {
                        blobOut.clear()
                        writeParamsCompact(blobOut, par, reg)
                        write(TeamSet(id, 2, blobOut.b.copyOf(blobOut.size)))
                        stats?.merge("texts: team.set2", 1, Int::plus)
                    }
                }
            }
            3, 4 -> {
                val players = p.getPlayers()
                blobOut.clear()
                blobOut.varint(players.size)
                for (pl in players) blobOut.str(pl)
                write(TeamSet(id, method, blobOut.b.copyOf(blobOut.size)))
                stats?.merge("texts: team.ply", 1, Int::plus)
            }
        }
        return true
    }

    // ---- 3. SetObjective & SetDisplayObjective ----

    private fun ensureObj(name: String): Int {
        objIds[name]?.let { return it }
        val id = lastObjVal.size
        objIds[name] = id
        lastObjVal += -1
        write(ObjDef(name))
        stats?.merge("texts: obj.def", 1, Int::plus)
        return id
    }

    fun setObjective(p: ClientboundSetObjectivePacket): Boolean {
        if (!Rooms.on) return false
        val reg = Values.registries ?: return false
        val method = p.getMethod()
        if (method !in 0..2) return false
        rawTap?.invoke(p)
        val objId = ensureObj(p.getObjectiveName())
        if (method == 1) {
            write(ObjRem(objId))
            stats?.merge("texts: obj.rem", 1, Int::plus)
            return true
        }
        encBuf.clear()
        val buf = RegistryFriendlyByteBuf(encBuf, reg)
        ComponentSerialization.TRUSTED_STREAM_CODEC.encode(buf, p.getDisplayName())
        buf.writeVarInt(p.getRenderType().ordinal)
        NumberFormatTypes.OPTIONAL_STREAM_CODEC.encode(buf, p.getNumberFormat())
        val valBytes = ByteArray(encBuf.readableBytes()).also { encBuf.readBytes(it) }
        val key = BytesKey(valBytes)
        val valId = objValIds[key] ?: objValIds.size.also { vid ->
            objValIds[key] = vid
            write(ObjVal(valBytes))
            stats?.merge("texts: obj.val", 1, Int::plus)
        }
        if (method == 0) {
            lastObjVal[objId] = valId
            write(ObjAdd(objId, valId))
            stats?.merge("texts: obj.add", 1, Int::plus)
        } else {
            if (lastObjVal[objId] == valId) {
                write(ObjNoop(objId))
                stats?.merge("texts: obj.noop", 1, Int::plus)
            } else {
                lastObjVal[objId] = valId
                write(ObjCh(objId, valId))
                stats?.merge("texts: obj.ch", 1, Int::plus)
            }
        }
        return true
    }

    fun setDisplayObjective(p: ClientboundSetDisplayObjectivePacket): Boolean {
        if (!Rooms.on) return false
        val slotId = p.getSlot().id()
        if (slotId !in 0..255) return false
        rawTap?.invoke(p)
        val name = p.getObjectiveName()
        val id = if (name == null) 0 else ensureObj(name) + 1
        write(ObjDisp(slotId, id))
        stats?.merge("texts: obj.disp", 1, Int::plus)
        return true
    }

    // ---- 4. SetScore & ResetScore ----

    private fun ensureOwner(name: String): Int {
        ownerIds[name]?.let { return it }
        val id = ownerIds.size
        ownerIds[name] = id
        write(ScoreOwner(name))
        stats?.merge("texts: score.owner", 1, Int::plus)
        return id
    }

    fun setScore(p: ClientboundSetScorePacket): Boolean {
        if (!Rooms.on) return false
        val hasExtra = p.display().isPresent || p.numberFormat().isPresent
        val reg = if (hasExtra) Values.registries ?: return false else null
        rawTap?.invoke(p)
        val objId = ensureObj(p.objectiveName())
        val ownerId = ensureOwner(p.owner())
        if (!hasExtra) {
            write(ScoreSet(objId, ownerId, p.score()))
            stats?.merge("texts: score.set", 1, Int::plus)
        } else {
            encBuf.clear()
            val buf = RegistryFriendlyByteBuf(encBuf, reg!!)
            ComponentSerialization.TRUSTED_OPTIONAL_STREAM_CODEC.encode(buf, p.display())
            NumberFormatTypes.OPTIONAL_STREAM_CODEC.encode(buf, p.numberFormat())
            val extra = ByteArray(encBuf.readableBytes()).also { encBuf.readBytes(it) }
            write(ScoreFull(objId, ownerId, p.score(), extra))
            stats?.merge("texts: score.full", 1, Int::plus)
        }
        return true
    }

    fun resetScore(p: ClientboundResetScorePacket): Boolean {
        if (!Rooms.on) return false
        rawTap?.invoke(p)
        val ownerId = ensureOwner(p.owner())
        val objName = p.objectiveName()
        val obj = if (objName == null) 0 else ensureObj(objName) + 1
        write(ScoreRst(ownerId, obj))
        stats?.merge("texts: score.rst", 1, Int::plus)
        return true
    }

    // ---- 5. BossEvent ----

    private fun ensureBoss(uuid: UUID): Int {
        bossIds[uuid]?.let { return it }
        val id = bossStates.size
        bossIds[uuid] = id
        bossStates += BossState()
        write(BossDef(uuid))
        stats?.merge("texts: boss.def", 1, Int::plus)
        return id
    }

    private val bossHandler = object : ClientboundBossEventPacket.Handler {
        override fun add(
            id: UUID,
            name: Component,
            progress: Float,
            color: BossEvent.BossBarColor,
            overlay: BossEvent.BossBarOverlay,
            darken: Boolean,
            music: Boolean,
            fog: Boolean,
        ) {
            val reg = Values.registries!!
            val bid = ensureBoss(id)
            val st = bossStates[bid]
            val style = (color.ordinal shl 3) or overlay.ordinal
            val flags = (if (darken) 1 else 0) or (if (music) 2 else 0) or (if (fog) 4 else 0)
            st.hasProg = true
            st.lastProgBits = progress.toRawBits()
            st.hasStyle = true
            st.lastStyle = style
            st.lastNameBytes = encodeCompWire(name, reg)
            st.hasProp = true
            st.lastProp = flags
            write(BossAdd(bid, progress, style, flags, encodeCompBlob(name, reg)))
            stats?.merge("texts: boss.add", 1, Int::plus)
        }

        override fun remove(id: UUID) {
            val bid = ensureBoss(id)
            write(BossRem(bid))
            stats?.merge("texts: boss.rem", 1, Int::plus)
        }

        override fun updateProgress(id: UUID, progress: Float) {
            val bid = ensureBoss(id)
            val st = bossStates[bid]
            val bits = progress.toRawBits()
            if (st.hasProg && st.lastProgBits == bits) {
                write(BossProg0(bid))
                stats?.merge("texts: boss.prog0", 1, Int::plus)
            } else {
                st.hasProg = true
                st.lastProgBits = bits
                write(BossProg(bid, progress))
                stats?.merge("texts: boss.prog", 1, Int::plus)
            }
        }

        override fun updateName(id: UUID, name: Component) {
            val reg = Values.registries!!
            val bid = ensureBoss(id)
            val st = bossStates[bid]
            val wire = encodeCompWire(name, reg)
            val prev = st.lastNameBytes
            if (prev != null && wire.contentEquals(prev)) {
                write(BossName0(bid))
                stats?.merge("texts: boss.name0", 1, Int::plus)
            } else {
                st.lastNameBytes = wire
                if (isPlainLiteral(name)) {
                    write(BossNames(bid, (name.contents as PlainTextContents).text()))
                    stats?.merge("texts: boss.names", 1, Int::plus)
                } else {
                    write(BossName(bid, encodeCompBlob(name, reg)))
                    stats?.merge("texts: boss.name", 1, Int::plus)
                }
            }
        }

        override fun updateStyle(id: UUID, color: BossEvent.BossBarColor, overlay: BossEvent.BossBarOverlay) {
            val bid = ensureBoss(id)
            val st = bossStates[bid]
            val style = (color.ordinal shl 3) or overlay.ordinal
            if (st.hasStyle && st.lastStyle == style) {
                write(BossStyle0(bid))
                stats?.merge("texts: boss.style0", 1, Int::plus)
            } else {
                st.hasStyle = true
                st.lastStyle = style
                write(BossStyle(bid, style))
                stats?.merge("texts: boss.style", 1, Int::plus)
            }
        }

        override fun updateProperties(id: UUID, darken: Boolean, music: Boolean, fog: Boolean) {
            val bid = ensureBoss(id)
            val st = bossStates[bid]
            val flags = (if (darken) 1 else 0) or (if (music) 2 else 0) or (if (fog) 4 else 0)
            if (st.hasProp && st.lastProp == flags) {
                write(BossProp0(bid))
                stats?.merge("texts: boss.prop0", 1, Int::plus)
            } else {
                st.hasProp = true
                st.lastProp = flags
                write(BossProp(bid, flags))
                stats?.merge("texts: boss.prop", 1, Int::plus)
            }
        }
    }

    fun bossEvent(p: ClientboundBossEventPacket): Boolean {
        if (!Rooms.on) return false
        if (Values.registries == null) return false
        rawTap?.invoke(p)
        p.dispatch(bossHandler)
        return true
    }

    // ---- 6. Titles ----

    fun titleText(p: ClientboundSetTitleTextPacket): Boolean {
        if (!Rooms.on) return false
        val reg = Values.registries ?: return false
        rawTap?.invoke(p)
        val c = p.text()
        val wire = encodeCompWire(c, reg)
        val prev = lastTitleBytes
        if (prev != null && wire.contentEquals(prev)) {
            write(TitleTxt0)
            stats?.merge("texts: title.txt0", 1, Int::plus)
        } else {
            lastTitleBytes = wire
            if (isPlainLiteral(c)) {
                write(TitleTxts((c.contents as PlainTextContents).text()))
                stats?.merge("texts: title.txts", 1, Int::plus)
            } else {
                write(TitleTxt(encodeCompBlob(c, reg)))
                stats?.merge("texts: title.txt", 1, Int::plus)
            }
        }
        return true
    }

    fun subtitleText(p: ClientboundSetSubtitleTextPacket): Boolean {
        if (!Rooms.on) return false
        val reg = Values.registries ?: return false
        rawTap?.invoke(p)
        val c = p.text()
        val wire = encodeCompWire(c, reg)
        val prev = lastSubBytes
        if (prev != null && wire.contentEquals(prev)) {
            write(TitleSub0)
            stats?.merge("texts: title.sub0", 1, Int::plus)
        } else {
            lastSubBytes = wire
            if (isPlainLiteral(c)) {
                write(TitleSubs((c.contents as PlainTextContents).text()))
                stats?.merge("texts: title.subs", 1, Int::plus)
            } else {
                write(TitleSub(encodeCompBlob(c, reg)))
                stats?.merge("texts: title.sub", 1, Int::plus)
            }
        }
        return true
    }

    fun titleAnimation(p: ClientboundSetTitlesAnimationPacket): Boolean {
        if (!Rooms.on) return false
        rawTap?.invoke(p)
        val fi = p.getFadeIn()
        val st = p.getStay()
        val fo = p.getFadeOut()
        if (hasAnim && fi == lastFadeIn && st == lastStay && fo == lastFadeOut) {
            write(TitleAnim0)
            stats?.merge("texts: title.anim0", 1, Int::plus)
        } else {
            hasAnim = true
            lastFadeIn = fi
            lastStay = st
            lastFadeOut = fo
            write(TitleAnim(fi, st, fo))
            stats?.merge("texts: title.anim", 1, Int::plus)
        }
        return true
    }

    fun clearTitles(p: ClientboundClearTitlesPacket): Boolean {
        if (!Rooms.on) return false
        rawTap?.invoke(p)
        write(TitleClr(if (p.shouldResetTimes()) 1 else 0))
        stats?.merge("texts: title.clr", 1, Int::plus)
        return true
    }

    fun actionBarText(p: ClientboundSetActionBarTextPacket): Boolean {
        if (!Rooms.on) return false
        val reg = Values.registries ?: return false
        rawTap?.invoke(p)
        write(TitleBar(encodeCompBlob(p.text(), reg)))
        stats?.merge("texts: title.bar", 1, Int::plus)
        return true
    }

    // Lockstep decoder mirroring TextLog's state machine to reconstruct exact MC packets.
    class Reader {
        private class RTeam(val name: String) {
            var lastParams: ClientboundSetPlayerTeamPacket.Parameters? = null
            var lastAddParams: ClientboundSetPlayerTeamPacket.Parameters? = null
            var lastAddPlayers: List<String>? = null
        }

        private class RBoss(val uuid: UUID) {
            var lastProg = 0f
            var lastStyle = 0
            var lastName: Component = Component.empty()
            var lastProp = 0
        }

        private var lastBar: Component = Component.empty()
        private val chatHistory = ArrayList<Component>()
        private val teams = ArrayList<RTeam>()
        private val objNames = ArrayList<String>()
        private val objVals = ArrayList<ByteArray>()
        private val lastObjVal = ArrayList<Int>()
        private val owners = ArrayList<String>()
        private val bosses = ArrayList<RBoss>()
        private var lastTitle: Component = Component.empty()
        private var lastSub: Component = Component.empty()
        private var lastFadeIn = 0
        private var lastStay = 0
        private var lastFadeOut = 0

        private val buf = Unpooled.buffer(1024)

        fun reset() {
            lastBar = Component.empty()
            chatHistory.clear()
            teams.clear()
            objNames.clear()
            objVals.clear()
            lastObjVal.clear()
            owners.clear()
            bosses.clear()
            lastTitle = Component.empty()
            lastSub = Component.empty()
            lastFadeIn = 0
            lastStay = 0
            lastFadeOut = 0
        }

        private fun buildTeam(
            name: String,
            method: Int,
            params: ClientboundSetPlayerTeamPacket.Parameters?,
            players: List<String>?,
            reg: RegistryAccess,
        ): ClientboundSetPlayerTeamPacket {
            buf.clear()
            val rb = RegistryFriendlyByteBuf(buf, reg)
            rb.writeUtf(name)
            rb.writeByte(method)
            if (method == 0 || method == 2) {
                ClientboundSetPlayerTeamPacket.Parameters.STREAM_CODEC.encode(rb, params!!)
            }
            if (method == 0 || method == 3 || method == 4) {
                val pl = players!!
                rb.writeVarInt(pl.size)
                for (s in pl) rb.writeUtf(s)
            }
            return ClientboundSetPlayerTeamPacket.STREAM_CODEC.decode(rb)
        }

        private fun buildObjective(name: String, method: Int, valBytes: ByteArray?, reg: RegistryAccess): ClientboundSetObjectivePacket {
            buf.clear()
            val rb = RegistryFriendlyByteBuf(buf, reg)
            rb.writeUtf(name)
            rb.writeByte(method)
            if (method == 0 || method == 2) {
                rb.writeBytes(valBytes!!)
            }
            return ClientboundSetObjectivePacket.STREAM_CODEC.decode(rb)
        }

        private fun buildDisplayObjective(slotId: Int, objName: String): ClientboundSetDisplayObjectivePacket {
            buf.clear()
            val fb = FriendlyByteBuf(buf)
            fb.writeById(DisplaySlot::id, DisplaySlot.BY_ID.apply(slotId))
            fb.writeUtf(objName)
            return ClientboundSetDisplayObjectivePacket.STREAM_CODEC.decode(fb)
        }

        private fun buildBoss(
            uuid: UUID,
            opOrd: Int,
            reg: RegistryAccess,
            writePayload: (RegistryFriendlyByteBuf) -> Unit,
        ): ClientboundBossEventPacket {
            buf.clear()
            val rb = RegistryFriendlyByteBuf(buf, reg)
            rb.writeUUID(uuid)
            rb.writeVarInt(opOrd)
            writePayload(rb)
            return ClientboundBossEventPacket.STREAM_CODEC.decode(rb)
        }

        fun expand(l: Line, out: MutableList<Packet<*>>): Boolean {
            when (l) {
                is ChatBar0 -> out += ClientboundSystemChatPacket(lastBar, true)
                is ChatBar -> {
                    val c = Component.literal(l.text!!)
                    lastBar = c
                    out += ClientboundSystemChatPacket(c, true)
                }
                is ChatPlain -> {
                    val c = Component.literal(l.text!!)
                    chatHistory += c
                    out += ClientboundSystemChatPacket(c, false)
                }
                is ChatMsg -> {
                    val reg = Values.registries ?: error("TextLog.Reader needs registries")
                    val c = decodeCompBlob(l.data, reg)
                    val ov = l.overlay != 0
                    if (ov) lastBar = c else chatHistory += c
                    out += ClientboundSystemChatPacket(c, ov)
                }
                is ChatRef -> out += ClientboundSystemChatPacket(chatHistory[l.id], false)

                is TeamDef -> teams += RTeam(l.name!!)
                is TeamRem -> {
                    val reg = Values.registries ?: error("TextLog.Reader needs registries")
                    out += buildTeam(teams[l.id].name, 1, null, null, reg)
                }
                is TeamNoop -> {
                    val reg = Values.registries ?: error("TextLog.Reader needs registries")
                    val st = teams[l.id]
                    out += buildTeam(st.name, 2, st.lastParams!!, null, reg)
                }
                is TeamAdd0 -> {
                    val reg = Values.registries ?: error("TextLog.Reader needs registries")
                    val st = teams[l.id]
                    st.lastParams = st.lastAddParams
                    out += buildTeam(st.name, 0, st.lastAddParams!!, st.lastAddPlayers!!, reg)
                }
                is TeamSuffs -> {
                    val reg = Values.registries ?: error("TextLog.Reader needs registries")
                    val st = teams[l.id]
                    val prev = st.lastParams!!
                    val next = ClientboundSetPlayerTeamPacket.Parameters(
                        prev.displayName(), prev.playerPrefix(), Component.literal(l.text!!),
                        prev.nameTagVisibility(), prev.collisionRule(), prev.color(), prev.options(),
                    )
                    st.lastParams = next
                    out += buildTeam(st.name, 2, next, null, reg)
                }
                is TeamSuff -> {
                    val reg = Values.registries ?: error("TextLog.Reader needs registries")
                    val st = teams[l.id]
                    val prev = st.lastParams!!
                    val next = ClientboundSetPlayerTeamPacket.Parameters(
                        prev.displayName(), prev.playerPrefix(), decodeCompBlob(l.data, reg),
                        prev.nameTagVisibility(), prev.collisionRule(), prev.color(), prev.options(),
                    )
                    st.lastParams = next
                    out += buildTeam(st.name, 2, next, null, reg)
                }
                is TeamPrefs -> {
                    val reg = Values.registries ?: error("TextLog.Reader needs registries")
                    val st = teams[l.id]
                    val prev = st.lastParams!!
                    val next = ClientboundSetPlayerTeamPacket.Parameters(
                        prev.displayName(), Component.literal(l.text!!), prev.playerSuffix(),
                        prev.nameTagVisibility(), prev.collisionRule(), prev.color(), prev.options(),
                    )
                    st.lastParams = next
                    out += buildTeam(st.name, 2, next, null, reg)
                }
                is TeamPref -> {
                    val reg = Values.registries ?: error("TextLog.Reader needs registries")
                    val st = teams[l.id]
                    val prev = st.lastParams!!
                    val next = ClientboundSetPlayerTeamPacket.Parameters(
                        prev.displayName(), decodeCompBlob(l.data, reg), prev.playerSuffix(),
                        prev.nameTagVisibility(), prev.collisionRule(), prev.color(), prev.options(),
                    )
                    st.lastParams = next
                    out += buildTeam(st.name, 2, next, null, reg)
                }
                is TeamSet -> {
                    val reg = Values.registries ?: error("TextLog.Reader needs registries")
                    val st = teams[l.id]
                    val r = LogReader().apply { of(l.data, l.data.size, 0) }
                    when (l.method) {
                        0 -> {
                            val par = readParamsCompact(r, reg)
                            val n = r.varint()
                            val players = List(n) { r.str()!! }
                            st.lastParams = par
                            st.lastAddParams = par
                            st.lastAddPlayers = players
                            out += buildTeam(st.name, 0, par, players, reg)
                        }
                        2 -> {
                            val par = readParamsCompact(r, reg)
                            st.lastParams = par
                            out += buildTeam(st.name, 2, par, null, reg)
                        }
                        3, 4 -> {
                            val n = r.varint()
                            val players = List(n) { r.str()!! }
                            out += buildTeam(st.name, l.method, null, players, reg)
                        }
                        else -> error("unexpected team.set method ${l.method}")
                    }
                }

                is ObjDef -> {
                    objNames += l.name!!
                    lastObjVal += -1
                }
                is ObjVal -> objVals += l.data
                is ObjAdd -> {
                    val reg = Values.registries ?: error("TextLog.Reader needs registries")
                    lastObjVal[l.id] = l.v
                    out += buildObjective(objNames[l.id], 0, objVals[l.v], reg)
                }
                is ObjRem -> {
                    val reg = Values.registries ?: error("TextLog.Reader needs registries")
                    out += buildObjective(objNames[l.id], 1, null, reg)
                }
                is ObjCh -> {
                    val reg = Values.registries ?: error("TextLog.Reader needs registries")
                    lastObjVal[l.id] = l.v
                    out += buildObjective(objNames[l.id], 2, objVals[l.v], reg)
                }
                is ObjNoop -> {
                    val reg = Values.registries ?: error("TextLog.Reader needs registries")
                    val vid = lastObjVal[l.id]
                    out += buildObjective(objNames[l.id], 2, objVals[vid], reg)
                }
                is ObjDisp -> {
                    val name = if (l.id == 0) "" else objNames[l.id - 1]
                    out += buildDisplayObjective(l.slot, name)
                }

                is ScoreOwner -> owners += l.name!!
                is ScoreSet -> {
                    out += ClientboundSetScorePacket(owners[l.owner], objNames[l.obj], l.score, Optional.empty(), Optional.empty())
                }
                is ScoreFull -> {
                    val reg = Values.registries ?: error("TextLog.Reader needs registries")
                    val rb = RegistryFriendlyByteBuf(Unpooled.wrappedBuffer(l.extra), reg)
                    val disp = ComponentSerialization.TRUSTED_OPTIONAL_STREAM_CODEC.decode(rb)
                    val fmt = NumberFormatTypes.OPTIONAL_STREAM_CODEC.decode(rb)
                    out += ClientboundSetScorePacket(owners[l.owner], objNames[l.obj], l.score, disp, fmt)
                }
                is ScoreRst -> {
                    val objName = if (l.obj == 0) null else objNames[l.obj - 1]
                    out += ClientboundResetScorePacket(owners[l.owner], objName)
                }

                is BossDef -> bosses += RBoss(l.uuid)
                is BossAdd -> {
                    val reg = Values.registries ?: error("TextLog.Reader needs registries")
                    val st = bosses[l.id]
                    val name = decodeCompBlob(l.name, reg)
                    st.lastProg = l.progress
                    st.lastStyle = l.style
                    st.lastName = name
                    st.lastProp = l.flags
                    out += buildBoss(st.uuid, 0, reg) { rb ->
                        ComponentSerialization.TRUSTED_STREAM_CODEC.encode(rb, name)
                        rb.writeFloat(l.progress)
                        rb.writeVarInt(l.style ushr 3)
                        rb.writeVarInt(l.style and 7)
                        rb.writeByte(l.flags)
                    }
                }
                is BossRem -> {
                    val reg = Values.registries ?: error("TextLog.Reader needs registries")
                    out += buildBoss(bosses[l.id].uuid, 1, reg) {}
                }
                is BossProg0 -> {
                    val reg = Values.registries ?: error("TextLog.Reader needs registries")
                    val st = bosses[l.id]
                    out += buildBoss(st.uuid, 2, reg) { rb -> rb.writeFloat(st.lastProg) }
                }
                is BossProg -> {
                    val reg = Values.registries ?: error("TextLog.Reader needs registries")
                    val st = bosses[l.id]
                    st.lastProg = l.progress
                    out += buildBoss(st.uuid, 2, reg) { rb -> rb.writeFloat(l.progress) }
                }
                is BossName0 -> {
                    val reg = Values.registries ?: error("TextLog.Reader needs registries")
                    val st = bosses[l.id]
                    out += buildBoss(st.uuid, 3, reg) { rb -> ComponentSerialization.TRUSTED_STREAM_CODEC.encode(rb, st.lastName) }
                }
                is BossNames -> {
                    val reg = Values.registries ?: error("TextLog.Reader needs registries")
                    val st = bosses[l.id]
                    val name = Component.literal(l.text!!)
                    st.lastName = name
                    out += buildBoss(st.uuid, 3, reg) { rb -> ComponentSerialization.TRUSTED_STREAM_CODEC.encode(rb, name) }
                }
                is BossName -> {
                    val reg = Values.registries ?: error("TextLog.Reader needs registries")
                    val st = bosses[l.id]
                    val name = decodeCompBlob(l.data, reg)
                    st.lastName = name
                    out += buildBoss(st.uuid, 3, reg) { rb -> ComponentSerialization.TRUSTED_STREAM_CODEC.encode(rb, name) }
                }
                is BossStyle0 -> {
                    val reg = Values.registries ?: error("TextLog.Reader needs registries")
                    val st = bosses[l.id]
                    out += buildBoss(st.uuid, 4, reg) { rb ->
                        rb.writeVarInt(st.lastStyle ushr 3)
                        rb.writeVarInt(st.lastStyle and 7)
                    }
                }
                is BossStyle -> {
                    val reg = Values.registries ?: error("TextLog.Reader needs registries")
                    val st = bosses[l.id]
                    st.lastStyle = l.style
                    out += buildBoss(st.uuid, 4, reg) { rb ->
                        rb.writeVarInt(l.style ushr 3)
                        rb.writeVarInt(l.style and 7)
                    }
                }
                is BossProp0 -> {
                    val reg = Values.registries ?: error("TextLog.Reader needs registries")
                    val st = bosses[l.id]
                    out += buildBoss(st.uuid, 5, reg) { rb -> rb.writeByte(st.lastProp) }
                }
                is BossProp -> {
                    val reg = Values.registries ?: error("TextLog.Reader needs registries")
                    val st = bosses[l.id]
                    st.lastProp = l.flags
                    out += buildBoss(st.uuid, 5, reg) { rb -> rb.writeByte(l.flags) }
                }

                is TitleTxt0 -> out += ClientboundSetTitleTextPacket(lastTitle)
                is TitleTxts -> {
                    val c = Component.literal(l.text!!)
                    lastTitle = c
                    out += ClientboundSetTitleTextPacket(c)
                }
                is TitleTxt -> {
                    val reg = Values.registries ?: error("TextLog.Reader needs registries")
                    val c = decodeCompBlob(l.data, reg)
                    lastTitle = c
                    out += ClientboundSetTitleTextPacket(c)
                }
                is TitleSub0 -> out += ClientboundSetSubtitleTextPacket(lastSub)
                is TitleSubs -> {
                    val c = Component.literal(l.text!!)
                    lastSub = c
                    out += ClientboundSetSubtitleTextPacket(c)
                }
                is TitleSub -> {
                    val reg = Values.registries ?: error("TextLog.Reader needs registries")
                    val c = decodeCompBlob(l.data, reg)
                    lastSub = c
                    out += ClientboundSetSubtitleTextPacket(c)
                }
                is TitleAnim0 -> out += ClientboundSetTitlesAnimationPacket(lastFadeIn, lastStay, lastFadeOut)
                is TitleAnim -> {
                    lastFadeIn = l.fadeIn
                    lastStay = l.stay
                    lastFadeOut = l.fadeOut
                    out += ClientboundSetTitlesAnimationPacket(l.fadeIn, l.stay, l.fadeOut)
                }
                is TitleClr -> out += ClientboundClearTitlesPacket(l.reset != 0)
                is TitleBar -> {
                    val reg = Values.registries ?: error("TextLog.Reader needs registries")
                    out += ClientboundSetActionBarTextPacket(decodeCompBlob(l.data, reg))
                }
                else -> return false
            }
            return true
        }
    }
}
