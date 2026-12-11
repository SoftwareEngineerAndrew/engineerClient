package io.github.aeterna.culling

import com.engineerclient.culling.CullState
import com.engineerclient.culling.TileRule
import io.github.aeterna.ClientTickClock
import org.objectweb.asm.ClassReader
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.FieldInsnNode
import org.objectweb.asm.tree.LdcInsnNode
import org.objectweb.asm.tree.MethodInsnNode
import org.objectweb.asm.tree.MethodNode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

// Entity visibility: defaults look vanilla, the shared predicate follows vanilla 26.3 + Sodium 0.9.4 bytecode, the room cull
// spans the whole box, and nothing hidden is reused or ray-tested by default.
class EntityVisibilityTest {
    private fun node(name: String) = ClassNode().also {
        val bytes = javaClass.classLoader.getResourceAsStream(name.replace('.', '/') + ".class")!!.readBytes()
        ClassReader(bytes).accept(it, 0)
    }

    private fun ClassNode.method(name: String, desc: String): MethodNode =
        methods.firstOrNull { it.name == name && it.desc == desc } ?: error("${this.name}.$name$desc missing")

    private fun MethodNode.calls(owner: String?, name: String) =
        instructions.toArray().withIndex().filter { (_, i) -> i is MethodInsnNode && (owner == null || i.owner == owner) && i.name == name }.map { it.index }

    // Shadow Verify's oracle must be vanilla's own LevelRenderer call: with the predicate's own sectionReady it agreed with
    // itself and could never report a mismatch from a wrong Sodium handle or section.
    @Test
    fun cullShadowUsesVanillasSectionCheckNotItsOwn() {
        val c = node("io.github.aeterna.culling.EntityCullPredicate")
        val shadow = c.methods.first { it.name == "shadowVerifyHidden" }
        assertTrue(shadow.calls(null, "vanillaSectionVisible").isNotEmpty())
        assertTrue(shadow.calls(null, "sectionReady").isEmpty(), "shadow reuses the predicate's own section answer")
        val oracle = c.methods.first { it.name == "vanillaSectionVisible" }
        assertTrue(oracle.calls(null, "isSectionCompiledAndVisible").isNotEmpty())
        assertTrue(oracle.calls(null, "isSectionBuiltInSodium").isEmpty() && oracle.calls(null, "sectionReady").isEmpty())
    }

    @Test
    fun defaultsAreVanilla() {
        // Aeterna's static init needs Fabric: read the initial values from its <clinit>
        val clinit = node("io.github.aeterna.Aeterna").methods.first { it.name == "<clinit>" }
        fun initial(field: String) = clinit.instructions.toArray().first { it is FieldInsnNode && it.opcode == Opcodes.PUTSTATIC && it.name == field }.previous.opcode
        assertEquals(Opcodes.ICONST_0, initial("nametagWallMode"))
        assertEquals(Opcodes.ICONST_0, initial("wallRayCulling"))
        assertFalse(VisWave.shadow)
    }

    @Test
    fun sodiumIsEntityVisibleOrderPinned() {
        val swr = node("net.caffeinemc.mods.sodium.client.render.SodiumWorldRenderer")
        val m = swr.method("isEntityVisible", "(Lnet/minecraft/client/renderer/entity/EntityRenderer;Lnet/minecraft/world/entity/Entity;F)Z")
        val insns = m.instructions.toArray()
        val useCull = insns.indexOfFirst { it is FieldInsnNode && it.name == "useEntityCulling" }
        val glow = m.calls("net/minecraft/client/Minecraft", "shouldEntityAppearGlowing").single()
        val named = m.calls("net/minecraft/world/entity/Entity", "shouldShowName").single()
        val volume = insns.indexOfFirst { it is LdcInsnNode && it.cst == EntityCullPredicate.SODIUM_MAX_CULL_VOLUME }
        val box = m.calls(null, "isBoxVisible").single()
        assertTrue(useCull in 0 until glow && glow < named && named < volume && volume < box)
        assertEquals(4, insns.count { it.opcode == Opcodes.IRETURN }, "SodiumEntityVisibleMixin keeps every return")
        swr.method("isSectionReady", "(III)Z")
        assertTrue(swr.fields.any { it.name == "useEntityCulling" && it.desc == "Z" })
    }

    @Test
    fun sodiumMayCullKeepsNamedAndGlowingFirst() {
        assertFalse(EntityCullPredicate.sodiumMayCull(false, false, false, 1.0))
        assertFalse(EntityCullPredicate.sodiumMayCull(true, true, false, 1.0))
        assertFalse(EntityCullPredicate.sodiumMayCull(true, false, true, 1.0))
        assertFalse(EntityCullPredicate.sodiumMayCull(true, false, false, 204800.5))
        assertTrue(EntityCullPredicate.sodiumMayCull(true, false, false, 204800.0))
    }

