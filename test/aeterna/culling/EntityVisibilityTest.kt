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
}
