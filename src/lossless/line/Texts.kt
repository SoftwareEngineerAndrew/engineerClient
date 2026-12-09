package adm.line

import adm.line.Encoder.raw
import adm.line.Values.json
import adm.line.Values.key
import adm.line.Values.text
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.numbers.NumberFormatTypes
import net.minecraft.network.protocol.common.*
import net.minecraft.network.protocol.game.*
import net.minecraft.world.BossEvent
import java.util.UUID

data class Chat(val text: Text, val overlay: Boolean) : Event
data class PlayerChat(val sender: UUID, val index: Int, val body: String, val unsigned: Text?, val type: String, val name: Text, val target: Text?) : Event
data class DisguisedChat(val text: Text, val type: String, val name: Text, val target: Text?) : Event
data class Unchat(val id: Int) : Event
data class Bar(val text: Text) : Event
data class Title(val text: Text) : Event
data class Subtitle(val text: Text) : Event
data class TitleTimes(val fadeIn: Int, val stay: Int, val fadeOut: Int) : Event
data class Untitle(val reset: Boolean) : Event
data class TabText(val header: Text, val footer: Text) : Event
data class Boss(val uuid: UUID, val op: String, val name: Text?, val progress: Float, val color: String?, val overlay: String?, val flags: Int) : Event
data class Objective(val name: String, val method: Int, val display: Text?, val render: String?, val format: String?) : Event
data class Display(val slot: String, val objective: String?) : Event
data class Score(val owner: String, val objective: String, val score: Int, val display: Text?, val format: String?) : Event
data class Unscore(val owner: String, val objective: String?) : Event
data class Team(val name: String, val team: String?, val players: String?, val names: List<String>, val display: Text?, val prefix: Text?, val suffix: Text?, val tags: String?, val collision: String?, val color: String?, val options: Int) : Event
data class Dialog(val json: String?) : Event

