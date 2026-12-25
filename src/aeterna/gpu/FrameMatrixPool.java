package io.github.aeterna.gpu;

import org.joml.Matrix4f;
import org.joml.Matrix4fc;

/**
 * Model-view copies for vanilla's dynamic transform writes (DynamicGpuData.writeTransform, RenderType.writeDynamicTransforms).
 * DynamicGpuDataStorage keeps the last written value object for its equality dedupe, so a written matrix must stay untouched until
 * DynamicGpuData.reset (Minecraft.runTick, once after every frame's render) drops that reference. Until then every copy is a distinct
 * pooled matrix; reset frees them all (DynamicGpuDataResetMixin). No cap to guess: pooling starts at the first reset seen, and a
 * frame that passes without one (GpuTextures.frame() more than one ahead of the last reset) switches it off with a log line, back to
 * the old fresh allocation per write. Render thread.
 */
public final class FrameMatrixPool {
   // the engine's logger by name, without loading Aeterna (its class init needs Fabric's config dir)
   private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger("Aeterna");
   private static Matrix4f[] pool = new Matrix4f[64];
   private static int used;
   private static boolean active;
   private static boolean disabled;
   private static long resetFrame;
   public static long copies;
   public static long fresh;
   public static long resets;
   public static int peak;

   private FrameMatrixPool() {
   }

   public static Matrix4f copy(Matrix4fc src) {
      if (!active || disabled) {
         fresh++;
         return new Matrix4f(src);
      }
      if (GpuTextures.frame() - resetFrame > 1L) {
         disabled = true;
         LOG.error("[AETERNA][MATRIX_POOL] no DynamicGpuData.reset since frame {} (now {}): pooling off, fresh copies", resetFrame, GpuTextures.frame());
         fresh++;
         return new Matrix4f(src);
      }
      if (used == pool.length) {
         pool = java.util.Arrays.copyOf(pool, used << 1);
      }
      Matrix4f m = pool[used];
      if (m == null) {
         m = new Matrix4f();
         pool[used] = m;
      }
      used++;
      copies++;
      return m.set(src);
   }

   /** DynamicGpuData.reset RETURN: the storages dropped their last-written references, every pooled matrix is free again. */
   public static void onDynamicReset() {
      if (used > peak) {
         peak = used;
      }
      used = 0;
      resets++;
      resetFrame = GpuTextures.frame();
      active = true;
   }

   static void resetForTest() {
      used = 0;
      active = false;
      disabled = false;
      resetFrame = 0L;
   }

   public static String json() {
      return "{\"active\": " + (active && !disabled) + ", \"disabled\": " + disabled + ", \"pooledCopiesTotal\": " + copies
         + ", \"freshCopiesTotal\": " + fresh + ", \"resetsTotal\": " + resets + ", \"peakPerFrame\": " + peak + ", \"poolSize\": " + pool.length + "}";
   }
}
