package io.github.aeterna.gpu;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.joml.Matrix3fc;
import org.joml.Matrix4fc;
import org.jspecify.annotations.Nullable;

/**
 * Per-frame instance records ({@link RetainedPipelines#INSTANCE_FORMAT}) for one retained engine. Records are staged on the heap
 * side while submits are visited, then written once per frame into a triple-buffered persistently sized ring (vanilla's
 * MappableRingBuffer: a fence per slot, so a slot is only rewritten after the GPU finished the frame that read it). The ring only
 * grows (power of two), never per frame, so steady state creates no GPU buffers at all; a replaced ring is closed only after a
 * fence says no in-flight frame reads it any more ({@link FencedRing}).
 */
public final class RetainedInstanceStream {
   private static final int MIN_RECORDS = 256;

   private final String label;
   private ByteBuffer staging = ByteBuffer.allocateDirect(RetainedPipelines.INSTANCE_STRIDE * MIN_RECORDS).order(ByteOrder.nativeOrder());
   private int count;
   private final FencedRing ring;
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
      this.ring = new FencedRing(label, GpuBuffer.USAGE_VERTEX | GpuBuffer.USAGE_MAP_WRITE, MIN_RECORDS * RetainedPipelines.INSTANCE_STRIDE);
   }

   public void beginFrame() {
      this.count = 0;
      this.frameSlice = null;
      this.uploaded = false;
   }

   public int count() {
      return this.count;
   }

   /** Drops the records staged after the first {@code n} (a rolled-back submit); only before {@link #upload}. */
   public void truncate(int n) {
      if (n < 0 || n > this.count || this.uploaded) {
         throw new IllegalStateException("truncate " + n + " of " + this.count + (this.uploaded ? " after upload" : ""));
      }
      this.records -= this.count - n;
      this.count = n;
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
      // packed coords = u | v << 16 (BufferBuilder.putPackedUv); ARGB -> RGBA8 bytes (= BufferBuilder.putRgba on little endian)
      if (b.order() == ByteOrder.LITTLE_ENDIAN) {
         b.putInt(off + 96, light).putInt(off + 100, overlay);
         b.putInt(off + 104, (color >> 16 & 0xFF) | (color & 0xFF00) | (color & 0xFF) << 16 | color & 0xFF000000);
      } else {
         b.putShort(off + 96, (short)(light & 0xFFFF)).putShort(off + 98, (short)(light >>> 16));
         b.putShort(off + 100, (short)(overlay & 0xFFFF)).putShort(off + 102, (short)(overlay >>> 16));
         b.put(off + 104, (byte)(color >> 16)).put(off + 105, (byte)(color >> 8)).put(off + 106, (byte)color).put(off + 107, (byte)(color >>> 24));
      }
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
      long grows = this.ring.grows;
      GpuBufferSlice slice;
      try {
         slice = this.ring.upload(this.staging, bytes);
      } catch (Throwable t) {
         io.github.aeterna.Aeterna.LOG.error("[Retained][Instances] stream={} upload failed: {}", this.label, t.toString());
         return null;
      }
      if (this.ring.grows != grows) {
         this.ringGrows++;
         this.ringCapacity = this.ring.capacity;
      }
      this.uploads++;
      this.uploadBytes += bytes;
      this.frameSlice = slice;
      return slice;
   }

   public void close() {
      this.ring.close();
      this.frameSlice = null;
      this.count = 0;
      this.ringCapacity = 0;
   }

   public static boolean onRenderThread() {
      return RenderSystem.isOnRenderThread();
   }
}
