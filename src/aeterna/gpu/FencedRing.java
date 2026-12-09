package io.github.aeterna.gpu;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.GpuFence;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.renderer.MappableRingBuffer;
import org.jspecify.annotations.Nullable;

/**
 * One per-frame upload target: vanilla's triple-buffered MappableRingBuffer (a fence per slot, so a slot is only rewritten after
 * the GPU finished the frame that read it), grown to the next power of two when a frame needs more. A ring that is replaced (grow)
 * or closed is RETIRED, not closed: it is closed only once a fence created at retire time has signalled, i.e. after every frame
 * that may still read it finished on the GPU (it used to be closed one frame later, while up to two in-flight frames could still
 * read it). Steady state creates nothing.
 */
public final class FencedRing {
   // no fence could be created: closed after this many polls (= vanilla MappableRingBuffer.BUFFER_COUNT, its frames in flight)
   static final int NO_FENCE_POLLS = 3;

   private static final class Retired {
      final MappableRingBuffer ring;
      final @Nullable GpuFence fence;
      int pollsLeft = NO_FENCE_POLLS;

      Retired(MappableRingBuffer ring, @Nullable GpuFence fence) {
         this.ring = ring;
         this.fence = fence;
      }
   }

   // render thread only; polled by every upload and by RetainedModelEngine once per level frame
   private static final List<Retired> RETIRED = new ArrayList<>(4);
   public static long retiredTotal;
   public static long retiredClosed;

   private final String label;
   private final int usage;
   private final int minBytes;
   private @Nullable MappableRingBuffer ring;
   public long grows;
   public int capacity;

   public FencedRing(String label, int usage, int minBytes) {
      this.label = label;
      this.usage = usage;
      this.minBytes = minBytes;
   }

   /** Copies {@code bytes} of {@code staging} into this frame's ring slot; null when the map / copy failed (logged by the caller). */
   public @Nullable GpuBufferSlice upload(ByteBuffer staging, int bytes) throws RuntimeException {
      pollRetired();
      MappableRingBuffer r = this.ring;
      if (r == null || r.size() < bytes) {
         int cap = Integer.highestOneBit(Math.max(bytes, this.minBytes) - 1) << 1;
         if (r != null) {
            retire(r);
         }
         String l = this.label;
         r = new MappableRingBuffer(() -> l, this.usage, cap);
         this.ring = r;
         this.capacity = cap;
         this.grows++;
      } else {
         r.rotate();
      }
      GpuBuffer buffer = r.currentBuffer();
      try (GpuBufferSlice.MappedView view = buffer.slice(0L, bytes).map(false, true)) {
         ByteBuffer dst = view.data();
         ByteBuffer src = staging.duplicate().order(ByteOrder.nativeOrder());
         src.position(0).limit(bytes);
         dst.put(src);
      }
      return buffer.slice(0L, bytes);
   }

   public void close() {
      if (this.ring != null) {
         retire(this.ring);
         this.ring = null;
      }
      this.capacity = 0;
   }

   private static void retire(MappableRingBuffer r) {
      GpuFence fence = null;
      try {
         fence = RenderSystem.getDevice().createCommandEncoder().createFence();
      } catch (Throwable t) {
         io.github.aeterna.Aeterna.LOG.warn("[Retained][Ring] kind=fenceFailed -> ring closed after " + NO_FENCE_POLLS + " polls instead", t);
      }
      RETIRED.add(new Retired(r, fence));
      retiredTotal++;
   }

   /** Non-blocking: closes every retired ring whose fence signalled. */
   public static void pollRetired() {
      for (int i = RETIRED.size() - 1; i >= 0; i--) {
         Retired r = RETIRED.get(i);
         boolean done;
         try {
            done = r.fence == null ? --r.pollsLeft <= 0 : r.fence.awaitCompletion(0L);
         } catch (Throwable t) {
            done = false;
         }
         if (done) {
            try {
               if (r.fence != null) {
                  r.fence.close();
               }
               r.ring.close();
            } catch (Throwable t) {
               io.github.aeterna.Aeterna.LOG.warn("[Retained][Ring] kind=closeFailed", t);
            }
            RETIRED.remove(i);
            retiredClosed++;
         }
      }
   }

   /** Device close / engine off: waits for every retired ring's fence and closes it. */
   public static void closeRetired() {
      for (int i = 0, n = RETIRED.size(); i < n; i++) {
         Retired r = RETIRED.get(i);
         try {
            if (r.fence != null) {
               r.fence.awaitCompletion(GpuFence.NO_TIMEOUT);
               r.fence.close();
            }
            r.ring.close();
         } catch (Throwable t) {
            io.github.aeterna.Aeterna.LOG.warn("[Retained][Ring] kind=closeFailed", t);
         }
         retiredClosed++;
      }
      RETIRED.clear();
   }

   public static int retiredPending() {
      return RETIRED.size();
   }
}
