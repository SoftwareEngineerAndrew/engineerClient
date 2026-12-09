package io.github.aeterna.gpu;

import com.mojang.renderpearl.api.buffers.GpuBuffer;
import io.github.aeterna.Aeterna;
import net.minecraft.client.renderer.MappableRingBuffer;
import org.jspecify.annotations.Nullable;

/**
 * Keeps Sodium's per-renderer GPU buffers across renderer rebuilds (every level swap / dungeon entry runs
 * SodiumWorldRenderer.initRenderer, which used to create a fresh "Indirect ring buffer" (3 x 512 KB+) and fresh
 * "Arena buffer"s (16-256 MB each) while the old renderer closed identical ones), the way SodiumUniformPool keeps the
 * uniform buffers.
 *
 * Indirect ring (VKIndirectContext): the old context's ring is kept on delete and handed to the next context's first
 * recreateRingBuffer if it is at least the requested size. No rotate on release/acquire: the new renderer's first
 * prepareRender rotates (fence on the current submit) before anything writes, exactly as with a fresh ring, so a slot the
 * GPU may still read from the last frame of the old renderer is never written (SodiumUniformPool's rapid-warp caveat).
 *
 * Arena buffers (ArenaAggregator): every buffer the old renderer closes while its RenderRegionManager is being deleted
 * (shared arenas, dedicated arenas, the aggregator's own free list) is kept, up to FREE_BUFFERS (Sodium's own free-list size,
 * ArenaAggregator.freeBuffers); the next renderer's getBufferOfSizeAtLeast takes one with Sodium's reuse rule (size >= bytes,
 * size <= bytes * MAX_BUFFER_REUSE_SIZE_FACTOR) before creating a buffer. Leftovers of an older generation are closed when a
 * newer teardown pools its buffers, so at most one renderer's worth is ever held.
 *
 * Render thread only. Off (or Render Engine off) = every buffer created and closed as Sodium does.
 */
public final class SodiumRendererPool {
   private SodiumRendererPool() {}

   // Sodium ArenaAggregator constants (0.9.4): free-list length and its reuse size factor.
   public static final int FREE_BUFFERS = 8;
   public static final float MAX_BUFFER_REUSE_SIZE_FACTOR = 1.4F;

   public static volatile boolean enabled = true;

   private static @Nullable MappableRingBuffer pooledRing;
   private static int pooledRingSize;

   private static final GpuBuffer[] ARENAS = new GpuBuffer[FREE_BUFFERS];
   private static final int[] ARENA_GENERATION = new int[FREE_BUFFERS];
   private static int generation;
   private static int teardownDepth;

   // --- counters (session totals): Chunk Build HUD + /aeterna prof chunkBuild.pools
   public static long ringsCreated;
   public static long ringsReused;
   public static long ringBytesCreated;
   public static long ringBytesReused;
   public static long ringsClosed;
   public static long arenasCreated;
   public static long arenasReused;
   public static long arenaBytesCreated;
   public static long arenaBytesReused;
   public static long arenasPooled;
   public static long arenasClosedUnclaimed;
   public static long arenasClosedOverflow;

   private static boolean on() {
      return enabled && Aeterna.enabled;
   }

   // a teardown with no level (disconnect: Minecraft clears the level before the renderer) has no next renderer to hand to
   private static boolean keep() {
      return on() && net.minecraft.client.Minecraft.getInstance().level != null;
   }

   // ---------------------------------------------------------------- indirect ring

   public static @Nullable MappableRingBuffer acquireRing(int size) {
      MappableRingBuffer ring = pooledRing;
      if (ring == null) {
         return null;
      }
      if (!on() || pooledRingSize < size) {
         pooledRing = null;
         ring.close();
         ringsClosed++;
         return null;
      }
      pooledRing = null;
      ringsReused++;
      ringBytesReused += 3L * pooledRingSize;
      return ring;
   }

   public static void noteRingCreated(int size) {
      ringsCreated++;
      ringBytesCreated += 3L * size;
   }

