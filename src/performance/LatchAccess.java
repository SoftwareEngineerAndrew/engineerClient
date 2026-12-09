package com.engineerclient.performance;

import net.caffeinemc.mods.sodium.client.render.chunk.UniformBufferManager;
import org.jspecify.annotations.Nullable;

// Implemented on Sodium's RenderSectionManager by ChunkBuildManagerMixin: the late-latch (C1-1).
public interface LatchAccess {
   boolean ec$latchArmed();

   // waits for the blocking set, uploads every finished result, refreshes the render lists (site = ChunkBuildState.SITE_*)
   void ec$latch(@Nullable UniformBufferManager uniforms, int site);

   // the last latch changed what an entity visibility test reads for this section
   boolean ec$latchFlipped(long sectionKey);

   int ec$latchFlippedCount();
}
