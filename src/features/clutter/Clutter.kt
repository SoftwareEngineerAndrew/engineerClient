package adm.features.clutter

import adm.kit.Feature
import adm.line.Core
import com.mojang.blaze3d.font.GlyphInfo
import it.unimi.dsi.fastutil.ints.IntOpenHashSet
import net.minecraft.ChatFormatting
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GlyphSource
import net.minecraft.client.gui.font.glyphs.BakedGlyph
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.particle.Particle
import net.minecraft.client.particle.SmokeParticle
import net.minecraft.client.particle.TerrainParticle
import net.minecraft.core.component.DataComponents
import net.minecraft.core.particles.ParticleOptions
import net.minecraft.core.particles.ParticleTypes
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.Style
import net.minecraft.resources.Identifier
import net.minecraft.util.Mth
import net.minecraft.util.RandomSource
import net.minecraft.world.effect.MobEffects
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.entity.ExperienceOrb
import net.minecraft.world.entity.LightningBolt
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.entity.item.FallingBlockEntity
import net.minecraft.world.entity.item.ItemEntity
import net.minecraft.world.inventory.InventoryMenu
import net.minecraft.world.inventory.Slot
import net.minecraft.world.item.ItemDisplayContext
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.item.component.ResolvableProfile
import net.minecraft.world.level.material.FogType
import java.util.IdentityHashMap
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

object Clutter : Feature("clutter") {
    val cleanScreen by toggle("clean screen", true)
    val cleanup by toggle("cleanup", true)
    val blackSkySetting by toggle("black sky", false)
    val noTextShadowSetting by toggle("no text shadow", true)

    private val mc get() = Minecraft.getInstance()

    @JvmStatic fun cleanScreenOn(): Boolean = enabled && cleanScreen && !ecOn("visibility")
    @JvmStatic fun cleanupOn(): Boolean = enabled && cleanup

    // ---- Clean screen ----

    @JvmStatic fun drawsVignette(): Boolean = !cleanScreenOn()
    @JvmStatic fun drawsWaterOverlay(): Boolean = !cleanScreenOn()
    @JvmStatic fun drawsInWallOverlay(): Boolean = !cleanScreenOn()
    @JvmStatic fun drawsEffectHud(): Boolean = !cleanScreenOn()
    @JvmStatic fun hidesInventoryEffects(): Boolean = cleanScreenOn()
    @JvmStatic fun hidesPortalOverlay(): Boolean = cleanScreenOn()
    @JvmStatic fun hidesBlindness(): Boolean = cleanScreenOn()
    @JvmStatic fun hidesNausea(): Boolean = cleanScreenOn()

    @JvmStatic
    fun noFog(): Boolean {
        if (!cleanScreenOn()) return false
        val player = mc.player ?: return true
        // Open air only; water/lava/powder snow and Darkness keep their fog.
        return mc.gameRenderer.mainCamera().fluidInCamera == FogType.NONE &&
            !player.hasEffect(MobEffects.DARKNESS)
    }

    @JvmStatic
    fun noTextShadow(): Boolean = enabled && noTextShadowSetting && !ecOn("visibility")

    @JvmStatic
    fun blackSky(): Boolean {
        if (!enabled || !blackSkySetting || ecOn("visibility")) return false
        return mc.gameRenderer.mainCamera().fluidInCamera == FogType.NONE
    }

    @JvmStatic
    fun highlightsSlot(slot: Slot?): Boolean {
        if (!cleanScreenOn() || slot == null) return true
        val stack = slot.item
        if (stack.isEmpty) return true
        return !(BuiltInRegistries.ITEM.getKey(stack.item).path.endsWith("glass_pane") && stack.hoverName.string.isBlank())
    }

    @JvmStatic
    fun emptySlotIcon(icon: Identifier?): Identifier? =
        if (icon != null && cleanScreenOn() && icon == InventoryMenu.EMPTY_ARMOR_SLOT_SHIELD) null else icon

    // Terminal GUIs use enchantment glint on panes/items to show clicked state -> keep glint there.
    private var lastGlintScreen: Any? = null
    private var lastGlintIsTerminal = false

