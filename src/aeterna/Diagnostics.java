package io.github.aeterna;

import io.github.aeterna.culling.SpatialVisibilityCache;
import io.github.aeterna.gpu.*;
import io.github.aeterna.gpu.GpuRegionBatchManager.RegionCell;
import io.github.aeterna.gui.*;
import io.github.aeterna.residency.*;
import it.unimi.dsi.fastutil.objects.*;
import java.io.IOException;
import java.nio.file.*;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.function.Function;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Util;
import net.minecraft.world.entity.Entity;

// Zero per-frame cost: maps touched only on rejections/invalidations or /aeterna report.
public final class Diagnostics {
   private static final Map<String, Long> GPU_REJECTIONS = new LinkedHashMap<>(), UNSUPPORTED_SUBMITS = new LinkedHashMap<>(), INVALIDATIONS = new LinkedHashMap<>();
   private static final Reference2LongOpenHashMap<Class<?>> MODEL_MISSES = new Reference2LongOpenHashMap<>();
   private static int peakPendingRetire;

   private Diagnostics() {}
   public static void reset() { GPU_REJECTIONS.clear(); UNSUPPORTED_SUBMITS.clear(); INVALIDATIONS.clear(); MODEL_MISSES.clear(); peakPendingRetire = 0; }
   public static void noteModelMiss(Object model) { if (model != null) MODEL_MISSES.addTo(model.getClass(), 1L); }
   private static void note(Map<String, Long> map, String key) { if (map.size() < 64 || map.containsKey(key)) map.merge(key, 1L, Long::sum); }
   public static void noteGpuReject(String reason) { note(GPU_REJECTIONS, reason); }
   public static void noteUnsupportedSubmit(String method) { note(UNSUPPORTED_SUBMITS, method); }
   public static void noteInvalidation(String reason) { note(INVALIDATIONS, reason); }
   public static void notePendingRetire(int count) { if (count > peakPendingRetire) peakPendingRetire = count; }

