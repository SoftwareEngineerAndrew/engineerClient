package io.github.aeterna;

import java.util.concurrent.atomic.AtomicLongArray;

// Perf hooks inside a vanilla packet handler or Minecraft.tick catch their throws here: a throw there would be a
// disconnect or a game crash. Logged per site with a stack trace for the first Tunables.hookErrorStackTraces, then one
// line per Tunables.hookErrorLogIntervalMs; counts on the Hook Engine HUD and in prof hookWave "hookErrors".
public final class HookGuard {
   private HookGuard() {}

   public static final int EQUIPMENT_INVALIDATE = 0;
   public static final int WORLD_SWAP_RENDER_STATES = 1;
   public static final int WORLD_SWAP_REGION_BATCHES = 2;
   public static final int WORLD_SWAP_RIGID_BATCHES = 3;
   public static final int WORLD_SWAP_HOLOGRAM_BATCHES = 4;
   public static final int WORLD_SWAP_OVERLAY_BATCHES = 5;
   public static final int WORLD_SWAP_ITEM_BATCHES = 6;
   public static final int WORLD_SWAP_HUD = 7;
   public static final int WORLD_SWAP_VISIBILITY = 8;
   public static final int WORLD_SWAP_BLOCK_ENTITIES = 9;
   public static final int ENTITY_EVENT_INVALIDATE = 10;
   public static final int TRAPPED_CHEST_LOADED = 11;
   public static final int TICK_START = 12;
   public static final int TICK_BLOCK_ENTITY_LIGHT = 13;
   public static final int TICK_TIMING = 14;
   public static final int ARMOR_STAND_TICK_SKIP = 15;
   public static final int MOTION_PROBE = 16;
   public static final int PROF_PACKET_EVENT = 17;
   public static final int SYNCHED_DATA = 18;
   public static final int LEVEL_BLOCK_UPDATED = 19;
   public static final int LEVEL_SECTION_DIRTY = 20;
   public static final int LEVEL_CHUNK_UNLOAD = 21;
   public static final int FALLBACK_INVALIDATE = 22;
   public static final int COUNT = 23;

   static final String[] SUBSYSTEM = {
      "RenderStateCache", "Aeterna", "Aeterna", "Aeterna", "Aeterna", "Aeterna", "Aeterna", "Aeterna", "Aeterna", "Aeterna",
      "RenderStateCache", "Mimic", "Aeterna", "BlockEntityFilter", "FrameWatch", "ArmorStandTick", "MotionProbe", "Prof",
      "RenderStateCache", "Aeterna", "Aeterna", "Aeterna", "RenderStateCache"
   };
   static final String[] SITE = {
      "handleSetEquipment.HEAD", "onWorldSwap.renderStates", "onWorldSwap.regionBatches", "onWorldSwap.rigidBatches",
      "onWorldSwap.hologramBatches", "onWorldSwap.overlayBatches", "onWorldSwap.itemBatches", "onWorldSwap.hud",
      "onWorldSwap.visibility", "onWorldSwap.blockEntities", "handleEntityEvent.RETURN", "LevelChunk.setBlockEntity.HEAD",
      "Minecraft.tick.HEAD", "Minecraft.tick.RETURN.tickLight", "Minecraft.tick.RETURN.timing", "LivingEntity.tick.HEAD",
      "handleMove/Sync/Teleport.HEAD", "handleLogin/Respawn/Radius.HEAD", "SynchedEntityData.assign/set.HEAD",
      "ClientLevel.sendBlockUpdated.HEAD", "ClientLevel.setSectionDirty*.HEAD", "ClientLevel.unload.HEAD", "fallback invalidateAll"
   };

   private static final AtomicLongArray COUNTS = new AtomicLongArray(COUNT);
   private static final AtomicLongArray LAST_LOG_NS = new AtomicLongArray(COUNT);
   private static volatile long total;
   private static volatile String last = "";

   public static void failed(int site, Throwable t) {
      long n = COUNTS.incrementAndGet(site);
      synchronized (HookGuard.class) {
         total++;
      }
      last = SITE[site] + ": " + t;
      long now = System.nanoTime();
      long prev = LAST_LOG_NS.get(site);
      boolean withStack = n <= Tunables.hookErrorStackTraces;
      boolean due = withStack || prev == 0L || now - prev >= Tunables.hookErrorLogIntervalMs * 1_000_000L;
      if (!due || !LAST_LOG_NS.compareAndSet(site, prev, now)) {
         return;
      }
      if (withStack) {
         Aeterna.LOG.error("[{}][HookError] site={} count={} thread={} ex={}", SUBSYSTEM[site], SITE[site], n, Thread.currentThread().getName(), t.toString(), t);
      } else {
         Aeterna.LOG.error("[{}][HookError] site={} count={} thread={} ex={} (stack traces logged for the first {})",
            SUBSYSTEM[site], SITE[site], n, Thread.currentThread().getName(), t.toString(), Tunables.hookErrorStackTraces);
      }
   }

   // non-capturing method refs are constants: no allocation per call
   public static void run(int site, Runnable step) {
      try {
         step.run();
      } catch (Throwable t) {
         failed(site, t);
      }
   }

   public static long total() {
      return total;
   }

   public static long count(int site) {
      return COUNTS.get(site);
   }

   public static String lastError() {
      return last;
   }

   public static String describe() {
      long t = total;
      if (t == 0L) {
         return "hook errors 0";
      }
      StringBuilder sb = new StringBuilder(96).append("HOOK ERRORS ").append(t).append(" (");
      boolean first = true;
      for (int i = 0; i < COUNT; i++) {
         long c = COUNTS.get(i);
         if (c == 0L) {
            continue;
         }
         if (!first) {
            sb.append(", ");
         }
         first = false;
         sb.append(SITE[i]).append(' ').append(c);
      }
      return sb.append(") last=").append(last).toString();
   }

   public static String json() {
      StringBuilder sb = new StringBuilder(256).append("{\"total\": ").append(total).append(", \"bySite\": {");
      boolean first = true;
      for (int i = 0; i < COUNT; i++) {
         long c = COUNTS.get(i);
         if (c == 0L) {
            continue;
         }
         if (!first) {
            sb.append(", ");
         }
         first = false;
         sb.append('"').append(SUBSYSTEM[i]).append('/').append(SITE[i]).append("\": ").append(c);
      }
      sb.append("}, \"last\": \"").append(last.replace("\\", "\\\\").replace("\"", "'")).append("\"}");
      return sb.toString();
   }
}
