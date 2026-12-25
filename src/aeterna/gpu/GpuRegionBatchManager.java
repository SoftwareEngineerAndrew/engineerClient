package io.github.aeterna.gpu;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.systems.RenderSystem.AutoStorageIndexBuffer;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.vertex.VertexFormat;
import io.github.aeterna.Aeterna;
import io.github.aeterna.Tunables;
import io.github.aeterna.VertexReplay;
import io.github.aeterna.culling.SpatialVisibilityCache;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import net.minecraft.client.renderer.oit.OitStage;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.Level;
import org.joml.Matrix4f;
import org.jspecify.annotations.Nullable;

// GPU-retained 16³ region batches keyed by SectionPos.asLong; geometry relative to cell int origin -> camera motion never re-uploads
public final class GpuRegionBatchManager {
   // A resident that leaves a cell's uploaded build (removed, or invalidated: a retextured skull is drawn by vanilla until it is
   // promoted again) stops drawing from the cell the same frame: its span is skipped at draw (RegionCell.spanDrawn). So the
   // rebuild budgets (Tunables.skullCellBuildsPerFrame / skullCellUploadKbPerFrame) only pace the background compaction that
   // drops dead spans and merges new residents, never what is seen.
   // Render Engine > Visuals > Hide Changed Skulls At Once; off = the old way, a departed resident's geometry draws until its cell
   // is rebuilt, counted in staleCellDraws (visible cell-frames that drew one; 0 by construction while on).
   public static volatile boolean hideRemovedSpans = true;
   public static long staleCellDraws;
   // visible cell-frames that hid a departed resident's span (what staleCellDraws counted before the fix)
   public static long hiddenCellFrames;
   public static long deferredBuilds;
   public static int maxDirtyVisible;
   private static final int PHASE_COUNT = GpuPassPhase.values().length;

   private static final Long2ObjectOpenHashMap<RegionCell> CELLS = new Long2ObjectOpenHashMap<>(512);
   private static final List<RegionCell> ACTIVE_CELLS = new ArrayList<>(128);
   private static final List<RegionCell> VISIBLE_CELLS = new ArrayList<>(128);
   private static final List<SolidDrawItem> SOLID_DRAW_QUEUE = new ArrayList<>(256);
   // allocation-free stable sort (ArrayList.sort's TimSort allocates a merge buffer per call of 32+ elements)
   private static final StableSort SOLID_SORT = new StableSort();
   private static final Comparator<SolidDrawItem> SOLID_DRAW_ORDER = (a, b) -> {
      int p = Integer.compare(a.pipelineHash, b.pipelineHash);
      if (p != 0) {
         return p;
      }
      int r = Integer.compare(a.bucket.renderTypeHash, b.bucket.renderTypeHash);
      return r != 0 ? r : Integer.compare(a.cellIndex, b.cellIndex);
   };
   private static final int[] MAX_INDEX_BY_TOPOLOGY = new int[PrimitiveTopology.values().length];
   private static final Matrix4f SCRATCH_MV = new Matrix4f();

   private static @Nullable Level activeLevel;
   private static int framePhaseMask;
   private static int frameTransformId = 1;
   private static int nextBuildId = 1;
   private static boolean preparedThisFrame;
   // = LevelRenderer's SubmitNodeStorage. Off-screen PiP passes (e.g. ImmediatelyFast sign/map atlases) run inside
   // LevelRenderer.render() with temp storage; scoping by identity keeps world batches out of them
   private static @Nullable Object activeLevelStorage;
   private static boolean preparingLevelFrame;
   private static double camX;
   private static double camY;
   private static double camZ;

   public static long cellUploads;
   public static long retainedDraws;

   private GpuRegionBatchManager() {
   }

   public static int activeCellCount() {
      return CELLS.size();
   }

   public static int visibleCellCount() {
      return VISIBLE_CELLS.size();
   }

   public static void syncLevel(@Nullable Level level) {
      if (level != activeLevel) {
         clearAll();
         activeLevel = level;
      }
   }

