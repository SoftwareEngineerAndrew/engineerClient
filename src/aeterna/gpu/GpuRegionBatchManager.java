package io.github.aeterna.gpu;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.systems.RenderSystem.AutoStorageIndexBuffer;
import com.mojang.renderpearl.api.buffers.*;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.*;
import com.mojang.renderpearl.api.vertex.VertexFormat;
import io.github.aeterna.*;
import io.github.aeterna.culling.SpatialVisibilityCache;
import io.github.aeterna.gpu.GpuBatchUtil.*;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.util.*;
import net.minecraft.client.renderer.oit.OitStage;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.Level;
import org.joml.Matrix4f;
import org.jspecify.annotations.Nullable;

// GPU-retained 16^3 region batches keyed by SectionPos.asLong; geometry relative to cell int origin.
public final class GpuRegionBatchManager {
   private static final int MAX_CELL_BUILDS_PER_FRAME = 4, MAX_UPLOAD_BYTES_PER_FRAME = 1024 * 1024;
   private static final CompiledBucket[] EMPTY_BUCKETS = new CompiledBucket[0];
   private static final Long2ObjectOpenHashMap<RegionCell> CELLS = new Long2ObjectOpenHashMap<>(512);
   private static final List<RegionCell> ACTIVE_CELLS = new ArrayList<>(128), VISIBLE_CELLS = new ArrayList<>(128);
   private static final DrawQueue DRAW_QUEUE = new DrawQueue();
   private static final FrameTracker FRAME = new FrameTracker();
   private static final PassScope LEVEL_SCOPE = new PassScope();
   private static final Matrix4f SCRATCH_MV = new Matrix4f();
   private static final GpuBuffer[] UPLOAD_BUF_OUT = new GpuBuffer[1];

   private static int frameTransformId = 1, nextBuildId = 1;
   private static double camX, camY, camZ;
   public static long cellUploads, retainedDraws;

   private GpuRegionBatchManager() {}

   public static int activeCellCount() { return CELLS.size(); }
   public static int visibleCellCount() { return VISIBLE_CELLS.size(); }
   public static Long2ObjectOpenHashMap<RegionCell> cells() { return CELLS; }
   public static List<RegionCell> activeCells() { return ACTIVE_CELLS; }
   public static void syncLevel(@Nullable Level level) { FRAME.syncLevel(level, GpuRegionBatchManager::clearAll); }
   public static void setActiveLevelStorage(@Nullable Object storage) { LEVEL_SCOPE.setStorage(storage); }
   public static boolean isActiveLevelStorage(@Nullable Object storage) { return LEVEL_SCOPE.isStorage(storage); }
   public static boolean setPreparingLevelFrame(boolean preparing) { return LEVEL_SCOPE.setPreparing(preparing); }
   public static boolean isLevelPassActive() { return LEVEL_SCOPE.preparing; }
   public static boolean hasPhase(GpuPassPhase phase) { return FRAME.hasPhase(phase); }

   public static void clearAll() {
      for (RegionCell cell : CELLS.values()) cell.retireAndDetach();
      CELLS.clear(); ACTIVE_CELLS.clear(); VISIBLE_CELLS.clear();
      FRAME.activeLevel = null; FRAME.reset(); LEVEL_SCOPE.setStorage(null);
   }

   public static void unloadChunk(int chunkX, int chunkZ) {
      if (CELLS.isEmpty()) return;
      for (var it = CELLS.long2ObjectEntrySet().fastIterator(); it.hasNext();) {
         var entry = it.next();
         long key = entry.getLongKey();
         if (SectionPos.x(key) == chunkX && SectionPos.z(key) == chunkZ) {
            RegionCell removed = entry.getValue();
            removed.retireAndDetach(); it.remove(); ACTIVE_CELLS.remove(removed);
         }
      }
   }

   public static void registerResident(ResidentEntry resident) { getOrCreateCell(resident.sectionKey()).addResident(resident); }

   public static void unregisterResident(ResidentEntry resident, @Nullable RegionCell cell) {
      if (cell == null) return;
      cell.removeResident(resident);
      if (cell.residents.isEmpty()) { cell.retireAndDetach(); CELLS.remove(cell.sectionKey); ACTIVE_CELLS.remove(cell); }
   }

   public static RegionCell getOrCreateCell(long sectionKey) {
      RegionCell cell = CELLS.get(sectionKey);
      if (cell == null) { cell = new RegionCell(sectionKey); CELLS.put(sectionKey, cell); ACTIVE_CELLS.add(cell); }
      return cell;
   }

