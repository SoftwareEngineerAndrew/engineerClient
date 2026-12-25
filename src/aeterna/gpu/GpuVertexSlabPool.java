package io.github.aeterna.gpu;

import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * Shared 256 KiB vertex slab suballocator for small GPU-retained meshes (items, rigid stands/skulls, cells).
 * Eliminates thousands of individual 4 KiB vmaCreateBuffer calls during busy Hub/Island/Dungeon loads.
 */
public final class GpuVertexSlabPool {
   public static final int SLAB_CAPACITY = 262_144;
   public static final int MAX_SLAB_ALLOC = 65_536;
   private static final int ALIGNMENT = 64;

   private static final Map<String, Slab> ACTIVE_BY_POOL = new HashMap<>(8);
   private static final List<Slab> ALL_SLABS = new ArrayList<>(16);
   // bumped by every release / slab retire: an Allocation's isClosed() can only turn true after a bump (a buffer is closed only
   // after its allocation was released or its slab retired)
   public static long closeEpoch;
   // R1: interned slab bind slices created (one per slab and residue)
   public static long residueSlices;

   private GpuVertexSlabPool() {
   }

   public static Allocation allocate(String poolLabel, int sizeBytes) {
      if (sizeBytes <= 0) {
         throw new IllegalArgumentException("sizeBytes must be > 0");
      }
      int aligned = alignUp(sizeBytes);
      if (aligned > MAX_SLAB_ALLOC) {
         GpuBuffer dedicated = GpuRetainedPool.createVertexBuffer(poolLabel, sizeBytes);
         return new Allocation(null, dedicated, 0, sizeBytes);
      }

      Slab current = ACTIVE_BY_POOL.get(poolLabel);
      if (current == null || current.retired || current.buffer.isClosed() || current.usedBytes + aligned > SLAB_CAPACITY) {
         if (current != null && !current.retired && current.liveAllocs <= 0) {
            retireSlab(current);
         }
         GpuBuffer buf = GpuRetainedPool.createVertexBuffer(poolLabel + "Slab", SLAB_CAPACITY);
         current = new Slab(poolLabel, buf);
         ACTIVE_BY_POOL.put(poolLabel, current);
         ALL_SLABS.add(current);
      }

      int offset = current.usedBytes;
      current.usedBytes += aligned;
      current.liveAllocs++;
      return new Allocation(current, current.buffer, offset, sizeBytes);
   }

   static int alignUp(int bytes) {
      return (bytes + (ALIGNMENT - 1)) & ~(ALIGNMENT - 1);
   }

   private static void retireSlab(Slab slab) {
      if (slab.retired) {
         return;
      }
      slab.retired = true;
      closeEpoch++;
      if (ACTIVE_BY_POOL.get(slab.poolLabel) == slab) {
         ACTIVE_BY_POOL.remove(slab.poolLabel);
      }
      ALL_SLABS.remove(slab);
      GpuRetainedPool.retire(slab.buffer);
   }

   public static void closeAll() {
      for (int i = 0, n = ALL_SLABS.size(); i < n; i++) {
         Slab slab = ALL_SLABS.get(i);
         if (!slab.retired) {
            slab.retired = true;
            closeEpoch++;
            GpuRetainedPool.retire(slab.buffer);
         }
      }
      ALL_SLABS.clear();
      ACTIVE_BY_POOL.clear();
   }

   public static int activeSlabCount() {
      return ALL_SLABS.size();
   }

   static final class Slab {
      final String poolLabel;
      final GpuBuffer buffer;
      int usedBytes;
      int liveAllocs;
      boolean retired;
      // R1: bind slices by residue (index = offset into the slab, < the largest stride seen)
      GpuBufferSlice[] residues = new GpuBufferSlice[0];

      Slab(String poolLabel, GpuBuffer buffer) {
         this.poolLabel = poolLabel;
         this.buffer = buffer;
      }

      GpuBufferSlice residueSlice(int residue) {
         if (residue >= this.residues.length) {
            this.residues = java.util.Arrays.copyOf(this.residues, residue + 1);
         }
         GpuBufferSlice s = this.residues[residue];
         if (s == null) {
            s = this.buffer.slice(residue, SLAB_CAPACITY - residue);
            this.residues[residue] = s;
            residueSlices++;
         }
         return s;
      }
   }

   public static final class Allocation {
      private final @Nullable Slab slab;
      public final GpuBuffer buffer;
      public final int byteOffset;
      public final int byteLength;
      private boolean released;

      Allocation(@Nullable Slab slab, GpuBuffer buffer, int byteOffset, int byteLength) {
         this.slab = slab;
         this.buffer = buffer;
         this.byteOffset = byteOffset;
         this.byteLength = byteLength;
      }

      public GpuBufferSlice slice(int relativeOffset, int length) {
         return this.buffer.slice((long)this.byteOffset + relativeOffset, length);
      }

      public GpuBufferSlice wholeSlice() {
         return this.buffer.slice(this.byteOffset, this.byteLength);
      }

      /**
       * R1: the slice to bind for drawing this allocation's vertices (format of {@code stride} bytes) with {@link #baseVertex}:
       * the slab bound from offset (byteOffset mod stride), interned per (slab, residue), so draws from one slab share one bound
       * slice and GpuPassState skips the rebind. Both backends bind buffer + offset only (no length: VulkanRenderPass
       * vkCmdBindVertexBuffers, GlRenderPass) and pass drawIndexed's 4th argument as the vertex offset (vkCmdDrawIndexed
       * vertexOffset / GL base vertex). Every attribute address stays the one the per-allocation bind gave (residue and byteOffset
       * are congruent mod the stride), so alignment is unchanged. A stride not a multiple of 4 or a dedicated buffer binds the
       * allocation itself (baseVertex 0). Call once per mesh, not per frame (first call per residue allocates the slice).
       */
      public GpuBufferSlice bindSlice(int stride) {
         if (this.slab == null || stride <= 0 || (stride & 3) != 0) {
            return this.wholeSlice();
         }
         return this.slab.residueSlice(this.byteOffset % stride);
      }

      /** The stride of {@code bytes} holding exactly {@code vertexCount} vertices, 0 (= bind the allocation itself) otherwise. */
      public static int exactStride(int bytes, int vertexCount) {
         return vertexCount > 0 && bytes % vertexCount == 0 ? bytes / vertexCount : 0;
      }

      public int baseVertex(int stride) {
         if (this.slab == null || stride <= 0 || (stride & 3) != 0) {
            return 0;
         }
         return this.byteOffset / stride;
      }

      public boolean isClosed() {
         return this.released || this.buffer.isClosed() || (this.slab != null && this.slab.retired);
      }

      public void release() {
         if (this.released) {
            return;
         }
         this.released = true;
         closeEpoch++;
         if (this.slab == null) {
            GpuRetainedPool.retire(this.buffer);
            return;
         }
         this.slab.liveAllocs--;
         if (this.slab.liveAllocs <= 0 && ACTIVE_BY_POOL.get(this.slab.poolLabel) != this.slab) {
            retireSlab(this.slab);
         }
      }
   }
}