   public static void clearAll() {
      if (!CELLS.isEmpty()) {
         for (RegionCell cell : CELLS.values()) {
            cell.retireAndDetach();
         }
         CELLS.clear();
      }
      ACTIVE_CELLS.clear();
      VISIBLE_CELLS.clear();
      POOL_SOLID_DRAWS.clear();
      activeSolidPoolIndex = 0;
      framePhaseMask = 0;
      activeLevel = null;
      activeLevelStorage = null;
      preparingLevelFrame = false;
   }

   public static void setActiveLevelStorage(@Nullable Object storage) {
      activeLevelStorage = storage;
      if (storage == null) {
         preparingLevelFrame = false;
      }
   }

   public static boolean isActiveLevelStorage(@Nullable Object storage) {
      return storage != null && storage == activeLevelStorage;
   }

   // returns prev flag: nested off-screen prepares restore it in finally
   public static boolean setPreparingLevelFrame(boolean preparing) {
      boolean previous = preparingLevelFrame;
      preparingLevelFrame = preparing;
      return previous;
   }

   public static boolean isLevelPassActive() {
      return preparingLevelFrame;
   }

   public static void unloadChunk(int chunkX, int chunkZ) {
      if (CELLS.isEmpty()) {
         return;
      }
      var it = CELLS.long2ObjectEntrySet().fastIterator();
      while (it.hasNext()) {
         var entry = it.next();
         long key = entry.getLongKey();
         if (SectionPos.x(key) == chunkX && SectionPos.z(key) == chunkZ) {
            RegionCell removed = entry.getValue();
            removed.retireAndDetach();
            it.remove();
            ACTIVE_CELLS.remove(removed);
         }
      }
   }

   public static void registerResident(ResidentEntry resident) {
      RegionCell cell = getOrCreateCell(resident.sectionKey());
      cell.addResident(resident);
   }

   public static void unregisterResident(ResidentEntry resident, @Nullable RegionCell cell) {
      if (cell == null) {
         return;
      }
      cell.removeResident(resident);
      if (cell.residents.isEmpty()) {
         cell.retireAndDetach();
         CELLS.remove(cell.sectionKey);
         ACTIVE_CELLS.remove(cell);
      }
   }

   public static RegionCell getOrCreateCell(long sectionKey) {
      RegionCell cell = CELLS.get(sectionKey);
      if (cell == null) {
         cell = new RegionCell(sectionKey);
         CELLS.put(sectionKey, cell);
         ACTIVE_CELLS.add(cell);
      }
      return cell;
   }

   public static Long2ObjectOpenHashMap<RegionCell> cells() {
      return CELLS;
   }

   public static List<RegionCell> activeCells() {
      return ACTIVE_CELLS;
   }

   public static void beginFrame(double cameraX, double cameraY, double cameraZ) {
      camX = cameraX;
      camY = cameraY;
      camZ = cameraZ;
      frameTransformId++;
      GpuRetainedPool.nextTextureFrame();
      VISIBLE_CELLS.clear();
      framePhaseMask = 0;
      preparedThisFrame = false;
      Arrays.fill(MAX_INDEX_BY_TOPOLOGY, 0);
      GpuRetainedPool.pollRetired();
   }

   public static void markCellVisible(RegionCell cell) {
      if (cell.gpuAlloc != null || cell.dirty) {
         VISIBLE_CELLS.add(cell);
      }
   }