    @Test
    fun vanillaShouldRenderConstantsPinned() {
        val m = node("net.minecraft.client.renderer.entity.EntityRenderer").method("shouldRender",
            "(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/client/renderer/culling/Frustum;DDDF)Z")
        val ldc = m.instructions.toArray().filterIsInstance<LdcInsnNode>().map { it.cst }
        assertTrue(EntityCullPredicate.VANILLA_FRUSTUM_INFLATE in ldc)
        assertTrue(EntityCullPredicate.VANILLA_NAN_BOX_HALF in ldc)
        val order = listOf("shouldRender", "affectedByCulling", "getBoundingBoxForCulling", "isVisible").map { m.calls(null, it).first() }
        assertEquals(order.sorted(), order)
    }

    @Test
    fun hideModeTargetsBothDiscreteReads() {
        val m = node("net.minecraft.client.renderer.entity.EntityRenderer").method("submitNameDisplay",
            "(Lnet/minecraft/client/renderer/entity/state/EntityRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/renderer/state/level/CameraRenderState;I)V")
        assertEquals(2, m.instructions.toArray().count { it is FieldInsnNode && it.opcode == Opcodes.GETFIELD && it.name == "isDiscrete" })
        assertEquals(2, m.calls(null, "submitNameTag").size)
    }

    // the old Hide mode cast rays at the tag and could skip it for up to several ticks; now it only switches depth testing
    @Test
    fun nameTagsNeverRayTested() {
        val ntv = node("io.github.aeterna.culling.NameTagVisibility")
        val state = ntv.methods.first { it.name == "nametagState" }
        assertEquals(emptyList(), state.calls(null, "isRayClear"))
        assertFalse(ntv.methods.any { it.name == "submitAllowed" || it.name == "hasLineOfSight" || it.name == "hasBodyLineOfSight" })
        val mixin = node("io.github.aeterna.mixin.EntityRendererNameDisplayMixin")
        assertFalse(mixin.methods.any { m -> (m.visibleAnnotations.orEmpty() + m.invisibleAnnotations.orEmpty()).any { it.desc.contains("WrapWithCondition") || it.desc.contains("Inject") } })
    }

    @Test
    fun prefilterOffWithEngineAndRoomCullOff() {
        val m = node("io.github.aeterna.mixin.LevelExtractorCullingMixin").methods.first { it.name == "aeterna\$prefilterEntities" }
        val gate = m.calls("io/github/aeterna/culling/SpatialVisibilityCache", "prefilterActive").single()
        val pass = m.calls("io/github/aeterna/culling/SpatialVisibilityCache", "filterEntities").single()
        assertTrue(gate < pass)
    }

    // a box crossing the door gap column belongs to both rooms: kept while either room is shown
    @Test
    fun roomSpanCoversTheWholeBox() {
        val gap = -200 + 31
        val inRoom1 = gap + 3
        val doorway = TileRule.boxSpan(gap - 1, gap + 1)
        val room1Only = 1L shl 1
        assertTrue(CullState.keepsSpan(room1Only, doorway, TileRule.span(-195)))
        assertFalse(CullState.keepsSpan(room1Only, TileRule.boxSpan(-198, -196), TileRule.span(-195)))
        assertTrue(CullState.keepsSpan(room1Only, TileRule.boxSpan(-198, inRoom1), TileRule.span(-195)))
        assertEquals(-1, TileRule.boxSpan(-260, -195))
        for (lo in -230..20 step 7) for (w in 0..40 step 5) {
            val s = TileRule.boxSpan(lo, lo + w)
            if (s < 0) continue
            for (b in lo..lo + w) {
                val t = TileRule.span(b)
                assertTrue(t >= 0 && t / 6 >= s / 6 && t % 6 <= s % 6, "lo=$lo w=$w b=$b")
            }
        }
    }

    @Test
    fun clientTickClockOnlyMovesForward() {
        val a = ClientTickClock.now()
        ClientTickClock.advance()
        assertEquals(a + 1, ClientTickClock.now())
    }

    @Test
    fun hideKeyHoldsForTheEpochOnly() {
        val k = SpatialVisibilityCache.hideKey(true, 100L, 7, 5)
        assertEquals(k, SpatialVisibilityCache.hideKey(true, 100L, 7, 6))
        assertTrue(k != SpatialVisibilityCache.hideKey(true, 101L, 7, 5))
        assertTrue(k != SpatialVisibilityCache.hideKey(true, 100L, 8, 5))
        assertTrue(k != SpatialVisibilityCache.hideKey(true, 100L, -1, 5))
        assertTrue(SpatialVisibilityCache.hideKey(true, 0L, -1, 5) >= 0L)
        // per-frame A/B keys are negative and never -1 (the cleared value)
        assertTrue(SpatialVisibilityCache.hideKey(false, 100L, 7, 1) < -1L)
        assertTrue(SpatialVisibilityCache.hideKey(false, 100L, 7, 1) != SpatialVisibilityCache.hideKey(false, 100L, 7, 2))
    }

