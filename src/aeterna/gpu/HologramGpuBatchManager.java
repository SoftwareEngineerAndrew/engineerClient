package io.github.aeterna.gpu;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.*;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.*;
import com.mojang.renderpearl.api.vertex.VertexFormat;
import io.github.aeterna.gpu.GpuBatchUtil.*;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import java.util.*;
import net.minecraft.client.renderer.oit.OitStage;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.world.level.Level;
import org.joml.*;
import org.jspecify.annotations.Nullable;

// Static nametags/holograms: quads in anchor-local space uploaded once; drawn per frame w/ billboard DynamicTransforms.
public final class HologramGpuBatchManager {
   private static final int SLAB_CAPACITY = 262144;
   private static final List<HologramMesh> ALL_MESHES = new ArrayList<>(256);
   private static final List<VertexSlab> ALL_SLABS = new ArrayList<>(16);
   private static final Int2ObjectOpenHashMap<VertexSlab> ACTIVE_SLABS_BY_STRIDE = new Int2ObjectOpenHashMap<>();
   private static final List<DrawItem> FRAME_DRAWS = new ArrayList<>(128), POOL_ITEMS = new ArrayList<>(128);
   private static final DrawQueue PASS_QUEUE = new DrawQueue();
   private static final FrameTracker FRAME = new FrameTracker();
   private static final Matrix4f SCRATCH_MV = new Matrix4f();
   private static final Comparator<DrawItem> BACK_TO_FRONT = (a, b) -> Double.compare(b.distSq, a.distSq);

   private static int activePoolIndex;
   public static long meshUploads, hologramDraws;

   private HologramGpuBatchManager() {}

   public static int activeMeshCount() { return ALL_MESHES.size(); }
   public static int activeSlabCount() { return ALL_SLABS.size(); }
   public static boolean hasPhase(GpuPassPhase phase) { return FRAME.hasPhase(phase); }
   public static void syncLevel(@Nullable Level level) { FRAME.syncLevel(level, HologramGpuBatchManager::clearAll); }
   public static void resetStats() { meshUploads = hologramDraws = 0L; }

   public static void clearAll() {
      for (int i = 0, n = ALL_MESHES.size(); i < n; i++) ALL_MESHES.get(i).retired = true;
      ALL_MESHES.clear();
      for (int i = 0, n = ALL_SLABS.size(); i < n; i++) ALL_SLABS.get(i).retireNow();
      ALL_SLABS.clear(); ACTIVE_SLABS_BY_STRIDE.clear(); FRAME_DRAWS.clear(); PASS_QUEUE.reset();
      POOL_ITEMS.clear(); activePoolIndex = 0; FRAME.activeLevel = null; FRAME.reset();
   }

   public static void beginFrame() { FRAME_DRAWS.clear(); PASS_QUEUE.reset(); activePoolIndex = 0; FRAME.reset(); }

   public static int compareSliceOrder(int pipeA, int rtA, int slabA, int orderA, int pipeB, int rtB, int slabB, int orderB) {
      return GpuBatchUtil.compareSliceOrder(pipeA, rtA, slabA, orderA, pipeB, rtB, slabB, orderB);
   }

   private static @Nullable VertexSlab allocateSlab(int stride, int byteLen) {
      if (stride <= 0 || byteLen > SLAB_CAPACITY) return null;
      VertexSlab current = ACTIVE_SLABS_BY_STRIDE.get(stride);
      if (current != null && !current.retired && !current.buffer.isClosed() && current.usedBytes + byteLen <= SLAB_CAPACITY) return current;
      GpuBuffer buffer = GpuRetainedPool.createVertexBuffer("AeternaHologramSlab", SLAB_CAPACITY);
      VertexSlab fresh = new VertexSlab(buffer, buffer.slice(), stride);
      ALL_SLABS.add(fresh); ACTIVE_SLABS_BY_STRIDE.put(stride, fresh);
      return fresh;
   }

