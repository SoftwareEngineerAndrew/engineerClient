package io.github.aeterna.prof;

import com.adm.utils.skyblock.LocationUtils;
import com.adm.utils.skyblock.dungeon.DungeonUtils;
import com.engineerclient.p3sim.P3Sim;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.device.DeviceInfo;
import io.github.aeterna.Aeterna;
import io.github.aeterna.FrameWatch;
import io.github.aeterna.NameTagReplay;
import io.github.aeterna.RenderStateCache;
import io.github.aeterna.SubmitReplay;
import io.github.aeterna.TextLayoutCache;
import io.github.aeterna.VertexReplay;
import io.github.aeterna.culling.SpatialVisibilityCache;
import io.github.aeterna.gpu.GpuRegionBatchManager;
import io.github.aeterna.gpu.GpuRetainedPool;
import io.github.aeterna.gpu.HologramGpuBatchManager;
import io.github.aeterna.gpu.ItemGpuBatchManager;
import io.github.aeterna.gpu.RigidGpuBatchManager;
import io.github.aeterna.gui.GuiItemCache;
import io.github.aeterna.gui.GuiTextCache;
import io.github.aeterna.gui.RetainedHudCache;
import java.io.BufferedWriter;
import java.io.IOException;
import java.lang.management.BufferPoolMXBean;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Util;
import org.jspecify.annotations.Nullable;

/**
 * Unified GPU + CPU profiler backing /aeterna prof.
 * - Zero overhead when inactive (single static boolean branch).
 * - Zero polling aliasing: records 100% of frames directly on the Render thread.
 * - Uses standard RenderPearl GpuQueryPool timestamps (works with or without Polydium/Sodium).
 * - Writes AI-friendly .summary.json and 1-second .windows.jsonl asynchronously on Util.ioPool().
 */
public final class AeternaProfiler {
   public static volatile boolean active = false;

   private static final ProfCounters COUNTERS = new ProfCounters();
   private static final GpuTimestampRing GPU_RING = new GpuTimestampRing();
   private static final FrameRecordRing RING = new FrameRecordRing();
   private static final long[] SCRATCH_GPU_BUCKETS = new long[ProfPassBucket.COUNT];

   // Exact Render-thread allocation tracking via com.sun.management.ThreadMXBean (zero alloc)
   private static final com.sun.management.@Nullable ThreadMXBean SUN_THREAD_MX = resolveSunThreadMx();
   private static final List<GarbageCollectorMXBean> GC_BEANS = ManagementFactory.getGarbageCollectorMXBeans();
   private static final List<BufferPoolMXBean> BUFFER_POOLS = ManagementFactory.getPlatformMXBeans(BufferPoolMXBean.class);

   // Per-module timing table (Render thread only): long[6] = { tickNs, tickMaxNs, renderNs, renderMaxNs, eventNs, eventMaxNs }
   private static final IdentityHashMap<Class<?>, long[]> MODULE_TIMINGS = new IdentityHashMap<>(128);
   public static final int MODULE_BUCKET_TICK = 0;
   public static final int MODULE_BUCKET_RENDER = 1;
   public static final int MODULE_BUCKET_EVENT = 2;
   // Per-HUD-widget rebuild count (Render thread only)
   private static final java.util.HashMap<String, long[]> HUD_WIDGET_CHANGES = new java.util.HashMap<>(64);
   // Per-HUD-layer rebuild count (Render thread only, bits 0..5 matching FrameWatch.HUD_MASK_*)
   private static final long[] HUD_LAYER_REBUILDS = new long[6];
   // Per-VMA-label create stats (Render thread only): long[2] = { count, bytes }
   private static final java.util.HashMap<String, long[]> VMA_LABELS = new java.util.HashMap<>(64);
   private static boolean screenOpen;

   private static long sessionStartNs;
   private static long sessionEndTargetNs;
   private static long renderThreadId = -1L;
   private static long frameIndex;
   private static long prevFrameStartNs;
   private static long prevAllocBytes;
   private static long totalAllocBytes;
   private static long heapStartMb;
   private static long heapPeakMb;
   private static long startGcCount;
   private static long prevGcCount;
   private static long startGcMs;

   // 1-second window tracking
   private static long windowStartNs;
   private static long windowFrames;
   private static long windowAllocStartBytes;
   private static long windowGcStartMs;
   private static long windowVmaCreates;
   private static long windowDraws;
   private static long windowGpuNs;
   private static long windowGpuFrames;
   private static final List<String> WINDOW_LINES = new ArrayList<>(320);

   // Cached context strings (updated once per tick, zero per-frame String alloc)
   private static String cachedContextKey = "none|Unknown";
   private static String cachedFullContext = "none|-1|Unknown";
   private static @Nullable String lastScreenName;
   private static int lastPlayers = Integer.MIN_VALUE;
   private static int lastAreaHash;

   // Cache snapshots at session start for exact deltas
   private static long startHudRebuilds, startHudReuses;
   private static long startVertexHits, startVertexMisses;
   private static long startRigidUploads, startRigidHits, startRigidDraws;
   private static long startCellUploads, startCellDraws;
   private static long startItemUploads, startItemHits;
   private static long startHoloUploads, startHoloDraws;
   private static long startStateHits, startStateRebuilt;
   private static long startLayoutHits, startLayoutMisses;
   private static long startNameTagHits, startNameTagMisses;
   private static long startSubmitHits, startSubmitMisses;
   private static long startGuiItemHits, startGuiItemMisses;
   private static long startGuiTextHits, startGuiTextMisses;
   private static long startEntitiesSkipped, startCellsCulled, startHologramsSkipped;
   private static long startPoolHits, startPoolMisses;