   // true = kept (caller must not close it)
   public static boolean releaseRing(MappableRingBuffer ring) {
      if (!keep()) {
         return false;
      }
      MappableRingBuffer prev = pooledRing;
      if (prev == ring) {
         return true;
      }
      if (prev != null) {
         // keep the bigger one: a grown ring serves any later request
         if (pooledRingSize >= ring.size()) {
            return false;
         }
         prev.close();
         ringsClosed++;
      }
      pooledRing = ring;
      pooledRingSize = ring.size();
      return true;
   }

   // ---------------------------------------------------------------- arena buffers

   public static void beginTeardown() {
      if (teardownDepth++ == 0) {
         generation++;
      }
   }

   public static void endTeardown() {
      if (teardownDepth > 0) {
         teardownDepth--;
      }
      if (teardownDepth == 0) {
         // buffers of older teardowns nobody took: one renderer's worth at most is ever held
         for (int i = 0; i < FREE_BUFFERS; i++) {
            if (ARENAS[i] != null && ARENA_GENERATION[i] != generation) {
               ARENAS[i].close();
               ARENAS[i] = null;
               arenasClosedUnclaimed++;
            }
         }
      }
   }

   public static boolean inTeardown() {
      return teardownDepth > 0;
   }

   // true = kept (caller must not close it)
   public static boolean releaseArena(GpuBuffer buffer) {
      if (!keep() || teardownDepth == 0 || buffer.isClosed()) {
         return false;
      }
      int free = -1;
      int oldest = -1;
      for (int i = 0; i < FREE_BUFFERS; i++) {
         if (ARENAS[i] == buffer) {
            return true;
         }
         if (ARENAS[i] == null) {
            if (free < 0) {
               free = i;
            }
         } else if (ARENA_GENERATION[i] != generation && oldest < 0) {
            oldest = i;
         }
      }
      if (free < 0 && oldest >= 0) {
         ARENAS[oldest].close();
         ARENAS[oldest] = null;
         arenasClosedUnclaimed++;
         free = oldest;
      }
      if (free < 0) {
         arenasClosedOverflow++;
         return false;
      }
      ARENAS[free] = buffer;
      ARENA_GENERATION[free] = generation;
      arenasPooled++;
      return true;
   }

   public static @Nullable GpuBuffer acquireArena(int usage, long bytes) {
      if (!on()) {
         closeArenas();
         return null;
      }
      long max = (long)((float)bytes * MAX_BUFFER_REUSE_SIZE_FACTOR);
      int best = -1;
      for (int i = 0; i < FREE_BUFFERS; i++) {
         GpuBuffer b = ARENAS[i];
         if (b == null) {
            continue;
         }
         if (b.isClosed()) {
            ARENAS[i] = null;
            continue;
         }
         long size = b.size();
         if (b.usage() == usage && size >= bytes && size <= max && (best < 0 || size < ARENAS[best].size())) {
            best = i;
         }
      }
      if (best < 0) {
         return null;
      }
      GpuBuffer b = ARENAS[best];
      ARENAS[best] = null;
      arenasReused++;
      arenaBytesReused += b.size();
      return b;
   }

   public static void noteArenaCreated(long bytes) {
      arenasCreated++;
      arenaBytesCreated += bytes;
   }

   public static int pooledArenas() {
      int n = 0;
      for (GpuBuffer b : ARENAS) {
         if (b != null) {
            n++;
         }
      }
      return n;
   }

   public static boolean holding() {
      return pooledRing != null || pooledArenas() > 0;
   }

   public static long pooledBytes() {
      long n = pooledRing != null ? 3L * pooledRingSize : 0L;
      for (GpuBuffer b : ARENAS) {
         if (b != null && !b.isClosed()) {
            n += b.size();
         }
      }
      return n;
   }

   public static void closeArenas() {
      for (int i = 0; i < FREE_BUFFERS; i++) {
         if (ARENAS[i] != null) {
            ARENAS[i].close();
            ARENAS[i] = null;
            arenasClosedUnclaimed++;
         }
      }
   }

   // switch turned off / engine off: give everything back
   public static void closeAll() {
      closeArenas();
      MappableRingBuffer ring = pooledRing;
      if (ring != null) {
         pooledRing = null;
         ring.close();
         ringsClosed++;
      }
   }
}