    private fun isTerminalGui(): Boolean {
        val screen = mc.gui.screen() as? AbstractContainerScreen<*> ?: return false
        if (screen === lastGlintScreen) return lastGlintIsTerminal
        lastGlintScreen = screen
        val title = screen.title.string
        lastGlintIsTerminal = title == "Click in order!" ||
            title == "Change all to same color!" ||
            title == "Correct all the panes!" ||
            title == "Click the button on time!" ||
            title.startsWith("Select all the ") ||
            title.startsWith("What starts with:")
        return lastGlintIsTerminal
    }

    @JvmStatic
    fun hidesGlint(context: ItemDisplayContext): Boolean =
        cleanScreenOn() && !(context == ItemDisplayContext.GUI && isTerminalGui())

    @JvmStatic fun hidesArmorGlint(): Boolean = cleanScreenOn()

    // Fix Obfuscated Text: pick from cached printable ASCII pools (prevents M7 bossbar Unifont atlas thrashing)
    // and lock advance width to original glyph so scrambled lines never jitter.
    private const val ASCII_FIRST = 33
    private const val ASCII_LAST = 126
    private const val MAX_GLYPH_W = 32
    private val asciiPools = ConcurrentHashMap<GlyphSource, Array<IntArray>>()
    private val keptAdvance = ConcurrentHashMap<BakedGlyph, ConcurrentHashMap<GlyphInfo, BakedGlyph>>()

    private class KeptAdvance(val glyph: BakedGlyph, val info: GlyphInfo) : BakedGlyph {
        override fun info() = info
        override fun createGlyph(x: Float, y: Float, color: Int, shadowColor: Int, style: Style, boldOffset: Float, shadowOffset: Float) =
            glyph.createGlyph(x, y, color, shadowColor, style, boldOffset, shadowOffset)
    }

    @JvmStatic
    fun pickObfuscatedAscii(source: GlyphSource, random: RandomSource, width: Int): BakedGlyph? {
        if (!cleanScreenOn() || width <= 0 || width > MAX_GLYPH_W) return null
        var pools = asciiPools[source]
        if (pools == null) {
            pools = buildAsciiPools(source)
            asciiPools[source] = pools
        }
        val pool = pools[width]
        if (pool.isEmpty()) return null
        val glyph = source.getGlyph(pool[random.nextInt(pool.size)])
        if (Mth.ceil(glyph.info().getAdvance(false)) != width) {
            asciiPools.remove(source)
            return null
        }
        return glyph
    }

    private fun buildAsciiPools(source: GlyphSource): Array<IntArray> {
        val counts = IntArray(MAX_GLYPH_W + 1)
        val widths = IntArray(ASCII_LAST + 1)
        val missing = source.getGlyph(0x10FFFD)
        for (cp in ASCII_FIRST..ASCII_LAST) {
            val g = source.getGlyph(cp)
            if (g === missing) continue
            val w = Mth.ceil(g.info().getAdvance(false))
            widths[cp] = w
            if (w in 1..MAX_GLYPH_W) counts[w]++
        }
        val pools = Array(MAX_GLYPH_W + 1) { w -> IntArray(counts[w]) }
        counts.fill(0)
        for (cp in ASCII_FIRST..ASCII_LAST) {
            val w = widths[cp]
            if (w in 1..MAX_GLYPH_W) pools[w][counts[w]++] = cp
        }
        return pools
    }

    @JvmStatic
    fun stabilizeObfuscated(random: BakedGlyph, original: BakedGlyph): BakedGlyph {
        if (!cleanScreenOn()) return random
        val info = original.info()
        if (random.info().getAdvance(false) == info.getAdvance(false)) return random
        if (keptAdvance.size > 4096) keptAdvance.clear()
        val byInfo = keptAdvance.computeIfAbsent(random) { ConcurrentHashMap() }
        return byInfo.computeIfAbsent(info) { KeptAdvance(random, info) }
    }

    // ---- Cleanup ----

    @JvmStatic fun hidesEntityFire(): Boolean = cleanupOn()
    @JvmStatic fun hidesHurtFlash(): Boolean = cleanupOn()
    @JvmStatic fun hidesFireOverlay(): Boolean = cleanupOn()