   private static @Nullable String lastOutputSummaryName;
   private static @Nullable String lastChatSummary;

   private AeternaProfiler() {
   }

   private static com.sun.management.@Nullable ThreadMXBean resolveSunThreadMx() {
      try {
         var mx = ManagementFactory.getThreadMXBean();
         if (mx instanceof com.sun.management.ThreadMXBean sun && sun.isThreadAllocatedMemorySupported()) {
            if (!sun.isThreadAllocatedMemoryEnabled()) {
               sun.setThreadAllocatedMemoryEnabled(true);
            }
            return sun;
         }
      } catch (Throwable ignored) {
      }
      return null;
   }

   private static long currentThreadAllocBytes() {
      if (SUN_THREAD_MX == null || renderThreadId < 0L) {
         return 0L;
      }
      long b = SUN_THREAD_MX.getThreadAllocatedBytes(renderThreadId);
      return Math.max(0L, b);
   }

   private static long totalGcCount() {
      long c = 0L;
      for (int i = 0, n = GC_BEANS.size(); i < n; i++) {
         long v = GC_BEANS.get(i).getCollectionCount();
         if (v > 0L) c += v;
      }
      return c;
   }

   private static long totalGcMs() {
      long t = 0L;
      for (int i = 0, n = GC_BEANS.size(); i < n; i++) {
         long v = GC_BEANS.get(i).getCollectionTime();
         if (v > 0L) t += v;
      }
      return t;
   }

   private static long usedHeapMb() {
      Runtime rt = Runtime.getRuntime();
      return (rt.totalMemory() - rt.freeMemory()) >> 20;
   }

   private static long directMemMb() {
      for (int i = 0, n = BUFFER_POOLS.size(); i < n; i++) {
         BufferPoolMXBean p = BUFFER_POOLS.get(i);
         if ("direct".equals(p.getName())) {
            return Math.max(0L, p.getMemoryUsed()) >> 20;
         }
      }
      return 0L;
   }

   public static int start(FabricClientCommandSource source, int seconds) {
      if (active) {
         source.sendError(Component.literal("[Aeterna] Profiler is already running. Use /aeterna prof stop."));
         return 0;
      }
      int clampedSec = seconds <= 0 ? 0 : Math.min(300, seconds);
      RING.reset();
      COUNTERS.resetFrame();
      MODULE_TIMINGS.clear();
      HUD_WIDGET_CHANGES.clear();
      VMA_LABELS.clear();
      WINDOW_LINES.clear();

      boolean gpuOk = GPU_RING.init();
      long now = System.nanoTime();
      sessionStartNs = now;
      sessionEndTargetNs = clampedSec > 0 ? now + clampedSec * 1_000_000_000L : 0L;
      renderThreadId = Thread.currentThread().threadId();
      frameIndex = 0L;
      prevFrameStartNs = 0L;
      prevAllocBytes = currentThreadAllocBytes();
      totalAllocBytes = 0L;
      heapStartMb = usedHeapMb();
      heapPeakMb = heapStartMb;
      startGcCount = totalGcCount();
      prevGcCount = startGcCount;
      startGcMs = totalGcMs();

      windowStartNs = now;
      windowFrames = 0L;
      windowAllocStartBytes = prevAllocBytes;
      windowGcStartMs = startGcMs;
      windowVmaCreates = 0L;
      windowDraws = 0L;
      windowGpuNs = 0L;
      windowGpuFrames = 0L;

      snapshotStartCaches();
      updateTickContext(Minecraft.getInstance());
      active = true;

      String durStr = clampedSec > 0 ? clampedSec + "s" : "manual";
      source.sendFeedback(Component.literal(
         "[Aeterna] Profiler started (" + durStr + ", gpuTimestamps=" + gpuOk + ")"
      ));
      return 1;
   }

   public static int stop(@Nullable FabricClientCommandSource source) {
      if (!active) {
         if (source != null) {
            source.sendError(Component.literal("[Aeterna] Profiler is not running."));
         }
         return 0;
      }
      finishSession(source);
      return 1;
   }

   public static int status(FabricClientCommandSource source) {
      if (!active) {
         String msg = lastChatSummary != null
            ? "[Aeterna] Profiler idle. Last run: " + lastChatSummary
            : "[Aeterna] Profiler idle. Run /aeterna prof start [seconds].";
         source.sendFeedback(Component.literal(msg));
         return 1;
      }
      double elapsed = (System.nanoTime() - sessionStartNs) / 1_000_000_000.0;
      source.sendFeedback(Component.literal(String.format(
         Locale.ROOT,
         "[Aeterna] Profiler running %.1fs | frames=%d avg=%.2fms p99=%.2fms | gpuHarvested=%d dropped=%d",
         elapsed, RING.totalFrames(), RING.avgMs(), RING.percentileMs(99.0),
         GPU_RING.harvestedFrames(), GPU_RING.droppedFrames()
      )));
      return 1;
   }

   public static int dump(FabricClientCommandSource source) {
      if (active) {
         writeFiles(source, false);
         return 1;
      }
      if (lastChatSummary != null) {
         source.sendFeedback(Component.literal("[Aeterna] Last profile: " + lastChatSummary + " (" + lastOutputSummaryName + ")"));
         return 1;
      }
      source.sendError(Component.literal("[Aeterna] No profile data yet. Run /aeterna prof start [seconds]."));
      return 0;
   }

   public static void onDisconnect() {
      if (active) {
         finishSession(null);
      }
   }

   public static void onDeviceClose() {
      active = false;
      GPU_RING.close();
   }

   // --- Render-thread lifecycle hooks ---

