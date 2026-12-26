package adm.features.screens

import adm.mixin.CustomDataAccessor
import com.mojang.authlib.GameProfile
import com.mojang.authlib.properties.Property
import com.mojang.blaze3d.systems.RenderSystem
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap
import net.minecraft.client.renderer.PlayerSkinRenderCache
import net.minecraft.client.renderer.rendertype.RenderType
import net.minecraft.client.resources.DefaultPlayerSkin
import net.minecraft.core.component.DataComponents
import net.minecraft.world.entity.player.PlayerSkin
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.component.ResolvableProfile
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.IdentityHashMap
import java.util.Optional
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.regex.Pattern

object SkullCache {
    private val URL_HASH = Pattern.compile("textures\\.minecraft\\.net/texture/([0-9a-fA-F]+)")
    private const val NONE = ""
    private const val FAIL_BACKOFF_MS = 15_000L

    private val b64ToHash = ConcurrentHashMap<String, String>()
    private val readyByHash = ConcurrentHashMap<String, PlayerSkinRenderCache.RenderInfo>()
    private val inFlightByHash = ConcurrentHashMap<String, CompletableFuture<Optional<PlayerSkinRenderCache.RenderInfo>>>()
    private val failedUntilByHash = ConcurrentHashMap<String, Long>()
    private val readyByProfile = ConcurrentHashMap<ResolvableProfile, PlayerSkinRenderCache.RenderInfo>()
    // Render-thread O(1) identity fast-path avoids Base64 decoding & hashing on repeated skull renders.
    private val readyByIdentity = IdentityHashMap<ResolvableProfile, PlayerSkinRenderCache.RenderInfo>(256)

    // Last-known-good visuals so animated skins or helmet swaps hold their previous frame
    // instead of flashing Steve OR invisible while a new texture hash finishes loading.
    private val lastWornByEntity = Int2ObjectOpenHashMap<RenderType>(128)
    private val lastItemByKey = ConcurrentHashMap<String, PlayerSkinRenderCache.RenderInfo>()
    private val lastBlockByPos = Long2ObjectOpenHashMap<RenderType>(256)

    @Volatile private var sentinel: PlayerSkinRenderCache.RenderInfo? = null

    @JvmStatic
    fun pendingSentinel(cache: PlayerSkinRenderCache): PlayerSkinRenderCache.RenderInfo {
        sentinel?.let { return it }
        synchronized(this) {
            sentinel?.let { return it }
            val dummy = cache.RenderInfo(GameProfile(UUID(0L, 0L), ""), DefaultPlayerSkin.getDefaultSkin(), PlayerSkin.Patch.EMPTY)
            sentinel = dummy
            return dummy
        }
    }

    @JvmStatic
    fun isPendingSentinel(info: PlayerSkinRenderCache.RenderInfo?): Boolean = info != null && info === sentinel

    @JvmStatic
    fun textureHash(b64: String?): String? {
        if (b64.isNullOrEmpty()) return null
        val cached = b64ToHash[b64]
        if (cached != null) return if (cached.isEmpty()) null else cached
        val extracted = runCatching {
            val decoded = decodeBase64Lenient(b64) ?: return@runCatching NONE
            val m = URL_HASH.matcher(decoded)
            if (m.find()) m.group(1).lowercase() else NONE
        }.getOrDefault(NONE)
        b64ToHash.putIfAbsent(b64, extracted)
        return if (extracted.isEmpty()) null else extracted
    }

    private fun decodeBase64Lenient(raw: String): String? {
        val trimmed = raw.trim()
        val bytes = runCatching { Base64.getMimeDecoder().decode(trimmed) }.getOrNull()
            ?: run {
                val clean = buildString(trimmed.length) {
                    for (ch in trimmed) {
                        if (ch in 'A'..'Z' || ch in 'a'..'z' || ch in '0'..'9' || ch == '+' || ch == '/' || ch == '=') {
                            append(ch)
                        }
                    }
                }
                val usableLen = clean.length - (clean.length % 4)
                if (usableLen <= 0) return null
                runCatching { Base64.getDecoder().decode(clean.substring(0, usableLen)) }.getOrNull()
            }
            ?: return null
        return String(bytes, StandardCharsets.UTF_8)
    }

    @JvmStatic
    fun profileTextureHash(profile: ResolvableProfile?): String? {
        if (profile == null || PlayerSkin.Patch.EMPTY != profile.skinPatch()) return null
        val props = profile.partialProfile().properties().get("textures")
        if (props.isEmpty()) return null
        val first: Property = props.iterator().next()
        return textureHash(first.value())
    }

    @JvmStatic
    fun getReady(profile: ResolvableProfile?): PlayerSkinRenderCache.RenderInfo? {
        if (profile == null) return null
        val onRender = RenderSystem.isOnRenderThread()
        if (onRender) {
            readyByIdentity[profile]?.let { return it }
        }
        val hash = profileTextureHash(profile)
        val found = (if (hash != null) readyByHash[hash] else null) ?: readyByProfile[profile]
        if (found != null && onRender) {
            if (readyByIdentity.size >= 4096) readyByIdentity.clear()
            readyByIdentity[profile] = found
        }
        return found
    }

