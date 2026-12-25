package io.github.aeterna;

import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;

// Counters for Render Engine > Network: the netty thread priority applies when a thread is made, so a change takes effect
// on the next connection. (Fast Packet Compression was removed: it changed the compressed bytes sent to the server, and FPS
// features never touch outgoing packets.)
public final class NetTuning {
   private NetTuning() {}

   public static final AtomicLong threadsPrioritized = new AtomicLong();
   public static final AtomicLong threadsDefault = new AtomicLong();
   public static volatile int lastThreadPriority = -1;

   public static String describe() {
      return String.format(Locale.ROOT, "Net: compression vanilla | netty threads %s prio %d (made %d prioritized, %d default)",
         Aeterna.highPriorityNetworkThread ? "high" : "NORMAL", Tunables.nettyThreadPriority, threadsPrioritized.get(), threadsDefault.get());
   }

   public static String json() {
      return String.format(Locale.ROOT, "{\"compression\": \"vanilla\", \"highPriorityNetworkThread\": %b, \"nettyThreadPriority\": %d, "
            + "\"threadsPrioritized\": %d, \"threadsDefault\": %d, \"lastThreadPriority\": %d}",
         Aeterna.highPriorityNetworkThread, Tunables.nettyThreadPriority, threadsPrioritized.get(), threadsDefault.get(), lastThreadPriority);
   }
}
