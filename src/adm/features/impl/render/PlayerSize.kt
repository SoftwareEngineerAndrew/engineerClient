package com.adm.features.impl.render

import com.mojang.blaze3d.vertex.PoseStack
import com.adm.AdmMod
import com.adm.clickgui.settings.impl.*
import com.adm.events.TickEvent
import com.adm.events.core.on
import com.adm.features.Module
import com.adm.utils.network.WebUtils.fetchJson
import io.github.aeterna.gui.HudVersions
import io.github.aeterna.prof.ProfSections
import kotlinx.coroutines.launch
import net.minecraft.client.player.AbstractClientPlayer
import net.minecraft.client.renderer.entity.state.AvatarRenderState
import net.minecraft.world.entity.Avatar
import net.minecraft.world.phys.Vec3
import java.util.*
import java.util.concurrent.atomic.AtomicInteger

// Each player's size is resolved once (PlayerSizeMemo on the player) and re-resolved only when key() moves: a setting write
// (HudVersions.settings) or a new cosmetics list. Extract copies it onto the render state as plain floats (PlayerSizeState),
// scale() reads them, and the name tag is raised where vanilla reads it (EntityRendererMixin): the state is never rewritten.
object PlayerSize : Module(
    name = "Player Size",
    description = "Changes the size of the player."
) {
    private val sizeX by NumberSetting("Size X", 1f, -1.0..3.0, 0.1, desc = "X scale of your client side size.")
    private val sizeY by NumberSetting("Size Y", 1f, -1.0..3.0, 0.1, desc = "Y scale of your client side size.")
    private val sizeZ by NumberSetting("Size Z", 1f, -1.0..3.0, 0.1, desc = "Z scale of your client side size.")
    private val customSizes by BooleanSetting("Show Custom Sizes", true, desc = "Other players' custom sizes.")

    private const val COSMETICS_URL = "https://api.noamm.org/cosmeticPeople.json"

    private data class CustomSize(val sizeX: Float, val sizeY: Float, val sizeZ: Float)
    @Volatile private var customSizeById: Map<UUID, CustomSize> = emptyMap()
    // bumped after customSizeById is replaced (a reader that sees the new version sees the new map)
    private val cosmeticsVersion = AtomicInteger()

    // counters for /aeterna prof ("playerSize")
    private var resolves = 0L
    private var sizedExtracts = 0L
    private var tagHits = 0L
    private var tagBuilds = 0L
    private var fetches = 0L

    init {
        on<TickEvent.End> {
            if (customSizes && fetchedAt != 0L && System.currentTimeMillis() - fetchedAt >= REFRESH_MS) refreshCustomSizes()
        }
        ProfSections.registerCounters("playerSize", arrayOf("resolves", "sizedExtracts", "tagHits", "tagBuilds", "fetches"),
            { longArrayOf(resolves, sizedExtracts, tagHits, tagBuilds, fetches) },
            { "\"cosmeticsVersion\": ${cosmeticsVersion.get()}, \"customSizes\": ${customSizeById.size}" })
    }

    @JvmStatic
    fun extract(entity: Avatar, state: AvatarRenderState) {
        val s = state as PlayerSizeState
        if (!enabled || entity !is AbstractClientPlayer) {
            s.`ec$setSize`(1f, 1f, 1f)
            return
        }
        val memo = entity as PlayerSizeMemo
        val key = PlayerSizeRules.key(HudVersions.settings, cosmeticsVersion.get())
        if (!memo.`ec$resolved`() || memo.`ec$sizeKey`() != key) resolve(entity, memo, key)
        s.`ec$setSize`(memo.`ec$memoX`(), memo.`ec$memoY`(), memo.`ec$memoZ`())
        if (s.`ec$sized`()) sizedExtracts++
    }

    private fun resolve(player: AbstractClientPlayer, memo: PlayerSizeMemo, key: Long) {
        resolves++
        val id = player.gameProfile.id
        if (id == mc.player?.gameProfile?.id) {
            memo.`ec$setMemo`(key, sizeX, sizeY, sizeZ)
            return
        }
        if (!customSizes) {
            memo.`ec$setMemo`(key, 1f, 1f, 1f)
            return
        }
        // first other player resolved with Show Custom Sizes on: fetch the list (then every REFRESH_MS from the tick)
        if (fetchedAt == 0L) refreshCustomSizes()
        val custom = customSizeById[id]
        if (custom == null) memo.`ec$setMemo`(key, 1f, 1f, 1f)
        else memo.`ec$setMemo`(key, custom.sizeX, custom.sizeY, custom.sizeZ)
    }

    @JvmStatic
    fun scale(state: AvatarRenderState, matrix: PoseStack) {
        val s = state as PlayerSizeState
        if (!s.`ec$sized`()) return
        val y = s.`ec$sizeY`()
        if (y < 0) matrix.translate(0f, y * 2, 0f)
        matrix.scale(s.`ec$sizeX`(), y, s.`ec$sizeZ`())
    }

    @JvmStatic
    fun nameTag(state: AvatarRenderState, attachment: Vec3?): Vec3? {
        if (attachment == null) return null
        val s = state as PlayerSizeState
        if (!s.`ec$sized`()) return attachment
        if (s.`ec$tagMatches`(attachment, s.`ec$sizeY`())) tagHits++ else tagBuilds++
        return PlayerSizeRules.tag(s, attachment)
    }

    private suspend fun loadCustomSizes() {
        val data = fetchJson<com.google.gson.JsonObject>(COSMETICS_URL).getOrNull() ?: return
        fun com.google.gson.JsonObject.size(key: String) = get(key)?.takeIf { it.isJsonPrimitive }?.asFloat ?: 1f
        customSizeById = data.entrySet().mapNotNull { (k, v) ->
            val o = v as? com.google.gson.JsonObject ?: return@mapNotNull null
            val size = CustomSize(o.size("sizeX"), o.size("sizeY"), o.size("sizeZ"))
            if (size.sizeX == 1f && size.sizeY == 1f && size.sizeZ == 1f) return@mapNotNull null
            runCatching { UUID.fromString(k) }.getOrNull()?.let { it to size }
        }.toMap()
        cosmeticsVersion.incrementAndGet()
    }

    private const val REFRESH_MS = 30 * 60_000L
    @Volatile private var fetchedAt = 0L

    private fun refreshCustomSizes() {
        fetchedAt = System.currentTimeMillis()
        fetches++
        AdmMod.scope.launch { loadCustomSizes() }
    }
}