   public static void prepareFrame() {
      if (preparedThisFrame || !Aeterna.enabled || VISIBLE_CELLS.isEmpty()) {
         return;
      }
      preparedThisFrame = true;

      int builds = 0;
      int uploadedBytes = 0;
      int maxBuilds = Tunables.skullCellBuildsPerFrame;
      int maxBytes = Tunables.skullCellUploadKbPerFrame << 10;
      int dirty = 0;
      for (int i = 0, n = VISIBLE_CELLS.size(); i < n; i++) {
         RegionCell cell = VISIBLE_CELLS.get(i);
         if (cell.dirty) {
            dirty++;
            if (builds < maxBuilds && uploadedBytes < maxBytes) {
               uploadedBytes += cell.rebuildGpu();
               builds++;
            } else {
               deferredBuilds++;
            }
         }
         if (cell.removedSinceBuild > 0 && cell.gpuAlloc != null) {
            if (hideRemovedSpans) {
               hiddenCellFrames++;
            } else {
               staleCellDraws++;
            }
         }
         if (cell.gpuAlloc != null) {
            framePhaseMask |= cell.phaseMask;
            for (CompiledBucket bucket : cell.buckets) {
               GpuTextures.resolve(bucket.access);
            }
            for (int t = 0; t < MAX_INDEX_BY_TOPOLOGY.length; t++) {
               if (cell.maxIndexByTopology[t] > MAX_INDEX_BY_TOPOLOGY[t]) {
                  MAX_INDEX_BY_TOPOLOGY[t] = cell.maxIndexByTopology[t];
               }
            }
         }
      }

      if (dirty > maxDirtyVisible) {
         maxDirtyVisible = dirty;
      }

      PrimitiveTopology[] topologies = PrimitiveTopology.values();
      for (int t = 0; t < topologies.length; t++) {
         int needed = MAX_INDEX_BY_TOPOLOGY[t];
         if (needed > 0) {
            AutoStorageIndexBuffer seqIdx = RenderSystem.getSequentialBuffer(topologies[t]);
            seqIdx.requestIndexCount(needed);
            seqIdx.resizeToRequestedIndexCount();
         }
      }
   }

   public static boolean hasPhase(GpuPassPhase phase) {
      return (framePhaseMask & phase.bit()) != 0;
   }

   private static final List<SolidDrawItem> POOL_SOLID_DRAWS = new ArrayList<>(128);
   private static int activeSolidPoolIndex;

   private static SolidDrawItem obtainSolidDrawItem() {
      if (activeSolidPoolIndex < POOL_SOLID_DRAWS.size()) {
         return POOL_SOLID_DRAWS.get(activeSolidPoolIndex++);
      }
      SolidDrawItem item = new SolidDrawItem();
      POOL_SOLID_DRAWS.add(item);
      activeSolidPoolIndex++;
      return item;
   }