   public static void beginFrame(double cameraX, double cameraY, double cameraZ) {
      camX = cameraX; camY = cameraY; camZ = cameraZ;
      frameTransformId++; GpuRetainedPool.nextTextureFrame();
      VISIBLE_CELLS.clear(); FRAME.reset(); GpuRetainedPool.pollRetired();
   }

   public static void markCellVisible(RegionCell cell) { if (cell.gpuBuffer != null || cell.dirty) VISIBLE_CELLS.add(cell); }

   public static void prepareFrame() {
      if (!FRAME.beginPrepare(!VISIBLE_CELLS.isEmpty())) return;
      int builds = 0, uploadedBytes = 0;
      for (int i = 0, n = VISIBLE_CELLS.size(); i < n; i++) {
         RegionCell cell = VISIBLE_CELLS.get(i);
         if (cell.dirty && builds < MAX_CELL_BUILDS_PER_FRAME && uploadedBytes < MAX_UPLOAD_BYTES_PER_FRAME) {
            uploadedBytes += cell.rebuildGpu(); builds++;
         }
         if (cell.gpuBuffer != null) {
            FRAME.phaseMask |= cell.phaseMask;
            for (CompiledBucket bucket : cell.buckets) GpuTextures.resolve(bucket.access);
            GpuBatchUtil.mergeMaxIndex(FRAME.maxIndex, cell.maxIndexByTopology);
         }
      }
      GpuBatchUtil.requestSequentialIndices(FRAME.maxIndex, true);
   }

   public static void executePhase(GpuPassPhase phase, @Nullable OitStage oitStage, RenderPass pass, GpuPassState passState) {
      if (!FRAME.canExecute(phase)) return;
      int phaseOrd = phase.ordinal(), phaseBit = phase.bit();
      DRAW_QUEUE.reset();
      for (int i = 0, n = VISIBLE_CELLS.size(); i < n; i++) {
         RegionCell cell = VISIBLE_CELLS.get(i);
         if ((cell.phaseMask & phaseBit) == 0 || !cell.hasUploadedGpu()) continue;
         for (int b = cell.phaseStart[phaseOrd], end = cell.phaseEnd[phaseOrd]; b < end; b++) {
            CompiledBucket bucket = cell.buckets[b];
            CompiledRenderPipeline compiled = bucket.resolvePipeline(oitStage);
            if (compiled != null) DRAW_QUEUE.add(cell, bucket, compiled, i, 0);
         }
      }
      if (DRAW_QUEUE.items.isEmpty()) return;
      if (phase != GpuPassPhase.TRANSLUCENT) DRAW_QUEUE.sort(false);

      Matrix4f baseMv = RenderSystem.getModelViewStack();
      int sliceKey = (frameTransformId << 3) | phaseOrd;
      for (int q = 0, qn = DRAW_QUEUE.items.size(); q < qn; q++) {
         DrawEntry e = DRAW_QUEUE.items.get(q);
         drawBucket(pass, passState, baseMv, (RegionCell)e.owner, (CompiledBucket)e.binding, e.pipeline, sliceKey);
      }
      DRAW_QUEUE.reset();
   }

   private static void drawBucket(
      RenderPass pass, GpuPassState passState, Matrix4f baseMv, RegionCell cell, CompiledBucket bucket, CompiledRenderPipeline pipeline, int sliceKey
   ) {
      passState.bindPipeline(pass, pipeline);
      if (!passState.bindTextures(pass, bucket.renderType, bucket.access)) return;
      float tx = (float)(cell.originX - camX), ty = (float)(cell.originY - camY), tz = (float)(cell.originZ - camZ);
      GpuBufferSlice dynamicSlice;
      if (!bucket.usesDefaultDynamic) {
         SCRATCH_MV.set(baseMv).translate(tx, ty, tz);
         dynamicSlice = bucket.writeDynamic(SCRATCH_MV);
      } else {
         if (cell.frameDefaultSlice == null || cell.frameDefaultSliceKey != sliceKey) {
            cell.frameDefaultMatrix.set(baseMv).translate(tx, ty, tz);
            cell.frameDefaultSlice = RenderSystem.getDynamicUniforms().writeTransform(cell.frameDefaultMatrix);
            cell.frameDefaultSliceKey = sliceKey;
         }
         dynamicSlice = cell.frameDefaultSlice;
      }
      passState.bindDynamicTransforms(pass, dynamicSlice);

      AutoStorageIndexBuffer seqIdx = RenderSystem.getSequentialBuffer(bucket.topology);
      if (!cell.hasAnyCulledResident()) {
         GpuBufferSlice vSlice = bucket.wholeSlice != null ? bucket.wholeSlice : cell.gpuBuffer.slice(bucket.byteOffset, bucket.byteLength);
         GpuBatchUtil.drawIndexed(pass, passState, seqIdx, bucket.indexCount, vSlice, 0);
         retainedDraws++; return;
      }
      ResidentSpan[] spans = bucket.spans;
      for (int si = 0, sn = spans.length; si < sn;) {
         if (spans[si].resident.isCulledByMods()) { si++; continue; }
         int runStart = spans[si].byteOffset, runBytes = spans[si].byteLength, runIndices = spans[si].indexCount, sj = si + 1;
         while (sj < sn && !spans[sj].resident.isCulledByMods() && spans[sj].byteOffset == runStart + runBytes) {
            runBytes += spans[sj].byteLength; runIndices += spans[sj].indexCount; sj++;
         }
         GpuBatchUtil.drawIndexed(pass, passState, seqIdx, runIndices, cell.gpuBuffer.slice(runStart, runBytes), 0);
         retainedDraws++; si = sj;
      }
   }

