package com.engineerclient.performance;

import net.caffeinemc.mods.sodium.client.render.chunk.compile.executor.ChunkJobCollector;
import org.jspecify.annotations.Nullable;

// Implemented on Sodium's ChunkJobTyped by ChunkJobSignalMixin. Exact permits (C1-3): every job bound to a collector releases
// exactly one permit on it, whichever way it exits (result consumer, cancelled before start, task returned null after a cancel).
// The one-shot token makes a cancel racing a worker's start release once.
public interface ChunkJobSignal {
   boolean ec$claimSignal();

   boolean ec$signalled();

   void ec$setCollector(ChunkJobCollector collector);

   @Nullable ChunkJobCollector ec$collector();

   // consumer path: token claimed in onJobFinished, permit released after the result is in buildResults
   boolean ec$takeOwedRelease();

   void ec$setOwedRelease();

   // queued on the idle pre-mesh lane (C1-2): not part of Sodium's job-duration sum
   boolean ec$isIdle();

   void ec$setIdle(boolean idle);

   // queued on the non-blocking reserved server-block lane: polled before normal jobs, excluded from deferred duration sum
   boolean ec$isServerBlock();

   void ec$setServerBlock(boolean serverBlock);

   // the job's RenderSection (Object: callers need no Sodium import)
   Object ec$section();
}
