package io.github.aeterna.gpu;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.systems.RenderSystem.AutoStorageIndexBuffer;
import com.mojang.renderpearl.api.buffers.*;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.*;
import io.github.aeterna.Aeterna;
import java.nio.*;
import java.util.*;
import java.util.function.Supplier;
import net.minecraft.client.renderer.oit.OitStage;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.world.level.Level;
import org.joml.Matrix4f;
import org.jspecify.annotations.Nullable;

final class GpuBatchUtil {
   static final PrimitiveTopology[] TOPOLOGIES = PrimitiveTopology.values();
   static final int TOPOLOGY_COUNT = TOPOLOGIES.length, PHASE_COUNT = GpuPassPhase.values().length;

   private GpuBatchUtil() {}

   static <T> T obtain(List<T> pool, int index, Supplier<T> factory) {
      if (index < pool.size()) return pool.get(index);
      T item = factory.get(); pool.add(item); return item;
   }

   static void requestSequentialIndices(int[] maxIndexByTopology, boolean resize) {
      for (int t = 0; t < TOPOLOGY_COUNT; t++) {
         int needed = maxIndexByTopology[t];
         if (needed > 0) {
            AutoStorageIndexBuffer seqIdx = RenderSystem.getSequentialBuffer(TOPOLOGIES[t]);
            seqIdx.requestIndexCount(needed);
            if (resize) seqIdx.resizeToRequestedIndexCount();
         }
      }
   }

   static void drawIndexed(RenderPass pass, GpuPassState state, AutoStorageIndexBuffer seqIdx, int indexCount, GpuBufferSlice vertexSlice, int baseVertex) {
      state.bindIndexBuffer(pass, seqIdx.getBuffer(indexCount), seqIdx.type());
      state.bindVertexBuffer(pass, vertexSlice);
      pass.drawIndexed(indexCount, 1, 0, baseVertex, 0);
   }

   static void bindAndDraw(
      RenderPass pass, GpuPassState state, RenderTypeBinding binding, CompiledRenderPipeline pipeline,
      GpuBufferSlice dynamicSlice, int indexCount, GpuBufferSlice vertexSlice, int baseVertex
   ) {
      binding.bindPipelineAndTextures(pass, state, pipeline);
      state.bindDynamicTransforms(pass, dynamicSlice);
      drawIndexed(pass, state, RenderSystem.getSequentialBuffer(binding.topology), indexCount, vertexSlice, baseVertex);
   }

   static void mergeMaxIndex(int[] dst, int[] src) {
      for (int t = 0; t < TOPOLOGY_COUNT; t++) if (src[t] > dst[t]) dst[t] = src[t];
   }

   static int alignSegment(List<byte[]> segments, int cursor) {
      int pad = (16 - (cursor & 15)) & 15;
      if (pad > 0) { segments.add(new byte[pad]); cursor += pad; }
      return cursor;
   }

   static int uploadAndBindSlices(
      String label, int totalBytes, List<byte[]> segments, SlicedBinding[] slices,
      int[] phaseStart, int[] phaseEnd, int[] maxIndexByTopology, @Nullable GpuBuffer[] outBuffer
   ) {
      GpuBuffer buffer = GpuRetainedPool.createVertexBuffer(label, totalBytes);
      GpuRetainedPool.uploadSegments(buffer, 0L, segments);
      int phaseMask = 0;
      for (int i = 0; i < slices.length; i++) {
         SlicedBinding b = slices[i];
         b.wholeSlice = buffer.slice(b.byteOffset, b.byteLength);
         phaseMask |= b.phase.bit();
         int topoOrd = b.topology.ordinal();
         if (b.indexCount > maxIndexByTopology[topoOrd]) maxIndexByTopology[topoOrd] = b.indexCount;
         int ord = b.phase.ordinal();
         if (phaseEnd[ord] == 0) phaseStart[ord] = i;
         phaseEnd[ord] = i + 1;
      }
      outBuffer[0] = buffer;
      return phaseMask;
   }

   static byte[] shiftPositions(byte[] src, int totalBytes, int stride, int posOffset, int vertexCount, double dx, double dy, double dz) {
      byte[] out = totalBytes == src.length ? src.clone() : Arrays.copyOf(src, totalBytes);
      if (dx == 0.0 && dy == 0.0 && dz == 0.0) return out;
      ByteBuffer view = ByteBuffer.wrap(out).order(ByteOrder.nativeOrder());
      for (int i = 0; i < vertexCount; i++) {
         int p = i * stride + posOffset;
         view.putFloat(p, (float)(view.getFloat(p) + dx));
         view.putFloat(p + 4, (float)(view.getFloat(p + 4) + dy));
         view.putFloat(p + 8, (float)(view.getFloat(p + 8) + dz));
      }
      return out;
   }

   static int compareDrawOrder(int pipeA, int rtA, int targetA, int pipeB, int rtB, int targetB) {
      int c = Integer.compare(pipeA, pipeB);
      if (c != 0) return c;
      c = Integer.compare(rtA, rtB);
      return c != 0 ? c : Integer.compare(targetA, targetB);
   }

   static int compareSliceOrder(int pipeA, int rtA, int slabA, int orderA, int pipeB, int rtB, int slabB, int orderB) {
      int c = compareDrawOrder(pipeA, rtA, slabA, pipeB, rtB, slabB);
      return c != 0 ? c : Integer.compare(orderA, orderB);
   }

