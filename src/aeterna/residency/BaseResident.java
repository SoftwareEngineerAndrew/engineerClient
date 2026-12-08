package io.github.aeterna.residency;

import io.github.aeterna.gpu.*;
import io.github.aeterna.gpu.GpuRegionBatchManager.RegionCell;
import java.util.*;
import org.jspecify.annotations.Nullable;

public abstract class BaseResident implements ResidentEntry {
   public long sectionKey;
   public double minX, minY, minZ, maxX, maxY, maxZ;
   public @Nullable RegionCell cell;
   public int uploadedBuildId;
   protected List<RegionDrawSlice> gpuSlices = Collections.emptyList();

   protected final void detachCell() {
      if (this.cell != null) { GpuRegionBatchManager.unregisterResident(this, this.cell); this.cell = null; }
   }

   protected abstract void onDetached();

   @Override public long sectionKey() { return this.sectionKey; }
   @Override public double minX() { return this.minX; }
   @Override public double minY() { return this.minY; }
   @Override public double minZ() { return this.minZ; }
   @Override public double maxX() { return this.maxX; }
   @Override public double maxY() { return this.maxY; }
   @Override public double maxZ() { return this.maxZ; }
   @Override public List<RegionDrawSlice> gpuSlices() { return this.gpuSlices; }
   @Override public int uploadedBuildId() { return this.uploadedBuildId; }
   @Override public void markUploadedBuild(int buildId) { this.uploadedBuildId = buildId; }

   @Override
   public void attachCell(@Nullable RegionCell cell) {
      this.cell = cell;
      if (cell == null) { this.gpuSlices = Collections.emptyList(); this.uploadedBuildId = 0; onDetached(); }
   }
}
