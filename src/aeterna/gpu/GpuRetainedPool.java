package io.github.aeterna.gpu;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.commands.GpuFence;
import com.mojang.renderpearl.api.device.GpuDevice;
import io.github.aeterna.Aeterna;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.function.LongSupplier;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryUtil;

/**
 * Cross-platform RenderPearl {@link GpuBuffer} allocator with fence-tracked deferred retirement so
 * no buffer is closed or overwritten while an in-flight Vulkan frame still references it.
 */
public final class GpuRetainedPool {
   private static final int BUFFER_ALIGNMENT = 4096;
   private static final List<PendingRetire> PENDING_RETIRE = new ArrayList<>();
   private static @Nullable ByteBuffer stagingDirect;
   private static long liveBytes;
   private static int liveBuffers;
   private static int textureBindFrame = 1;

   private GpuRetainedPool() {
   }

   public static void nextTextureFrame() {
      textureBindFrame++;
   }

   public static int textureBindFrame() {
      return textureBindFrame;
   }

   public static long liveBytes() {
      return liveBytes;
   }

   public static int liveBuffers() {
      return liveBuffers;
   }

   public static int pendingRetireCount() {
      return PENDING_RETIRE.size();
   }

   /**
    * Allocates a device-local vertex buffer sized to a clean page multiple.
    */
   public static GpuBuffer createVertexBuffer(String label, int sizeBytes) {
      int aligned = alignUp(sizeBytes);
      GpuDevice device = RenderSystem.getDevice();
      GpuBuffer buffer = device.createBuffer(() -> label, GpuBuffer.USAGE_VERTEX | GpuBuffer.USAGE_COPY_DST, aligned);
      liveBytes += buffer.size();
      liveBuffers++;
      return buffer;
   }

   /**
    * Copies heap vertex arrays directly into {@code dst} via a reusable off-heap direct buffer
    * and {@link CommandEncoder#writeToBuffer}.
    */
   public static void uploadSegments(GpuBuffer dst, long dstOffset, List<byte[]> segments) {
      int total = 0;
      for (int i = 0, n = segments.size(); i < n; i++) {
         total += segments.get(i).length;
      }
      if (total <= 0) {
         return;
      }

      ByteBuffer buf = ensureStaging(total);
      buf.clear();
      for (int i = 0, n = segments.size(); i < n; i++) {
         buf.put(segments.get(i));
      }
      buf.flip();

      CommandEncoder encoder = RenderSystem.getDevice().createCommandEncoder();
      encoder.writeToBuffer(dst.slice(dstOffset, total), buf);
   }

   /**
    * Uploads a single heap vertex array directly into {@code dst} at {@code dstOffset}.
    */
   public static void uploadBytes(GpuBuffer dst, long dstOffset, byte[] data) {
      if (data.length <= 0) {
         return;
      }
      ByteBuffer buf = ensureStaging(data.length);
      buf.clear();
      buf.put(data);
      buf.flip();

      CommandEncoder encoder = RenderSystem.getDevice().createCommandEncoder();
      encoder.writeToBuffer(dst.slice(dstOffset, data.length), buf);
   }

   /**
    * Retires a replaced or unloaded {@link GpuBuffer} behind a GPU fence rather than closing immediately.
    */
   public static void retire(@Nullable GpuBuffer buffer) {
      if (buffer == null || buffer.isClosed()) {
         return;
      }
      GpuFence fence = null;
      try {
         fence = RenderSystem.getDevice().createCommandEncoder().createFence();
      } catch (Throwable t) {
         Aeterna.LOG.warn("Failed to create GPU retirement fence; deferring buffer close by 3 frames", t);
      }
      PENDING_RETIRE.add(new PendingRetire(buffer, fence, fence == null ? 3 : 0));
      io.github.aeterna.Diagnostics.notePendingRetire(PENDING_RETIRE.size());
   }

