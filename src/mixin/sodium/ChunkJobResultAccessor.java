package com.engineerclient.mixin.sodium;

import net.caffeinemc.mods.sodium.client.render.chunk.compile.executor.ChunkJob;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.executor.ChunkJobResult;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.gen.Accessor;

// The job a result belongs to (set by ChunkJobTyped.execute before the consumer runs): exact permits' consumer path.
@Pseudo
@Mixin(value = ChunkJobResult.class, remap = false)
public interface ChunkJobResultAccessor {
   @Accessor(value = "associatedJob", remap = false)
   ChunkJob ec$associatedJob();
}