   public static void onFrameStart() {
      if (!active) {
         return;
      }
      long now = System.nanoTime();
      if (prevFrameStartNs != 0L) {
         long durationNs = now - prevFrameStartNs;
         long allocNow = currentThreadAllocBytes();
         long frameAlloc = Math.max(0L, allocNow - prevAllocBytes);
         prevAllocBytes = allocNow;
         totalAllocBytes += frameAlloc;
         long gcNow = totalGcCount();
         int frameGc = (int)Math.max(0L, gcNow - prevGcCount);
         prevGcCount = gcNow;

         RING.recordFrame(frameIndex, durationNs, COUNTERS, frameAlloc, frameGc, cachedContextKey, cachedFullContext);
         windowFrames++;
         windowVmaCreates += COUNTERS.vmaBufferCreates;
         windowDraws += COUNTERS.totalDraws();

         if (now - windowStartNs >= 1_000_000_000L) {
            flushWindowLine(now, allocNow);
         }

         if (sessionEndTargetNs > 0L && now >= sessionEndTargetNs) {
            finishSession(null);
            return;
         }
      }

      prevFrameStartNs = now;
      frameIndex++;
      COUNTERS.resetFrame();
      GPU_RING.beginFrame(frameIndex);
   }

   public static void onSubmit() {
      if (!active) {
         return;
      }
      Arrays.fill(SCRATCH_GPU_BUCKETS, 0L);
      long gpuTotal = GPU_RING.rotateAndHarvest(SCRATCH_GPU_BUCKETS);
      if (gpuTotal >= 0L) {
         GPU_RING.noteHarvestResult(gpuTotal);
         RING.recordGpuHarvest(gpuTotal, SCRATCH_GPU_BUCKETS, cachedContextKey);
         windowGpuNs += gpuTotal;
         windowGpuFrames++;
      }
   }

   public static void updateTickContext(Minecraft mc) {
      if (!active) {
         return;
      }
      try {
         Screen open = mc.gui.screen();
         screenOpen = open != null;
         String screen = open == null ? "none" : open.getClass().getSimpleName();
         int players = mc.level == null ? -1 : mc.level.players().size();
         String phase;
         if (P3Sim.INSTANCE.getInSim()) {
            phase = "P3Sim";
         } else if (DungeonUtils.INSTANCE.getInBoss()) {
            phase = "DungeonBoss";
         } else if (DungeonUtils.INSTANCE.getInClear()) {
            phase = "DungeonClear";
         } else {
            phase = LocationUtils.INSTANCE.getCurrentArea().name();
         }
         int areaHash = phase.hashCode();
         if (players != lastPlayers || !screen.equals(lastScreenName) || areaHash != lastAreaHash) {
            lastScreenName = screen;
            lastPlayers = players;
            lastAreaHash = areaHash;
            cachedContextKey = screen + "|" + phase;
            cachedFullContext = screen + "|" + players + "|" + phase;
         }
      } catch (RuntimeException ignored) {
      }
   }

   // --- Exclusive CPU phase recorders ---

   public static void recordTickNs(long ns) {
      if (active) COUNTERS.tickNs += ns;
   }

   public static void recordPollEventsNs(long ns) {
      if (active) COUNTERS.pollEventsNs += ns;
   }

   public static void recordExtractTotalNs(long totalNs) {
      if (active) {
         // Subtract nested hudCaptureNs so extractWorldNs is strictly exclusive
         long excl = Math.max(0L, totalNs - COUNTERS.hudCaptureNs);
         COUNTERS.extractWorldNs += excl;
      }
   }

   public static void recordHudCaptureNs(long ns) {
      if (active) COUNTERS.hudCaptureNs += ns;
   }

   public static void recordHudRebuild(int maskBit) {
      if (active) {
         COUNTERS.hudRebuiltMask |= maskBit;
         int idx = Integer.numberOfTrailingZeros(maskBit);
         if (idx >= 0 && idx < HUD_LAYER_REBUILDS.length) {
            HUD_LAYER_REBUILDS[idx]++;
         }
      }
   }

   public static void recordWorldSubmitNs(long ns) {
      if (active) COUNTERS.worldSubmitNs += ns;
   }

   public static void recordGuiRenderNs(long ns) {
      if (active) COUNTERS.guiRenderNs += ns;
   }

   public static void recordPresentWaitNs(long ns) {
      if (active) {
         COUNTERS.presentWaitNs += ns;
         COUNTERS.vkWaitSemaphoresNs += ns;
      }
   }

   public static void recordAcquireNs(long ns) {
      if (active) COUNTERS.vkAcquireNextImageNs += ns;
   }

   public static void recordBlitNs(long ns) {
      if (active) COUNTERS.presentBlitNs += ns;
   }

   public static void recordPresentSubmitNs(long ns) {
      if (active) {
         COUNTERS.presentSubmitNs += ns;
         COUNTERS.vkQueuePresentNs += ns;
      }
   }

   public static boolean isScreenOpen() {
      return screenOpen;
   }

   public static void recordHudWidgetChange(String name) {
      if (!active || name == null) return;
      long[] c = HUD_WIDGET_CHANGES.get(name);
      if (c == null) {
         if (HUD_WIDGET_CHANGES.size() >= 128) return;
         c = new long[1];
         HUD_WIDGET_CHANGES.put(name, c);
      }
      c[0]++;
   }

   public static void recordQueueSubmitNs(long ns) {
      if (active) {
         COUNTERS.vkQueueSubmitNs += ns;
         COUNTERS.presentSubmitNs += ns;
      }
   }

   public static void recordVmaCreate(long ns, long bytes) {
      recordVmaCreate(ns, bytes, null);
   }

