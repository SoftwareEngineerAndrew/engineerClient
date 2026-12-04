package io.github.aeterna.gpu;

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * Common interface for settled world objects (entities and static skull block entities) owned by a
 * {@link GpuRegionBatchManager.RegionCell}.
 */
public interface ResidentEntry {
   long sectionKey();

   double minX();

   double minY();

   double minZ();

   double maxX();

   double maxY();

   double maxZ();

   boolean hasNameTag();

   boolean isGlowing();

   boolean isCulledByMods();

   boolean isReadyForGpu();

   List<RegionDrawSlice> gpuSlices();

   void attachCell(GpuRegionBatchManager.@Nullable RegionCell cell);

   default int uploadedBuildId() {
      return 0;
   }

   default void markUploadedBuild(int buildId) {
   }
}
