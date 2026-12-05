package com.engineerclient.misc

import org.objectweb.asm.ClassReader
import org.objectweb.asm.tree.ClassNode
import kotlin.test.Test
import kotlin.test.assertTrue

/** A mixin whose target is gone crashes the game on launch. */
class LoudMixinTargetTest {
    private fun node(name: String) = ClassNode().also {
        val bytes = javaClass.classLoader.getResourceAsStream(name.replace('.', '/') + ".class")!!.readBytes()
        ClassReader(bytes).accept(it, ClassReader.SKIP_CODE)
    }

    @Test fun channelHasSetVolumeAndSource() {
        val c = node("com.mojang.blaze3d.audio.Channel")
        assertTrue(c.methods.any { it.name == "setVolume" && it.desc == "(F)V" })
        assertTrue(c.fields.any { it.name == "source" && it.desc == "I" })
    }

    @Test fun engineerHasCalculateVolume() {
        val c = node("net.minecraft.client.sounds.SoundEngine")
        assertTrue(c.methods.any { it.name == "calculateVolume" && it.desc == "(Lnet/minecraft/client/resources/sounds/SoundInstance;)F" })
    }
}
