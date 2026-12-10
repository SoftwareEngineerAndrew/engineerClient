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
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import net.minecraft.client.renderer.oit.OitStage;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.world.level.Level;
import org.joml.Matrix3fc;
import org.joml.Matrix4f;
import org.jspecify.annotations.Nullable;

// Static nametags/holograms: quads in capture-anchor-local space uploaded once via GpuRetainedPool; drawn per frame in PreparedFrame
// w/ per-hologram billboard DynamicTransforms (replaces per-frame VertexReplay.replayTransformed + staging uploads).
public final class HologramGpuBatchManager {
   private static final int SLAB_CAPACITY = 262144;
   private static final List<HologramMesh> ALL_MESHES = new ArrayList<>(256);
   private static final List<VertexSlab> ALL_SLABS = new ArrayList<>(16);
   private static final Int2ObjectOpenHashMap<VertexSlab> ACTIVE_SLABS_BY_STRIDE = new Int2ObjectOpenHashMap<>();
   private static final List<DrawItem> FRAME_DRAWS = new ArrayList<>(128);
   private static final List<DrawItem> POOL_ITEMS = new ArrayList<>(128);
   private static final List<SliceDrawItem> PASS_QUEUE = new ArrayList<>(256);
   // allocation-free stable sorts (ArrayList.sort's TimSort allocates a merge buffer per call of 32+ elements)
   private static final StableSort FRAME_SORT = new StableSort();
   private static final StableSort PASS_SORT = new StableSort();
   private static final List<SliceDrawItem> SLICE_POOL = new ArrayList<>(256);
   private static final int[] MAX_INDEX_BY_TOPOLOGY = new int[PrimitiveTopology.values().length];
   private static final Matrix4f SCRATCH_MV = new Matrix4f();
   private static final Matrix4f SCRATCH_DELTA_4 = new Matrix4f();

   private static final Comparator<DrawItem> BACK_TO_FRONT = (a, b) -> Double.compare(b.distSq, a.distSq);
   private static final Comparator<SliceDrawItem> SLICE_DRAW_ORDER = (a, b) ->
      compareSliceOrder(a.pipelineHash, a.renderTypeHash, a.slabHash, a.drawOrder, b.pipelineHash, b.renderTypeHash, b.slabHash, b.drawOrder);

   private static @Nullable Level activeLevel;
   private static int framePhaseMask;
   private static boolean preparedThisFrame;
   private static int activePoolIndex;
   private static int activeSlicePoolIndex;

   public static long meshUploads;
   public static long hologramDraws;
   // A/B (World Overlays > "See-Through Labels Pass"): text without a depth test (DisplayMode.SEE_THROUGH: labels / name tags
   // through walls) is drawn where vanilla draws it, the see-through pass. Off = old routing (TRANSLUCENT/OIT by OIT set), where a
   // depth-less text type without an OIT set lands in TRANSLUCENT, which never runs with improved transparency.
   public static volatile boolean seeThroughPhase = true;
   public static long seeThroughSlices;

   private HologramGpuBatchManager() {
   }

   public static void syncLevel(@Nullable Level level) {
      if (level != activeLevel) {
         clearAll();
         activeLevel = level;
      }
   }

   // The retained name tag engine draws in the same passes (and the same backgrounds-first / grouped order), so it rides on
   // this manager's lifecycle and pass hooks instead of adding its own to every PreparedFrame mixin.
   public static void clearAll() {
      RetainedTextEngine.clearAll();
      for (int i = 0, n = ALL_MESHES.size(); i < n; i++) {
         ALL_MESHES.get(i).retired = true;
      }
      ALL_MESHES.clear();
      for (int i = 0, n = ALL_SLABS.size(); i < n; i++) {
         ALL_SLABS.get(i).retireNow();
      }
      ALL_SLABS.clear();
      ACTIVE_SLABS_BY_STRIDE.clear();
      FRAME_DRAWS.clear();
      PASS_QUEUE.clear();
      POOL_ITEMS.clear();
      SLICE_POOL.clear();
      activePoolIndex = 0;
      activeSlicePoolIndex = 0;
      activeLevel = null;
      framePhaseMask = 0;
      preparedThisFrame = false;
   }

   public static void beginFrame() {
      RetainedTextEngine.beginFrame();
      FRAME_DRAWS.clear();
      PASS_QUEUE.clear();
      activePoolIndex = 0;
      activeSlicePoolIndex = 0;
      framePhaseMask = 0;
      preparedThisFrame = false;
      Arrays.fill(MAX_INDEX_BY_TOPOLOGY, 0);
   }