   public static void executePhase(GpuPassPhase phase, @Nullable OitStage oitStage, RenderPass pass, GpuPassState passState) {
      if (!Aeterna.enabled || !hasPhase(phase)) {
         return;
      }

      Matrix4f baseMv = RenderSystem.getModelViewStack();
      int phaseOrdinal = phase.ordinal();
      int phaseBit = phase.bit();

      if (phase != GpuPassPhase.TRANSLUCENT) {
         SOLID_DRAW_QUEUE.clear();
         activeSolidPoolIndex = 0;
         for (int i = 0, n = VISIBLE_CELLS.size(); i < n; i++) {
            RegionCell cell = VISIBLE_CELLS.get(i);
            if ((cell.phaseMask & phaseBit) == 0 || !cell.hasUploadedGpu()) {
               continue;
            }
            int start = cell.phaseStart[phaseOrdinal];
            int end = cell.phaseEnd[phaseOrdinal];
            for (int b = start; b < end; b++) {
               CompiledBucket bucket = cell.buckets[b];
               RenderTypePrepareAccess access = bucket.access;
               CompiledRenderPipeline compiled = bucket.cachedPipeline;
               if (compiled == null || bucket.cachedOitStage != oitStage) {
                  RenderPipeline pipeline = access.aeterna$resolvePipeline(oitStage);
                  if (pipeline == null) {
                     continue;
                  }
                  compiled = RenderSystem.getCompiledPipeline(pipeline);
                  bucket.cachedPipeline = compiled;
                  bucket.cachedOitStage = oitStage;
               }
               SolidDrawItem item = obtainSolidDrawItem();
               item.cell = cell;
               item.cellIndex = i;
               item.bucket = bucket;
               item.pipeline = compiled;
               item.pipelineHash = System.identityHashCode(compiled);
               SOLID_DRAW_QUEUE.add(item);
            }
         }
         SOLID_SORT.sort(SOLID_DRAW_QUEUE, SOLID_DRAW_ORDER);
         DynamicTransformBatcher.begin();
         for (int q = 0, qn = SOLID_DRAW_QUEUE.size(); q < qn; q++) {
            SolidDrawItem item = SOLID_DRAW_QUEUE.get(q);
            RegionCell cell = item.cell;
            if (item.bucket.usesDefaultDynamic
               && cell.frameDefaultBatchSlot < 0
               && (cell.frameDefaultSlice == null || cell.frameDefaultSliceFrame != frameTransformId)) {
               float tx = (float)(cell.originX - camX);
               float ty = (float)(cell.originY - camY);
               float tz = (float)(cell.originZ - camZ);
               cell.frameDefaultMatrix.set(baseMv).translate(tx, ty, tz);
               cell.frameDefaultBatchSlot = DynamicTransformBatcher.add(cell.frameDefaultMatrix);
               cell.frameDefaultSliceFrame = frameTransformId;
               cell.frameDefaultSlice = null;
            }
         }
         GpuBufferSlice[] batchedCellSlices = DynamicTransformBatcher.upload();
         for (int q = 0, qn = SOLID_DRAW_QUEUE.size(); q < qn; q++) {
            RegionCell cell = SOLID_DRAW_QUEUE.get(q).cell;
            if (cell.frameDefaultBatchSlot >= 0) {
               cell.frameDefaultSlice = batchedCellSlices[cell.frameDefaultBatchSlot];
               cell.frameDefaultBatchSlot = -1;
            }
         }
         for (int q = 0, qn = SOLID_DRAW_QUEUE.size(); q < qn; q++) {
            SolidDrawItem item = SOLID_DRAW_QUEUE.get(q);
            RegionCell cell = item.cell;
            CompiledBucket bucket = item.bucket;
            RenderTypePrepareAccess access = bucket.access;
            CompiledRenderPipeline compiledPipeline = item.pipeline;
            passState.bindPipeline(pass, compiledPipeline);
            if (!passState.bindTextures(pass, bucket.renderType, access)) {
               continue;
            }

            float tx = (float)(cell.originX - camX);
            float ty = (float)(cell.originY - camY);
            float tz = (float)(cell.originZ - camZ);
            GpuBufferSlice dynamicSlice;
            if (bucket.usesDefaultDynamic) {
               if (cell.frameDefaultSlice == null || cell.frameDefaultSliceFrame != frameTransformId) {
                  cell.frameDefaultMatrix.set(baseMv).translate(tx, ty, tz);
                  cell.frameDefaultSlice = RenderSystem.getDynamicUniforms().writeTransform(cell.frameDefaultMatrix);
                  cell.frameDefaultSliceFrame = frameTransformId;
               }
               dynamicSlice = cell.frameDefaultSlice;
            } else {
               SCRATCH_MV.set(baseMv).translate(tx, ty, tz);
               dynamicSlice = access.aeterna$writeDynamicTransforms(SCRATCH_MV);
            }
            passState.bindDynamicTransforms(pass, dynamicSlice);

            AutoStorageIndexBuffer seqIdx = RenderSystem.getSequentialBuffer(bucket.topology);
            if (!cell.drawsBySpan()) {
               passState.bindIndexBuffer(pass, seqIdx.getBuffer(bucket.totalIndexCount), seqIdx.type());
               passState.bindVertexBuffer(pass, bucket.wholeSlice != null ? bucket.wholeSlice : cell.gpuAlloc.slice(bucket.byteOffset, bucket.byteLength));
               pass.drawIndexed(bucket.totalIndexCount, 1, 0, 0, 0);
               retainedDraws++;
            } else {
               ResidentSpan[] spans = bucket.spans;
               int si = 0;
               int sn = spans.length;
               while (si < sn) {
                  if (!cell.spanDrawn(spans[si])) {
                     si++;
                     continue;
                  }
                  int runStartByte = spans[si].byteOffset;
                  int runBytes = spans[si].byteLength;
                  int runIndices = spans[si].indexCount;
                  int sj = si + 1;
                  while (sj < sn && spans[sj].byteOffset == runStartByte + runBytes && cell.spanDrawn(spans[sj])) {
                     runBytes += spans[sj].byteLength;
                     runIndices += spans[sj].indexCount;
                     sj++;
                  }
                  passState.bindIndexBuffer(pass, seqIdx.getBuffer(runIndices), seqIdx.type());
                  passState.bindVertexBuffer(pass, cell.gpuAlloc.slice(runStartByte, runBytes));
                  pass.drawIndexed(runIndices, 1, 0, 0, 0);
                  retainedDraws++;
                  si = sj;
               }
            }
         }
         SOLID_DRAW_QUEUE.clear();
         return;
      }

      for (int i = 0, n = VISIBLE_CELLS.size(); i < n; i++) {
         RegionCell cell = VISIBLE_CELLS.get(i);
         if ((cell.phaseMask & phaseBit) == 0 || !cell.hasUploadedGpu()) {
            continue;
         }
         int start = cell.phaseStart[phaseOrdinal];
         int end = cell.phaseEnd[phaseOrdinal];
         if (start >= end) {
            continue;
         }

         float tx = (float)(cell.originX - camX);
         float ty = (float)(cell.originY - camY);
         float tz = (float)(cell.originZ - camZ);
         boolean cellPartialCull = cell.drawsBySpan();
         @Nullable GpuBufferSlice cellDefaultSlice = null;

         for (int b = start; b < end; b++) {
            CompiledBucket bucket = cell.buckets[b];
            RenderTypePrepareAccess access = bucket.access;
            CompiledRenderPipeline compiledPipeline = bucket.cachedPipeline;
            if (compiledPipeline == null || bucket.cachedOitStage != oitStage) {
               RenderPipeline pipeline = access.aeterna$resolvePipeline(oitStage);
               if (pipeline == null) {
                  continue;
               }
               compiledPipeline = RenderSystem.getCompiledPipeline(pipeline);
               bucket.cachedPipeline = compiledPipeline;
               bucket.cachedOitStage = oitStage;
            }
            passState.bindPipeline(pass, compiledPipeline);

            GpuBufferSlice dynamicSlice;
            if (bucket.usesDefaultDynamic) {
               if (cellDefaultSlice == null) {
                  cell.frameDefaultMatrix.set(baseMv).translate(tx, ty, tz);
                  cellDefaultSlice = RenderSystem.getDynamicUniforms().writeTransform(cell.frameDefaultMatrix);
               }
               dynamicSlice = cellDefaultSlice;
            } else {
               SCRATCH_MV.set(baseMv).translate(tx, ty, tz);
               dynamicSlice = access.aeterna$writeDynamicTransforms(SCRATCH_MV);
            }
            passState.bindDynamicTransforms(pass, dynamicSlice);
            if (!passState.bindTextures(pass, bucket.renderType, access)) {
               continue;
            }

            AutoStorageIndexBuffer seqIdx = RenderSystem.getSequentialBuffer(bucket.topology);
            if (!cellPartialCull) {
               passState.bindIndexBuffer(pass, seqIdx.getBuffer(bucket.totalIndexCount), seqIdx.type());
               passState.bindVertexBuffer(pass, bucket.wholeSlice != null ? bucket.wholeSlice : cell.gpuAlloc.slice(bucket.byteOffset, bucket.byteLength));
               pass.drawIndexed(bucket.totalIndexCount, 1, 0, 0, 0);
               retainedDraws++;
            } else {
               ResidentSpan[] spans = bucket.spans;
               int si = 0;
               int sn = spans.length;
               while (si < sn) {
                  if (!cell.spanDrawn(spans[si])) {
                     si++;
                     continue;
                  }
                  int runStartByte = spans[si].byteOffset;
                  int runBytes = spans[si].byteLength;
                  int runIndices = spans[si].indexCount;
                  int sj = si + 1;
                  while (sj < sn && spans[sj].byteOffset == runStartByte + runBytes && cell.spanDrawn(spans[sj])) {
                     runBytes += spans[sj].byteLength;
                     runIndices += spans[sj].indexCount;
                     sj++;
                  }
                  passState.bindIndexBuffer(pass, seqIdx.getBuffer(runIndices), seqIdx.type());
                  passState.bindVertexBuffer(pass, cell.gpuAlloc.slice(runStartByte, runBytes));
                  pass.drawIndexed(runIndices, 1, 0, 0, 0);
                  retainedDraws++;
                  si = sj;
               }
            }
         }
      }
   }

