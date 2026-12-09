package com.engineerclient.performance;

import net.caffeinemc.mods.sodium.client.render.chunk.RenderSectionManager;
import net.caffeinemc.mods.sodium.client.render.chunk.UniformBufferManager;
import org.jspecify.annotations.Nullable;

// Implemented on SodiumWorldRenderer by SodiumRendererAccessMixin (late-latch: the current section manager + uniforms).
public interface SodiumRendererAccess {
   @Nullable RenderSectionManager ec$renderSectionManager();

   @Nullable UniformBufferManager ec$uniformBufferManager();
}
