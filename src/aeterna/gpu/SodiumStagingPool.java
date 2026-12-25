package io.github.aeterna.gpu;

import com.mojang.renderpearl.api.buffers.GpuBuffer;
import io.github.aeterna.Aeterna;
import org.jspecify.annotations.Nullable;

/**
 * Retains Sodium's 32 MB persistently-mapped staging GpuBuffer across level unloads/swaps
 * instead of tearing down and reallocating a 32 MB VMA buffer 4x per world transition.
 */
public final class SodiumStagingPool {
   private static @Nullable GpuBuffer pooledBuffer;
   private static long pooledSize;

   private SodiumStagingPool() {
   }

   public static @Nullable GpuBuffer tryAcquire(long requestedSize) {
      if (!Aeterna.enabled) {
         closeAll();
         return null;
      }
      return tryAcquirePooled(requestedSize);
   }

   public static @Nullable GpuBuffer tryAcquirePooled(long requestedSize) {
      GpuBuffer buf = pooledBuffer;
      if (buf == null) {
         return null;
      }
      if (buf.isClosed() || pooledSize != requestedSize) {
         pooledBuffer = null;
         pooledSize = 0L;
         if (!buf.isClosed()) {
            buf.close();
         }
         return null;
      }
      pooledBuffer = null;
      pooledSize = 0L;
      return buf;
   }

   public static boolean tryRelease(@Nullable GpuBuffer buffer) {
      if (buffer == null) {
         return true;
      }
      if (!Aeterna.enabled || buffer.isClosed()) {
         return false;
      }
      return tryReleasePooled(buffer);
   }

   public static boolean tryReleasePooled(@Nullable GpuBuffer buffer) {
      if (buffer == null) {
         return true;
      }
      if (buffer.isClosed()) {
         return false;
      }
      GpuBuffer previous = pooledBuffer;
      if (previous != null) {
         if (previous == buffer) {
            return true;
         }
         if (!previous.isClosed()) {
            previous.close();
         }
      }
      pooledBuffer = buffer;
      pooledSize = buffer.size();
      return true;
   }

   public static void closeAll() {
      GpuBuffer buf = pooledBuffer;
      pooledBuffer = null;
      pooledSize = 0L;
      if (buf != null && !buf.isClosed()) {
         buf.close();
      }
      SodiumUniformPool.closeAll();
   }
}