   public static byte[] toRegionLocal(
      byte[] src,
      VertexFormat format,
      int vertexCount,
      double captureCamX,
      double captureCamY,
      double captureCamZ,
      int cellOriginX,
      int cellOriginY,
      int cellOriginZ
   ) {
      int posOffset = VertexReplay.positionOffset(format);
      byte[] out = src.clone();
      double sx = captureCamX - cellOriginX;
      double sy = captureCamY - cellOriginY;
      double sz = captureCamZ - cellOriginZ;
      if (sx == 0.0 && sy == 0.0 && sz == 0.0) {
         return out;
      }
      int stride = format.getVertexSize();
      var view = java.nio.ByteBuffer.wrap(out).order(java.nio.ByteOrder.nativeOrder());
      for (int i = 0; i < vertexCount; i++) {
         int p = i * stride + posOffset;
         view.putFloat(p, (float)((double)view.getFloat(p) + sx));
         view.putFloat(p + 4, (float)((double)view.getFloat(p + 4) + sy));
         view.putFloat(p + 8, (float)((double)view.getFloat(p + 8) + sz));
      }
      return out;
   }

   public static final class RegionCell {
      public final long sectionKey;
      public final int originX;
      public final int originY;
      public final int originZ;
      final List<ResidentEntry> residents = new ArrayList<>();
      final int[] phaseStart = new int[PHASE_COUNT];
      final int[] phaseEnd = new int[PHASE_COUNT];
      final int[] maxIndexByTopology = new int[PrimitiveTopology.values().length];