   public static @Nullable HologramMesh uploadMesh(List<PartSource> parts, float anchorX, float anchorY, float anchorZ, boolean useOit) {
      List<MeshSlice> slices = new ArrayList<>(parts.size());
      List<byte[]> payloads = new ArrayList<>(parts.size());
      for (int i = 0, n = parts.size(); i < n; i++) {
         PartSource part = parts.get(i);
         if (part.vertexCount() <= 0 || part.positionOffset() < 0) continue;
         PrimitiveTopology topology = part.renderType().primitiveTopology();
         if (topology != PrimitiveTopology.QUADS) return null;
         GpuPassPhase phase = useOit && ((RenderTypePrepareAccess)(Object)part.renderType()).aeterna$hasOit() ? GpuPassPhase.OIT : GpuPassPhase.TRANSLUCENT;
         int stride = part.format().getVertexSize();
         slices.add(new MeshSlice(part.renderType(), phase, topology, stride, part.vertexCount() * stride, topology.indexCount(part.vertexCount())));
         payloads.add(toAnchorLocal(part.data(), stride, part.positionOffset(), part.vertexCount(), anchorX, anchorY, anchorZ));
      }
      if (slices.isEmpty()) return null;

      MeshSlice[] sliceArray = slices.toArray(MeshSlice[]::new);
      for (int i = 0; i < sliceArray.length; i++) {
         MeshSlice s = sliceArray[i];
         byte[] local = payloads.get(i);
         VertexSlab slab = allocateSlab(s.stride, s.byteLength);
         if (slab != null) {
            int byteOffset = slab.usedBytes;
            slab.usedBytes += s.byteLength; slab.liveSlices++;
            s.slab = slab; s.baseVertex = byteOffset / s.stride; s.wholeSlice = slab.fullSlice;
            GpuRetainedPool.uploadBytes(slab.buffer, byteOffset, local);
         } else {
            GpuBuffer dedicated = GpuRetainedPool.createVertexBuffer("AeternaHologram", s.byteLength);
            s.dedicatedBuffer = dedicated; s.baseVertex = 0; s.wholeSlice = dedicated.slice(0L, s.byteLength);
            GpuRetainedPool.uploadBytes(dedicated, 0L, local);
         }
      }
      meshUploads++;
      HologramMesh mesh = new HologramMesh(sliceArray);
      ALL_MESHES.add(mesh);
      return mesh;
   }

   public static void retireMesh(@Nullable HologramMesh mesh) {
      if (mesh != null && !mesh.retired) { mesh.retire(); ALL_MESHES.remove(mesh); }
   }

   public static void queueDraw(HologramMesh mesh, float targetX, float targetY, float targetZ, @Nullable Matrix3fc delta) {
      if (mesh.isRetired()) return;
      DrawItem item = GpuBatchUtil.obtain(POOL_ITEMS, activePoolIndex++, DrawItem::new);
      item.mesh = mesh; item.frameDefaultSlice = null;
      item.tx = targetX; item.ty = targetY; item.tz = targetZ;
      item.distSq = (double)targetX * targetX + (double)targetY * targetY + (double)targetZ * targetZ;
      item.hasDelta = delta != null;
      if (delta != null) item.deltaMat.set(delta);
      FRAME_DRAWS.add(item);
      for (MeshSlice s : mesh.slices) FRAME.record(s.phase, s.topology, s.indexCount);
   }

   public static void prepareFrame() {
      if (!FRAME.beginPrepare(!FRAME_DRAWS.isEmpty())) return;
      GpuBatchUtil.requestSequentialIndices(FRAME.maxIndex, true);
      if (FRAME_DRAWS.size() > 1) FRAME_DRAWS.sort(BACK_TO_FRONT);
      for (int i = 0, n = FRAME_DRAWS.size(); i < n; i++) {
         for (MeshSlice slice : FRAME_DRAWS.get(i).mesh.slices) GpuTextures.resolve(slice.access);
      }
   }

   public static void executePhase(GpuPassPhase phase, @Nullable OitStage oitStage, RenderPass pass, GpuPassState passState) {
      if (!FRAME.canExecute(phase) || FRAME_DRAWS.isEmpty() || !FRAME.prepared) return;
      Matrix4f baseMv = RenderSystem.getModelViewStack();

      for (int passIdx = 0; passIdx < 2; passIdx++) {
         boolean bgOnly = passIdx == 0;
         PASS_QUEUE.reset();
         for (int i = 0, n = FRAME_DRAWS.size(); i < n; i++) {
            DrawItem item = FRAME_DRAWS.get(i);
            if (item.mesh.isRetired()) continue;
            MeshSlice[] slices = item.mesh.slices;
            if (bgOnly) {
               if (slices.length > 1) enqueueSlice(item, slices[0], phase, oitStage, i);
            } else {
               for (int s = slices.length > 1 ? 1 : 0; s < slices.length; s++) enqueueSlice(item, slices[s], phase, oitStage, i);
            }
         }
         if (PASS_QUEUE.items.isEmpty()) continue;
         PASS_QUEUE.sort(true);
         for (int i = 0, n = PASS_QUEUE.items.size(); i < n; i++) {
            DrawEntry entry = PASS_QUEUE.items.get(i);
            DrawItem item = (DrawItem)entry.owner;
            MeshSlice slice = (MeshSlice)entry.binding;
            passState.bindPipeline(pass, entry.pipeline);
            if (!passState.bindTextures(pass, slice.renderType, slice.access)) continue;
            GpuBufferSlice dynamicSlice;
            if (slice.usesDefaultDynamic) {
               if (item.frameDefaultSlice == null) {
                  item.applyTransform(item.mvCopy, baseMv);
                  item.frameDefaultSlice = RenderSystem.getDynamicUniforms().writeTransform(item.mvCopy);
               }
               dynamicSlice = item.frameDefaultSlice;
            } else {
               item.applyTransform(SCRATCH_MV, baseMv);
               dynamicSlice = slice.writeDynamic(SCRATCH_MV);
            }
            passState.bindDynamicTransforms(pass, dynamicSlice);
            GpuBatchUtil.drawIndexed(pass, passState, RenderSystem.getSequentialBuffer(slice.topology), slice.indexCount, slice.wholeSlice, slice.baseVertex);
            hologramDraws++;
         }
      }
   }

