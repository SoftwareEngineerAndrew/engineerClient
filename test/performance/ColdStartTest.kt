package com.engineerclient.performance

import java.util.function.Supplier
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame

class ColdStartTest {
    private val mixins = listOf("com.engineerclient.mixin", "io.github.aeterna.mixin")

    @Test
    fun classNamesSkipMixinPackagesAndNonClasses() {
        assertEquals("com.engineerclient.pov.PosePov\$1", ColdStart.className("com/engineerclient/pov/PosePov\$1.class", mixins))
        assertEquals("adm.line.Ack", ColdStart.className("adm/line/Ack.class", mixins))
        assertEquals("com.engineerclient.mixinx.A", ColdStart.className("com/engineerclient/mixinx/A.class", mixins))
        assertNull(ColdStart.className("com/engineerclient/mixin/core/HudElementMixin.class", mixins))
        assertNull(ColdStart.className("io/github/aeterna/mixin/A.class", mixins))
        assertNull(ColdStart.className("META-INF/versions/9/module-info.class", mixins))
        assertNull(ColdStart.className("com/engineerclient/package-info.class", mixins))
        assertNull(ColdStart.className("engineerclient.mixins.json", mixins))
        assertEquals("a.B", ColdStart.className("a\\B.class", mixins))
    }

    private class Holder {
        val kotlinLambda: () -> Unit = {}
        val javaLambda: Supplier<Int> = Supplier { 1 }
    }

    @Test
    fun tickOwnerIsOuterClass() {
        val h = Holder()
        assertEquals(ColdStartTest::class.java, TimedClientTicks.owner(h.kotlinLambda.javaClass))
        assertEquals(ColdStartTest::class.java, TimedClientTicks.owner(h.javaLambda.javaClass))
        assertEquals(ColdStartTest::class.java, TimedClientTicks.owner(Holder::class.java))
        assertEquals(String::class.java, TimedClientTicks.owner(String::class.java))
    }

    @Test
    fun nonTickListenersPassThrough() {
        val l = Runnable {}
        assertSame(l, TimedClientTicks.wrap(l))
    }
}
