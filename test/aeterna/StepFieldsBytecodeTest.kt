package io.github.aeterna

import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.FieldInsnNode
import org.objectweb.asm.tree.MethodInsnNode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

// NAME_STEP_FIELDS / LIGHT_STEP_FIELDS (stepOfField: which gated step a pose shadow diff promotes) derived from the
// 26.3 jar, so a field vanilla starts writing in either step can never be missed again.
// delta-audit port of away-1210 563e4c45: main has no RenderStateCache.NAME_STEP_FIELDS / LIGHT_STEP_FIELDS; its stepOfField
// hardcodes the sets in a switch, mirrored here so the jar derivation is checked against main's actual mapping.
class StepFieldsBytecodeTest {
    private val NAME_STEP_FIELDS = setOf("nameTag", "nameTagAttachment", "scoreText", "distanceToCameraSq")
    private val LIGHT_STEP_FIELDS = setOf("lightCoords")
    private val ER = "net/minecraft/client/renderer/entity/EntityRenderer"
    private val LER = "net/minecraft/client/renderer/entity/LivingEntityRenderer"
    private val STATE_PKG = "net/minecraft/client/renderer/entity/state/"

    @Test
    fun nameStepFieldsAreEveryStoreOfExtractNameTags() {
        val renderers = LightBytecode.names.filter { LightBytecode.isSubclass(it, ER) }
        // start: every declaration of extractNameTags; follow every call into a renderer method (all same-named methods of every
        // renderer class: an override reached by virtual dispatch writes for the step too)
        val queue = ArrayDeque<Pair<String, String>>()
        val done = HashSet<Pair<String, String>>()
        for (r in renderers) if ("extractNameTags" in LightBytecode.methodNames(r)) queue.add(r to "extractNameTags")
        val stored = sortedSetOf<String>()
        while (queue.isNotEmpty()) {
            val key = queue.removeFirst()
            if (!done.add(key)) continue
            for (m in LightBytecode.methods(LightBytecode.cls(key.first), key.second)) {
                for (insn in m.instructions.toArray()) {
                    if (insn is FieldInsnNode && insn.opcode == Opcodes.PUTFIELD && insn.owner.startsWith(STATE_PKG)) stored.add(insn.name)
                    if (insn is MethodInsnNode && insn.owner in LightBytecode.index && LightBytecode.isSubclass(insn.owner, ER)) {
                        for (r in renderers) if (insn.name in LightBytecode.methodNames(r)) queue.add(r to insn.name)
                    }
                }
            }
        }
        assertTrue(done.any { it.first == LER && it.second == "extractNameTags" }, "LivingEntityRenderer.extractNameTags reached")
        assertEquals(NAME_STEP_FIELDS.toSortedSet(), stored, "fields the name step writes (followed calls: ${done.map { it.second }.toSortedSet()})")
    }

    @Test
    fun lightStepFieldIsWhereExtractRenderStateStoresPackedLight() {
        val extract = LightBytecode.method(LightBytecode.cls(ER), "extractRenderState")
        val insns = extract.instructions.toArray()
        val calls = insns.withIndex().filter { (_, i) -> i is MethodInsnNode && i.name == "getPackedLightCoords" }
        assertEquals(1, calls.size, "one getPackedLightCoords call in EntityRenderer.extractRenderState")
        val store = insns.drop(calls.single().index + 1).first { it is FieldInsnNode && it.opcode == Opcodes.PUTFIELD } as FieldInsnNode
        assertTrue(store.owner.startsWith(STATE_PKG))
        assertEquals(LIGHT_STEP_FIELDS, setOf(store.name))
        // the light step's field is written nowhere else in extractRenderState (a second store would bypass the wrap)
        assertEquals(1, LightBytecode.fieldInsns(extract, Opcodes.PUTFIELD).count { it.name == store.name })
    }

    @Test
    fun stepOfFieldUsesTheDerivedSets() {
        for (f in NAME_STEP_FIELDS) assertEquals(RenderStateCache.STEP_NAME, RenderStateCache.stepOfField(".$f"))
        for (f in LIGHT_STEP_FIELDS) assertEquals(RenderStateCache.STEP_LIGHT, RenderStateCache.stepOfField(".$f.sub[0]"))
        assertEquals(RenderStateCache.STEP_EQUIPMENT, RenderStateCache.stepOfField(".flyAnimationState.startTick"))
    }
}