    @JvmStatic
    fun getInFlight(profile: ResolvableProfile?): CompletableFuture<Optional<PlayerSkinRenderCache.RenderInfo>>? {
        val hash = profileTextureHash(profile) ?: return null
        val fut = inFlightByHash[hash]
        return if (fut != null && !fut.isCompletedExceptionally) fut else null
    }

    @JvmStatic
    fun recordLookup(profile: ResolvableProfile?, fut: CompletableFuture<Optional<PlayerSkinRenderCache.RenderInfo>>?) {
        if (profile == null || fut == null) return
        val hash = profileTextureHash(profile)
        if (hash != null) {
            if (inFlightByHash.putIfAbsent(hash, fut) == null) {
                fut.whenComplete { opt, err ->
                    if (err == null && opt != null && opt.isPresent) {
                        readyByHash.putIfAbsent(hash, opt.get())
                        failedUntilByHash.remove(hash)
                    } else {
                        failedUntilByHash[hash] = System.currentTimeMillis() + FAIL_BACKOFF_MS
                    }
                    inFlightByHash.remove(hash, fut)
                }
            }
        } else {
            fut.whenComplete { opt, err ->
                if (err == null && opt != null && opt.isPresent) {
                    readyByProfile.putIfAbsent(profile, opt.get())
                }
            }
        }
    }

    /**
     * True when a custom-textured skull has a valid texture URL hash and is still asynchronously loading.
     * Kicks off the lookup if not already started so it resolves as fast as possible.
     */
    @JvmStatic
    fun isPendingCustom(cache: PlayerSkinRenderCache, profile: ResolvableProfile?): Boolean {
        if (profile == null) return false
        val onRender = RenderSystem.isOnRenderThread()
        if (onRender && readyByIdentity.containsKey(profile)) return false
        val hash = profileTextureHash(profile) ?: return false
        readyByHash[hash]?.let { ready ->
            if (onRender) {
                if (readyByIdentity.size >= 4096) readyByIdentity.clear()
                readyByIdentity[profile] = ready
            }
            return false
        }
        val failedUntil = failedUntilByHash[hash]
        if (failedUntil != null && System.currentTimeMillis() < failedUntil) return false
        val fut = cache.lookup(profile)
        if (fut.isDone) {
            if (!fut.isCompletedExceptionally) {
                val opt = fut.getNow(Optional.empty())
                if (opt.isPresent) {
                    val ready = opt.get()
                    readyByHash.putIfAbsent(hash, ready)
                    if (onRender) {
                        if (readyByIdentity.size >= 4096) readyByIdentity.clear()
                        readyByIdentity[profile] = ready
                    }
                    failedUntilByHash.remove(hash)
                }
            }
            return false
        }
        return true
    }

    @JvmStatic
    fun getLastWornSkull(entityId: Int): RenderType? = if (entityId < 0) null else lastWornByEntity.get(entityId)

    @JvmStatic
    fun setLastWornSkull(entityId: Int, rt: RenderType?) {
        if (entityId < 0 || rt == null) return
        if (lastWornByEntity.get(entityId) === rt) return
        if (lastWornByEntity.size > 2048) lastWornByEntity.clear()
        lastWornByEntity.put(entityId, rt)
    }

    @JvmStatic
    fun clearLastWornSkull(entityId: Int) {
        if (entityId >= 0) lastWornByEntity.remove(entityId)
    }

    @JvmStatic
    fun getLastBlockSkull(posLong: Long): RenderType? = lastBlockByPos.get(posLong)

    @JvmStatic
    fun setLastBlockSkull(posLong: Long, rt: RenderType?) {
        if (rt == null) return
        if (lastBlockByPos.get(posLong) === rt) return
        if (lastBlockByPos.size > 4096) lastBlockByPos.clear()
        lastBlockByPos.put(posLong, rt)
    }

    @JvmStatic
    fun itemCacheKey(stack: ItemStack?): String? {
        if (stack == null || stack.isEmpty) return null
        val cd = stack.get(DataComponents.CUSTOM_DATA) ?: return null
        val tag = (cd as Any as CustomDataAccessor).`adm$tag`()
        val uuid = tag.getStringOr("uuid", "")
        if (uuid.isNotEmpty()) return uuid
        val id = tag.getStringOr("id", "")
        if (id.isNotEmpty()) return id
        return null
    }

    @JvmStatic
    fun getLastItemInfo(key: String?): PlayerSkinRenderCache.RenderInfo? =
        if (key == null) null else lastItemByKey[key]

    @JvmStatic
    fun setLastItemInfo(key: String?, info: PlayerSkinRenderCache.RenderInfo?) {
        if (key == null || info == null || info === sentinel) return
        if (lastItemByKey.size > 2048) lastItemByKey.clear()
        lastItemByKey[key] = info
    }

    @JvmStatic
    fun clearWorldCaches() {
        lastWornByEntity.clear()
        lastBlockByPos.clear()
        if (RenderSystem.isOnRenderThread()) {
            readyByIdentity.clear()
        }
    }
}