   public static void resetStats() {
      meshUploads = 0L;
      hologramDraws = 0L;
   }

   public static int activeMeshCount() {
      return ALL_MESHES.size();
   }

   public static int activeSlabCount() {
      return ALL_SLABS.size();
   }

   public static int compareSliceOrder(
      int pipeA, int rtA, int slabA, int orderA, int pipeB, int rtB, int slabB, int orderB
   ) {
      int c = Integer.compare(pipeA, pipeB);
      if (c != 0) {
         return c;
      }
      c = Integer.compare(rtA, rtB);
      if (c != 0) {
         return c;
      }
      c = Integer.compare(slabA, slabB);
      return c != 0 ? c : Integer.compare(orderA, orderB);
   }

   private static @Nullable VertexSlab allocateSlab(int stride, int byteLen) {
      if (stride <= 0 || byteLen > SLAB_CAPACITY) {
         return null;
      }
      VertexSlab current = ACTIVE_SLABS_BY_STRIDE.get(stride);
      if (current != null && !current.retired && !current.buffer.isClosed() && current.usedBytes + byteLen <= SLAB_CAPACITY) {
         return current;
      }
      GpuBuffer buffer = GpuRetainedPool.createVertexBuffer("AeternaHologramSlab", SLAB_CAPACITY);
      VertexSlab fresh = new VertexSlab(buffer, buffer.slice(), stride);
      ALL_SLABS.add(fresh);
      ACTIVE_SLABS_BY_STRIDE.put(stride, fresh);
      return fresh;
   }

   public static @Nullable HologramMesh uploadMesh(
      List<PartSource> parts, float anchorX, float anchorY, float anchorZ, boolean useOit
   ) {
      List<MeshSlice> slices = new ArrayList<>(parts.size());
      List<byte[]> payloads = new ArrayList<>(parts.size());

      for (int i = 0, n = parts.size(); i < n; i++) {
         PartSource part = parts.get(i);
         if (part.vertexCount() <= 0 || part.positionOffset() < 0) {
            continue;
         }
         PrimitiveTopology topology = part.renderType().primitiveTopology();
         if (topology != PrimitiveTopology.QUADS) {
            return null;
         }
         GpuPassPhase phase;
         if (seeThroughPhase && part.renderType().pipeline().getDepthStencilState() == null) {
            phase = GpuPassPhase.SEE_THROUGH;
            seeThroughSlices++;
         } else {
            phase = useOit && ((RenderTypePrepareAccess)(Object)part.renderType()).aeterna$hasOit() ? GpuPassPhase.OIT : GpuPassPhase.TRANSLUCENT;
         }

         int stride = part.format().getVertexSize();
         int byteLen = part.vertexCount() * stride;
         byte[] local = toAnchorLocal(part.data(), stride, part.positionOffset(), part.vertexCount(), anchorX, anchorY, anchorZ);
         int indexCount = topology.indexCount(part.vertexCount());
         slices.add(new MeshSlice(part.renderType(), phase, topology, stride, byteLen, indexCount));
         payloads.add(local);
      }

      if (slices.isEmpty()) {
         return null;
      }

      MeshSlice[] sliceArray = slices.toArray(MeshSlice[]::new);
      for (int i = 0; i < sliceArray.length; i++) {
         MeshSlice s = sliceArray[i];
         byte[] local = payloads.get(i);
         VertexSlab slab = allocateSlab(s.stride, s.byteLength);
         if (slab != null) {
            int byteOffset = slab.usedBytes;
            slab.usedBytes += s.byteLength;
            slab.liveSlices++;
            s.slab = slab;
            s.baseVertex = byteOffset / s.stride;
            s.vertexSlice = slab.fullSlice;
            GpuRetainedPool.uploadBytes(slab.buffer, byteOffset, local);
         } else {
            GpuBuffer dedicated = GpuRetainedPool.createVertexBuffer("AeternaHologram", s.byteLength);
            s.dedicatedBuffer = dedicated;
            s.baseVertex = 0;
            s.vertexSlice = dedicated.slice(0L, s.byteLength);
            GpuRetainedPool.uploadBytes(dedicated, 0L, local);
         }
      }
      meshUploads++;

      HologramMesh mesh = new HologramMesh(sliceArray);
      ALL_MESHES.add(mesh);
      return mesh;
   }

   public static void retireMesh(@Nullable HologramMesh mesh) {
      if (mesh != null && !mesh.retired) {
         mesh.retire();
         ALL_MESHES.remove(mesh);
      }
   }

