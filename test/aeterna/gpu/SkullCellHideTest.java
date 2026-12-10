package io.github.aeterna.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.aeterna.gpu.GpuRegionBatchManager.RegionCell;
import io.github.aeterna.gpu.GpuRegionBatchManager.ResidentSpan;
import java.util.List;
import net.minecraft.core.SectionPos;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

// Hide Changed Skulls At Once: a resident that leaves a cell's uploaded build stops drawing from the cell at once, and the same
// membership test (RegionCell.holds) is what lets vanilla draw it, so it is never drawn twice or not at all.
class SkullCellHideTest {
   private static final long KEY = SectionPos.asLong(1, 4, -2);

   // tracks its build like SkullBlockResident / EntityResident: attachCell(null) forgets it
   private static final class Resident implements ResidentEntry {
      int uploaded;
      @Nullable RegionCell cell;

      @Override public long sectionKey() { return KEY; }
      @Override public double minX() { return 16; }
      @Override public double minY() { return 64; }
      @Override public double minZ() { return -32; }
      @Override public double maxX() { return 17; }
      @Override public double maxY() { return 65; }
      @Override public double maxZ() { return -31; }
      @Override public boolean hasNameTag() { return false; }
      @Override public boolean isGlowing() { return false; }
      @Override public boolean isCulledByMods() { return false; }
      @Override public boolean isReadyForGpu() { return false; }
      @Override public List<RegionDrawSlice> gpuSlices() { return List.of(); }

      @Override
      public void attachCell(@Nullable RegionCell attached) {
         cell = attached;
         if (attached == null) {
            uploaded = 0;
         }
      }

      @Override public int uploadedBuildId() { return uploaded; }
      @Override public void markUploadedBuild(int buildId) { uploaded = buildId; }
   }

   @AfterEach
   void restore() {
      GpuRegionBatchManager.hideRemovedSpans = true;
   }

   // two residents baked into build 7 (a real build also needs uploaded geometry: drawsBySpan / spanDrawn are what the draw
   // loops consult, and they run only for cells with an upload)
   private static RegionCell built(Resident a, Resident b) {
      RegionCell cell = new RegionCell(KEY);
      cell.addResident(a);
      cell.addResident(b);
      cell.buildId = 7;
      a.markUploadedBuild(7);
      b.markUploadedBuild(7);
      cell.dirty = false;
      return cell;
   }

   @Test
   void departedResidentIsHiddenTheSameFrame() {
      Resident a = new Resident();
      Resident b = new Resident();
      RegionCell cell = built(a, b);
      ResidentSpan spanA = new ResidentSpan(a, 0, 64, 6);
      ResidentSpan spanB = new ResidentSpan(b, 64, 64, 6);
      assertTrue(cell.spanDrawn(spanA));
      assertEquals(0, cell.removedSinceBuild);

      cell.removeResident(a);
      assertTrue(cell.dirty, "the compaction rebuild is still owed");
      assertEquals(1, cell.removedSinceBuild);
      assertTrue(cell.drawsBySpan(), "drawn span by span until compacted");
      assertFalse(cell.spanDrawn(spanA), "the removed skull's old geometry is skipped");
      assertTrue(cell.spanDrawn(spanB), "its neighbour still draws");
   }

   @Test
   void reAddedResidentStaysWithVanillaUntilTheRebuild() {
      Resident a = new Resident();
      Resident b = new Resident();
      RegionCell cell = built(a, b);
      cell.removeResident(a);
      // promoted again (a retextured skull settles) before the cell is rebuilt: its new geometry isn't uploaded yet
      cell.addResident(a);
      assertFalse(cell.spanDrawn(new ResidentSpan(a, 0, 64, 6)), "the old texture never comes back");
      assertEquals(1, cell.removedSinceBuild);
      // not in the build, so the cell doesn't hold it: exactly when vanilla draws it (BlockEntityFilter / SpatialVisibilityCache
      // skip vanilla only while RegionCell.holds, which is inBuild && uploaded)
      assertFalse(cell.inBuild(a));
      assertFalse(cell.holds(a));
      assertTrue(cell.inBuild(b));
   }

   @Test
   void residentAddedAfterTheBuildIsNotCountedAsDeparted() {
      Resident a = new Resident();
      Resident b = new Resident();
      RegionCell cell = built(a, b);
      Resident c = new Resident();
      cell.addResident(c);
      cell.removeResident(c);
      assertEquals(0, cell.removedSinceBuild, "c was never in build 7: nothing of it is drawn from the cell");
   }

   @Test
   void rebuildClearsTheDepartedCount() {
      Resident a = new Resident();
      Resident b = new Resident();
      RegionCell cell = built(a, b);
      cell.removeResident(a);
      cell.rebuildGpu();
      assertEquals(0, cell.removedSinceBuild);
      assertFalse(cell.dirty);
   }

   @Test
   void offIsTheOldWay() {
      Resident a = new Resident();
      Resident b = new Resident();
      RegionCell cell = built(a, b);
      cell.removeResident(a);
      GpuRegionBatchManager.hideRemovedSpans = false;
      assertTrue(cell.spanDrawn(new ResidentSpan(a, 0, 64, 6)), "off: the old geometry draws until the rebuild");
   }
}