   public static void recordVmaCreate(long ns, long bytes, @Nullable String label) {
      if (active) {
         COUNTERS.vmaBufferCreates++;
         COUNTERS.vmaBufferCreateNs += ns;
         COUNTERS.vmaBufferBytes += bytes;
         if (label != null) {
            String key = normalizeVmaLabel(label);
            long[] slot = VMA_LABELS.get(key);
            if (slot == null) {
               if (VMA_LABELS.size() >= 128) return;
               slot = new long[2];
               VMA_LABELS.put(key, slot);
            }
            slot[0]++;
            slot[1] += bytes;
         }
      }
   }

   private static String normalizeVmaLabel(String label) {
      if (label.startsWith("Aeterna Cell ")) return "Aeterna Cell";
      if (label.startsWith("Aeterna RigidMesh ")) return "Aeterna RigidMesh";
      return label;
   }

   public static void recordStagingUpload(long bytes) {
      if (active) {
         COUNTERS.stagingUploads++;
         COUNTERS.stagingUploadBytes += bytes;
      }
   }

   // --- RenderPass & CommandEncoder hooks ---

   public static void onRenderPassBegin(RenderPass pass, @Nullable String label) {
      if (!active) {
         return;
      }
      int bucket = ProfPassBucket.classify(label);
      COUNTERS.activeBucket = bucket;
      COUNTERS.activePassStartNs = System.nanoTime();
      COUNTERS.renderPassOpens[bucket]++;
      GPU_RING.beginPass(pass, bucket);
   }

   public static void onRenderPassEnd(RenderPass pass) {
      if (!active) {
         return;
      }
      int b = COUNTERS.activeBucket;
      if (COUNTERS.activePassStartNs != 0L && b >= 0 && b < ProfPassBucket.COUNT) {
         COUNTERS.cpuPassSubmitNs[b] += System.nanoTime() - COUNTERS.activePassStartNs;
      }
      COUNTERS.activePassStartNs = 0L;
      GPU_RING.endPass(pass);
   }

   public static void onBlitBegin(CommandEncoder encoder) {
      if (active) GPU_RING.writeEncoderPairStart(encoder, ProfPassBucket.SWAPCHAIN_BLIT);
   }

   public static void onBlitEnd(CommandEncoder encoder) {
      if (active) GPU_RING.writeEncoderPairEnd(encoder);
   }

   public static void onSetPipeline() {
      if (active) COUNTERS.pipelineBinds[COUNTERS.activeBucket]++;
   }

   public static void onSetUniform(boolean isTexture) {
      if (!active) return;
      int b = COUNTERS.activeBucket;
      if (isTexture) COUNTERS.textureBinds[b]++;
      else COUNTERS.uniformWrites[b]++;
   }

   public static void onScissorChange() {
      if (active) COUNTERS.scissorChanges[COUNTERS.activeBucket]++;
   }

   public static void onDraw(int vertexCount, int instanceCount) {
      if (!active) return;
      int b = COUNTERS.activeBucket;
      COUNTERS.drawCalls[b]++;
      if (instanceCount > 1) COUNTERS.instancedDraws[b]++;
      COUNTERS.vertices[b] += (long)vertexCount * Math.max(1, instanceCount);
   }

   public static void onDrawIndexed(int indexCount, int instanceCount) {
      if (!active) return;
      int b = COUNTERS.activeBucket;
      COUNTERS.drawCalls[b]++;
      if (instanceCount > 1) COUNTERS.instancedDraws[b]++;
      COUNTERS.indices[b] += (long)indexCount * Math.max(1, instanceCount);
   }

   public static void onMultiDraw(int drawCount) {
      if (!active) return;
      int b = COUNTERS.activeBucket;
      COUNTERS.drawCalls[b] += Math.max(1, drawCount);
      COUNTERS.multiDraws[b]++;
   }

   public static void onIndirectDraw(int drawCount) {
      if (!active) return;
      int b = COUNTERS.activeBucket;
      COUNTERS.drawCalls[b] += Math.max(1, drawCount);
      COUNTERS.indirectDraws[b]++;
   }

   /**
    * Optional zero-alloc per-listener module timing hook (Render thread only).
    */
   public static void recordModuleNs(Class<?> owner, long ns, boolean isTick) {
      recordModuleNs(owner, ns, isTick ? MODULE_BUCKET_TICK : MODULE_BUCKET_RENDER);
   }

   /**
    * Zero-alloc per-listener module timing hook split by bucket (tick / renderExtract / other events).
    */
   public static void recordModuleNs(Class<?> owner, long ns, int bucket) {
      if (!active || owner == null) {
         return;
      }
      long[] slot = MODULE_TIMINGS.get(owner);
      if (slot == null) {
         if (MODULE_TIMINGS.size() >= 128) {
            return;
         }
         slot = new long[6];
         MODULE_TIMINGS.put(owner, slot);
      }
      int idx = switch (bucket) {
         case MODULE_BUCKET_TICK -> 0;
         case MODULE_BUCKET_RENDER -> 2;
         default -> 4;
      };
      slot[idx] += ns;
      if (ns > slot[idx + 1]) slot[idx + 1] = ns;
   }

   // --- Window & Session Finalization ---