interface Texts : Family {
    // vanilla /msg and /teammsg chat types
    private fun privateType(key: String) = "msg_command" in key
    override fun handleSystemChat(p: ClientboundSystemChatPacket) {
        if (!p.overlay() && Encoder.hides(p.content().string)) return Encoder.drop()
        if (Rooms.on) {
            if (p.overlay()) Encoder.emitTs()
            else RunManifest.onChat(Encoder.tick, p.content())
        }
        if (TextLog.systemChat(p)) Encoder.claim()
        raw { Chat(text(p.content()), p.overlay()) }
    }
    override fun handlePlayerChat(p: ClientboundPlayerChatPacket) {
        if (privateType(key(p.chatType().chatType())) || Encoder.hides(p.body().content()) || p.unsignedContent().map { Encoder.hides(it.string) }.orElse(false)) return Encoder.drop()
        raw { p.chatType().let { PlayerChat(p.sender(), p.index(), p.body().content(), text(p.unsignedContent()), key(it.chatType()), text(it.name()), text(it.targetName())) } }
    }
    override fun handleDisguisedChat(p: ClientboundDisguisedChatPacket) {
        if (privateType(key(p.chatType().chatType())) || Encoder.hides(p.message().string)) return Encoder.drop()
        raw { p.chatType().let { DisguisedChat(text(p.message()), key(it.chatType()), text(it.name()), text(it.targetName())) } }
    }
    override fun handleDeleteChat(p: ClientboundDeleteChatPacket) = raw { Unchat(p.messageSignature().id()) }
    override fun setActionBarText(p: ClientboundSetActionBarTextPacket) {
        if (TextLog.actionBarText(p)) Encoder.claim()
        raw { Bar(text(p.text())) }
    }
    override fun setTitleText(p: ClientboundSetTitleTextPacket) {
        if (TextLog.titleText(p)) Encoder.claim()
        raw { Title(text(p.text())) }
    }
    override fun setSubtitleText(p: ClientboundSetSubtitleTextPacket) {
        if (TextLog.subtitleText(p)) Encoder.claim()
        raw { Subtitle(text(p.text())) }
    }
    override fun setTitlesAnimation(p: ClientboundSetTitlesAnimationPacket) {
        if (TextLog.titleAnimation(p)) Encoder.claim()
        raw { TitleTimes(p.getFadeIn(), p.getStay(), p.getFadeOut()) }
    }
    override fun handleTitlesClear(p: ClientboundClearTitlesPacket) {
        if (TextLog.clearTitles(p)) Encoder.claim()
        raw { Untitle(p.shouldResetTimes()) }
    }
    override fun handleTabListCustomisation(p: ClientboundTabListPacket) {
        if (TabLog.tabList(p)) Encoder.claim()
        raw { TabText(text(p.header()), text(p.footer())) }
    }
    override fun handleBossUpdate(p: ClientboundBossEventPacket) {
        if (TextLog.bossEvent(p)) Encoder.claim()
        p.dispatch(boss)
    }
    override fun handleAddObjective(p: ClientboundSetObjectivePacket) {
        if (TextLog.setObjective(p)) Encoder.claim()
        raw { Objective(p.getObjectiveName(), p.getMethod(), text(p.getDisplayName()), p.getRenderType().name, p.getNumberFormat().map { json(NumberFormatTypes.CODEC, it) }.orElse(null)) }
    }
    override fun handleSetDisplayObjective(p: ClientboundSetDisplayObjectivePacket) {
        if (TextLog.setDisplayObjective(p)) Encoder.claim()
        raw { Display(p.getSlot().name, p.getObjectiveName()) }
    }
    override fun handleSetScore(p: ClientboundSetScorePacket) {
        if (TextLog.setScore(p)) Encoder.claim()
        raw { Score(p.owner(), p.objectiveName(), p.score(), text(p.display()), p.numberFormat().map { json(NumberFormatTypes.CODEC, it) }.orElse(null)) }
    }
    override fun handleResetScore(p: ClientboundResetScorePacket) {
        if (TextLog.resetScore(p)) Encoder.claim()
        raw { Unscore(p.owner(), p.objectiveName()) }
    }
    override fun handleSetPlayerTeamPacket(p: ClientboundSetPlayerTeamPacket) {
        if (Rooms.on) RunManifest.onTeam(p)
        if (TextLog.playerTeam(p)) Encoder.claim()
        raw { team(p) }
    }
    override fun handleShowDialog(p: ClientboundShowDialogPacket) = raw { Dialog(p.dialog().toString()) }
    override fun handleClearDialog(p: ClientboundClearDialogPacket) = raw { Dialog(null) }

    private fun team(p: ClientboundSetPlayerTeamPacket): Team {
        val q = p.getParameters().orElse(null)
        return Team(p.getName(), p.getTeamAction()?.name, p.getPlayerAction()?.name, p.getPlayers().toList(),
            q?.displayName?.let(::text), q?.playerPrefix?.let(::text), q?.playerSuffix?.let(::text),
            q?.nameTagVisibility?.name, q?.collisionRule?.name, q?.color?.map { it.name }?.orElse(null), q?.options?.toInt() ?: 0)
    }
}

private val boss = object : ClientboundBossEventPacket.Handler {
    override fun add(id: UUID, name: Component, progress: Float, color: BossEvent.BossBarColor, overlay: BossEvent.BossBarOverlay, darken: Boolean, music: Boolean, fog: Boolean) =
        raw { Boss(id, "add", text(name), progress, color.name, overlay.name, flags(darken, music, fog)) }
    override fun remove(id: UUID) = raw { Boss(id, "remove", null, 0f, null, null, 0) }
    override fun updateProgress(id: UUID, progress: Float) = raw { Boss(id, "progress", null, progress, null, null, 0) }
    override fun updateName(id: UUID, name: Component) = raw { Boss(id, "name", text(name), 0f, null, null, 0) }
    override fun updateStyle(id: UUID, color: BossEvent.BossBarColor, overlay: BossEvent.BossBarOverlay) = raw { Boss(id, "style", null, 0f, color.name, overlay.name, 0) }
    override fun updateProperties(id: UUID, darken: Boolean, music: Boolean, fog: Boolean) = raw { Boss(id, "flags", null, 0f, null, null, flags(darken, music, fog)) }
    private fun flags(a: Boolean, b: Boolean, c: Boolean) = (if (a) 1 else 0) or (if (b) 2 else 0) or (if (c) 4 else 0)
}
