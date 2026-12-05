package com.devgineerclient.misc

import com.adm.clickgui.settings.impl.BooleanSetting
import com.adm.features.Category
import com.adm.features.Module

// persistentBuffers read once at GlDevice creation (RenderTweaksBufferStorageMixin) -> restart needed. fastParticles: MixinParticleFastMove.
object RenderTweaks : Module(
    name = "Render Tweaks",
    key = null,
    category = Category.custom("Devgineer Client", 860, 10),
    description = "Rendering experiments.",
) {
    private val persistentBuffersSetting by BooleanSetting("NVIDIA Persistent Buffers", true, desc = "Minecraft turns off persistent (ARB_buffer_storage) buffers on NVIDIA, so every frame maps, waits on the GPU and unmaps instead (a third of the render thread in a profile). This turns them back on. Restart to apply; turn off if you see flicker or corruption.")
    private val fastParticlesSetting by BooleanSetting("Fast Particle Movement", true, desc = "Particles skip block collisions: they pass through blocks and drips never splash.")

    val persistentBuffers get() = enabled && persistentBuffersSetting

    val fastParticles get() = enabled && fastParticlesSetting
}