      public double minX;
      public double minY;
      public double minZ;
      public double maxX;
      public double maxY;
      public double maxZ;
      public boolean boundsDirty = true;
      public boolean hasNamedOrGlowing;
      public boolean dirty = true;
      public boolean frustumVisible = true;
      public boolean sodiumVisible = true;
      public int visibleFrame;
      public int anyCulledFrame = -1;
      public int buildId;
      // residents that were in the uploaded build (buildId) and left it since: their spans are dead until the next rebuild
      int removedSinceBuild;
      int phaseMask;

      GpuVertexSlabPool.@Nullable Allocation gpuAlloc;
      CompiledBucket[] buckets = new CompiledBucket[0];
      final Matrix4f frameDefaultMatrix = new Matrix4f();
      @Nullable GpuBufferSlice frameDefaultSlice;
      int frameDefaultSliceFrame;
      int frameDefaultBatchSlot = -1;

      RegionCell(long sectionKey) {
         this.sectionKey = sectionKey;
         this.originX = SectionPos.sectionToBlockCoord(SectionPos.x(sectionKey));
         this.originY = SectionPos.sectionToBlockCoord(SectionPos.y(sectionKey));
         this.originZ = SectionPos.sectionToBlockCoord(SectionPos.z(sectionKey));
      }

      public boolean hasUploadedGpu() {
         return this.gpuAlloc != null && !this.gpuAlloc.isClosed();
      }

      public List<ResidentEntry> residents() {
         return this.residents;
      }

      void addResident(ResidentEntry resident) {
         if (!this.residents.contains(resident)) {
            this.residents.add(resident);
         }
         resident.attachCell(this);
         this.boundsDirty = true;
         this.dirty = true;
      }

      void removeResident(ResidentEntry resident) {
         if (this.residents.remove(resident)) {
            // read before attachCell(null) zeroes it
            if (this.buildId != 0 && resident.uploadedBuildId() == this.buildId) {
               this.removedSinceBuild++;
            }
            resident.attachCell(null);
            this.boundsDirty = true;
            this.dirty = true;
         }
      }

      public void ensureBounds() {
         if (!this.boundsDirty) {
            return;
         }
         double x0 = Double.POSITIVE_INFINITY;
         double y0 = Double.POSITIVE_INFINITY;
         double z0 = Double.POSITIVE_INFINITY;
         double x1 = Double.NEGATIVE_INFINITY;
         double y1 = Double.NEGATIVE_INFINITY;
         double z1 = Double.NEGATIVE_INFINITY;
         boolean special = false;
         for (int i = 0, n = this.residents.size(); i < n; i++) {
            ResidentEntry r = this.residents.get(i);
            x0 = Math.min(x0, r.minX());
            y0 = Math.min(y0, r.minY());
            z0 = Math.min(z0, r.minZ());
            x1 = Math.max(x1, r.maxX());
            y1 = Math.max(y1, r.maxY());
            z1 = Math.max(z1, r.maxZ());
            if (r.hasNameTag() || r.isGlowing()) {
               special = true;
            }
         }
         this.minX = x0;
         this.minY = y0;
         this.minZ = z0;
         this.maxX = x1;
         this.maxY = y1;
         this.maxZ = z1;
         this.hasNamedOrGlowing = special;
         this.boundsDirty = false;
      }

