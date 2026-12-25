package com.engineerclient.performance;

import io.github.aeterna.Tunables;
import it.unimi.dsi.fastutil.longs.LongArrayFIFOQueue;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.Locale;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;

/**
 * Coordinates the non-blocking reserved server-block rebuild lane (replacing the guessed radius-24 flag-8 stall).
 * Client thread enqueues affected chunk sections (including 1-block boundary neighbors for face/AO culling) on
 * ClientLevel.setServerVerifiedBlockState; RenderSectionManager.submitSectionTasks drains them first onto ChunkJobQueue's
 * reserved front-of-line deque with an independent upload budget and without awaiting completion on the render thread.
 *
 * <p>No Sodium classes are referenced here so this loads safely without Sodium.
 */
public final class ServerBlockPromotion {
   private static final Object LOCK = new Object();
   private static final LongArrayFIFOQueue PENDING_QUEUE = new LongArrayFIFOQueue();
   private static final LongOpenHashSet PENDING_SET = new LongOpenHashSet();

   public static long seen;
   public static long sectionsMarked;
   public static long laneSubmitted;
   public static long laneSkippedEmpty;
   public static long laneStallsAvoided;
   public static volatile int laneQueuedNow;

   private ServerBlockPromotion() {
   }

   public static void mark(BlockPos pos) {
      seen++;
      int cx = pos.getX() >> 4;
      int cy = pos.getY() >> 4;
      int cz = pos.getZ() >> 4;
      int lx = pos.getX() & 15;
      int ly = pos.getY() & 15;
      int lz = pos.getZ() & 15;
      int x0 = lx == 0 ? cx - 1 : cx;
      int x1 = lx == 15 ? cx + 1 : cx;
      int y0 = ly == 0 ? cy - 1 : cy;
      int y1 = ly == 15 ? cy + 1 : cy;
      int z0 = lz == 0 ? cz - 1 : cz;
      int z1 = lz == 15 ? cz + 1 : cz;
      synchronized (LOCK) {
         for (int x = x0; x <= x1; x++) {
            for (int y = y0; y <= y1; y++) {
               for (int z = z0; z <= z1; z++) {
                  enqueueLocked(SectionPos.asLong(x, y, z));
               }
            }
         }
      }
   }

   private static void enqueueLocked(long sectionKey) {
      if (PENDING_SET.add(sectionKey)) {
         PENDING_QUEUE.enqueue(sectionKey);
         sectionsMarked++;
      }
   }

   public static int drain(long[] out, int limit) {
      int cap = Math.min(limit, out.length);
      if (cap <= 0) {
         return 0;
      }
      synchronized (LOCK) {
         int n = 0;
         while (n < cap && !PENDING_QUEUE.isEmpty()) {
            long key = PENDING_QUEUE.dequeueLong();
            PENDING_SET.remove(key);
            out[n++] = key;
         }
         return n;
      }
   }

   public static int pendingCount() {
      synchronized (LOCK) {
         return PENDING_QUEUE.size();
      }
   }

   public static void clear() {
      synchronized (LOCK) {
         PENDING_QUEUE.clear();
         PENDING_SET.clear();
      }
      laneQueuedNow = 0;
   }

   public static void resetForTest() {
      clear();
      seen = 0L;
      sectionsMarked = 0L;
      laneSubmitted = 0L;
      laneSkippedEmpty = 0L;
      laneStallsAvoided = 0L;
      laneQueuedNow = 0;
   }

   public static String describe() {
      return String.format(Locale.ROOT, "reserved non-blocking lane (cap %d/f)", Tunables.serverBlockCapPerFrame);
   }
}