   public static void queueDraw(
      HologramMesh mesh, float targetX, float targetY, float targetZ, @Nullable Matrix3fc delta
   ) {
      if (mesh.isRetired()) {
         return;
      }
      DrawItem item = obtainItem();
      item.mesh = mesh;
      item.frameDefaultSlice = null;
      item.tx = targetX;
      item.ty = targetY;
      item.tz = targetZ;
      item.distSq = (double)targetX * targetX + (double)targetY * targetY + (double)targetZ * targetZ;
      if (delta != null) {
         item.hasDelta = true;
         item.m00 = delta.m00();
         item.m01 = delta.m01();
         item.m02 = delta.m02();
         item.m10 = delta.m10();
         item.m11 = delta.m11();
         item.m12 = delta.m12();
         item.m20 = delta.m20();
         item.m21 = delta.m21();
         item.m22 = delta.m22();
      } else {
         item.hasDelta = false;
      }
      FRAME_DRAWS.add(item);

      MeshSlice[] slices = mesh.slices;
      for (int i = 0; i < slices.length; i++) {
         MeshSlice s = slices[i];
         framePhaseMask |= s.phase.bit();
         int topoOrd = s.topology.ordinal();
         if (s.indexCount > MAX_INDEX_BY_TOPOLOGY[topoOrd]) {
            MAX_INDEX_BY_TOPOLOGY[topoOrd] = s.indexCount;
         }
      }
   }

   public static void prepareFrame() {
      RetainedTextEngine.prepareFrame();
      if (preparedThisFrame || !Aeterna.enabled || FRAME_DRAWS.isEmpty()) {
         return;
      }
      preparedThisFrame = true;
      PrimitiveTopology[] topologies = PrimitiveTopology.values();
      for (int i = 0; i < topologies.length; i++) {
         int maxIdx = MAX_INDEX_BY_TOPOLOGY[i];
         if (maxIdx > 0) {
            AutoStorageIndexBuffer seqIdx = RenderSystem.getSequentialBuffer(topologies[i]);
            seqIdx.requestIndexCount(maxIdx);
            seqIdx.resizeToRequestedIndexCount();
         }
      }
      FRAME_SORT.sort(FRAME_DRAWS, BACK_TO_FRONT);
      for (int i = 0, n = FRAME_DRAWS.size(); i < n; i++) {
         for (MeshSlice slice : FRAME_DRAWS.get(i).mesh.slices) {
            GpuTextures.resolve(slice.access);
         }
      }
   }

   public static boolean hasPhase(GpuPassPhase phase) {
      return (framePhaseMask & phase.bit()) != 0 || RetainedTextEngine.hasPhase(phase);
   }

   public static void executePhase(GpuPassPhase phase, @Nullable OitStage oitStage, RenderPass pass, GpuPassState passState) {
      RetainedTextEngine.executePhase(phase, oitStage, pass, passState);
      if ((framePhaseMask & phase.bit()) == 0) {
         return;
      }
      if (!Aeterna.enabled || !hasPhase(phase) || FRAME_DRAWS.isEmpty()) {
         return;
      }
      if (!preparedThisFrame) {
         return;
      }

      Matrix4f baseMv = RenderSystem.getModelViewStack();

      // Vanilla TextFeatureRenderer order: all backgrounds (slice 0 if >1 slice), then glyphs (1..N). Group by
      // (pipeline, renderType, slab) to cut binds; back-to-front drawOrder kept within group.
      flushGroupedPass(phase, oitStage, pass, passState, baseMv, true);
      flushGroupedPass(phase, oitStage, pass, passState, baseMv, false);
   }

   private static void flushGroupedPass(
      GpuPassPhase phase,
      @Nullable OitStage oitStage,
      RenderPass pass,
      GpuPassState passState,
      Matrix4f baseMv,
      boolean backgroundsOnly
   ) {
      PASS_QUEUE.clear();
      activeSlicePoolIndex = 0;
      for (int i = 0, n = FRAME_DRAWS.size(); i < n; i++) {
         DrawItem item = FRAME_DRAWS.get(i);
         HologramMesh mesh = item.mesh;
         if (mesh.isRetired()) {
            continue;
         }
         MeshSlice[] slices = mesh.slices;
         if (backgroundsOnly) {
            if (slices.length <= 1) {
               continue;
            }
            enqueueSlice(item, slices[0], phase, oitStage, i);
         } else {
            int startSlice = slices.length > 1 ? 1 : 0;
            for (int s = startSlice; s < slices.length; s++) {
               enqueueSlice(item, slices[s], phase, oitStage, i);
            }
         }
      }
      int count = PASS_QUEUE.size();
      if (count == 0) {
         return;
      }
      PASS_SORT.sort(PASS_QUEUE, SLICE_DRAW_ORDER);
      for (int i = 0; i < count; i++) {
         SliceDrawItem entry = PASS_QUEUE.get(i);
         drawSlice(entry.item, entry.slice, entry.pipeline, baseMv, pass, passState);
      }
   }