    @JvmStatic
    fun hidesParticleOptions(options: ParticleOptions, x: Double, y: Double, z: Double): Boolean {
        val type = options.type
        if (cleanScreenOn() && type === ParticleTypes.ENTITY_EFFECT) return true
        if (!cleanupOn()) return false
        if (type === ParticleTypes.BLOCK || type === ParticleTypes.BLOCK_CRUMBLE) return true
        if (type === ParticleTypes.SMOKE || type === ParticleTypes.LARGE_SMOKE ||
            type === ParticleTypes.CAMPFIRE_COSY_SMOKE || type === ParticleTypes.CAMPFIRE_SIGNAL_SMOKE ||
            type === ParticleTypes.WHITE_SMOKE
        ) return true
        if (type === ParticleTypes.EXPLOSION || type === ParticleTypes.EXPLOSION_EMITTER) return true
        if (type === ParticleTypes.DUST && healerOrbs.isNotEmpty()) {
            for (i in healerOrbs.indices) {
                val o = healerOrbs[i]
                val dx = o.x - x; val dy = o.y - y; val dz = o.z - z
                if (dx * dx + dy * dy + dz * dz < 4.0) return true
            }
        }
        return false
    }

    @JvmStatic
    fun hidesParticle(particle: Particle): Boolean {
        if (!cleanupOn()) return false
        return particle is TerrainParticle || particle is SmokeParticle
    }

    // Skin textures for SkyBlock clutter entities (coins, healer fairy, soul weaver).
    private const val HEALER_FAIRY_TEXTURE =
        "ewogICJ0aW1lc3RhbXAiIDogMTcxOTQ2MzA5MTA0NywKICAicHJvZmlsZUlkIiA6ICIyNjRkYzBlYjVlZGI0ZmI3OTgxNWIyZGY1NGY0OTgyNCIsCiAgInByb2ZpbGVOYW1lIiA6ICJxdWludHVwbGV0IiwKICAic2lnbmF0dXJlUmVxdWlyZWQiIDogdHJ1ZSwKICAidGV4dHVyZXMiIDogewogICAgIlNLSU4iIDogewogICAgICAidXJsIiA6ICJodHRwOi8vdGV4dHVyZXMubWluZWNyYWZ0Lm5ldC90ZXh0dXJlLzJlZWRjZmZjNmExMWEzODM0YTI4ODQ5Y2MzMTZhZjdhMjc1MmEzNzZkNTM2Y2Y4NDAzOWNmNzkxMDhiMTY3YWUiCiAgICB9CiAgfQp9"
    private const val SOUL_WEAVER_TEXTURE =
        "eyJ0aW1lc3RhbXAiOjE1NTk1ODAzNjI1NTMsInByb2ZpbGVJZCI6ImU3NmYwZDlhZjc4MjQyYzM5NDY2ZDY3MjE3MzBmNDUzIiwicHJvZmlsZU5hbWUiOiJLbGxscmFoIiwic2lnbmF0dXJlUmVxdWlyZWQiOnRydWUsInRleHR1cmVzIjp7IlNLSU4iOnsidXJsIjoiaHR0cDovL3RleHR1cmVzLm1pbmVjcmFmdC5uZXQvdGV4dHVyZS8yZjI0ZWQ2ODc1MzA0ZmE0YTFmMGM3ODViMmNiNmE2YTcyNTYzZTlmM2UyNGVhNTVlMTgxNzg0NTIxMTlhYTY2In19fQ=="
    private val COIN_TEXTURES = setOf(
        "ewogICJ0aW1lc3RhbXAiIDogMTcxOTYwMDMwOTQ4MywKICAicHJvZmlsZUlkIiA6ICI1OTgyOWY1ZGY3MmM0ZmFlOTBmOGVhYmM0MjFjMzJkYiIsCiAgInByb2ZpbGVOYW1lIiA6ICJQZXBwZXJEcmlua2VyIiwKICAic2lnbmF0dXJlUmVxdWlyZWQiIDogdHJ1ZSwKICAidGV4dHVyZXMiIDogewogICAgIlNLSU4iIDogewogICAgICAidXJsIiA6ICJodHRwOi8vdGV4dHVyZXMubWluZWNyYWZ0Lm5ldC90ZXh0dXJlLzE2YjkwZjRmYTNlYzEwNmJmZWYyMWYzYjc1ZjU0MWExOGU0NzU3Njc0ZjdkNTgyNTBmYTdlNzQ5NTJmMDg3ZGMiLAogICAgICAibWV0YWRhdGEiIDogewogICAgICAgICJtb2RlbCIgOiAic2xpbSIKICAgICAgfQogICAgfQogIH0KfQ==",
        "eyJ0aW1lc3RhbXAiOjE1NjAwMzYyODI5MTcsInByb2ZpbGVJZCI6ImU3NmYwZDlhZjc4MjQyYzM5NDY2ZDY3MjE3MzBmNDUzIiwicHJvZmlsZU5hbWUiOiJLbGxscmFoIiwic2lnbmF0dXJlUmVxdWlyZWQiOnRydWUsInRleHR1cmVzIjp7IlNLSU4iOnsidXJsIjoiaHR0cDovL3RleHR1cmVzLm1pbmVjcmFmdC5uZXQvdGV4dHVyZS9jZGVlNjIxZWI4MmIwZGFiNDE2NjMzMGQxZGEwMjdiYTJhYzEzMjQ2YTRjMWU3ZDUxNzRmNjA1ZmRkZjEwYTEwIn19fQ==",
        "ewogICJ0aW1lc3RhbXAiIDogMTcxOTg2ODk5MTUyNCwKICAicHJvZmlsZUlkIiA6ICIxMTM1Njg1ZTk3ZGE0ZjYyYTliNDQ3MzA0NGFiZjQ0MSIsCiAgInByb2ZpbGVOYW1lIiA6ICJNYXJpb1dsZXMiLAogICJzaWduYXR1cmVSZXF1aXJlZCIgOiB0cnVlLAogICJ0ZXh0dXJlcyIgOiB7CiAgICAiU0tJTiIgOiB7CiAgICAgICJ1cmwiIDogImh0dHA6Ly90ZXh0dXJlcy5taW5lY3JhZnQubmV0L3RleHR1cmUvY2NiY2NlMjJhZjU1OWVkNmJhNjAzODg0NWRiMzhjY2JjYTJlNjJiNzdiODdhMjZhMDY2NTcxMDljZTBlZmJhNiIsCiAgICAgICJtZXRhZGF0YSIgOiB7CiAgICAgICAgIm1vZGVsIiA6ICJzbGltIgogICAgICB9CiAgICB9CiAgfQp9",
        "ewogICJ0aW1lc3RhbXAiIDogMTU5ODg0NzA4MjYxMywKICAicHJvZmlsZUlkIiA6ICI0MWQzYWJjMmQ3NDk0MDBjOTA5MGQ1NDM0ZDAzODMxYiIsCiAgInByb2ZpbGVOYW1lIiA6ICJNZWdha2xvb24iLAogICJzaWduYXR1cmVSZXF1aXJlZCIgOiB0cnVlLAogICJ0ZXh0dXJlcyIgOiB7CiAgICAiU0tJTiIgOiB7CiAgICAgICJ1cmwiIDogImh0dHA6Ly90ZXh0dXJlcy5taW5lY3JhZnQubmV0L3RleHR1cmUvNzQwZDZlMzYyYmM3ZWVlNGY5MTFkYmQwNDQ2MzA3ZTc0NThkMTA1MGQwOWFlZTUzOGViY2IwMjczY2Y3NTc0MiIKICAgIH0KICB9Cn0=",
    )

