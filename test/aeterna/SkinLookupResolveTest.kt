package io.github.aeterna

import java.util.Optional
import java.util.concurrent.CompletableFuture
import java.util.function.Supplier
import net.minecraft.world.entity.player.PlayerSkin
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.objectweb.asm.ClassReader
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.InvokeDynamicInsnNode

class SkinLookupResolveTest {
    private fun node(name: String) = ClassNode().also { n ->
        javaClass.classLoader.getResourceAsStream("$name.class")!!.use { ClassReader(it.readBytes()).accept(n, 0) }
    }

    @Test
    fun thirdReturnIsThePendingFutureSupplier() {
        val m = node("net/minecraft/client/resources/SkinManager").methods.single { it.name == "createLookup" }
        val returns = m.instructions.toArray().filter { it.opcode == Opcodes.ARETURN }
        assertEquals(3, returns.size)
        // the value returned at the third ARETURN is built by an invokedynamic capturing (CompletableFuture, boolean, PlayerSkin)
        val indy = returns[2].previous as InvokeDynamicInsnNode
        assertEquals("(Ljava/util/concurrent/CompletableFuture;ZLnet/minecraft/world/entity/player/PlayerSkin;)Ljava/util/function/Supplier;", indy.desc)
        // @Local CompletableFuture must be unambiguous
        assertEquals(1, m.localVariables.count { it.desc == "Ljava/util/concurrent/CompletableFuture;" })
    }

    // identity is all the memo cares about; the record's fields are non-null in Kotlin's view, so build them reflectively
    private fun skin(secure: Boolean) = PlayerSkin::class.java.declaredConstructors.single { it.parameterCount == 5 }
        .newInstance(null, null, null, null, secure) as PlayerSkin
    private val skinA = skin(false)
    private val skinB = skin(true)

    @Test
    fun pendingDelegatesEveryCallThenKeepsTheFinishedAnswer() {
        val f = CompletableFuture<Optional<PlayerSkin>>()
        var calls = 0
        val vanilla = Supplier { calls++; f.getNow(Optional.empty()).orElse(skinA) }
        val s = SkinLookupResolve.wrap(f, vanilla)
        assertSame(skinA, s.get()); assertSame(skinA, s.get())
        assertEquals(2, calls)
        f.complete(Optional.of(skinB))
        assertSame(skinB, s.get())
        assertSame(skinB, s.get()); assertSame(skinB, s.get())
        assertEquals(3, calls)
    }

    @Test
    fun exceptionalFutureIsNeverCached() {
        val f = CompletableFuture<Optional<PlayerSkin>>()
        f.completeExceptionally(IllegalStateException("x"))
        var calls = 0
        val s = SkinLookupResolve.wrap(f) { calls++; f.getNow(Optional.empty()).orElse(skinA) }
        assertThrows(java.util.concurrent.CompletionException::class.java) { s.get() }
        assertThrows(java.util.concurrent.CompletionException::class.java) { s.get() }
        assertEquals(2, calls)
    }
}