   private static void enqueueSlice(
      DrawItem item, MeshSlice slice, GpuPassPhase phase, @Nullable OitStage oitStage, int drawOrder
   ) {
      if (slice.phase != phase) {
         return;
      }
      CompiledRenderPipeline compiled = slice.cachedPipeline;
      if (compiled == null || slice.cachedOitStage != oitStage) {
         RenderPipeline pipeline = slice.access.aeterna$resolvePipeline(oitStage);
         if (pipeline == null) {
            return;
         }
         compiled = RenderSystem.getCompiledPipeline(pipeline);
         slice.cachedPipeline = compiled;
         slice.cachedOitStage = oitStage;
      }
      SliceDrawItem entry = obtainSliceDrawItem();
      entry.item = item;
      entry.slice = slice;
      entry.pipeline = compiled;
      entry.pipelineHash = System.identityHashCode(compiled);
      entry.renderTypeHash = System.identityHashCode(slice.renderType);
      entry.slabHash = System.identityHashCode(slice.vertexSlice);
      entry.drawOrder = drawOrder;
      PASS_QUEUE.add(entry);
   }

   private static void drawSlice(
      DrawItem item,
      MeshSlice slice,
      CompiledRenderPipeline compiled,
      Matrix4f baseMv,
      RenderPass pass,
      GpuPassState passState
   ) {
      RenderTypePrepareAccess access = slice.access;
      passState.bindPipeline(pass, compiled);
      if (!passState.bindTextures(pass, slice.renderType, access)) {
         return;
      }

      GpuBufferSlice dynamicSlice;
      if (slice.usesDefaultDynamic) {
         if (item.frameDefaultSlice == null) {
            applyBillboardTransform(item.mvCopy, baseMv, item);
            item.frameDefaultSlice = RenderSystem.getDynamicUniforms().writeTransform(item.mvCopy);
         }
         dynamicSlice = item.frameDefaultSlice;
      } else {
         applyBillboardTransform(SCRATCH_MV, baseMv, item);
         dynamicSlice = access.aeterna$writeDynamicTransforms(SCRATCH_MV);
      }
      passState.bindDynamicTransforms(pass, dynamicSlice);

      AutoStorageIndexBuffer seqIdx = RenderSystem.getSequentialBuffer(slice.topology);
      passState.bindIndexBuffer(pass, seqIdx.getBuffer(slice.indexCount), seqIdx.type());
      passState.bindVertexBuffer(pass, slice.vertexSlice);
      pass.drawIndexed(slice.indexCount, 1, 0, slice.baseVertex, 0);
      hologramDraws++;
   }

   private static void applyBillboardTransform(Matrix4f dst, Matrix4f baseMv, DrawItem item) {
      dst.set(baseMv).translate(item.tx, item.ty, item.tz);
      if (item.hasDelta) {
         SCRATCH_DELTA_4.set(
            item.m00, item.m01, item.m02, 0.0F,
            item.m10, item.m11, item.m12, 0.0F,
            item.m20, item.m21, item.m22, 0.0F,
            0.0F, 0.0F, 0.0F, 1.0F
         );
         dst.mul(SCRATCH_DELTA_4);
      }
   }

   public static byte[] toAnchorLocal(
      byte[] src, int stride, int posOffset, int vertexCount, float anchorX, float anchorY, float anchorZ
   ) {
      int totalBytes = vertexCount * stride;
      byte[] dst = new byte[totalBytes];
      System.arraycopy(src, 0, dst, 0, totalBytes);
      ByteBuffer out = ByteBuffer.wrap(dst).order(ByteOrder.nativeOrder());
      for (int i = 0; i < vertexCount; i++) {
         int off = i * stride + posOffset;
         out.putFloat(off, out.getFloat(off) - anchorX);
         out.putFloat(off + 4, out.getFloat(off + 4) - anchorY);
         out.putFloat(off + 8, out.getFloat(off + 8) - anchorZ);
      }
      return dst;
   }

