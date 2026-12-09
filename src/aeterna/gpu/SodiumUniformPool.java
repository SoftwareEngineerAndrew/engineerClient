package io.github.aeterna.gpu;

import com.mojang.renderpearl.api.buffers.GpuBuffer;
import io.github.aeterna.Aeterna;
import net.minecraft.client.renderer.DynamicGpuDataStorageMapped;
import org.jspecify.annotations.Nullable;

/**
 * Retains Sodium's UniformBufferManager GPU resources (sectionTimeInfo + 3-slot terrain uniform ring)
 * across level swaps instead of destroying and recreating 4 VMA buffers on every /warp or dungeon entry.
 */
public final class SodiumUniformPool {
   private static @Nullable GpuBuffer pooledSectionTime;
   private static long pooledSectionTimeSize;
   private static int pooledSectionTimeUsage;

   private static @Nullable DynamicGpuDataStorageMapped<?> pooledUniformStorage;
   private static @Nullable String pooledUniformName;
   private static int pooledUniformAlign;
   private static int pooledUniformSize;
   private static int pooledUniformCap;

   private static int levelSwapDepth;
   // LevelExtractor.allChanged calls (render thread): any call after a renderer was built means its inputs may have changed
   public static int allChangedCalls;

   private SodiumUniformPool() {
   }

   public static void enterLevelSwap() {
      levelSwapDepth++;
   }

   public static void exitLevelSwap() {
      if (levelSwapDepth > 0) {
         levelSwapDepth--;
      }
   }

   public static boolean isInLevelSwap() {
      return levelSwapDepth > 0;
   }

   public static @Nullable GpuBuffer tryAcquireSectionTime(int usage, long requestedSize) {
      if (!Aeterna.enabled) {
         closeSectionTime();
         return null;
      }
      return tryAcquireSectionTimePooled(usage, requestedSize);
   }

   public static @Nullable GpuBuffer tryAcquireSectionTimePooled(int usage, long requestedSize) {
      GpuBuffer buf = pooledSectionTime;
      if (buf == null) {
         return null;
      }
      pooledSectionTime = null;
      long sz = pooledSectionTimeSize;
      int us = pooledSectionTimeUsage;
      pooledSectionTimeSize = 0L;
      pooledSectionTimeUsage = 0;
      if (buf.isClosed() || sz != requestedSize || us != usage) {
         if (!buf.isClosed()) {
            buf.close();
         }
         return null;
      }
      return buf;
   }

   public static boolean tryReleaseSectionTime(@Nullable GpuBuffer buffer) {
      if (buffer == null) {
         return true;
      }
      if (!Aeterna.enabled || buffer.isClosed()) {
         return false;
      }
      return tryReleaseSectionTimePooled(buffer);
   }

   public static boolean tryReleaseSectionTimePooled(@Nullable GpuBuffer buffer) {
      if (buffer == null) {
         return true;
      }
      if (buffer.isClosed()) {
         return false;
      }
      GpuBuffer prev = pooledSectionTime;
      if (prev != null) {
         if (prev == buffer) {
            return true;
         }
         if (!prev.isClosed()) {
            prev.close();
         }
      }
      pooledSectionTime = buffer;
      pooledSectionTimeSize = buffer.size();
      pooledSectionTimeUsage = buffer.usage();
      return true;
   }

   public static @Nullable DynamicGpuDataStorageMapped<?> tryAcquireUniformStorage(
      String name, int align, int size, int cap
   ) {
      if (!Aeterna.enabled) {
         closeUniformStorage();
         return null;
      }
      DynamicGpuDataStorageMapped<?> storage = pooledUniformStorage;
      if (storage == null) {
         return null;
      }
      pooledUniformStorage = null;
      boolean matches = name.equals(pooledUniformName)
         && align == pooledUniformAlign
         && size == pooledUniformSize
         && cap == pooledUniformCap;
      pooledUniformName = null;
      pooledUniformAlign = 0;
      pooledUniformSize = 0;
      pooledUniformCap = 0;
      if (!matches) {
         storage.close();
         return null;
      }
      // Do NOT call storage.endFrame() here: MappableRingBuffer has 3 slots and rotate() attaches a fence for the
      // current unsubmitted command buffer. Rapid multi-hop warps (e.g. Hypixel Lobby -> SkyBlock) in one submit
      // would wrap all 3 slots onto the current submit and crash with "Cannot wait on a fence for the current submit".
      return storage;
   }

   public static boolean tryReleaseUniformStorage(
      @Nullable DynamicGpuDataStorageMapped<?> storage, String name, int align, int size, int cap
   ) {
      if (storage == null) {
         return true;
      }
      if (!Aeterna.enabled) {
         return false;
      }
      DynamicGpuDataStorageMapped<?> prev = pooledUniformStorage;
      if (prev != null) {
         if (prev == storage) {
            return true;
         }
         prev.close();
      }
      pooledUniformStorage = storage;
      pooledUniformName = name;
      pooledUniformAlign = align;
      pooledUniformSize = size;
      pooledUniformCap = cap;
      return true;
   }

   private static void closeSectionTime() {
      GpuBuffer buf = pooledSectionTime;
      pooledSectionTime = null;
      pooledSectionTimeSize = 0L;
      pooledSectionTimeUsage = 0;
      if (buf != null && !buf.isClosed()) {
         buf.close();
      }
   }

   private static void closeUniformStorage() {
      DynamicGpuDataStorageMapped<?> storage = pooledUniformStorage;
      pooledUniformStorage = null;
      pooledUniformName = null;
      pooledUniformAlign = 0;
      pooledUniformSize = 0;
      pooledUniformCap = 0;
      if (storage != null) {
         storage.close();
      }
   }

   public static void closeAll() {
      closeSectionTime();
      closeUniformStorage();
      levelSwapDepth = 0;
   }
}
