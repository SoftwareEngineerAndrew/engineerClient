package io.github.aeterna.gpu;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.commands.GpuFence;
import com.mojang.renderpearl.api.vertex.VertexFormat;
import io.github.aeterna.Aeterna;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * Every retained ModelPart mesh of one vertex format in ONE GPU vertex buffer, so a slot's instanced draws bind one vertex buffer
 * and can be issued as one multi-draw-indirect call (each command's vertexOffset = the mesh's first vertex).
 *
 * <p>Ranges come from a first-fit coalescing {@link VertexRangeAllocator} (a freed mesh's range is reused, no slab fragmentation).
 * A range freed by eviction is only reusable after a fence created after the freeing frame's submission has signalled (the GPU may
 * still draw the old mesh from it). Growth makes a new buffer of the next pool size and uploads every live mesh from its CPU copy in
 * one write; the old buffer is retired through {@link GpuRetainedPool#retire} (fenced). Uploads happen in {@link #flush} only (start
 * of the level frame and right before vanilla's staged upload), never mid-draw. Render thread only.
 */
final class ModelMeshArena {
   final VertexFormat format;
   final int stride;
   final String label;
   private VertexRangeAllocator alloc = new VertexRangeAllocator();
   private @Nullable GpuBuffer buffer;
   // bumps whenever the buffer object changes (grow / release): the frame's validation compares it
   int bufferGen;
   // every non-retired, non-empty mesh of this format (ranged or waiting for one)
   private final List<RetainedModelEngine.Mesh> members = new ArrayList<>(1024);
   private final List<RetainedModelEngine.Mesh> pending = new ArrayList<>(256);
   // eviction frees waiting for their fence (batch b = ranges [batchFrom(b), batchEnd[b]) guarded by fences[b])
   private int[] freeStart = new int[64];
   private int[] freeLen = new int[64];
   private int freeCount;
   private final List<GpuFence> fences = new ArrayList<>(4);
   private int[] batchEnd = new int[4];
   // upload failure: no retry until the next arena event (eviction freed space, reload, release) clears it
   boolean failed;

   // counters
   long grows;
   long uploads;
   long uploadBytes;
   long uploadFailures;
   long deferredFrees;
   long fencedFreesApplied;

   ModelMeshArena(VertexFormat format) {
      this.format = format;
      this.stride = format.getVertexSize();
      this.label = "AeternaModelArena/" + format;
   }

   @Nullable GpuBuffer buffer() {
      return this.buffer;
   }

   int memberCount() {
      return this.members.size();
   }

   int pendingCount() {
      return this.pending.size();
   }

   int capacityVertices() {
      return this.alloc.capacity();
   }

   int usedVertices() {
      return this.alloc.used();
   }

   int freeRanges() {
      return this.alloc.freeRanges();
   }

   int fencedFreesWaiting() {
      return this.freeCount;
   }

   void add(RetainedModelEngine.Mesh mesh) {
      mesh.firstVertex = -1;
      mesh.uploaded = false;
      this.members.add(mesh);
      this.pending.add(mesh);
   }

   /** Eviction: the mesh's range becomes reusable once the frames that may still draw it are done. */
   void remove(RetainedModelEngine.Mesh mesh) {
      this.members.remove(mesh);
      this.pending.remove(mesh);
      if (mesh.firstVertex >= 0) {
         if (this.freeCount == this.freeStart.length) {
            this.freeStart = java.util.Arrays.copyOf(this.freeStart, this.freeCount * 2);
            this.freeLen = java.util.Arrays.copyOf(this.freeLen, this.freeCount * 2);
         }
         this.freeStart[this.freeCount] = mesh.firstVertex;
         this.freeLen[this.freeCount] = mesh.vertexCount;
         this.freeCount++;
         this.deferredFrees++;
      }
      mesh.firstVertex = -1;
      mesh.uploaded = false;
      this.failed = false;
   }

   private int fencedUpTo() {
      return this.fences.isEmpty() ? 0 : this.batchEnd[this.fences.size() - 1];
   }

   /** Ranges whose fence signalled go back to the allocator; a new fence covers this frame's new frees. Non-blocking. */
   private void pollFrees() {
      int applied = 0;
      while (!this.fences.isEmpty()) {
         GpuFence f = this.fences.get(0);
         boolean done;
         try {
            done = f.awaitCompletion(0L);
         } catch (Throwable t) {
            done = false;
         }
         if (!done) {
            break;
         }
         f.close();
         int end = this.batchEnd[0];
         for (int i = applied; i < end; i++) {
            this.alloc.free(this.freeStart[i], this.freeLen[i]);
            this.fencedFreesApplied++;
         }
         applied = end;
         this.fences.remove(0);
         System.arraycopy(this.batchEnd, 1, this.batchEnd, 0, this.fences.size());
      }
      if (applied > 0) {
         int left = this.freeCount - applied;
         System.arraycopy(this.freeStart, applied, this.freeStart, 0, left);
         System.arraycopy(this.freeLen, applied, this.freeLen, 0, left);
         this.freeCount = left;
         for (int b = 0; b < this.fences.size(); b++) {
            this.batchEnd[b] -= applied;
         }
      }
      if (this.freeCount > this.fencedUpTo()) {
         try {
            GpuFence f = RenderSystem.getDevice().createCommandEncoder().createFence();
            if (this.fences.size() == this.batchEnd.length) {
               this.batchEnd = java.util.Arrays.copyOf(this.batchEnd, this.batchEnd.length * 2);
            }
            this.batchEnd[this.fences.size()] = this.freeCount;
            this.fences.add(f);
         } catch (Throwable t) {
            Aeterna.LOG.warn("[EntityModel][Arena] kind=fenceFailed arena={} -> freed ranges wait for the next grow", this.label, t);
         }
      }
   }

   /** Gives every pending mesh a range and uploads it. False = upload failed (meshes stay pending; {@link #failed} set). */
   boolean flush() {
      this.pollFrees();
      if (this.pending.isEmpty()) {
         return true;
      }
      if (this.failed) {
         return false;
      }
      try {
         boolean grow = this.buffer == null;
         int unranged = 0;
         for (int i = 0, n = this.pending.size(); i < n; i++) {
            RetainedModelEngine.Mesh m = this.pending.get(i);
            if (m.firstVertex < 0) {
               int s = grow ? -1 : this.alloc.allocate(m.vertexCount);
               if (s < 0) {
                  grow = true;
                  unranged += m.vertexCount;
               } else {
                  m.firstVertex = s;
               }
            }
         }
         if (grow) {
            this.grow(unranged);
         } else {
            for (int i = 0, n = this.pending.size(); i < n; i++) {
               RetainedModelEngine.Mesh m = this.pending.get(i);
               GpuRetainedPool.uploadBytes(this.buffer, (long)m.firstVertex * this.stride, m.local);
               m.uploaded = true;
               this.uploads++;
               this.uploadBytes += m.local.length;
            }
         }
         this.pending.clear();
         return true;
      } catch (Throwable t) {
         this.failed = true;
         this.uploadFailures++;
         Aeterna.LOG.error("[EntityModel][Arena] kind=uploadFailed arena={} pending={} error={} -> those meshes' submits stay on vanilla's path until the next arena event (eviction, reload, release)",
            this.label, this.pending.size(), t.toString());
         return false;
      }
   }

   // New buffer: old capacity + every unranged vertex, rounded to the pool's size class (GpuRetainedPool.createVertexBuffer); ranges
   // keep their offsets, so meshes ranged earlier stay valid; frees waiting for a fence apply at once (the new buffer was never read).
   private void grow(int unranged) {
      for (int b = 0; b < this.fences.size(); b++) {
         this.fences.get(b).close();
      }
      this.fences.clear();
      for (int i = 0; i < this.freeCount; i++) {
         this.alloc.free(this.freeStart[i], this.freeLen[i]);
         this.fencedFreesApplied++;
      }
      this.freeCount = 0;
      int needVertices = this.alloc.capacity() + unranged;
      GpuBuffer next = GpuRetainedPool.createVertexBuffer(this.label, Math.max(1, needVertices) * this.stride);
      int capacity = (int)(next.size() / this.stride);
      this.alloc.grow(capacity);
      int high = 0;
      for (int i = 0, n = this.members.size(); i < n; i++) {
         RetainedModelEngine.Mesh m = this.members.get(i);
         if (m.firstVertex < 0) {
            int s = this.alloc.allocate(m.vertexCount);
            if (s < 0) {
               throw new IllegalStateException("arena grow left " + m.vertexCount + " vertices unranged (capacity " + capacity + ")");
            }
            m.firstVertex = s;
         }
         high = Math.max(high, m.firstVertex + m.vertexCount);
      }
      byte[] image = new byte[high * this.stride];
      for (int i = 0, n = this.members.size(); i < n; i++) {
         RetainedModelEngine.Mesh m = this.members.get(i);
         System.arraycopy(m.local, 0, image, m.firstVertex * this.stride, m.local.length);
      }
      if (image.length > 0) {
         GpuRetainedPool.uploadBytes(next, 0L, image);
      }
      GpuBuffer old = this.buffer;
      this.buffer = next;
      this.bufferGen++;
      for (int i = 0, n = this.members.size(); i < n; i++) {
         this.members.get(i).uploaded = true;
      }
      if (old != null) {
         GpuRetainedPool.retire(old);
      }
      this.grows++;
      this.uploads++;
      this.uploadBytes += image.length;
      if (io.github.aeterna.Tunables.devLogging) {
         Aeterna.LOG.info("[EntityModel][Arena] kind=grow arena={} meshes={} capacityVertices={} usedVertices={} imageKB={} oldBuffer={}",
            this.label, this.members.size(), capacity, this.alloc.used(), image.length / 1024, old == null ? "none" : "retired(fenced)");
      }
   }

   /** GPU side dropped (engine off / disabled); CPU copies kept, so the next flush re-uploads everything in one write. */
   void releaseGpu() {
      for (int b = 0; b < this.fences.size(); b++) {
         this.fences.get(b).close();
      }
      this.fences.clear();
      this.freeCount = 0;
      if (this.buffer != null) {
         GpuRetainedPool.retire(this.buffer);
         this.buffer = null;
         this.bufferGen++;
      }
      // capacity 0: the next flush grows from scratch
      this.alloc = new VertexRangeAllocator();
      this.pending.clear();
      for (int i = 0, n = this.members.size(); i < n; i++) {
         RetainedModelEngine.Mesh m = this.members.get(i);
         m.firstVertex = -1;
         m.uploaded = false;
         this.pending.add(m);
      }
      this.failed = false;
   }

   void clearFailure() {
      this.failed = false;
   }
}