   public static byte[] toRegionLocal(
      byte[] src, VertexFormat format, int vertexCount, double captureCamX, double captureCamY, double captureCamZ, int ox, int oy, int oz
   ) {
      return GpuBatchUtil.shiftPositions(src, src.length, format.getVertexSize(), VertexReplay.positionOffset(format),
         vertexCount, captureCamX - ox, captureCamY - oy, captureCamZ - oz);
   }

   public static final class RegionCell {
      public final long sectionKey;
      public final int originX, originY, originZ;
      final List<ResidentEntry> residents = new ArrayList<>();
      final int[] phaseStart = new int[GpuBatchUtil.PHASE_COUNT], phaseEnd = new int[GpuBatchUtil.PHASE_COUNT];
      final int[] maxIndexByTopology = new int[GpuBatchUtil.TOPOLOGY_COUNT];

      public double minX, minY, minZ, maxX, maxY, maxZ;
      public boolean boundsDirty = true, hasNamedOrGlowing, dirty = true, frustumVisible = true, sodiumVisible = true;
      public int visibleFrame, anyCulledFrame = -1, buildId;
      int phaseMask, frameDefaultSliceKey;

      @Nullable GpuBuffer gpuBuffer;
      CompiledBucket[] buckets = EMPTY_BUCKETS;
      final Matrix4f frameDefaultMatrix = new Matrix4f();
      @Nullable GpuBufferSlice frameDefaultSlice;

      RegionCell(long sectionKey) {
         this.sectionKey = sectionKey;
         this.originX = SectionPos.sectionToBlockCoord(SectionPos.x(sectionKey));
         this.originY = SectionPos.sectionToBlockCoord(SectionPos.y(sectionKey));
         this.originZ = SectionPos.sectionToBlockCoord(SectionPos.z(sectionKey));
      }

      public boolean hasUploadedGpu() { return this.gpuBuffer != null && !this.gpuBuffer.isClosed(); }
      public List<ResidentEntry> residents() { return this.residents; }

      void addResident(ResidentEntry resident) {
         if (!this.residents.contains(resident)) this.residents.add(resident);
         resident.attachCell(this); this.boundsDirty = this.dirty = true;
      }

      void removeResident(ResidentEntry resident) {
         if (this.residents.remove(resident)) { resident.attachCell(null); this.boundsDirty = this.dirty = true; }
      }

      public void ensureBounds() {
         if (!this.boundsDirty) return;
         double x0 = Double.POSITIVE_INFINITY, y0 = Double.POSITIVE_INFINITY, z0 = Double.POSITIVE_INFINITY;
         double x1 = Double.NEGATIVE_INFINITY, y1 = Double.NEGATIVE_INFINITY, z1 = Double.NEGATIVE_INFINITY;
         boolean special = false;
         for (int i = 0, n = this.residents.size(); i < n; i++) {
            ResidentEntry r = this.residents.get(i);
            x0 = Math.min(x0, r.minX()); y0 = Math.min(y0, r.minY()); z0 = Math.min(z0, r.minZ());
            x1 = Math.max(x1, r.maxX()); y1 = Math.max(y1, r.maxY()); z1 = Math.max(z1, r.maxZ());
            special |= r.hasNameTag() || r.isGlowing();
         }
         this.minX = x0; this.minY = y0; this.minZ = z0; this.maxX = x1; this.maxY = y1; this.maxZ = z1;
         this.hasNamedOrGlowing = special; this.boundsDirty = false;
      }

