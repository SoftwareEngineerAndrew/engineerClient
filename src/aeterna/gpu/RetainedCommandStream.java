package io.github.aeterna.gpu;

import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.jspecify.annotations.Nullable;

/**
 * Per-frame indexed indirect draw commands (VkDrawIndexedIndirectCommand: indexCount, instanceCount, firstIndex, vertexOffset,
 * firstInstance) for RetainedModelEngine's slots, staged while the frame's slots are finished and written once into a
 * {@link FencedRing}. One command per run of consecutive equal-mesh records, in vanilla's submission order.
 */
public final class RetainedCommandStream {
   public static final int CMD_BYTES = RenderPass.INDIRECT_INDEXED_DRAW_SIZE;
   private static final int MIN_COMMANDS = 256;

   private final String label;
   private ByteBuffer staging = ByteBuffer.allocateDirect(CMD_BYTES * MIN_COMMANDS).order(ByteOrder.nativeOrder());
   private final FencedRing ring;
   private int count;
   private @Nullable GpuBufferSlice frameSlice;

   public long commands;
   public long uploads;
   public long uploadBytes;
   public long uploadFailures;
   public int peakCommands;

   public RetainedCommandStream(String label) {
      this.label = label;
      this.ring = new FencedRing(label, GpuBuffer.USAGE_INDIRECT_PARAMETERS | GpuBuffer.USAGE_MAP_WRITE, CMD_BYTES * MIN_COMMANDS);
   }

   public void beginFrame() {
      this.count = 0;
      this.frameSlice = null;
   }

   public int count() {
      return this.count;
   }

   public int add(int indexCount, int instanceCount, int firstIndex, int vertexOffset, int firstInstance) {
      int off = this.count * CMD_BYTES;
      if (off + CMD_BYTES > this.staging.capacity()) {
         ByteBuffer grown = ByteBuffer.allocateDirect(this.staging.capacity() * 2).order(ByteOrder.nativeOrder());
         ByteBuffer old = this.staging.duplicate();
         old.position(0).limit(off);
         grown.put(old);
         this.staging = grown;
      }
      write(this.staging, off, indexCount, instanceCount, firstIndex, vertexOffset, firstInstance);
      this.commands++;
      return this.count++;
   }

   /** Layout shared with the tests (= what drawIndexedIndirect reads). */
   public static void write(ByteBuffer b, int off, int indexCount, int instanceCount, int firstIndex, int vertexOffset, int firstInstance) {
      b.putInt(off, indexCount).putInt(off + 4, instanceCount).putInt(off + 8, firstIndex).putInt(off + 12, vertexOffset).putInt(off + 16, firstInstance);
   }

   public @Nullable GpuBufferSlice upload() {
      if (this.count == 0) {
         return null;
      }
      this.peakCommands = Math.max(this.peakCommands, this.count);
      int bytes = this.count * CMD_BYTES;
      try {
         this.frameSlice = this.ring.upload(this.staging, bytes);
      } catch (Throwable t) {
         this.uploadFailures++;
         io.github.aeterna.Aeterna.LOG.error("[Retained][Commands] stream={} upload failed: {}", this.label, t.toString());
         this.frameSlice = null;
         return null;
      }
      this.uploads++;
      this.uploadBytes += bytes;
      return this.frameSlice;
   }

   public @Nullable GpuBufferSlice frameSlice() {
      return this.frameSlice;
   }

   public int ringCapacity() {
      return this.ring.capacity;
   }

   public void close() {
      this.ring.close();
      this.frameSlice = null;
      this.count = 0;
   }
}