    private val modPrefixes = listOf("com/engineerclient/", "com/adm/")

    private fun modCalls(m: MethodNode) = m.instructions.toArray().filterIsInstance<MethodInsnNode>()
        .filter { c -> modPrefixes.any { c.owner.startsWith(it) } }

    private fun MethodNode.reads(owner: String, name: String) =
        instructions.toArray().any { it is FieldInsnNode && it.owner == owner && it.name == name }

    // frame-time state: anything a rule reads from here changes between two frames of one tick with no packet
    private fun frameTime(c: MethodInsnNode) =
        c.owner == "net/minecraft/client/DeltaTracker" || c.owner == "net/minecraft/client/DeltaTracker\$Timer" ||
            c.owner == "net/minecraft/client/Camera" || c.name == "mainCamera" || c.name == "getDeltaTracker" ||
            c.owner == "java/lang/System" && (c.name == "currentTimeMillis" || c.name == "nanoTime")

    // Every EC hide rule input is tick-, packet- or setting-driven (the per-epoch hide cache relies on it). A new rule must be
    // added here after checking its inputs; one reading the camera, partial tick or a clock joins bypassesHideCache instead.
    @Test
    fun hideRuleInputsAreTickPacketOrSettingDriven() {
        val bridge = node("com.engineerclient.culling.EntityVisibilityBridge")
        val rules = bridge.methods.filter { it.name == "shouldHideByEngineerClient" }.flatMap { modCalls(it) }
            .map { it.owner.substringAfterLast('/') + "." + it.name }.toSortedSet()
        assertEquals(sortedSetOf(
            "Arrows.hidesGroundedArrows", "Arrows.hidesOwnArrow", "ArrowInGroundInvoker.ec\$isInGround",
            "EarlyPickup.hides", "GhostMobs.isGhost", "GhostMobs.isGhostTag", "Highlight.hidesTag", "ItemHighlight.hides", "LividSolver.hidesWrong", "M4.hidesMob", "M4.hidesTag",
            "PuzzleSolvers.shouldHideBlaze", "ScoreboardNametags.hidesMobDialogue", "Visibility.hidesDamageNumber",
            "Visibility.shouldRenderPlayer", "VisHide\$Holder.ec\$visHide",
        ), rules)
        val bypassed = setOf("EarlyPickup.hides", "Visibility.shouldRenderPlayer")
        val seen = HashSet<String>()
        val hits = ArrayList<String>()
        fun walk(owner: String, name: String, desc: String, path: String, depth: Int) {
            if (depth > 5 || !seen.add("$owner.$name$desc")) return
            val cls = runCatching { node(owner.replace('/', '.')) }.getOrNull() ?: return
            for (m in cls.methods.filter { it.name == name && it.desc == desc }) for (c in m.instructions.toArray().filterIsInstance<MethodInsnNode>()) {
                if (frameTime(c)) hits += "$path -> ${c.owner}.${c.name}"
                else if (modPrefixes.any { c.owner.startsWith(it) }) walk(c.owner, c.name, c.desc, "$path > ${c.name}", depth + 1)
            }
        }
        for (m in bridge.methods.filter { it.name == "shouldHideByEngineerClient" }) for (c in modCalls(m)) {
            if ((c.owner.substringAfterLast('/') + "." + c.name) !in bypassed) walk(c.owner, c.name, c.desc, c.name, 0)
        }
        assertEquals(emptyList(), hits)
        // the walk does see frame-time reads: the bypassed Hide Players range reads the camera
        val visibility = "com/engineerclient/render/Visibility"
        walk(visibility, "shouldRenderPlayer", node("com.engineerclient.render.Visibility").methods.first { it.name == "shouldRenderPlayer" }.desc, "bypassed", 0)
        assertTrue(hits.any { it.endsWith("mainCamera") }, hits.toString())
        val svc = node("io.github.aeterna.culling.SpatialVisibilityCache")
        val bypass = svc.methods.first { it.name == "bypassesHideCache" }
        assertEquals(1, bypass.calls("com/engineerclient/culling/EntityVisibilityBridge", "isHidePlayersActive").size)
        assertEquals(1, bypass.calls("com/engineerclient/secretping/EarlyPickup", "hasTaken").size)
        // vanilla's shouldRender hook reuses the prefilter's answer
        assertEquals(1, bridge.methods.first { it.name == "shouldHideForRenderer" }.calls("io/github/aeterna/culling/SpatialVisibilityCache", "ecHideDecidedThisFrame").size)
        // the per-epoch key reads the packet and setting counters
        val begin = svc.methods.first { it.name == "beginExtract" }
        assertTrue(begin.reads("io/github/aeterna/gui/HudVersions", "packets") && begin.reads("io/github/aeterna/gui/HudVersions", "settings"))
        assertTrue(node("com.adm.events.core.SubscribeWhile").methods.first { it.name == "changed" }.calls("io/github/aeterna/gui/HudVersions", "settingsChanged").size == 1)
    }

