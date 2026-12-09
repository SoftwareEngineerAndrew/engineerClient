package com.engineerclient.performance;

import java.util.List;
import java.util.concurrent.Semaphore;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.executor.ChunkJob;

// Implemented on Sodium's ChunkJobCollector by ChunkJobCollectorMixin (its submitted jobs + their completion semaphore).
public interface ChunkJobCollectorAccess {
   List<ChunkJob> ec$submitted();

   Semaphore ec$semaphore();
}
