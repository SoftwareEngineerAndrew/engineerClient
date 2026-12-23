package adm.features.screens

import adm.mixin.CustomDataAccessor
import com.google.common.collect.ImmutableMultimap
import com.mojang.authlib.GameProfile
import com.mojang.authlib.properties.Property
import com.mojang.authlib.properties.PropertyMap
import net.minecraft.client.Minecraft
import net.minecraft.core.component.DataComponents
import net.minecraft.nbt.CompoundTag
import net.minecraft.resources.Identifier
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.component.ResolvableProfile
import java.io.BufferedReader
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

object HypixelItems {
    private class Entry(val model: Identifier, val skullHash: String?)

    private val ARROW = Identifier.withDefaultNamespace("arrow")
    private val GOLD_SWORD = Identifier.withDefaultNamespace("golden_sword")
    private val DIAMOND_SWORD = Identifier.withDefaultNamespace("diamond_sword")
    private val IRON_SWORD = Identifier.withDefaultNamespace("iron_sword")
    private val STONE_SWORD = Identifier.withDefaultNamespace("stone_sword")
    private val RED_MUSHROOM = Identifier.withDefaultNamespace("red_mushroom")
    private val BROWN_MUSHROOM = Identifier.withDefaultNamespace("brown_mushroom")
    private val KATANAS = setOf("VOIDWALKER_KATANA", "VOIDEDGE_KATANA", "VORPAL_KATANA", "ATOMSPLIT_KATANA")
    private val FUNGI_CUTTERS = setOf("FUNGI_CUTTER", "FUNGI_CUTTER_2", "FUNGI_CUTTER_3")

    private val byId = HashMap<String, Entry>(12000)
    private val byHypModel = HashMap<String, Entry>(2048)
    private val profileCache = ConcurrentHashMap<String, ResolvableProfile>()
    @Volatile private var loaded = false

    fun warmUp() {
        ensureLoaded()
    }

    private fun ensureLoaded() {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            val stream = HypixelItems::class.java.getResourceAsStream("/skyblock_items.tsv")
            if (stream != null) {
                BufferedReader(InputStreamReader(stream, StandardCharsets.UTF_8)).use { br ->
                    while (true) {
                        val line = br.readLine() ?: break
                        if (line.isEmpty()) continue
                        val t1 = line.indexOf('\t')
                        if (t1 <= 0) continue
                        val id = line.substring(0, t1)
                        val t2 = line.indexOf('\t', t1 + 1)
                        val modelStr: String
                        var hypStr = ""
                        var hashStr = ""
                        if (t2 < 0) {
                            modelStr = line.substring(t1 + 1)
                        } else {
                            modelStr = line.substring(t1 + 1, t2)
                            val t3 = line.indexOf('\t', t2 + 1)
                            if (t3 < 0) {
                                hypStr = line.substring(t2 + 1)
                            } else {
                                hypStr = line.substring(t2 + 1, t3)
                                hashStr = line.substring(t3 + 1)
                            }
                        }
                        val modelId = if (modelStr.indexOf(':') >= 0) Identifier.tryParse(modelStr)
                        else Identifier.tryBuild("minecraft", modelStr)
                        if (modelId == null) continue
                        val entry = Entry(modelId, hashStr.ifEmpty { null })
                        byId[id] = entry
                        if (hypStr.isNotEmpty()) byHypModel.putIfAbsent(hypStr, entry)
                    }
                }
            }
            loaded = true
        }
    }

    private fun rawTag(stack: ItemStack): CompoundTag? {
        val cd = stack.get(DataComponents.CUSTOM_DATA) ?: return null
        return (cd as Any as CustomDataAccessor).`adm$tag`()
    }

    private fun lookupEntry(stack: ItemStack, hypModelId: Identifier?): Pair<Entry?, String?> {
        ensureLoaded()
        val tag = rawTag(stack)
        val sbId = tag?.getString("id")?.orElse(null)?.takeIf { it.isNotEmpty() }
        val skinId = tag?.getString("skin")?.orElse(null)?.takeIf { it.isNotEmpty() }

        if (skinId != null) {
            byId[skinId]?.let { return Pair(it, sbId) }
        }
        if (sbId != null) {
            byId[sbId]?.let { return Pair(it, sbId) }
        }
        if (hypModelId != null) {
            byHypModel[hypModelId.path]?.let { return Pair(it, sbId) }
        }
        return Pair(null, sbId)
    }

    @JvmStatic
    fun resolveModel(stack: ItemStack, hypModelId: Identifier): Identifier {
        val tag = rawTag(stack)
        if (tag != null && tag.contains("quiver_arrow")) return ARROW

        val (entry, sbId) = lookupEntry(stack, hypModelId)
        val base = entry?.model ?: stack.item.components().get(DataComponents.ITEM_MODEL) ?: hypModelId

        if (sbId != null && tag != null) {
            if (sbId in FUNGI_CUTTERS) {
                return when (tag.getString("fungi_cutter_mode").orElse("")) {
                    "RED" -> RED_MUSHROOM
                    "BROWN" -> BROWN_MUSHROOM
                    else -> base
                }
            }
            if (sbId in KATANAS) {
                val player = Minecraft.getInstance().player
                if (player != null && player.cooldowns.isOnCooldown(stack)) return GOLD_SWORD
            }
            val attune = tag.getInt("td_attune_mode").orElse(-1)
            if (attune >= 0) {
                when (sbId) {
                    "FIREDUNE_DAGGER", "PYROCHAOS_DAGGER", "DEATHRIPPER_DAGGER" ->
                        if (attune == 1) return DIAMOND_SWORD else if (attune == 0) return IRON_SWORD
                    "TWILIGHT_DAGGER", "MAWDREDGE_DAGGER", "HEARTFIRE_DAGGER" ->
                        if (attune == 1) return STONE_SWORD else if (attune == 0) return GOLD_SWORD
                }
            }
        }
        return base
    }

    @JvmStatic
    fun resolveSkullProfile(stack: ItemStack): ResolvableProfile? {
        val hypModel = stack.get(DataComponents.ITEM_MODEL)
            ?.takeIf { it.namespace == "hypixel_skyblock" }
        val (entry, _) = lookupEntry(stack, hypModel)
        val hash = entry?.skullHash ?: return null
        return profileCache.computeIfAbsent(hash) { h ->
            val json = "{\"textures\":{\"SKIN\":{\"url\":\"http://textures.minecraft.net/texture/$h\"}}}"
            val b64 = Base64.getEncoder().encodeToString(json.toByteArray(StandardCharsets.UTF_8))
            val uuid = UUID.nameUUIDFromBytes(h.toByteArray(StandardCharsets.UTF_8))
            val props = PropertyMap(ImmutableMultimap.of("textures", Property("textures", b64)))
            ResolvableProfile.createResolved(GameProfile(uuid, "", props))
        }
    }
}
