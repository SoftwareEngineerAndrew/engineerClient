package io.github.aeterna;

import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;

// Counters for Render Engine > Network. Both apply when the object is made: compression per connection, priority per
// netty thread, so a change takes effect on the next connection / thread.
public final class NetTuning {
   private NetTuning() {}

   public static final AtomicLong encodersFast = new AtomicLong();
   public static final AtomicLong encodersDefault = new AtomicLong();
   public static final AtomicLong threadsPrioritized = new AtomicLong();
   public static final AtomicLong threadsDefault = new AtomicLong();
   public static volatile int lastThreadPriority = -1;

   public static String describe() {
      return String.format(Locale.ROOT, "Net compression %s (encoders fast %d default %d) | netty threads %s prio %d (made %d prioritized, %d default)",
         Aeterna.fastPacketCompression ? "fast" : "DEFAULT", encodersFast.get(), encodersDefault.get(),
         Aeterna.highPriorityNetworkThread ? "high" : "NORMAL", Tunables.nettyThreadPriority, threadsPrioritized.get(), threadsDefault.get());
   }

   public static String json() {
      return String.format(Locale.ROOT, "{\"fastPacketCompression\": %b, \"highPriorityNetworkThread\": %b, \"nettyThreadPriority\": %d, "
            + "\"encodersFast\": %d, \"encodersDefault\": %d, \"threadsPrioritized\": %d, \"threadsDefault\": %d, \"lastThreadPriority\": %d}",
         Aeterna.fastPacketCompression, Aeterna.highPriorityNetworkThread, Tunables.nettyThreadPriority,
         encodersFast.get(), encodersDefault.get(), threadsPrioritized.get(), threadsDefault.get(), lastThreadPriority);
   }
}
