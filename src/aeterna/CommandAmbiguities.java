package io.github.aeterna;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.mojang.brigadier.AmbiguityConsumer;
import com.mojang.brigadier.CommandDispatcher;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * N05: Fabric's ClientCommandInternals.finalizeInit (fabric-command-api-v2 3.1.4/3.1.5, javap: @102) runs
 * CommandDispatcher.findAmbiguities over the whole client command tree on the render thread at every join, only to WARN about
 * ambiguous nodes (~2.2 ms per join in 151716; the same lines every join). With this on, the walk runs on a background thread over
 * the finished tree (each join builds a fresh dispatcher, so the walked tree is not mutated by the next join) and each distinct
 * ambiguity is logged once per session. Same diagnostics, no packets, nothing on the join frame. A walk that fails (a mod changed
 * the tree mid-walk) is logged and counted.
 */
public final class CommandAmbiguities {
   public static volatile boolean enabled = true;

   public static volatile long walks;
   public static volatile long walkNsTotal;
   public static volatile long walkNsMax;
   public static volatile long failures;
   public static volatile long suppressedRepeats;
   private static final Set<String> SEEN = ConcurrentHashMap.newKeySet();
   // the logger Fabric's ClientCommandInternals writes these lines with (LoggerFactory.getLogger(ClientCommandInternals.class))
   private static final org.slf4j.Logger FABRIC_LOG = org.slf4j.LoggerFactory.getLogger("net.fabricmc.fabric.impl.command.client.ClientCommandInternals");
   private static final ExecutorService EXEC = Executors.newSingleThreadExecutor(r -> {
      Thread t = new Thread(r, "Aeterna-CommandAmbiguity");
      t.setDaemon(true);
      t.setPriority(Thread.MIN_PRIORITY);
      return t;
   });

   private CommandAmbiguities() {
   }

   /**
    * finalizeInit's findAmbiguities call. Returns false when the caller should run it inline with Fabric's own consumer (off);
    * on, Fabric's consumer is replaced (see below) and only used by that inline path.
    */
   @SuppressWarnings({"unchecked", "rawtypes"})
   public static boolean offThread(CommandDispatcher dispatcher, AmbiguityConsumer consumer, Operation<Void> original) {
      if (!enabled) {
         return false;
      }
      // Fabric's own consumer (lambda$finalizeInit$0) resolves paths through the static activeDispatcher, which the next join
      // replaces: off-thread it could name nodes in the wrong tree. Same message, same logger, paths from the walked dispatcher.
      AmbiguityConsumer once = (parent, child, sibling, inputs) -> {
         java.util.Collection<String> a = dispatcher.getPath(child);
         java.util.Collection<String> b = dispatcher.getPath(sibling);
         if (SEEN.add(a + "|" + b + "|" + inputs)) {
            FABRIC_LOG.warn("Ambiguity between arguments {} and {} with inputs: {}", a, b, inputs);
         } else {
            suppressedRepeats++;
         }
      };
      EXEC.execute(() -> {
         long t0 = System.nanoTime();
         try {
            original.call(dispatcher, once);
         } catch (Throwable t) {
            failures++;
            Aeterna.LOG.warn("[CMD][AMBIGUITY_WALK][FAILED] {}", t.toString());
         }
         long dt = System.nanoTime() - t0;
         walks++;
         walkNsTotal += dt;
         walkNsMax = Math.max(walkNsMax, dt);
         Aeterna.LOG.debug("[CMD][AMBIGUITY_WALK] ms={} distinct={} suppressed={}", dt / 1e6, SEEN.size(), suppressedRepeats);
      });
      return true;
   }

   public static final String[] COUNTERS = {"walks", "walkUsTotal", "failures", "suppressedRepeats"};

   public static long[] counters() {
      return new long[] {walks, walkNsTotal / 1000L, failures, suppressedRepeats};
   }

   static boolean seen(String key) {
      return SEEN.contains(key);
   }

   public static String toJson() {
      return String.format(Locale.ROOT, "\"enabled\": %b, \"distinct\": %d, \"walkMaxMsSinceLaunch\": %.3f", enabled, SEEN.size(), walkNsMax / 1e6);
   }

   public static String line() {
      return String.format(Locale.ROOT, "Cmd walk %s %d (%.1f ms max, off-thread) distinct %d", enabled ? "on" : "off", walks, walkNsMax / 1e6, SEEN.size());
   }
}
