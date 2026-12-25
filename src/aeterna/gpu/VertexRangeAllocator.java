package io.github.aeterna.gpu;

import java.util.Arrays;

/**
 * First-fit range allocator over one arena (units: whole vertices) with coalescing frees. Pure (no GPU): the ranges a freed mesh
 * leaves behind are reused by later meshes instead of piling up as dead space (the bump slab's fragmentation). Free ranges are kept
 * sorted by start in two parallel int arrays; allocation and free are O(free ranges) and only happen when a mesh is built or
 * evicted, never per frame.
 */
public final class VertexRangeAllocator {
   private int[] start = new int[16];
   private int[] length = new int[16];
   private int count;
   private int capacity;
   private int used;

   public int capacity() {
      return this.capacity;
   }

   public int used() {
      return this.used;
   }

   public int freeRanges() {
      return this.count;
   }

   /** Largest single free range (what one allocation can get without growing). */
   public int largestFree() {
      int best = 0;
      for (int i = 0; i < this.count; i++) {
         best = Math.max(best, this.length[i]);
      }
      return best;
   }

   /** Extends the arena to {@code newCapacity} vertices; the added tail becomes free (coalesced with a free range ending at the old end). */
   public void grow(int newCapacity) {
      if (newCapacity <= this.capacity) {
         return;
      }
      int old = this.capacity;
      this.capacity = newCapacity;
      this.insertFree(old, newCapacity - old);
   }

   /** Start vertex of a range of {@code n} vertices, or -1 when no free range is large enough (caller grows). */
   public int allocate(int n) {
      if (n <= 0) {
         throw new IllegalArgumentException("n must be > 0");
      }
      for (int i = 0; i < this.count; i++) {
         if (this.length[i] >= n) {
            int s = this.start[i];
            if (this.length[i] == n) {
               this.removeAt(i);
            } else {
               this.start[i] += n;
               this.length[i] -= n;
            }
            this.used += n;
            return s;
         }
      }
      return -1;
   }

   public void free(int s, int n) {
      if (n <= 0) {
         return;
      }
      if (s < 0 || s + n > this.capacity) {
         throw new IllegalArgumentException("range " + s + "+" + n + " outside arena of " + this.capacity);
      }
      this.used -= n;
      this.insertFree(s, n);
   }

   /** Every vertex is free again (arena reset); capacity kept. */
   public void reset() {
      this.count = 0;
      this.used = 0;
      if (this.capacity > 0) {
         this.insertFree(0, this.capacity);
      }
   }

   private void insertFree(int s, int n) {
      int i = 0;
      while (i < this.count && this.start[i] < s) {
         i++;
      }
      if (i > 0 && this.start[i - 1] + this.length[i - 1] > s || i < this.count && s + n > this.start[i]) {
         throw new IllegalStateException("double free / overlap at " + s + "+" + n);
      }
      boolean mergeLeft = i > 0 && this.start[i - 1] + this.length[i - 1] == s;
      boolean mergeRight = i < this.count && s + n == this.start[i];
      if (mergeLeft && mergeRight) {
         this.length[i - 1] += n + this.length[i];
         this.removeAt(i);
      } else if (mergeLeft) {
         this.length[i - 1] += n;
      } else if (mergeRight) {
         this.start[i] = s;
         this.length[i] += n;
      } else {
         if (this.count == this.start.length) {
            this.start = Arrays.copyOf(this.start, this.count * 2);
            this.length = Arrays.copyOf(this.length, this.count * 2);
         }
         System.arraycopy(this.start, i, this.start, i + 1, this.count - i);
         System.arraycopy(this.length, i, this.length, i + 1, this.count - i);
         this.start[i] = s;
         this.length[i] = n;
         this.count++;
      }
   }

   private void removeAt(int i) {
      System.arraycopy(this.start, i + 1, this.start, i, this.count - i - 1);
      System.arraycopy(this.length, i + 1, this.length, i, this.count - i - 1);
      this.count--;
   }
}
