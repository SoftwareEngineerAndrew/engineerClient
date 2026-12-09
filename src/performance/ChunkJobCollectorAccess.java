package com.engineerclient.performance;

import java.util.List;
import java.util.concurrent.Semaphore;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.executor.ChunkJob;

// Implemented on Sodium's ChunkJobCollector by ChunkJobCollectorMixin: its jobs, their completion semaphore, and when the last
// permit was released off the render thread (late-latch hidden-wait estimate).
public interface ChunkJobCollectorAccess {
   List<ChunkJob> ec$submitted();

   Semaphore ec$semaphore();

   long ec$lastWorkerSignalNs();

   void ec$noteWorkerSignal(long nanos);
}