      // per-span drawing: some resident is culled this frame, or left the build (hidden until compaction)
      boolean drawsBySpan() {
         return hideRemovedSpans && this.removedSinceBuild > 0 || this.hasAnyCulledResident();
      }

      // a span's resident is drawn from this cell: still in the uploaded build (when hiding departed ones) and not culled
      boolean spanDrawn(ResidentSpan span) {
         ResidentEntry r = span.resident();
         return (!hideRemovedSpans || this.inBuild(r)) && !r.isCulledByMods();
      }

      // the resident's geometry was baked into this cell's current build
      boolean inBuild(ResidentEntry r) {
         return this.buildId != 0 && r.uploadedBuildId() == this.buildId;
      }

      /**
       * The cell draws this resident: in the current build and the build is uploaded. The one membership test. The cell draws a
       * resident's span only while it is in the build (spanDrawn; the draw loops run only for uploaded cells), and vanilla skips a
       * retained resident only while its cell holds it (BlockEntityFilter, SpatialVisibilityCache), so a resident hidden from the
       * cell is always drawn by vanilla.
       */
      public boolean holds(ResidentEntry r) {
         return this.inBuild(r) && this.hasUploadedGpu();
      }

      boolean hasAnyCulledResident() {
         if (Aeterna.spatialCulling) {
            return this.anyCulledFrame == SpatialVisibilityCache.currentFrameId();
         }
         for (int i = 0, n = this.residents.size(); i < n; i++) {
            if (this.residents.get(i).isCulledByMods()) {
               return true;
            }
         }
         return false;
      }

      int rebuildGpu() {
         this.dirty = false;
         this.removedSinceBuild = 0;
         this.phaseMask = 0;
         Arrays.fill(this.phaseStart, 0);
         Arrays.fill(this.phaseEnd, 0);
         Arrays.fill(this.maxIndexByTopology, 0);

         Map<BucketKey, List<SpanBuild>> grouped = new java.util.LinkedHashMap<>();
         List<ResidentEntry> bakedResidents = new ArrayList<>(this.residents.size());
         for (int i = 0, n = this.residents.size(); i < n; i++) {
            ResidentEntry r = this.residents.get(i);
            if (!r.isReadyForGpu()) {
               continue;
            }
            List<RegionDrawSlice> slices = r.gpuSlices();
            if (!slices.isEmpty()) {
               bakedResidents.add(r);
            }
            for (int s = 0, sn = slices.size(); s < sn; s++) {
               RegionDrawSlice slice = slices.get(s);
               BucketKey key = new BucketKey(slice.phase(), slice.renderType(), slice.topology());
               grouped.computeIfAbsent(key, k -> new ArrayList<>()).add(new SpanBuild(r, slice));
            }
         }

         if (grouped.isEmpty()) {
            retireBuffer();
            this.buildId = 0;
            this.buckets = new CompiledBucket[0];
            return 0;
         }

         List<Map.Entry<BucketKey, List<SpanBuild>>> sorted = new ArrayList<>(grouped.entrySet());
         sorted.sort(Comparator.comparingInt(e -> e.getKey().phase.ordinal()));

         int cursor = 0;
         List<byte[]> segments = new ArrayList<>();
         List<CompiledBucket> compiled = new ArrayList<>(sorted.size());
         for (Map.Entry<BucketKey, List<SpanBuild>> entry : sorted) {
            BucketKey key = entry.getKey();
            List<SpanBuild> builds = entry.getValue();
            int pad = (16 - (cursor & 15)) & 15;
            if (pad > 0) {
               segments.add(new byte[pad]);
               cursor += pad;
            }
            int bucketOffset = cursor;
            int bucketIndices = 0;
            ResidentSpan[] spans = new ResidentSpan[builds.size()];
            for (int i = 0; i < builds.size(); i++) {
               SpanBuild sb = builds.get(i);
               byte[] data = sb.slice.localBytes();
               int len = data.length;
               int idx = key.topology.indexCount(sb.slice.vertexCount());
               segments.add(data);
               spans[i] = new ResidentSpan(sb.resident, cursor, len, idx);
               cursor += len;
               bucketIndices += idx;
            }
            int bucketLen = cursor - bucketOffset;
            compiled.add(new CompiledBucket(key.phase, key.renderType, key.topology, bucketOffset, bucketLen, bucketIndices, spans));
            this.phaseMask |= key.phase.bit();
            int topoOrd = key.topology.ordinal();
            if (bucketIndices > this.maxIndexByTopology[topoOrd]) {
               this.maxIndexByTopology[topoOrd] = bucketIndices;
            }
         }

         if (cursor <= 0) {
            retireBuffer();
            this.buildId = 0;
            this.buckets = new CompiledBucket[0];
            return 0;
         }

         GpuVertexSlabPool.Allocation nextAlloc = GpuVertexSlabPool.allocate("Aeterna Cell", cursor);
         GpuRetainedPool.uploadSegments(nextAlloc.buffer, nextAlloc.byteOffset, segments);
         retireBuffer();
         this.gpuAlloc = nextAlloc;
         int id = ++nextBuildId;
         if (id == 0) {
            id = ++nextBuildId;
         }
         this.buildId = id;
         for (int i = 0, n = bakedResidents.size(); i < n; i++) {
            bakedResidents.get(i).markUploadedBuild(id);
         }
         this.buckets = compiled.toArray(new CompiledBucket[0]);

         for (int i = 0; i < this.buckets.length; i++) {
            CompiledBucket bucket = this.buckets[i];
            bucket.wholeSlice = nextAlloc.slice(bucket.byteOffset, bucket.byteLength);
            int ord = bucket.phase.ordinal();
            if (this.phaseEnd[ord] == 0) {
               this.phaseStart[ord] = i;
            }
            this.phaseEnd[ord] = i + 1;
         }
         cellUploads++;
         return cursor;
      }