    private const val SKIN_NONE = 0
    private const val SKIN_COIN = 1
    private const val SKIN_FAIRY = 2
    private const val SKIN_WEAVER = 3
    private val profileKinds = IdentityHashMap<ResolvableProfile, Int>()

    private fun headSkinKind(stack: ItemStack): Int {
        if (stack.item !== Items.PLAYER_HEAD) return SKIN_NONE
        val profile = stack.get(DataComponents.PROFILE) ?: return SKIN_NONE
        profileKinds[profile]?.let { return it }
        if (profileKinds.size > 2048) profileKinds.clear()
        val tex = profile.partialProfile().properties().get("textures").firstOrNull()?.value()
        val kind = when (tex) {
            HEALER_FAIRY_TEXTURE -> SKIN_FAIRY
            SOUL_WEAVER_TEXTURE -> SKIN_WEAVER
            in COIN_TEXTURES -> SKIN_COIN
            else -> SKIN_NONE
        }
        profileKinds[profile] = kind
        return kind
    }

    private const val TAG_NONE = 0
    private const val TAG_ZERO_HP = 1
    private const val TAG_ORB = 2
    private val ZERO_HP = Regex("""\s0(?:/\S+)?❤$""")
    private val ORB_TAG = Regex("""^(?:DAMAGE|DEFENSE|ABILITY DAMAGE) \d+s$""")
    private val nameKinds = IdentityHashMap<Component, Int>()

