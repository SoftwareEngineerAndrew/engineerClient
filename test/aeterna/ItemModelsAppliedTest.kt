package io.github.aeterna

import net.minecraft.resources.Identifier
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

// PD13: one "item models applied" event; registration order against the first resource load can't matter.
class ItemModelsAppliedTest {
    @AfterTest fun reset() = ItemModelsApplied.resetForTest()

    @Test fun everyListenerSeesEveryBakeAndALateOneGetsTheLastAtOnce() {
        ItemModelsApplied.resetForTest()
        val seen = ArrayList<String>()
        ItemModelsApplied.listen("early") { seen += "early:${it.size}" }
        val bake = setOf(Identifier.withDefaultNamespace("a"), Identifier.withDefaultNamespace("b"))
        ItemModelsApplied.fire(bake)
        ItemModelsApplied.listen("late") { seen += "late:${it.size}" }
        assertEquals(listOf("early:2", "late:2"), seen)
        ItemModelsApplied.fire(setOf(Identifier.withDefaultNamespace("c")))
        assertEquals(listOf("early:2", "late:2", "early:1", "late:1"), seen)
    }

    @Test fun aThrowingListenerNeverStopsTheOthersOrTheReload() {
        ItemModelsApplied.resetForTest()
        var after = 0
        ItemModelsApplied.listen("bad") { throw IllegalStateException("boom") }
        ItemModelsApplied.listen("good") { after++ }
        ItemModelsApplied.fire(emptySet())
        assertEquals(1, after)
        assertEquals(1L, ItemModelsApplied.listenerFailures)
    }

    // the one hook on ModelManager.apply fires it after the engine's own model-keyed tables; nothing else hooks apply
    @Test fun oneHookOnModelManagerApply() {
        val hooks = Files.walk(Path.of("src")).use { s ->
            s.filter { it.toString().endsWith(".java") }
                .filter { val t = Files.readString(it); "@Mixin(ModelManager.class)" in t && "method = \"apply\"" in t }.toList()
        }
        assertEquals(listOf("ModelManagerItemInputsMixin.java"), hooks.map { it.fileName.toString() })
        val mixin = Files.readString(hooks[0])
        val fire = mixin.indexOf("ItemModelsApplied.fire(")
        for (clear in listOf("GuiItemCache.clear()", "ItemRoots.clear()", "ItemAppearanceCache.clear()", "ItemModelMemo.clear()")) {
            assertTrue(mixin.indexOf(clear) in 0 until fire, "$clear must run before the listeners")
        }
        assertFalse(Files.exists(Path.of("src/mixin/ModelManagerMixin.java")))
        assertFalse("\"ModelManagerMixin\"" in Files.readString(Path.of("src/resources/engineerclient.mixins.json")))
        assertTrue("ItemModelsApplied.listen(\"PackDisabler\")" in Files.readString(Path.of("src/render/PackDisabler.kt")))
        assertTrue("ItemModelsApplied.listen(\"CustomTextures\")" in Files.readString(Path.of("src/render/CustomTextures.kt")))
    }
}