      private void retireBuffer() {
         if (this.gpuAlloc != null) {
            this.gpuAlloc.release();
            this.gpuAlloc = null;
         }
      }

      void retireAndDetach() {
         retireBuffer();
         this.removedSinceBuild = 0;
         this.buckets = new CompiledBucket[0];
         this.phaseMask = 0;
         for (int i = 0, n = this.residents.size(); i < n; i++) {
            this.residents.get(i).attachCell(null);
         }
         this.residents.clear();
      }
   }

   static final class SolidDrawItem {
      RegionCell cell;
      int cellIndex;
      CompiledBucket bucket;
      CompiledRenderPipeline pipeline;
      int pipelineHash;
   }

   record BucketKey(GpuPassPhase phase, RenderType renderType, PrimitiveTopology topology) {
   }

   record SpanBuild(ResidentEntry resident, RegionDrawSlice slice) {
   }

   record ResidentSpan(ResidentEntry resident, int byteOffset, int byteLength, int indexCount) {
   }

   static final class CompiledBucket {
      final GpuPassPhase phase;
      final RenderType renderType;
      final int renderTypeHash;
      final RenderTypePrepareAccess access;
      final boolean usesDefaultDynamic;
      final PrimitiveTopology topology;
      final int byteOffset;
      final int byteLength;
      final int totalIndexCount;
      final ResidentSpan[] spans;
      @Nullable GpuBufferSlice wholeSlice;
      @Nullable CompiledRenderPipeline cachedPipeline;
      @Nullable OitStage cachedOitStage;

      CompiledBucket(
         GpuPassPhase phase,
         RenderType renderType,
         PrimitiveTopology topology,
         int byteOffset,
         int byteLength,
         int totalIndexCount,
         ResidentSpan[] spans
      ) {
         this.phase = phase;
         this.renderType = renderType;
         this.renderTypeHash = System.identityHashCode(renderType);
         this.access = (RenderTypePrepareAccess)(Object)renderType;
         this.usesDefaultDynamic = this.access.aeterna$usesDefaultDynamicTransform();
         this.topology = topology;
         this.byteOffset = byteOffset;
         this.byteLength = byteLength;
         this.totalIndexCount = totalIndexCount;
         this.spans = spans;
      }
   }
}