   public static int writeAndReport(FabricClientCommandSource source) {
      Minecraft mc = Minecraft.getInstance();
      int fps = mc.getFps(), total = 0, noRes = 0, mDyn = 0, mSet = 0, mGpu = 0, mAnim = 0, mHolo = 0, stuck = 0, pending = 0;
      boolean oit = mc.gameRenderer.useImprovedTransparency();
      Map<String, int[]> byType = new LinkedHashMap<>();
      if (mc.level != null) {
         for (Entity e : mc.level.entitiesForRendering()) {
            total++;
            int[] c = byType.computeIfAbsent(BuiltInRegistries.ENTITY_TYPE.getKey(e.getType()).toString(), k -> new int[6]);
            c[0]++;
            EntityResident res = e instanceof CacheHolder h ? h.aeterna$resident() : null;
            if (res == null) { noRes++; c[5]++; continue; }
            switch (res.mode) {
               case DYNAMIC -> { mDyn++; c[5]++; }
               case SETTLING -> { mSet++; c[4]++; }
               case RETAINED_GPU -> {
                  mGpu++; c[1]++;
                  RegionCell cell = res.cell;
                  if (cell == null || (!cell.dirty && (!cell.hasUploadedGpu() || res.uploadedBuildId != cell.buildId))) stuck++;
                  else if (cell.dirty) pending++;
               }
               case RIGID_INSTANCE_GPU -> { mGpu++; c[1]++; if (res.rigidMesh == null) stuck++; }
               case RETAINED_ANIMATED -> { mAnim++; c[3]++; }
               case HOLOGRAM_ONLY -> { mHolo++; c[2]++; }
            }
         }
      }

      int activeCells = GpuRegionBatchManager.activeCellCount(), visibleCells = GpuRegionBatchManager.visibleCellCount();
      int dirty = 0, uploaded = 0, empty = 0, cellEnt = 0, cellSkulls = 0;
      for (RegionCell cell : GpuRegionBatchManager.cells().values()) {
         if (cell.dirty) dirty++;
         if (cell.hasUploadedGpu()) uploaded++;
         List<ResidentEntry> resList = cell.residents();
         if (resList.isEmpty()) empty++;
         for (int i = 0, n = resList.size(); i < n; i++) {
            ResidentEntry r = resList.get(i);
            if (r instanceof SkullBlockResident) cellSkulls++; else if (r instanceof EntityResident) cellEnt++;
         }
      }

      FabricLoader fl = FabricLoader.getInstance();
      long hits = RenderStateCache.hits, totalStates = hits + RenderStateCache.rebuilt;
      double vramMb = GpuRetainedPool.liveBytes() / (1024.0 * 1024.0);
      StringBuilder sb = new StringBuilder(2048);
      sb.append("=== Aeterna Diagnostic Report ===\nTime: ").append(LocalDateTime.now().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME)).append('\n')
         .append(String.format("FPS: %d | enabled=%s gpuRetained=%s spatialCulling=%s hologramFastPath=%s retainSkullBlocks=%s verify=%s oit=%s%n",
            fps, Aeterna.enabled, Aeterna.gpuRetained, Aeterna.spatialCulling, Aeterna.hologramFastPath, Aeterna.retainSkullBlocks, StateVerifier.active, oit))
         .append(String.format("Compat mods: sodium=%s polydium=%s entityculling=%s immediatelyfast=%s obe=%s bbe=%s moreculling=%s%n",
            fl.isModLoaded("sodium"), fl.isModLoaded("polydium"), fl.isModLoaded("entityculling"), fl.isModLoaded("immediatelyfast"),
            fl.isModLoaded("obe"), fl.isModLoaded("bbe"), fl.isModLoaded("moreculling")))
         .append(String.format("StateCache: %d reused, %d rebuilt (%.1f%%), %d stored%n", hits, RenderStateCache.rebuilt, totalStates == 0L ? 0.0 : 100.0 * hits / totalStates, RenderStateCache.stored))
         .append(String.format("Replays: layouts=%d/%d | vertex=%d/%d | nametag=%d/%d | submit=%d/%d | guiItems=%d/%d | guiText=%d/%d%n",
            TextLayoutCache.hits, TextLayoutCache.misses, VertexReplay.replayed, VertexReplay.built, NameTagReplay.replayed, NameTagReplay.built,
            SubmitReplay.replayed, SubmitReplay.built, GuiItemCache.hits, GuiItemCache.misses, GuiTextCache.hits, GuiTextCache.misses))
         .append(String.format("GPU Pool: %.2f MB VRAM (%d buffers, %d pendingRetire, peakPending=%d) | Cells: active=%d visible=%d uploaded=%d dirty=%d empty=%d (entities=%d skulls=%d) | uploads=%d retainedDraws=%d | Rigid: meshes=%d visible=%d uploads=%d hits=%d draws=%d%n",
            vramMb, GpuRetainedPool.liveBuffers(), GpuRetainedPool.pendingRetireCount(), peakPendingRetire, activeCells, visibleCells, uploaded, dirty, empty, cellEnt, cellSkulls,
            GpuRegionBatchManager.cellUploads, GpuRegionBatchManager.retainedDraws, RigidGpuBatchManager.activeMeshCount(), RigidGpuBatchManager.visibleRigidCount(),
            RigidGpuBatchManager.meshUploads, RigidGpuBatchManager.meshHits, RigidGpuBatchManager.rigidDraws))
         .append(String.format("Culling: entitiesSkipped=%d cellsCulled=%d hologramsSkipped=%d%n", SpatialVisibilityCache.entitiesSkipped, SpatialVisibilityCache.cellsCulled, SpatialVisibilityCache.hologramsSkipped))
         .append(String.format("Live Entities (%d): GPU=%d Hologram=%d Animated=%d Settling=%d Dynamic=%d Uncached=%d (pendingGpu=%d, stuckGpu=%d)%n",
            total, mGpu, mHolo, mAnim, mSet, mDyn, noRes, pending, stuck))
         .append("\nTop Entity Types (total | gpu | hologram | animated | settling | dynamic/uncached):\n");