    private fun nameKind(name: Component): Int {
        nameKinds[name]?.let { return it }
        if (nameKinds.size > 4096) nameKinds.clear()
        val text = ChatFormatting.stripFormatting(name.string) ?: ""
        val kind = when {
            ZERO_HP.containsMatchIn(text) -> TAG_ZERO_HP
            ORB_TAG.matches(text) -> TAG_ORB
            else -> TAG_NONE
        }
        nameKinds[name] = kind
        return kind
    }

    // Healer orb tracking (head ArmorStand + timer ArmorStand); cleared on level swap & pruned each tick.
    private var trackedLevel: ClientLevel? = null
    private val healerOrbIds = IntOpenHashSet()
    private val healerOrbs = ArrayList<Entity>()

    private fun syncLevel(level: ClientLevel) {
        if (level === trackedLevel) return
        trackedLevel = level
        healerOrbIds.clear()
        healerOrbs.clear()
        nameKinds.clear()
    }

    private fun noteHealerOrb(tag: ArmorStand) {
        if (!healerOrbIds.add(tag.id)) return
        healerOrbs += tag
        for (stand in tag.level().getEntitiesOfClass(ArmorStand::class.java, tag.boundingBox.inflate(1.0, 3.0, 1.0))) {
            if (stand !== tag && stand.getItemBySlot(EquipmentSlot.HEAD).item === Items.PLAYER_HEAD &&
                nearOrbTag(stand, tag) && healerOrbIds.add(stand.id)
            ) {
                healerOrbs += stand
            }
        }
    }

    private fun nearOrbTag(stand: Entity, tag: Entity): Boolean {
        val dx = stand.x - tag.x
        val dz = stand.z - tag.z
        return dx * dx + dz * dz < 1.0 && abs(stand.y - tag.y) < 3.0
    }

    init {
        tick {
            val lvl = mc.level
            if (lvl != null) syncLevel(lvl)
            if (healerOrbs.isNotEmpty()) {
                var i = healerOrbs.size - 1
                while (i >= 0) {
                    val e = healerOrbs[i]
                    if (e.isRemoved) {
                        healerOrbIds.remove(e.id)
                        healerOrbs.removeAt(i)
                    }
                    i--
                }
            }
        }
    }

    // Pure render-time entity hiding (zero ClientLevel.remove mutations -> ADML logs & timers stay 100% lossless!).
    @JvmStatic
    fun hidesEntity(entity: Entity): Boolean {
        if (!cleanupOn()) return false
        val lvl = entity.level() as? ClientLevel
        if (lvl != null) syncLevel(lvl)

        if (entity is FallingBlockEntity || entity is LightningBolt || entity is ExperienceOrb) return true

        if (entity is ItemEntity) {
            val stack = entity.item
            if (stack.isEmpty) return false
            if (Core.inDungeon && stack.item === Items.BONE_MEAL) return true
            if (headSkinKind(stack) == SKIN_COIN) return true
            return false
        }

        if (entity is ArmorStand) {
            if (healerOrbIds.contains(entity.id)) return true
            if (Core.inDungeon) {
                if (headSkinKind(entity.getItemBySlot(EquipmentSlot.HEAD)) == SKIN_WEAVER) return true
                if (headSkinKind(entity.getItemBySlot(EquipmentSlot.MAINHAND)) == SKIN_FAIRY) return true
            }
            if (entity.isInvisible) {
                val name = entity.customName
                if (name != null) {
                    when (nameKind(name)) {
                        TAG_ZERO_HP -> return true
                        TAG_ORB -> {
                            noteHealerOrb(entity)
                            return true
                        }
                    }
                    if (isDyingMobStand(entity)) return true
                }
            }
            return false
        }

        if (entity is LivingEntity && entity.isDeadOrDying) return true
        return false
    }

    private fun isDyingMobStand(stand: ArmorStand): Boolean {
        val lvl = stand.level()
        val prev = lvl.getEntity(stand.id - 1) ?: return false
        if (prev is LivingEntity && prev !is ArmorStand) return prev.isDeadOrDying
        // Two-line mob name tags put the second stand at mobId + 2.
        if (prev is ArmorStand && prev.isInvisible && prev.hasCustomName()) {
            val prev2 = lvl.getEntity(stand.id - 2)
            if (prev2 is LivingEntity && prev2 !is ArmorStand) return prev2.isDeadOrDying
        }
        return false
    }
}
