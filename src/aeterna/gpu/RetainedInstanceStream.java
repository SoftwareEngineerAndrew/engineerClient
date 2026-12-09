package io.github.aeterna.gpu;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import net.minecraft.client.renderer.MappableRingBuffer;
import org.joml.Matrix3fc;
import org.joml.Matrix4fc;
import org.jspecify.annotations.Nullable;

/**
 * Per-frame instance records ({@link RetainedPipelines#INSTANCE_FORMAT}) for one retained engine. Records are staged on the heap
 * side while submits are visited, then written once per frame into a triple-buffered persistently sized ring (vanilla's
 * MappableRingBuffer: a fence per slot, so a slot is only rewritten after the GPU finished the frame that read it). The ring only
 * grows (power of two), never per frame, so steady state creates no GPU buffers at all.
 */
public final class RetainedInstanceStream {
   private static final int MIN_RECORDS = 256;

   private final String label;
   private ByteBuffer staging = ByteBuffer.allocateDirect(RetainedPipelines.INSTANCE_STRIDE * MIN_RECORDS).order(ByteOrder.nativeOrder());
   private int count;
   private @Nullable MappableRingBuffer ring;
   private @Nullable MappableRingBuffer retiring;
   private @Nullable GpuBufferSlice frameSlice;
   private boolean uploaded;

   // counters (render thread)
   public long records;
   public long uploads;
   public long uploadBytes;
   public long ringGrows;
   public long stagingGrows;
   public int peakRecords;
   public int ringCapacity;

   public RetainedInstanceStream(String label) {
      this.label = label;
   }

   public void beginFrame() {
      this.count = 0;
      this.frameSlice = null;
      this.uploaded = false;
   }

   public int count() {
      return this.count;
   }

   /** Stages one record and returns its instance index (firstInstance of the draw). */
   public int add(Matrix4fc pose, @Nullable Matrix3fc normal, boolean normalize, int light, int overlay, int color) {
      int index = this.count;
      int off = index * RetainedPipelines.INSTANCE_STRIDE;
      if (off + RetainedPipelines.INSTANCE_STRIDE > this.staging.capacity()) {
         ByteBuffer grown = ByteBuffer.allocateDirect(this.staging.capacity() * 2).order(ByteOrder.nativeOrder());
         for (int i = 0; i < off; i++) {
            grown.put(i, this.staging.get(i));
         }
         this.staging = grown;
         this.stagingGrows++;
      }
      writeRecord(this.staging, off, pose, normal, normalize, light, overlay, color);
      this.count = index + 1;
      this.records++;
      return index;
   }

   /** Record layout, shared with the tests (= what the retained shaders read). */
   public static void writeRecord(
      ByteBuffer b, int off, Matrix4fc pose, @Nullable Matrix3fc normal, boolean normalize, int light, int overlay, int color
   ) {
      b.putFloat(off, pose.m00()).putFloat(off + 4, pose.m10()).putFloat(off + 8, pose.m20()).putFloat(off + 12, pose.m30());
      b.putFloat(off + 16, pose.m01()).putFloat(off + 20, pose.m11()).putFloat(off + 24, pose.m21()).putFloat(off + 28, pose.m31());
      b.putFloat(off + 32, pose.m02()).putFloat(off + 36, pose.m12()).putFloat(off + 40, pose.m22()).putFloat(off + 44, pose.m32());
      if (normal != null) {
         b.putFloat(off + 48, normal.m00()).putFloat(off + 52, normal.m10()).putFloat(off + 56, normal.m20()).putFloat(off + 60, normalize ? 1.0F : 0.0F);
         b.putFloat(off + 64, normal.m01()).putFloat(off + 68, normal.m11()).putFloat(off + 72, normal.m21()).putFloat(off + 76, 0.0F);
         b.putFloat(off + 80, normal.m02()).putFloat(off + 84, normal.m12()).putFloat(off + 88, normal.m22()).putFloat(off + 92, 0.0F);
      } else {
         b.putFloat(off + 48, 1.0F).putFloat(off + 52, 0.0F).putFloat(off + 56, 0.0F).putFloat(off + 60, 0.0F);
         b.putFloat(off + 64, 0.0F).putFloat(off + 68, 1.0F).putFloat(off + 72, 0.0F).putFloat(off + 76, 0.0F);
         b.putFloat(off + 80, 0.0F).putFloat(off + 84, 0.0F).putFloat(off + 88, 1.0F).putFloat(off + 92, 0.0F);
      }
      // packed coords = u | v << 16 (BufferBuilder.putPackedUv)
      b.putShort(off + 96, (short)(light & 0xFFFF)).putShort(off + 98, (short)(light >>> 16));
      b.putShort(off + 100, (short)(overlay & 0xFFFF)).putShort(off + 102, (short)(overlay >>> 16));
      // ARGB -> RGBA8 bytes (= BufferBuilder.putRgba on little endian)
      b.put(off + 104, (byte)(color >> 16)).put(off + 105, (byte)(color >> 8)).put(off + 106, (byte)color).put(off + 107, (byte)(color >>> 24));
      b.putFloat(off + 108, 0.0F);
   }

   /** Writes this frame's records to the GPU once; returns the binding-1 slice, or null when there is nothing / it failed. */
   public @Nullable GpuBufferSlice upload() {
      if (this.uploaded) {
         return this.frameSlice;
      }
      this.uploaded = true;
      int n = this.count;
      if (n == 0) {
         return null;
      }
      this.peakRecords = Math.max(this.peakRecords, n);
      int bytes = n * RetainedPipelines.INSTANCE_STRIDE;
      if (this.retiring != null) {
         this.retiring.close();
         this.retiring = null;
      }
      MappableRingBuffer r = this.ring;
      if (r == null || r.size() < bytes) {
         int cap = Integer.highestOneBit(Math.max(bytes, MIN_RECORDS * RetainedPipelines.INSTANCE_STRIDE) - 1) << 1;
         this.retiring = r;
         String l = this.label;
         r = new MappableRingBuffer(() -> l, GpuBuffer.USAGE_VERTEX | GpuBuffer.USAGE_MAP_WRITE, cap);
         this.ring = r;
         this.ringCapacity = cap;
         this.ringGrows++;
      } else {
         r.rotate();
      }
      GpuBuffer buffer = r.currentBuffer();
      try (GpuBufferSlice.MappedView view = buffer.slice(0L, bytes).map(false, true)) {
         ByteBuffer dst = view.data();
         ByteBuffer src = this.staging.duplicate().order(ByteOrder.nativeOrder());
         src.position(0).limit(bytes);
         dst.put(src);
      } catch (Throwable t) {
         io.github.aeterna.Aeterna.LOG.error("[Retained][Instances] stream={} upload failed: {}", this.label, t.toString());
         return null;
      }
      this.uploads++;
      this.uploadBytes += bytes;
      this.frameSlice = buffer.slice(0L, bytes);
      return this.frameSlice;
   }

   public void close() {
      if (this.ring != null) {
         this.ring.close();
         this.ring = null;
      }
      if (this.retiring != null) {
         this.retiring.close();
         this.retiring = null;
      }
      this.frameSlice = null;
      this.count = 0;
      this.ringCapacity = 0;
   }

   public static boolean onRenderThread() {
      return RenderSystem.isOnRenderThread();
   }
}
