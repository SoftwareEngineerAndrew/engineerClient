package io.github.aeterna;

import com.mojang.brigadier.tree.CommandNode;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.lang.ref.WeakReference;
import java.util.Locale;
import java.util.Set;

/**
 * P57 step 1: where a join's ClientboundCommandsPacket time goes (151716: 7 x 995 us), before choosing what to build once.
 * handleCommands total (every hook on it: Fabric's client-command merge, the Dungeon Recorder's commandsApplied, ...) vs vanilla's
 * own getRoot (decoding the server's tree, unavoidable), the recorder's hook alone, and the tree's size. Game thread. Not once per
 * join: Hypixel resends the tree on every world change and permission update (210 in a 300 s dungeon clear, 1210-201252), so
 * the node walk (1,736 nodes into an identity set) is done only when a dump asks for it, from the last root kept weakly.
 */
public final class CommandTreeTiming {
   public static long trees;
   public static long totalNsSum;
   public static long totalNsMax;
   public static long rootNsSum;
   public static long recorderNsSum;
   public static long lastTotalNs;
   public static long lastRootNs;
   public static long lastRecorderNs;
   private static WeakReference<CommandNode<?>> lastRoot = new WeakReference<>(null);
   public static int lastTopLevel;
   static long rootNs;
   static long recorderNs;

   private CommandTreeTiming() {
   }

   public static void beginTree() {
      rootNs = 0L;
      recorderNs = 0L;
   }

   public static void root(long ns) {
      rootNs += ns;
   }

   public static void recorder(long ns) {
      recorderNs += ns;
   }

   /**
    * After a game-thread handleCommands completed normally (the netty pass throws to hop threads and is not counted). The node
    * count is the final dispatcher: the server's tree plus the client commands Fabric merged into it.
    */
   public static void endTree(long totalNs, CommandNode<?> serverRoot) {
      trees++;
      totalNsSum += totalNs;
      totalNsMax = Math.max(totalNsMax, totalNs);
      rootNsSum += rootNs;
      recorderNsSum += recorderNs;
      lastTotalNs = totalNs;
      lastRootNs = rootNs;
      lastRecorderNs = recorderNs;
      lastTopLevel = serverRoot == null ? 0 : serverRoot.getChildren().size();
      lastRoot = new WeakReference<>(serverRoot);
      if (io.github.aeterna.Tunables.devLogging) {
         Aeterna.LOG.info("[CMD][TREE] n={} totalUs={} vanillaRootUs={} recorderUs={} restUs={} topLevel={}", trees, totalNs / 1000L, rootNs / 1000L,
            recorderNs / 1000L, (totalNs - rootNs - recorderNs) / 1000L, lastTopLevel);
      }
   }

   // distinct nodes reachable through children (redirects point back into the tree and are not followed)
   static int countNodes(CommandNode<?> root) {
      Set<CommandNode<?>> seen = Collections.newSetFromMap(new IdentityHashMap<>());
      ArrayDeque<CommandNode<?>> todo = new ArrayDeque<>();
      todo.add(root);
      while (!todo.isEmpty()) {
         CommandNode<?> n = todo.poll();
         if (seen.add(n)) {
            todo.addAll(n.getChildren());
         }
      }
      return seen.size();
   }

   // dump time only (-1: tree collected)
   public static int lastTreeNodes() {
      CommandNode<?> root = lastRoot.get();
      return root == null ? -1 : countNodes(root);
   }

   public static final String[] COUNTERS = {"trees", "totalUsSum", "totalUsMax", "vanillaRootUsSum", "recorderUsSum"};

   public static long[] counters() {
      return new long[] {trees, totalNsSum / 1000L, totalNsMax / 1000L, rootNsSum / 1000L, recorderNsSum / 1000L};
   }

   public static String toJson() {
      return String.format(Locale.ROOT, "\"lastTotalUs\": %d, \"lastVanillaRootUs\": %d, \"lastRecorderUs\": %d, \"lastTreeNodes\": %d, \"lastTopLevel\": %d",
         lastTotalNs / 1000L, lastRootNs / 1000L, lastRecorderNs / 1000L, lastTreeNodes(), lastTopLevel);
   }
}