   private static DrawItem obtainItem() {
      if (activePoolIndex < POOL_ITEMS.size()) {
         DrawItem item = POOL_ITEMS.get(activePoolIndex++);
         item.frameDefaultSlice = null;
         return item;
      }
      DrawItem item = new DrawItem();
      POOL_ITEMS.add(item);
      activePoolIndex++;
      return item;
   }

   private static SliceDrawItem obtainSliceDrawItem() {
      if (activeSlicePoolIndex < SLICE_POOL.size()) {
         return SLICE_POOL.get(activeSlicePoolIndex++);
      }
      SliceDrawItem item = new SliceDrawItem();
      SLICE_POOL.add(item);
      activeSlicePoolIndex++;
      return item;
   }

   public record PartSource(
      RenderType renderType, VertexFormat format, int positionOffset, int vertexCount, byte[] data
   ) {
   }

   private static final class VertexSlab {
      final GpuBuffer buffer;
      final GpuBufferSlice fullSlice;
      final int stride;
      int usedBytes;
      int liveSlices;
      boolean retired;

      VertexSlab(GpuBuffer buffer, GpuBufferSlice fullSlice, int stride) {
         this.buffer = buffer;
         this.fullSlice = fullSlice;
         this.stride = stride;
      }

      void releaseSlice() {
         this.liveSlices--;
         if (this.liveSlices <= 0 && ACTIVE_SLABS_BY_STRIDE.get(this.stride) != this) {
            retireNow();
            ALL_SLABS.remove(this);
         }
      }

      void retireNow() {
         if (!this.retired) {
            this.retired = true;
            GpuRetainedPool.retire(this.buffer);
         }
      }
   }

   private static final class MeshSlice {
      final RenderType renderType;
      final RenderTypePrepareAccess access;
      final boolean usesDefaultDynamic;
      final GpuPassPhase phase;
      final PrimitiveTopology topology;
      final int stride;
      final int byteLength;
      final int indexCount;
      @Nullable VertexSlab slab;
      @Nullable GpuBuffer dedicatedBuffer;
      GpuBufferSlice vertexSlice;
      int baseVertex;
      @Nullable CompiledRenderPipeline cachedPipeline;
      @Nullable OitStage cachedOitStage;

      MeshSlice(
         RenderType renderType,
         GpuPassPhase phase,
         PrimitiveTopology topology,
         int stride,
         int byteLength,
         int indexCount
      ) {
         this.renderType = renderType;
         this.access = (RenderTypePrepareAccess)(Object)renderType;
         this.usesDefaultDynamic = this.access.aeterna$usesDefaultDynamicTransform();
         this.phase = phase;
         this.topology = topology;
         this.stride = stride;
         this.byteLength = byteLength;
         this.indexCount = indexCount;
      }
   }

   public static final class HologramMesh {
      final MeshSlice[] slices;
      boolean retired;

      HologramMesh(MeshSlice[] slices) {
         this.slices = slices;
      }

      public boolean isRetired() {
         if (this.retired) {
            return true;
         }
         for (int i = 0; i < this.slices.length; i++) {
            MeshSlice s = this.slices[i];
            if (s.slab != null && (s.slab.retired || s.slab.buffer.isClosed())) {
               return true;
            }
            if (s.dedicatedBuffer != null && s.dedicatedBuffer.isClosed()) {
               return true;
            }
         }
         return false;
      }

      void retire() {
         if (!this.retired) {
            this.retired = true;
            for (int i = 0; i < this.slices.length; i++) {
               MeshSlice s = this.slices[i];
               if (s.slab != null) {
                  s.slab.releaseSlice();
                  s.slab = null;
               }
               if (s.dedicatedBuffer != null) {
                  GpuRetainedPool.retire(s.dedicatedBuffer);
                  s.dedicatedBuffer = null;
               }
            }
         }
      }
   }

   private static final class SliceDrawItem {
      DrawItem item;
      MeshSlice slice;
      CompiledRenderPipeline pipeline;
      int pipelineHash;
      int renderTypeHash;
      int slabHash;
      int drawOrder;
   }

   private static final class DrawItem {
      HologramMesh mesh;
      final Matrix4f mvCopy = new Matrix4f();
      @Nullable GpuBufferSlice frameDefaultSlice;
      float tx;
      float ty;
      float tz;
      double distSq;
      boolean hasDelta;
      float m00, m01, m02;
      float m10, m11, m12;
      float m20, m21, m22;
   }
}
