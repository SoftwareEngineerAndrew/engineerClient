package io.github.aeterna.gpu;

import java.util.List;
import org.jspecify.annotations.Nullable;

// Settled entity or static skull block entity owned by a GpuRegionBatchManager.RegionCell.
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
