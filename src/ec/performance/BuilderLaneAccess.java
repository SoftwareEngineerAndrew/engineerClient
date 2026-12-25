package com.engineerclient.performance;

import org.jspecify.annotations.Nullable;

// Implemented on Sodium's ChunkBuilder by ChunkBuilderLaneMixin: its (package-private) ChunkJobQueue's idle lane.
public interface BuilderLaneAccess {
   @Nullable IdleLaneAccess ec$lane();
}
