package com.engineerclient.mixin.sodium;

import com.engineerclient.performance.ChunkJobCollectorAccess;
import java.util.List;
import java.util.concurrent.Semaphore;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.executor.ChunkJob;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.executor.ChunkJobCollector;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;

// Read access to a collector's jobs and completion semaphore (ChunkBuildState: completion check + hang-free wait).
@Pseudo
@Mixin(value = ChunkJobCollector.class, remap = false)
public abstract class ChunkJobCollectorMixin implements ChunkJobCollectorAccess {
   @Shadow(remap = false) @Final private Semaphore semaphore;
   @Shadow(remap = false) @Final private List<ChunkJob> submitted;

   @Override
   public List<ChunkJob> ec$submitted() {
      return this.submitted;
   }

   @Override
   public Semaphore ec$semaphore() {
      return this.semaphore;
   }
}