    // off view is tested before the rules run, and before Sodium in the shared predicate (Sodium only ANDs, so order is free)
    @Test
    fun offViewDecidedBeforeHideRulesAndSodium() {
        val svc = node("io.github.aeterna.culling.SpatialVisibilityCache")
        val fast = svc.methods.first { it.name == "tryFastVisibility" }
        val view = fast.calls("io/github/aeterna/culling/EntityCullPredicate", "viewTest").single()
        val rules = fast.calls("io/github/aeterna/culling/SpatialVisibilityCache", "ecHidden")
        assertEquals(2, rules.size)
        assertTrue(rules[0] < view && view < rules[1])
        val ecp = node("io.github.aeterna.culling.EntityCullPredicate")
        val eval = ecp.methods.first { it.name == "evaluate" }
        assertTrue(eval.calls(null, "viewTest").single() < eval.calls(null, "sodiumBoxVisible").single())
        assertEquals(emptyList(), ecp.methods.first { it.name == "viewTest" }.calls(null, "sodiumBoxVisible"))
    }

    // healer orbs are found on name data, not as a side effect of drawing (culled or off-view timers were missed)
    @Test
    fun healerOrbsFoundOnNameData() {
        val vis = node("com.engineerclient.render.Visibility")
        assertEquals(emptyList(), vis.methods.first { it.name == "hidesDamageNumber" }.calls(null, "noteOrbTag"))
        assertEquals(1, vis.methods.first { it.name == "checkOrbTag" }.calls(null, "noteOrbTag").size)
    }

    // hologram tags: light keyed on the light engine epoch, name on team packets + settings; no periodic recheck
    @Test
    fun hologramTagsEventDriven() {
        val holo = node("io.github.aeterna.hologram.HologramFastPath")
        assertEquals(1, holo.methods.first { it.name == "submitHologramNameTag" }.calls("io/github/aeterna/RenderStateCache", "lightEpoch").size)
        val refresh = holo.methods.first { it.name == "refreshHologramMetadata" }
        assertEquals(1, refresh.calls("io/github/aeterna/residency/EntityResident", "markNameBuilt").size)
        assertFalse(refresh.reads("io/github/aeterna/residency/EntityResident", "nextNameOrLightCheckTick"))
        val stale = node("io.github.aeterna.residency.EntityResident").methods.first { it.name == "nameStale" }
        assertTrue(stale.reads("io/github/aeterna/gui/HudVersions", "tab") && stale.reads("io/github/aeterna/gui/HudVersions", "settings"))
        val handle = node("io.github.aeterna.culling.SpatialVisibilityCache").methods.first { it.name == "handleHologramVisibility" }
        assertFalse(handle.reads("io/github/aeterna/residency/EntityResident", "nextNameOrLightCheckTick"))
        assertEquals(1, handle.calls("io/github/aeterna/residency/EntityResident", "nameStale").size)
    }

    // the invisible-stand skip reads isInvisibleTo once per hide epoch: its 26.3 inputs are the player's game mode, both teams
    // and the invisible flag (all packet-driven)
    @Test
    fun invisibleToCachedPerHideEpoch() {
        val svc = node("io.github.aeterna.culling.SpatialVisibilityCache")
        val fast = svc.methods.first { it.name == "tryFastVisibility" }
        assertEquals(emptyList(), fast.calls(null, "isInvisibleTo"))
        assertEquals(1, fast.calls("io/github/aeterna/culling/SpatialVisibilityCache", "invisibleToPlayer").size)
        val cached = svc.methods.first { it.name == "invisibleToPlayer" }
        assertTrue(cached.reads("io/github/aeterna/culling/SpatialVisibilityCache", "frameHideKey"))
        val vanilla = node("net.minecraft.world.entity.Entity").methods.first { it.name == "isInvisibleTo" }
        val calls = vanilla.instructions.toArray().filterIsInstance<MethodInsnNode>().map { it.name }.toSet()
        assertEquals(setOf("isSpectator", "getTeam", "canSeeFriendlyInvisibles", "isInvisible"), calls)
    }
}