   private static void enqueueSlice(DrawItem item, MeshSlice slice, GpuPassPhase phase, @Nullable OitStage oitStage, int drawOrder) {
      CompiledRenderPipeline compiled = slice.phase == phase ? slice.resolvePipeline(oitStage) : null;
      if (compiled != null) PASS_QUEUE.add(item, slice, compiled, System.identityHashCode(slice.wholeSlice), drawOrder);
   }

   public static byte[] toAnchorLocal(byte[] src, int stride, int posOffset, int vertexCount, float anchorX, float anchorY, float anchorZ) {
      return GpuBatchUtil.shiftPositions(src, vertexCount * stride, stride, posOffset, vertexCount, -anchorX, -anchorY, -anchorZ);
   }

   public record PartSource(RenderType renderType, VertexFormat format, int positionOffset, int vertexCount, byte[] data) {}

   private static final class VertexSlab {
      final GpuBuffer buffer;
      final GpuBufferSlice fullSlice;
      final int stride;
      int usedBytes, liveSlices;
      boolean retired;

      VertexSlab(GpuBuffer buffer, GpuBufferSlice fullSlice, int stride) { this.buffer = buffer; this.fullSlice = fullSlice; this.stride = stride; }
      void releaseSlice() { if (--this.liveSlices <= 0 && ACTIVE_SLABS_BY_STRIDE.get(this.stride) != this) { retireNow(); ALL_SLABS.remove(this); } }
      void retireNow() { if (!this.retired) { this.retired = true; GpuRetainedPool.retire(this.buffer); } }
   }

   private static final class MeshSlice extends SlicedBinding {
      final int stride;
      @Nullable VertexSlab slab;
      @Nullable GpuBuffer dedicatedBuffer;
      int baseVertex;

      MeshSlice(RenderType renderType, GpuPassPhase phase, PrimitiveTopology topology, int stride, int byteLength, int indexCount) {
         super(phase, renderType, topology, 0, byteLength, indexCount);
         this.stride = stride;
      }
   }

   public static final class HologramMesh {
      final MeshSlice[] slices;
      boolean retired;

      HologramMesh(MeshSlice[] slices) { this.slices = slices; }

      public boolean isRetired() {
         if (this.retired) return true;
         for (MeshSlice s : this.slices) {
            if ((s.slab != null && (s.slab.retired || s.slab.buffer.isClosed()))
               || (s.dedicatedBuffer != null && s.dedicatedBuffer.isClosed())) return true;
         }
         return false;
      }

      void retire() {
         if (!this.retired) {
            this.retired = true;
            for (MeshSlice s : this.slices) {
               if (s.slab != null) { s.slab.releaseSlice(); s.slab = null; }
               if (s.dedicatedBuffer != null) { GpuRetainedPool.retire(s.dedicatedBuffer); s.dedicatedBuffer = null; }
            }
         }
      }
   }

   private static final class DrawItem {
      HologramMesh mesh;
      final Matrix4f mvCopy = new Matrix4f(), deltaMat = new Matrix4f();
      @Nullable GpuBufferSlice frameDefaultSlice;
      float tx, ty, tz;
      double distSq;
      boolean hasDelta;

      void applyTransform(Matrix4f dst, Matrix4f baseMv) {
         dst.set(baseMv).translate(this.tx, this.ty, this.tz);
         if (this.hasDelta) dst.mul(this.deltaMat);
      }
   }
}