   private static void flushWindowLine(long now, long allocNow) {
      long heap = usedHeapMb();
      if (heap > heapPeakMb) heapPeakMb = heap;
      long gcNow = totalGcMs();
      long gcDelta = Math.max(0L, gcNow - windowGcStartMs);
      double allocMb = Math.max(0L, allocNow - windowAllocStartBytes) / (1024.0 * 1024.0);
      double gpuAvgMs = windowGpuFrames > 0L ? (windowGpuNs / (double)windowGpuFrames) / 1_000_000.0 : -1.0;
      long tSec = (now - sessionStartNs) / 1_000_000_000L;

      if (WINDOW_LINES.size() < 360) {
         WINDOW_LINES.add(String.format(
            Locale.ROOT,
            "{\"type\":\"win\",\"t\":%d,\"frames\":%d,\"gpuAvgMs\":%.3f,\"allocMB\":%.1f,\"heapMB\":%d,\"gcMs\":%d,\"vmaCreates\":%d,\"draws\":%d,\"ctx\":\"%s\"}",
            tSec, windowFrames, gpuAvgMs, allocMb, heap, gcDelta, windowVmaCreates, windowDraws, escapeJson(cachedFullContext)
         ));
      }

      windowStartNs = now;
      windowFrames = 0L;
      windowAllocStartBytes = allocNow;
      windowGcStartMs = gcNow;
      windowVmaCreates = 0L;
      windowDraws = 0L;
      windowGpuNs = 0L;
      windowGpuFrames = 0L;
   }

   private static void finishSession(@Nullable FabricClientCommandSource source) {
      active = false;
      writeFiles(source, true);
      GPU_RING.close();
   }

   private static void snapshotStartCaches() {
      startHudRebuilds = RetainedHudCache.totalRebuilds();
      startHudReuses = RetainedHudCache.totalReuses();
      startVertexHits = VertexReplay.replayed;
      startVertexMisses = VertexReplay.built;
      startRigidUploads = RigidGpuBatchManager.meshUploads;
      startRigidHits = RigidGpuBatchManager.meshHits;
      startRigidDraws = RigidGpuBatchManager.rigidDraws;
      startCellUploads = GpuRegionBatchManager.cellUploads;
      startCellDraws = GpuRegionBatchManager.retainedDraws;
      startItemUploads = ItemGpuBatchManager.meshUploads;
      startItemHits = ItemGpuBatchManager.itemHits;
      startHoloUploads = HologramGpuBatchManager.meshUploads;
      startHoloDraws = HologramGpuBatchManager.hologramDraws;
      startStateHits = RenderStateCache.hits;
      startStateRebuilt = RenderStateCache.rebuilt;
      startLayoutHits = TextLayoutCache.hits;
      startLayoutMisses = TextLayoutCache.misses;
      startNameTagHits = NameTagReplay.replayed;
      startNameTagMisses = NameTagReplay.built;
      startSubmitHits = SubmitReplay.replayed;
      startSubmitMisses = SubmitReplay.built;
      startGuiItemHits = GuiItemCache.hits;
      startGuiItemMisses = GuiItemCache.misses;
      startGuiTextHits = GuiTextCache.hits;
      startGuiTextMisses = GuiTextCache.misses;
      startEntitiesSkipped = SpatialVisibilityCache.entitiesSkipped;
      startCellsCulled = SpatialVisibilityCache.cellsCulled;
      startHologramsSkipped = SpatialVisibilityCache.hologramsSkipped;
      startPoolHits = GpuRetainedPool.poolHits;
      startPoolMisses = GpuRetainedPool.poolMisses;
      Arrays.fill(HUD_LAYER_REBUILDS, 0L);
   }

   private static void writeFiles(@Nullable FabricClientCommandSource source, boolean isStop) {
      double durationSec = Math.max(0.001, (System.nanoTime() - sessionStartNs) / 1_000_000_000.0);
      String ts = LocalDateTime.now().format(DateTimeFormatter.ofPattern("MMdd-HHmmss"));
      String summaryName = "aeterna-prof-" + ts + ".summary.json";
      String windowsName = "aeterna-prof-" + ts + ".windows.jsonl";

      String summaryJson = buildSummaryJson(durationSec);
      List<String> winCopy = new ArrayList<>(WINDOW_LINES);

      long frames = RING.totalFrames();
      double avg = RING.avgMs();
      double p99 = RING.percentileMs(99.0);
      double max = RING.maxMs();
      double gpuAvg = RING.gpuMeasuredFrames > 0L ? (RING.sumGpuTotalNs / (double)RING.gpuMeasuredFrames) / 1_000_000.0 : -1.0;
      double allocRate = (totalAllocBytes / (1024.0 * 1024.0)) / durationSec;
      String chatLine = String.format(
         Locale.ROOT,
         "[Aeterna] Prof %s: %d frames (%.1fs) | avg=%.2fms (%.0f FPS) p99=%.2fms max=%.2fms | gpu=%.2fms | alloc=%.0fMB/s | saved %s",
         isStop ? "saved" : "dump", frames, durationSec, avg, avg > 0 ? 1000.0 / avg : 0.0, p99, max, gpuAvg, allocRate, summaryName
      );
      lastOutputSummaryName = summaryName;
      lastChatSummary = chatLine;

      Path gameDir = FabricLoader.getInstance().getGameDir();
      Util.ioPool().execute(() -> {
         try {
            Files.writeString(gameDir.resolve(summaryName), summaryJson, StandardCharsets.UTF_8);
            try (BufferedWriter bw = Files.newBufferedWriter(gameDir.resolve(windowsName), StandardCharsets.UTF_8)) {
               for (String line : winCopy) {
                  bw.write(line);
                  bw.newLine();
               }
            }
         } catch (IOException ex) {
            Aeterna.LOG.warn("[Aeterna][Prof] Failed to write profile files: {}", ex.toString());
         }
      });

      if (source != null) {
         source.sendFeedback(Component.literal(chatLine));
      } else {
         Minecraft mc = Minecraft.getInstance();
         mc.execute(() -> {
            if (mc.player != null) {
               mc.player.sendSystemMessage(Component.literal(chatLine));
            }
         });
      }
   }