   static final class FrameTracker {
      @Nullable Level activeLevel;
      int phaseMask;
      boolean prepared;
      final int[] maxIndex = new int[TOPOLOGY_COUNT];

      void syncLevel(@Nullable Level level, Runnable onClear) { if (level != this.activeLevel) { onClear.run(); this.activeLevel = level; } }
      void reset() { this.phaseMask = 0; this.prepared = false; Arrays.fill(this.maxIndex, 0); }
      boolean hasPhase(GpuPassPhase phase) { return (this.phaseMask & phase.bit()) != 0; }
      void record(GpuPassPhase phase, PrimitiveTopology topo, int indexCount) {
         this.phaseMask |= phase.bit();
         int ord = topo.ordinal();
         if (indexCount > this.maxIndex[ord]) this.maxIndex[ord] = indexCount;
      }
      boolean beginPrepare(boolean hasWork) { return !this.prepared && Aeterna.enabled && Aeterna.gpuRetained && hasWork && (this.prepared = true); }
      boolean canExecute(GpuPassPhase phase) { return Aeterna.enabled && Aeterna.gpuRetained && hasPhase(phase); }
   }

   static final class PassScope {
      @Nullable Object activeStorage;
      boolean preparing;

      void setStorage(@Nullable Object storage) { this.activeStorage = storage; if (storage == null) this.preparing = false; }
      boolean isStorage(@Nullable Object storage) { return storage != null && storage == this.activeStorage; }
      boolean setPreparing(boolean value) { boolean prev = this.preparing; this.preparing = value; return prev; }
   }

   static class RenderTypeBinding {
      final GpuPassPhase phase;
      final RenderType renderType;
      final int renderTypeHash;
      final RenderTypePrepareAccess access;
      final boolean usesDefaultDynamic;
      final PrimitiveTopology topology;
      @Nullable CompiledRenderPipeline cachedPipeline;
      @Nullable OitStage cachedOitStage;

      RenderTypeBinding(GpuPassPhase phase, RenderType renderType, PrimitiveTopology topology) {
         this.phase = phase; this.renderType = renderType;
         this.renderTypeHash = System.identityHashCode(renderType);
         this.access = (RenderTypePrepareAccess)(Object)renderType;
         this.usesDefaultDynamic = this.access.aeterna$usesDefaultDynamicTransform();
         this.topology = topology;
      }

      @Nullable CompiledRenderPipeline resolvePipeline(@Nullable OitStage oitStage) {
         if (this.cachedPipeline != null && this.cachedOitStage == oitStage) return this.cachedPipeline;
         RenderPipeline pipeline = this.access.aeterna$resolvePipeline(oitStage);
         CompiledRenderPipeline compiled = pipeline == null ? null : RenderSystem.getCompiledPipeline(pipeline);
         this.cachedPipeline = compiled; this.cachedOitStage = oitStage;
         return compiled;
      }

      GpuBufferSlice writeDynamic(Matrix4f mv) {
         return this.usesDefaultDynamic ? RenderSystem.getDynamicUniforms().writeTransform(mv) : this.access.aeterna$writeDynamicTransforms(mv);
      }

      void bindPipelineAndTextures(RenderPass pass, GpuPassState state, CompiledRenderPipeline pipeline) {
         state.bindPipeline(pass, pipeline); state.bindTextures(pass, this.renderType, this.access);
      }
   }

   static class SlicedBinding extends RenderTypeBinding {
      final int byteOffset, byteLength, indexCount;
      @Nullable GpuBufferSlice wholeSlice;

      SlicedBinding(GpuPassPhase phase, RenderType renderType, PrimitiveTopology topology, int byteOffset, int byteLength, int indexCount) {
         super(phase, renderType, topology);
         this.byteOffset = byteOffset; this.byteLength = byteLength; this.indexCount = indexCount;
      }
   }

   static final class DrawEntry {
      Object owner;
      RenderTypeBinding binding;
      CompiledRenderPipeline pipeline;
      int pipelineHash, targetHash, order;
      final Matrix4f mvCopy = new Matrix4f();
   }

   static final class DrawQueue {
      private static final Comparator<DrawEntry> BY_TARGET = (a, b) ->
         compareDrawOrder(a.pipelineHash, a.binding.renderTypeHash, a.targetHash, b.pipelineHash, b.binding.renderTypeHash, b.targetHash);
      private static final Comparator<DrawEntry> BY_TARGET_AND_ORDER = (a, b) ->
         compareSliceOrder(a.pipelineHash, a.binding.renderTypeHash, a.targetHash, a.order, b.pipelineHash, b.binding.renderTypeHash, b.targetHash, b.order);

      final List<DrawEntry> items = new ArrayList<>(256);
      private final List<DrawEntry> pool = new ArrayList<>(128);
      private int poolIdx;

      void reset() { this.items.clear(); this.poolIdx = 0; }
      void add(Object owner, RenderTypeBinding binding, CompiledRenderPipeline pipeline, int targetHash, int order) {
         DrawEntry e = obtain(this.pool, this.poolIdx++, DrawEntry::new);
         e.owner = owner; e.binding = binding; e.pipeline = pipeline;
         e.pipelineHash = System.identityHashCode(pipeline); e.targetHash = targetHash; e.order = order;
         this.items.add(e);
      }
      void sort(boolean withOrder) { if (this.items.size() > 1) this.items.sort(withOrder ? BY_TARGET_AND_ORDER : BY_TARGET); }
   }
}