      List<Map.Entry<String, int[]>> sorted = new ArrayList<>(byType.entrySet());
      sorted.sort(Comparator.comparingInt((Map.Entry<String, int[]> e) -> e.getValue()[0]).reversed());
      for (int i = 0, n = Math.min(15, sorted.size()); i < n; i++) {
         var e = sorted.get(i); int[] c = e.getValue();
         sb.append(String.format("  %-34s total=%4d gpu=%4d holo=%4d anim=%4d set=%3d dyn=%4d%n", e.getKey(), c[0], c[1], c[2], c[3], c[4], c[5]));
      }
      appendTop(sb, "GPU Promotion Rejections", GPU_REJECTIONS, Function.identity(), 12);
      appendTop(sb, "Unsupported Submit Calls", UNSUPPORTED_SUBMITS, Function.identity(), 12);
      appendTop(sb, "Resident Invalidations", INVALIDATIONS, Function.identity(), 12);
      appendModelMisses(sb);

      List<String> warnings = new ArrayList<>();
      if (StateVerifier.active) warnings.add("Verify is ON (hurts FPS substantially — run /aeterna verify to turn off)");
      if (GpuRetainedPool.pendingRetireCount() > 64) warnings.add("High pendingRetire GPU buffers: " + GpuRetainedPool.pendingRetireCount());
      if (stuck > 0) warnings.add("Stuck RETAINED_GPU residents missing uploaded cell/buildId: " + stuck);
      if (empty > 0) warnings.add("Empty RegionCells left in map: " + empty);
      if (mAnim > mGpu && total > 20) warnings.add("More RETAINED_ANIMATED (" + mAnim + ") than RETAINED_GPU (" + mGpu + ") — check GPU Promotion Rejections above");
      String warnStr = warnings.isEmpty() ? "none" : String.join("; ", warnings);
      sb.append("\nAnomalies: ").append(warnStr).append('\n');

      String reportText = sb.toString(); Path reportPath = fl.getGameDir().resolve("aeterna-report.txt");
      Util.ioPool().execute(() -> { try { Files.writeString(reportPath, reportText); } catch (IOException ex) { Aeterna.LOG.warn("Couldn't write diagnostic report {}", reportPath, ex); } });
      Aeterna.LOG.info("\n{}", reportText);
      source.sendFeedback(Component.literal(String.format("[Aeterna] %d FPS | Live %d entities: GPU=%d Holo=%d Anim=%d Dyn=%d | SkullsInGpu=%d", fps, total, mGpu, mHolo, mAnim, mDyn + noRes, cellSkulls)));
      source.sendFeedback(Component.literal(String.format("GPU cells: %d active (%d visible, %.2f MB VRAM, %d pendingRetire), %d retained draws | Culling skipped: %d entities, %d cells",
         activeCells, visibleCells, vramMb, GpuRetainedPool.pendingRetireCount(), GpuRegionBatchManager.retainedDraws, SpatialVisibilityCache.entitiesSkipped, SpatialVisibilityCache.cellsCulled)));
      source.sendFeedback(Component.literal("Anomalies: " + warnStr + " | Full report saved to " + reportPath.getFileName()));
      return 1;
   }

   private static void appendModelMisses(StringBuilder sb) {
      sb.append("\nModel Cache Misses (Top 10): ");
      if (MODEL_MISSES.isEmpty()) { sb.append("none\n"); return; }
      sb.append('\n');
      List<Reference2LongMap.Entry<Class<?>>> list = new ArrayList<>(MODEL_MISSES.reference2LongEntrySet());
      list.sort(Comparator.comparingLong((Reference2LongMap.Entry<Class<?>> e) -> e.getLongValue()).reversed());
      for (int i = 0, n = Math.min(10, list.size()); i < n; i++) {
         var e = list.get(i);
         sb.append(String.format("  %-42s %d%n", e.getKey().getSimpleName(), e.getLongValue()));
      }
   }

   private static <K> void appendTop(StringBuilder sb, String title, Map<K, Long> map, Function<K, String> keyFmt, int limit) {
      sb.append('\n').append(title).append(": ");
      if (map.isEmpty()) { sb.append("none\n"); return; }
      sb.append('\n');
      List<Map.Entry<K, Long>> list = new ArrayList<>(map.entrySet());
      list.sort(Map.Entry.<K, Long>comparingByValue().reversed());
      for (int i = 0, n = Math.min(limit, list.size()); i < n; i++) sb.append(String.format("  %-42s %d%n", keyFmt.apply(list.get(i).getKey()), list.get(i).getValue()));
   }
}