   private static String buildSummaryJson(double durationSec) {
      long n = Math.max(1L, RING.totalFrames());
      long gn = Math.max(1L, RING.gpuMeasuredFrames);
      FabricLoader fl = FabricLoader.getInstance();
      String gpuName = "unknown";
      String driver = "unknown";
      try {
         DeviceInfo info = RenderSystem.getDevice().getDeviceInfo();
         gpuName = info.name();
         driver = info.driverInfo();
      } catch (Throwable ignored) {
      }

      StringBuilder sb = new StringBuilder(8192);
      sb.append("{\n  \"schemaVersion\": 1,\n");
      sb.append(String.format(Locale.ROOT,
         "  \"meta\": {\"gpu\": \"%s\", \"driver\": \"%s\", \"durationSec\": %.3f, \"totalFrames\": %d, \"gpuMeasuredFrames\": %d, \"droppedGpuFrames\": %d, \"mods\": {\"sodium\": %s, \"polydium\": %s, \"immediatelyfast\": %s, \"obe\": %s, \"moreculling\": %s}},\n",
         escapeJson(gpuName), escapeJson(driver), durationSec, RING.totalFrames(), RING.gpuMeasuredFrames, GPU_RING.droppedFrames(),
         fl.isModLoaded("sodium"), fl.isModLoaded("polydium"), fl.isModLoaded("immediatelyfast"), fl.isModLoaded("obe"), fl.isModLoaded("moreculling")
      ));

      sb.append(String.format(Locale.ROOT,
         "  \"frameTimesMs\": {\"avg\": %.3f, \"p50\": %.3f, \"p95\": %.3f, \"p99\": %.3f, \"p999\": %.3f, \"max\": %.3f, \"ge2ms\": %d, \"ge2msPct\": %.2f, \"ge5ms\": %d, \"ge10ms\": %d, \"ge16ms\": %d},\n",
         RING.avgMs(), RING.percentileMs(50.0), RING.percentileMs(95.0), RING.percentileMs(99.0), RING.percentileMs(99.9), RING.maxMs(),
         RING.ge2msCount(), 100.0 * RING.ge2msCount() / n, RING.ge5msCount(), RING.ge10msCount(), RING.ge16msCount()
      ));

      sb.append(String.format(Locale.ROOT,
         "  \"cpuPhasesAvgMs\": {\"tick\": %.4f, \"pollEvents\": %.4f, \"extractWorld\": %.4f, \"extractGui\": %.4f, \"worldSubmit\": %.4f, \"hudCapture\": %.4f, \"guiRender\": %.4f, \"presentBlit\": %.4f, \"presentWait\": %.4f, \"presentSubmit\": %.4f},\n",
         nsToAvgMs(RING.sumTickNs, n), nsToAvgMs(RING.sumPollEventsNs, n), nsToAvgMs(RING.sumExtractWorldNs, n),
         nsToAvgMs(RING.sumExtractGuiNs, n), nsToAvgMs(RING.sumWorldSubmitNs, n), nsToAvgMs(RING.sumHudCaptureNs, n),
         nsToAvgMs(RING.sumGuiRenderNs, n), nsToAvgMs(RING.sumPresentBlitNs, n), nsToAvgMs(RING.sumPresentWaitNs, n),
         nsToAvgMs(RING.sumPresentSubmitNs, n)
      ));

      sb.append("  \"gpuPasses\": {\n");
      for (int i = 0; i < ProfPassBucket.COUNT; i++) {
         sb.append(String.format(Locale.ROOT,
            "    \"%s\": {\"gpuAvgUs\": %.2f, \"cpuSubmitAvgUs\": %.2f, \"drawsAvg\": %.2f, \"instancedAvg\": %.2f, \"multiDrawsAvg\": %.2f, \"indirectDrawsAvg\": %.2f, \"vertsAvg\": %.1f, \"indicesAvg\": %.1f, \"pipelineBindsAvg\": %.2f, \"uniformBindsAvg\": %.2f, \"textureBindsAvg\": %.2f, \"scissorsAvg\": %.2f, \"passOpensAvg\": %.2f}%s\n",
            ProfPassBucket.NAMES[i],
            RING.gpuMeasuredFrames > 0L ? (RING.sumGpuPassNs[i] / (double)gn) / 1000.0 : -1.0,
            (RING.sumCpuPassNs[i] / (double)n) / 1000.0,
            RING.sumDraws[i] / (double)n, RING.sumInstancedDraws[i] / (double)n,
            RING.sumMultiDraws[i] / (double)n, RING.sumIndirectDraws[i] / (double)n,
            RING.sumVertices[i] / (double)n, RING.sumIndices[i] / (double)n,
            RING.sumPipelineBinds[i] / (double)n, RING.sumUniformWrites[i] / (double)n,
            RING.sumTextureBinds[i] / (double)n, RING.sumScissorChanges[i] / (double)n,
            RING.sumRenderPassOpens[i] / (double)n,
            i + 1 < ProfPassBucket.COUNT ? "," : ""
         ));
      }
      sb.append("  },\n");

      sb.append(String.format(Locale.ROOT,
         "  \"gpuMemoryAndSync\": {\"vmaCreates\": %d, \"vmaCreateTotalMs\": %.3f, \"vmaBytes\": %d, \"stagingUploads\": %d, \"stagingMBps\": %.2f, \"vkWaitSemaphoresAvgUs\": %.2f, \"vkAcquireAvgUs\": %.2f, \"vkSubmitAvgUs\": %.2f, \"vkPresentAvgUs\": %.2f},\n",
         RING.sumVmaCreates, RING.sumVmaCreateNs / 1_000_000.0, RING.sumVmaBytes,
         RING.sumStagingUploads, (RING.sumStagingBytes / (1024.0 * 1024.0)) / durationSec,
         (RING.sumVkWaitSemaphoresNs / (double)n) / 1000.0, (RING.sumVkAcquireNs / (double)n) / 1000.0,
         (RING.sumVkSubmitNs / (double)n) / 1000.0, (RING.sumVkPresentNs / (double)n) / 1000.0
      ));

      long gcCountDelta = Math.max(0L, totalGcCount() - startGcCount);
      long gcMsDelta = Math.max(0L, totalGcMs() - startGcMs);
      sb.append(String.format(Locale.ROOT,
         "  \"gcAndAlloc\": {\"renderThreadAllocMBps\": %.2f, \"heapStartMB\": %d, \"heapEndMB\": %d, \"heapPeakMB\": %d, \"gcCount\": %d, \"gcTotalMs\": %d, \"directMemMB\": %d},\n",
         (totalAllocBytes / (1024.0 * 1024.0)) / durationSec, heapStartMb, usedHeapMb(), heapPeakMb, gcCountDelta, gcMsDelta, directMemMb()
      ));

      sb.append(String.format(Locale.ROOT,
         "  \"caches\": {\"retainedHud\": {\"rebuilds\": %d, \"reuses\": %d, \"byLayer\": {\"hotbar\": %d, \"thirdParty\": %d, \"engStatic\": %d, \"engFast\": %d, \"staticPackets\": %d, \"engSlow\": %d}}, \"stateCache\": {\"hits\": %d, \"rebuilt\": %d}, \"vertexReplay\": {\"hits\": %d, \"misses\": %d}, \"submitReplay\": {\"hits\": %d, \"misses\": %d}, \"textLayout\": {\"hits\": %d, \"misses\": %d}, \"nameTag\": {\"hits\": %d, \"misses\": %d}, \"guiItem\": {\"hits\": %d, \"misses\": %d}, \"guiText\": {\"hits\": %d, \"misses\": %d}, \"rigidGpu\": {\"uploads\": %d, \"hits\": %d, \"draws\": %d}, \"regionGpu\": {\"uploads\": %d, \"draws\": %d}, \"itemGpu\": {\"uploads\": %d, \"hits\": %d}, \"hologramGpu\": {\"uploads\": %d, \"draws\": %d}, \"gpuPool\": {\"liveBytes\": %d, \"liveBuffers\": %d, \"pooledBytes\": %d, \"pooledBuffers\": %d, \"hits\": %d, \"misses\": %d, \"pendingRetire\": %d}, \"spatialCull\": {\"entitiesSkipped\": %d, \"cellsCulled\": %d, \"hologramsSkipped\": %d}},\n",
         RetainedHudCache.totalRebuilds() - startHudRebuilds, RetainedHudCache.totalReuses() - startHudReuses,
         HUD_LAYER_REBUILDS[0], HUD_LAYER_REBUILDS[1], HUD_LAYER_REBUILDS[2], HUD_LAYER_REBUILDS[3], HUD_LAYER_REBUILDS[4], HUD_LAYER_REBUILDS[5],
         RenderStateCache.hits - startStateHits, RenderStateCache.rebuilt - startStateRebuilt,
         VertexReplay.replayed - startVertexHits, VertexReplay.built - startVertexMisses,
         SubmitReplay.replayed - startSubmitHits, SubmitReplay.built - startSubmitMisses,
         TextLayoutCache.hits - startLayoutHits, TextLayoutCache.misses - startLayoutMisses,
         NameTagReplay.replayed - startNameTagHits, NameTagReplay.built - startNameTagMisses,
         GuiItemCache.hits - startGuiItemHits, GuiItemCache.misses - startGuiItemMisses,
         GuiTextCache.hits - startGuiTextHits, GuiTextCache.misses - startGuiTextMisses,
         RigidGpuBatchManager.meshUploads - startRigidUploads, RigidGpuBatchManager.meshHits - startRigidHits, RigidGpuBatchManager.rigidDraws - startRigidDraws,
         GpuRegionBatchManager.cellUploads - startCellUploads, GpuRegionBatchManager.retainedDraws - startCellDraws,
         ItemGpuBatchManager.meshUploads - startItemUploads, ItemGpuBatchManager.itemHits - startItemHits,
         HologramGpuBatchManager.meshUploads - startHoloUploads, HologramGpuBatchManager.hologramDraws - startHoloDraws,
         GpuRetainedPool.liveBytes(), GpuRetainedPool.liveBuffers(), GpuRetainedPool.pooledBytes(), GpuRetainedPool.pooledBuffers(),
         GpuRetainedPool.poolHits - startPoolHits, GpuRetainedPool.poolMisses - startPoolMisses, GpuRetainedPool.pendingRetireCount(),
         SpatialVisibilityCache.entitiesSkipped - startEntitiesSkipped, SpatialVisibilityCache.cellsCulled - startCellsCulled, SpatialVisibilityCache.hologramsSkipped - startHologramsSkipped
      ));

      // Top 15 VMA buffer create labels
      List<Map.Entry<String, long[]>> vmaLabels = new ArrayList<>(VMA_LABELS.entrySet());
      vmaLabels.sort(Comparator.comparingLong((Map.Entry<String, long[]> e) -> e.getValue()[1]).reversed());
      sb.append("  \"topVmaLabels\": [");
      int vLimit = Math.min(15, vmaLabels.size());
      for (int i = 0; i < vLimit; i++) {
         var e = vmaLabels.get(i);
         long[] v = e.getValue();
         if (i > 0) sb.append(", ");
         sb.append(String.format(Locale.ROOT, "{\"label\": \"%s\", \"creates\": %d, \"bytes\": %d}", escapeJson(e.getKey()), v[0], v[1]));
      }
      sb.append("],\n");

      // Top 15 EngineerClient modules by total (tick + render + other event) time
      List<Map.Entry<Class<?>, long[]>> mods = new ArrayList<>(MODULE_TIMINGS.entrySet());
      mods.sort(Comparator.comparingLong((Map.Entry<Class<?>, long[]> e) -> e.getValue()[0] + e.getValue()[2] + e.getValue()[4]).reversed());
      sb.append("  \"topModules\": [");
      int mLimit = Math.min(15, mods.size());
      for (int i = 0; i < mLimit; i++) {
         var e = mods.get(i);
         long[] v = e.getValue();
         if (i > 0) sb.append(", ");
         sb.append(String.format(Locale.ROOT,
            "{\"name\": \"%s\", \"tickTotalMs\": %.3f, \"tickMaxMs\": %.3f, \"renderTotalMs\": %.3f, \"renderMaxMs\": %.3f, \"eventTotalMs\": %.3f, \"eventMaxMs\": %.3f}",
            escapeJson(e.getKey().getSimpleName()), v[0] / 1e6, v[1] / 1e6, v[2] / 1e6, v[3] / 1e6, v[4] / 1e6, v[5] / 1e6
         ));
      }
      sb.append("],\n");

      // Top 15 HUD widgets triggering cache rebuilds
      List<Map.Entry<String, long[]>> hudWidgets = new ArrayList<>(HUD_WIDGET_CHANGES.entrySet());
      hudWidgets.sort(Comparator.comparingLong((Map.Entry<String, long[]> e) -> e.getValue()[0]).reversed());
      sb.append("  \"topHudRebuilders\": [");
      int hLimit = Math.min(15, hudWidgets.size());
      for (int i = 0; i < hLimit; i++) {
         var e = hudWidgets.get(i);
         if (i > 0) sb.append(", ");
         sb.append(String.format(Locale.ROOT, "{\"name\": \"%s\", \"changes\": %d}", escapeJson(e.getKey()), e.getValue()[0]));
      }
      sb.append("],\n");

      // By context
      sb.append("  \"byContext\": {");
      int ci = 0;
      for (var e : RING.byContext.entrySet()) {
         FrameRecordRing.ContextStats cs = e.getValue();
         if (ci++ > 0) sb.append(", ");
         sb.append(String.format(Locale.ROOT,
            "\"%s\": {\"frames\": %d, \"avgMs\": %.3f, \"maxMs\": %.3f, \"ge2ms\": %d, \"gpuAvgMs\": %.3f}",
            escapeJson(e.getKey()), cs.frames, cs.frames > 0 ? (cs.totalNs / (double)cs.frames) / 1e6 : 0.0,
            cs.maxNs / 1e6, cs.ge2ms, cs.gpuFrames > 0 ? (cs.gpuTotalNs / (double)cs.gpuFrames) / 1e6 : -1.0
         ));
      }
      sb.append("},\n");

      // Worst frames
      sb.append("  \"worstFrames\": [\n");
      for (int i = 0; i < RING.worstFrames.size(); i++) {
         FrameRecordRing.WorstFrame w = RING.worstFrames.get(i);
         long accountedNs = w.tickNs() + w.extractWorldNs() + w.extractGuiNs() + w.worldSubmitNs()
            + w.hudCaptureNs() + w.guiRenderNs() + w.presentWaitNs() + w.presentBlitNs() + w.vkSubmitNs() + w.vkPresentNs();
         long unaccountedNs = Math.max(0L, w.durationNs() - accountedNs);
         sb.append(String.format(Locale.ROOT,
            "    {\"frame\": %d, \"ms\": %.3f, \"tickMs\": %.3f, \"extractMs\": %.3f, \"worldMs\": %.3f, \"hudMs\": %.3f, \"guiMs\": %.3f, \"waitMs\": %.3f, \"blitMs\": %.3f, \"submitMs\": %.3f, \"presentMs\": %.3f, \"unaccountedMs\": %.3f, \"gc\": %d, \"vmaCreates\": %d, \"draws\": %d, \"allocKB\": %d, \"hudRebuilt\": \"%s\", \"ctx\": \"%s\"}%s\n",
            w.frameIndex(), w.durationNs() / 1e6, w.tickNs() / 1e6, w.extractWorldNs() / 1e6, w.worldSubmitNs() / 1e6,
            w.hudCaptureNs() / 1e6, w.guiRenderNs() / 1e6, w.presentWaitNs() / 1e6, w.presentBlitNs() / 1e6,
            w.vkSubmitNs() / 1e6, w.vkPresentNs() / 1e6, unaccountedNs / 1e6, w.gcCount(),
            w.vmaCreates(), w.draws(), w.allocBytes() >> 10, FrameWatch.formatHudMask(w.hudMask()), escapeJson(w.context()),
            i + 1 < RING.worstFrames.size() ? "," : ""
         ));
      }
      sb.append("  ]\n}\n");
      return sb.toString();
   }

   private static double nsToAvgMs(long totalNs, long frames) {
      return (totalNs / (double)frames) / 1_000_000.0;
   }

   private static String escapeJson(String s) {
      if (s == null) return "";
      return s.replace("\\", "\\\\").replace("\"", "\\\"");
   }
}
