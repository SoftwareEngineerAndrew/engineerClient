package io.github.aeterna.gpu;

import java.lang.management.ManagementFactory;
import org.jspecify.annotations.Nullable;

/** Current-thread allocated bytes (HotSpot TLAB counter, no allocation), or -1 when unsupported. Measures overlay frame work. */
final class AllocMeter {
   private static final com.sun.management.@Nullable ThreadMXBean BEAN = resolve();

   private AllocMeter() {
   }

   private static com.sun.management.@Nullable ThreadMXBean resolve() {
      try {
         if (ManagementFactory.getThreadMXBean() instanceof com.sun.management.ThreadMXBean b && b.isThreadAllocatedMemorySupported()) {
            if (!b.isThreadAllocatedMemoryEnabled()) {
               b.setThreadAllocatedMemoryEnabled(true);
            }
            return b;
         }
      } catch (Throwable ignored) {
      }
      return null;
   }

   static long now() {
      com.sun.management.ThreadMXBean b = BEAN;
      return b == null ? -1L : b.getCurrentThreadAllocatedBytes();
   }
}