   /**
    * Polls pending retirement fences once per frame (non-blocking) and closes completed buffers.
    */
   public static void pollRetired() {
      if (PENDING_RETIRE.isEmpty()) {
         return;
      }
      Iterator<PendingRetire> it = PENDING_RETIRE.iterator();
      while (it.hasNext()) {
         PendingRetire pending = it.next();
         boolean completed;
         if (pending.fence == null) {
            completed = --pending.fallbackFrames <= 0;
         } else {
            try {
               completed = pending.fence.awaitCompletion(0L);
            } catch (Throwable t) {
               Aeterna.LOG.warn("Failed to poll GPU retirement fence; deferring buffer close", t);
               completed = false;
            }
         }
         if (completed) {
            closeEntry(pending);
            it.remove();
         }
      }
   }

   /**
    * Forces completion or closure of all retired buffers and staging memory (e.g., world exit or close).
    */
   public static void closeAll() {
      for (int i = 0, n = PENDING_RETIRE.size(); i < n; i++) {
         PendingRetire pending = PENDING_RETIRE.get(i);
         try {
            if (pending.fence != null) {
               pending.fence.awaitCompletion(GpuFence.NO_TIMEOUT);
            }
         } catch (Throwable ignored) {
         }
         closeEntry(pending);
      }
      PENDING_RETIRE.clear();

      if (stagingDirect != null) {
         MemoryUtil.memFree(stagingDirect);
         stagingDirect = null;
      }
   }

   static int alignUp(int bytes) {
      return Math.max(BUFFER_ALIGNMENT, ((bytes + BUFFER_ALIGNMENT - 1) / BUFFER_ALIGNMENT) * BUFFER_ALIGNMENT);
   }

   /**
    * Pure helper for unit testing fence-gated retirement without needing a live Vulkan device.
    */
   static int drainCompleted(List<PendingRetireEntry> queue, LongSupplier waitZeroNs, java.util.function.Consumer<Object> closer) {
      int closed = 0;
      Iterator<PendingRetireEntry> it = queue.iterator();
      while (it.hasNext()) {
         PendingRetireEntry entry = it.next();
         if (entry.poll.getAsLong() != 0L) {
            closer.accept(entry.resource);
            it.remove();
            closed++;
         }
      }
      return closed;
   }

   private static ByteBuffer ensureStaging(int minBytes) {
      ByteBuffer current = stagingDirect;
      if (current == null || current.capacity() < minBytes) {
         int newCap = Math.max(65536, alignUp(minBytes));
         if (current != null) {
            MemoryUtil.memFree(current);
         }
         current = MemoryUtil.memAlloc(newCap);
         stagingDirect = current;
      }
      return current;
   }

   private static void closeEntry(PendingRetire pending) {
      try {
         if (pending.fence != null) {
            pending.fence.close();
         }
      } catch (Throwable t) {
         Aeterna.LOG.warn("Failed to close GPU retirement fence", t);
      }
      try {
         if (!pending.buffer.isClosed()) {
            liveBytes = Math.max(0L, liveBytes - pending.buffer.size());
            liveBuffers = Math.max(0, liveBuffers - 1);
            pending.buffer.close();
         }
      } catch (Throwable t) {
         Aeterna.LOG.warn("Failed to close retired GPU buffer", t);
      }
   }

   static final class PendingRetire {
      final GpuBuffer buffer;
      final @Nullable GpuFence fence;
      int fallbackFrames;

      PendingRetire(GpuBuffer buffer, @Nullable GpuFence fence, int fallbackFrames) {
         this.buffer = buffer;
         this.fence = fence;
         this.fallbackFrames = fallbackFrames;
      }
   }

   static final class PendingRetireEntry {
      final Object resource;
      final LongSupplier poll;

      PendingRetireEntry(Object resource, LongSupplier poll) {
         this.resource = resource;
         this.poll = poll;
      }
   }
}