      boolean hasAnyCulledResident() {
         if (Aeterna.spatialCulling) return this.anyCulledFrame == SpatialVisibilityCache.currentFrameId();
         for (int i = 0, n = this.residents.size(); i < n; i++) if (this.residents.get(i).isCulledByMods()) return true;
         return false;
      }

      int rebuildGpu() {
         this.dirty = false; this.phaseMask = 0;
         Arrays.fill(this.phaseStart, 0); Arrays.fill(this.phaseEnd, 0); Arrays.fill(this.maxIndexByTopology, 0);
         Map<BucketKey, List<SpanBuild>> grouped = new LinkedHashMap<>();
         List<ResidentEntry> baked = new ArrayList<>(this.residents.size());
         for (int i = 0, n = this.residents.size(); i < n; i++) {
            ResidentEntry r = this.residents.get(i);
            if (!r.isReadyForGpu()) continue;
            List<RegionDrawSlice> slices = r.gpuSlices();
            if (!slices.isEmpty()) baked.add(r);
            for (int s = 0, sn = slices.size(); s < sn; s++) {
               RegionDrawSlice sl = slices.get(s);
               grouped.computeIfAbsent(new BucketKey(sl.phase(), sl.renderType(), sl.topology()), k -> new ArrayList<>()).add(new SpanBuild(r, sl));
            }
         }
         if (grouped.isEmpty()) return clearGpu();

         List<Map.Entry<BucketKey, List<SpanBuild>>> sorted = new ArrayList<>(grouped.entrySet());
         sorted.sort(Comparator.comparingInt(e -> e.getKey().phase.ordinal()));
         int cursor = 0;
         List<byte[]> segments = new ArrayList<>();
         CompiledBucket[] built = new CompiledBucket[sorted.size()];
         for (int b = 0; b < sorted.size(); b++) {
            BucketKey key = sorted.get(b).getKey();
            List<SpanBuild> builds = sorted.get(b).getValue();
            cursor = GpuBatchUtil.alignSegment(segments, cursor);
            int bucketOffset = cursor, bucketIndices = 0;
            ResidentSpan[] spans = new ResidentSpan[builds.size()];
            for (int i = 0, n = builds.size(); i < n; i++) {
               SpanBuild sb = builds.get(i);
               byte[] data = sb.slice.localBytes();
               int idx = key.topology.indexCount(sb.slice.vertexCount());
               segments.add(data);
               spans[i] = new ResidentSpan(sb.resident, cursor, data.length, idx);
               cursor += data.length; bucketIndices += idx;
            }
            built[b] = new CompiledBucket(key.phase, key.renderType, key.topology, bucketOffset, cursor - bucketOffset, bucketIndices, spans);
         }
         if (cursor <= 0) return clearGpu();

         this.phaseMask = GpuBatchUtil.uploadAndBindSlices("Aeterna Cell " + this.sectionKey, cursor, segments,
            built, this.phaseStart, this.phaseEnd, this.maxIndexByTopology, UPLOAD_BUF_OUT);
         retireBuffer();
         this.gpuBuffer = UPLOAD_BUF_OUT[0]; UPLOAD_BUF_OUT[0] = null;
         int id = ++nextBuildId;
         this.buildId = id == 0 ? ++nextBuildId : id;
         for (int i = 0, n = baked.size(); i < n; i++) baked.get(i).markUploadedBuild(this.buildId);
         this.buckets = built; cellUploads++;
         return cursor;
      }

      private int clearGpu() { retireBuffer(); this.buildId = 0; this.buckets = EMPTY_BUCKETS; return 0; }
      private void retireBuffer() { if (this.gpuBuffer != null) { GpuRetainedPool.retire(this.gpuBuffer); this.gpuBuffer = null; } }

      void retireAndDetach() {
         retireBuffer(); this.buckets = EMPTY_BUCKETS; this.phaseMask = 0;
         for (int i = 0, n = this.residents.size(); i < n; i++) this.residents.get(i).attachCell(null);
         this.residents.clear();
      }
   }

   record BucketKey(GpuPassPhase phase, RenderType renderType, PrimitiveTopology topology) {}
   record SpanBuild(ResidentEntry resident, RegionDrawSlice slice) {}
   record ResidentSpan(ResidentEntry resident, int byteOffset, int byteLength, int indexCount) {}

   static final class CompiledBucket extends SlicedBinding {
      final ResidentSpan[] spans;
      CompiledBucket(GpuPassPhase phase, RenderType renderType, PrimitiveTopology topology, int byteOffset, int byteLength, int totalIndexCount, ResidentSpan[] spans) {
         super(phase, renderType, topology, byteOffset, byteLength, totalIndexCount);
         this.spans = spans;
      }
   }
}
