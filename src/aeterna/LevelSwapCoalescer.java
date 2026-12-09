package io.github.aeterna;

import io.github.aeterna.prof.AeternaProfiler;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.extract.LevelExtractor;
import org.jspecify.annotations.Nullable;

/**
 * One renderer init per settled level. A Hypixel server hop arrives as one packet batch: login (level A) ->
 * respawn (hypixel:dimension_switch B) -> respawn (level C). Each LevelExtractor.setLevel rebuilt Sodium's whole chunk
 * renderer (~13.5 MB heap + 3 indirect rings + ~60 MB arenas) for levels that were never drawn. setLevel calls made
 * while a packet batch is running are deferred; only the last one is applied, when the batch ends or right before any
 * extract (handleLogin renders a loading-screen frame mid-batch). setLevel(null) is never deferred.
 */
public final class LevelSwapCoalescer {
   private static boolean inPacketBatch;
   private static boolean applying;
   private static @Nullable LevelExtractor pendingExtractor;
   private static @Nullable ClientLevel pendingLevel;
   public static long deferred;
   public static long applied;
   public static long skippedIntermediate;
   public static long dirtyDropped;

   private LevelSwapCoalescer() {
   }

   public static void beginPacketBatch() {
      inPacketBatch = true;
   }

   public static void endPacketBatch() {
      inPacketBatch = false;
      flush("batchEnd");
   }

   // LevelExtractor.setLevel wrap: true = deferred, caller must not run the original.
   public static boolean defer(LevelExtractor extractor, @Nullable ClientLevel level) {
      if (applying) {
         return false;
      }
      if (level == null || !inPacketBatch || !Aeterna.enabled || !Aeterna.coalesceLevelSwaps) {
         // a disconnect / non-batch swap supersedes anything pending
         pendingLevel = null;
         pendingExtractor = null;
         return false;
      }
      if (pendingLevel != null) {
         skippedIntermediate++;
         AeternaProfiler.event("levelSwap.skipIntermediate", String.valueOf(pendingLevel.dimension()), false);
      }
      pendingExtractor = extractor;
      pendingLevel = level;
      deferred++;
      AeternaProfiler.event("levelSwap.deferred", String.valueOf(level.dimension()), false);
      return true;
   }

   // Dirty marks for the extractor while a swap is pending: its renderer may be torn down (setLevel(null) is never deferred,
   // Sodium then has no section manager) and the pending setLevel's allChanged supersedes them anyway.
   public static boolean keepDirty() {
      if (pendingLevel == null) {
         return true;
      }
      dirtyDropped++;
      return false;
   }

   public static void flush(String reason) {
      LevelExtractor extractor = pendingExtractor;
      ClientLevel level = pendingLevel;
      if (extractor == null || level == null) {
         return;
      }
      pendingExtractor = null;
      pendingLevel = null;
      applying = true;
      try {
         applied++;
         AeternaProfiler.event("levelSwap.applied", reason + " " + level.dimension(), false);
         extractor.setLevel(level);
      } finally {
         applying = false;
      }
   }
}
