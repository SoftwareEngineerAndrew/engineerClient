package io.github.aeterna.gpu;

import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import java.nio.ByteBuffer;
import net.minecraft.client.renderer.MappableRingBuffer;
import org.jspecify.annotations.Nullable;

/**
 * Per-frame GPU stream (instances, transform records, sorted indices): a vanilla MappableRingBuffer (three buffers, a fence per
 * slot), capacity grows by powers of two. Slices are cached per ring buffer, so steady state creates no buffers or slices.
 * At most one write per frame.
 */
final class OverlayStreamRing {
   static final int SLOTS = 3; // = MappableRingBuffer's buffer count

   final String label;
   private final @GpuBuffer.Usage int usage;
   private final int minBytes;
   private @Nullable MappableRingBuffer ring;
   private @Nullable MappableRingBuffer retiring;
   private final @Nullable GpuBuffer[] buffers = new GpuBuffer[SLOTS];
   private final @Nullable GpuBufferSlice[] whole = new GpuBufferSlice[SLOTS];
   private int blockSize;
   private final @Nullable GpuBufferSlice[][] blocks = new GpuBufferSlice[SLOTS][];
   private int current = -1;
   private int capacity;
   private boolean usedSinceRotate;

   long writes;
   long bytes;
   long grows;
   long sliceCreates;
   int peakBytes;

   OverlayStreamRing(String label, @GpuBuffer.Usage int usage, int minBytes) {
      this.label = label;
      this.usage = usage | GpuBuffer.USAGE_MAP_WRITE;
      this.minBytes = minBytes;
   }

   /** Smallest power of two >= max(bytes, min). Pure (tests). */
   static int capacityFor(int bytes, int min) {
      int b = Math.max(bytes, Math.max(min, 1));
      int cap = Integer.highestOneBit(b);
      return cap == b ? cap : cap << 1;
   }

   int capacity() {
      return this.capacity;
   }

   /** Writes [0, bytes) of src into this frame's slot (one map, one bulk copy); src is cleared. Before the frame's draws. */
   void write(ByteBuffer src, int bytes) {
      if (bytes <= 0) {
         return;
      }
      if (this.retiring != null) {
         // grown out last frame: closed one frame later, like vanilla DynamicGpuDataStorageMapped's old buffers
         this.retiring.close();
         this.retiring = null;
      }
      MappableRingBuffer r = this.ring;
      if (r == null || this.capacity < bytes) {
         int cap = capacityFor(bytes, this.minBytes);
         this.retiring = r;
         String l = this.label;
         r = new MappableRingBuffer(() -> l, this.usage, cap);
         this.ring = r;
         this.capacity = cap;
         this.grows++;
         for (int i = 0; i < SLOTS; i++) {
            this.buffers[i] = null;
            this.whole[i] = null;
            this.blocks[i] = null;
         }
      } else if (this.usedSinceRotate) {
         r.rotate();
      }
      GpuBuffer buffer = r.currentBuffer();
      this.current = slotOf(buffer);
      src.limit(bytes).position(0);
      try (GpuBufferSlice.MappedView view = buffer.slice(0L, bytes).map(false, true)) {
         view.data().put(src);
      } finally {
         src.clear();
      }
      this.usedSinceRotate = true;
      this.writes++;
      this.bytes += bytes;
      this.peakBytes = Math.max(this.peakBytes, bytes);
   }

   @Nullable GpuBuffer buffer() {
      return this.current < 0 ? null : this.buffers[this.current];
   }

   /** Uncached slice of the current buffer (devices without nonZeroFirstInstance). */
   @Nullable GpuBufferSlice slice(long offset, long length) {
      GpuBuffer b = buffer();
      return b == null ? null : b.slice(offset, length);
   }

   private int slotOf(GpuBuffer buffer) {
      for (int i = 0; i < SLOTS; i++) {
         if (this.buffers[i] == buffer) {
            return i;
         }
      }
      for (int i = 0; i < SLOTS; i++) {
         if (this.buffers[i] == null) {
            this.buffers[i] = buffer;
            return i;
         }
      }
      for (int i = 0; i < SLOTS; i++) {
         this.buffers[i] = null;
         this.whole[i] = null;
         this.blocks[i] = null;
      }
      this.buffers[0] = buffer;
      return 0;
   }

   /** The whole current buffer (vertex binding; draws pick their range with firstInstance / firstIndex). */
   @Nullable GpuBufferSlice wholeSlice() {
      int c = this.current;
      if (c < 0 || this.buffers[c] == null) {
         return null;
      }
      GpuBufferSlice s = this.whole[c];
      if (s == null) {
         s = this.buffers[c].slice(0L, this.capacity);
         this.whole[c] = s;
         this.sliceCreates++;
      }
      return s;
   }

   /** Fixed-size block i of the current buffer (UBO record binding), cached per buffer. */
   @Nullable GpuBufferSlice block(int i, int size) {
      int c = this.current;
      if (c < 0 || this.buffers[c] == null) {
         return null;
      }
      if (size != this.blockSize) {
         this.blockSize = size;
         for (int k = 0; k < SLOTS; k++) {
            this.blocks[k] = null;
         }
      }
      GpuBufferSlice[] row = this.blocks[c];
      int n = this.capacity / size;
      if (row == null || row.length != n) {
         row = new GpuBufferSlice[n];
         this.blocks[c] = row;
      }
      if (i < 0 || i >= n) {
         return null;
      }
      GpuBufferSlice s = row[i];
      if (s == null) {
         s = this.buffers[c].slice((long)i * size, size);
         row[i] = s;
         this.sliceCreates++;
      }
      return s;
   }

   void close() {
      if (this.ring != null) {
         this.ring.close();
         this.ring = null;
      }
      if (this.retiring != null) {
         this.retiring.close();
         this.retiring = null;
      }
      for (int i = 0; i < SLOTS; i++) {
         this.buffers[i] = null;
         this.whole[i] = null;
         this.blocks[i] = null;
      }
      this.current = -1;
      this.capacity = 0;
      this.usedSinceRotate = false;
   }
}
