package com.engineerclient.performance;

import java.util.Iterator;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.executor.ChunkJob;

// Implemented on Sodium's package-private ChunkJobQueue by ChunkJobQueueIdleMixin: the idle pre-mesh lane (C1-2).
public interface IdleLaneAccess {
   int ec$idleQueued();

   // weakly consistent view of the waiting idle jobs (render thread, only while some wait)
   Iterator<ChunkJob> ec$idleIterator();

   // moves a waiting idle job to the back of Sodium's own queue; false = a worker already took it
   boolean ec$promote(ChunkJob job);
}
