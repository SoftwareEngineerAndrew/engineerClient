package io.github.aeterna;

import io.github.aeterna.culling.SpatialVisibilityCache;
import io.github.aeterna.gui.GuiItemCache;
import io.github.aeterna.gui.GuiTextCache;
import io.github.aeterna.gpu.GpuPassPhase;
import io.github.aeterna.gpu.GpuRegionBatchManager;
import io.github.aeterna.gpu.GpuRegionBatchManager.RegionCell;
import io.github.aeterna.gpu.GpuRetainedPool;
import io.github.aeterna.gpu.ResidentEntry;
import io.github.aeterna.residency.EntityResident;
import io.github.aeterna.residency.EntityResident.Mode;
import io.github.aeterna.residency.SkullBlockResident;
import it.unimi.dsi.fastutil.objects.Reference2LongMap;
import it.unimi.dsi.fastutil.objects.Reference2LongOpenHashMap;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Util;
import net.minecraft.world.entity.Entity;

// Zero per-frame cost: maps touched only on rejections/invalidations or /aeterna report.
public final class Diagnostics {
   private static final Map<String, Long> GPU_REJECTIONS = new LinkedHashMap<>();
   private static final Map<String, Long> UNSUPPORTED_SUBMITS = new LinkedHashMap<>();
   private static final Map<String, Long> INVALIDATIONS = new LinkedHashMap<>();
   private static final Reference2LongOpenHashMap<Class<?>> MODEL_MISSES = new Reference2LongOpenHashMap<>();
   private static int peakPendingRetire;

   private Diagnostics() {
   }

   public static void reset() {
      GPU_REJECTIONS.clear();
      UNSUPPORTED_SUBMITS.clear();
      INVALIDATIONS.clear();
      MODEL_MISSES.clear();
      peakPendingRetire = 0;
   }

   public static void noteModelMiss(Object model) {
      if (model != null) {
         MODEL_MISSES.addTo(model.getClass(), 1L);
      }
   }

   public static void noteGpuReject(String reason) {
      if (GPU_REJECTIONS.size() < 64 || GPU_REJECTIONS.containsKey(reason)) {
         GPU_REJECTIONS.merge(reason, 1L, Long::sum);
      }
   }

   public static void noteUnsupportedSubmit(String method) {
      if (UNSUPPORTED_SUBMITS.size() < 64 || UNSUPPORTED_SUBMITS.containsKey(method)) {
         UNSUPPORTED_SUBMITS.merge(method, 1L, Long::sum);
      }
   }

   public static void noteInvalidation(String reason) {
      if (INVALIDATIONS.size() < 64 || INVALIDATIONS.containsKey(reason)) {
         INVALIDATIONS.merge(reason, 1L, Long::sum);
      }
   }

   public static void notePendingRetire(int count) {
      if (count > peakPendingRetire) {
         peakPendingRetire = count;
      }
   }

   public static int writeAndReport(FabricClientCommandSource source) {
      Minecraft mc = Minecraft.getInstance();
      ClientLevel level = mc.level;
      int fps = mc.getFps();
      boolean oit = mc.gameRenderer.useImprovedTransparency();

      int totalEntities = 0;
      int noResident = 0;
      int modeDynamic = 0;
      int modeSettling = 0;
      int modeGpu = 0;
      int modeAnimated = 0;
      int modeHologram = 0;
      int stuckPromoted = 0;
      int pendingGpu = 0;

      Map<String, int[]> byType = new LinkedHashMap<>();
      if (level != null) {
         for (Entity e : level.entitiesForRendering()) {
            totalEntities++;
            String typeKey = BuiltInRegistries.ENTITY_TYPE.getKey(e.getType()).toString();
            int[] counts = byType.computeIfAbsent(typeKey, k -> new int[6]);
            counts[0]++;
            EntityResident res = e instanceof CacheHolder h ? h.aeterna$resident() : null;
            if (res == null) {
               noResident++;
               counts[5]++;
            } else {
               switch (res.mode) {
                  case DYNAMIC -> {
                     modeDynamic++;
                     counts[5]++;
                  }
                  case SETTLING -> {
                     modeSettling++;
                     counts[4]++;
                  }
                  case RETAINED_GPU -> {
                     modeGpu++;
                     counts[1]++;
                     RegionCell cell = res.cell;
                     if (cell == null) {
                        stuckPromoted++;
                     } else if (cell.dirty) {
                        pendingGpu++;
                     } else if (!cell.hasUploadedGpu() || res.uploadedBuildId != cell.buildId) {
                        stuckPromoted++;
                     }
                  }
                  case RIGID_INSTANCE_GPU -> {
                     modeGpu++;
                     counts[1]++;
                     if (res.rigidMesh == null) {
                        stuckPromoted++;
                     }
                  }
                  case RETAINED_ANIMATED -> {
                     modeAnimated++;
                     counts[3]++;
                  }
                  case HOLOGRAM_ONLY -> {
                     modeHologram++;
                     counts[2]++;
                  }
               }
            }
         }
      }

      int activeCells = GpuRegionBatchManager.activeCellCount();
      int visibleCells = GpuRegionBatchManager.visibleCellCount();
      int dirtyCells = 0;
      int uploadedCells = 0;
      int emptyCells = 0;
      int cellEntityResidents = 0;
      int cellSkullResidents = 0;
      for (RegionCell cell : GpuRegionBatchManager.cells().values()) {
         if (cell.dirty) {
            dirtyCells++;
         }
         if (cell.hasUploadedGpu()) {
            uploadedCells++;
         }
         List<ResidentEntry> resList = cell.residents();
         if (resList.isEmpty()) {
            emptyCells++;
         }
         for (int i = 0, n = resList.size(); i < n; i++) {
            ResidentEntry r = resList.get(i);
            if (r instanceof SkullBlockResident) {
               cellSkullResidents++;
            } else if (r instanceof EntityResident) {
               cellEntityResidents++;
            }
         }
      }

      StringBuilder sb = new StringBuilder(2048);
      sb.append("=== Aeterna Diagnostic Report ===\n");
      sb.append("Time: ").append(LocalDateTime.now().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME)).append('\n');
      sb.append(String.format(
         "FPS: %d | enabled=%s gpuRetained=%s spatialCulling=%s hologramFastPath=%s retainSkullBlocks=%s verify=%s oit=%s%n",
         fps,
         Aeterna.enabled,
         Aeterna.gpuRetained,
         Aeterna.spatialCulling,
         Aeterna.hologramFastPath,
         Aeterna.retainSkullBlocks,
         StateVerifier.active,
         oit
      ));
      FabricLoader fl = FabricLoader.getInstance();
      sb.append(String.format(
         "Compat mods: sodium=%s polydium=%s entityculling=%s immediatelyfast=%s obe=%s bbe=%s moreculling=%s%n",
         fl.isModLoaded("sodium"),
         fl.isModLoaded("polydium"),
         fl.isModLoaded("entityculling"),
         fl.isModLoaded("immediatelyfast"),
         fl.isModLoaded("obe"),
         fl.isModLoaded("bbe"),
         fl.isModLoaded("moreculling")
      ));

      long hits = RenderStateCache.hits;
      long totalStates = hits + RenderStateCache.rebuilt;
      sb.append(String.format(
         "StateCache: %d reused, %d rebuilt (%.1f%%), %d stored%n",
         hits, RenderStateCache.rebuilt, totalStates == 0L ? 0.0 : 100.0 * hits / totalStates, RenderStateCache.stored
      ));
      sb.append("LiveStates: ").append(LiveStateStats.toJson(new long[LiveStateStats.snapshot().length])).append('\n');
      sb.append("HudScheduler: ").append(io.github.aeterna.gui.RetainedHudCache.schedulerJson()).append('\n');
      sb.append(String.format(
         "Replays: layouts=%d/%d | vertex=%d/%d | nametag=%d/%d | submit=%d/%d | guiItems=%d/%d | guiText=%d/%d%n",
         TextLayoutCache.hits,
         TextLayoutCache.misses,
         VertexReplay.replayed,
         VertexReplay.built,
         NameTagReplay.replayed,
         NameTagReplay.built,
         SubmitReplay.replayed,
         SubmitReplay.built,
         GuiItemCache.hits,
         GuiItemCache.misses,
         GuiTextCache.hits,
         GuiTextCache.misses
      ));
      sb.append(String.format(
         "GPU Pool: %.2f MB VRAM (%d buffers, %d pendingRetire, peakPending=%d) | Cells: active=%d visible=%d uploaded=%d dirty=%d empty=%d (entities=%d skulls=%d) | uploads=%d retainedDraws=%d | Rigid: meshes=%d visible=%d uploads=%d hits=%d draws=%d%n",
         GpuRetainedPool.liveBytes() / (1024.0 * 1024.0),
         GpuRetainedPool.liveBuffers(),
         GpuRetainedPool.pendingRetireCount(),
         peakPendingRetire,
         activeCells,
         visibleCells,
         uploadedCells,
         dirtyCells,
         emptyCells,
         cellEntityResidents,
         cellSkullResidents,
         GpuRegionBatchManager.cellUploads,
         GpuRegionBatchManager.retainedDraws,
         io.github.aeterna.gpu.RigidGpuBatchManager.activeMeshCount(),
         io.github.aeterna.gpu.RigidGpuBatchManager.visibleRigidCount(),
         io.github.aeterna.gpu.RigidGpuBatchManager.meshUploads,
         io.github.aeterna.gpu.RigidGpuBatchManager.meshHits,
         io.github.aeterna.gpu.RigidGpuBatchManager.rigidDraws
      ));
      sb.append(String.format(
         "Culling: entitiesSkipped=%d cellsCulled=%d hologramsSkipped=%d%n",
         SpatialVisibilityCache.entitiesSkipped,
         SpatialVisibilityCache.cellsCulled,
         SpatialVisibilityCache.hologramsSkipped
      ));
      sb.append(String.format(
         "Live Entities (%d): GPU=%d Hologram=%d Animated=%d Settling=%d Dynamic=%d Uncached=%d (pendingGpu=%d, stuckGpu=%d)%n",
         totalEntities, modeGpu, modeHologram, modeAnimated, modeSettling, modeDynamic, noResident, pendingGpu, stuckPromoted
      ));

      sb.append("\nTop Entity Types (total | gpu | hologram | animated | settling | dynamic/uncached):\n");
      List<Map.Entry<String, int[]>> sortedTypes = new ArrayList<>(byType.entrySet());
      sortedTypes.sort(Comparator.comparingInt((Map.Entry<String, int[]> e) -> e.getValue()[0]).reversed());
      for (int i = 0, n = Math.min(15, sortedTypes.size()); i < n; i++) {
         var e = sortedTypes.get(i);
         int[] c = e.getValue();
         sb.append(String.format("  %-34s total=%4d gpu=%4d holo=%4d anim=%4d set=%3d dyn=%4d%n", e.getKey(), c[0], c[1], c[2], c[3], c[4], c[5]));
      }

      appendMap(sb, "GPU Promotion Rejections", GPU_REJECTIONS);
      appendMap(sb, "Unsupported Submit Calls", UNSUPPORTED_SUBMITS);
      appendMap(sb, "Resident Invalidations", INVALIDATIONS);
      appendModelMisses(sb);

      List<String> warnings = new ArrayList<>();
      if (StateVerifier.active) {
         warnings.add("Verify is ON (hurts FPS substantially — run /aeterna verify to turn off)");
      }
      if (GpuRetainedPool.pendingRetireCount() > 64) {
         warnings.add("High pendingRetire GPU buffers: " + GpuRetainedPool.pendingRetireCount());
      }
      if (stuckPromoted > 0) {
         warnings.add("Stuck RETAINED_GPU residents missing uploaded cell/buildId: " + stuckPromoted);
      }
      if (emptyCells > 0) {
         warnings.add("Empty RegionCells left in map: " + emptyCells);
      }
      if (modeAnimated > modeGpu && totalEntities > 20) {
         warnings.add("More RETAINED_ANIMATED (" + modeAnimated + ") than RETAINED_GPU (" + modeGpu + ") — check GPU Promotion Rejections above");
      }
      sb.append("\nAnomalies: ").append(warnings.isEmpty() ? "none" : String.join("; ", warnings)).append('\n');

      String reportText = sb.toString();
      Path reportPath = fl.getGameDir().resolve("aeterna-report.txt");
      Util.ioPool().execute(() -> {
         try {
            Files.writeString(reportPath, reportText);
         } catch (IOException ex) {
            Aeterna.LOG.warn("Couldn't write diagnostic report {}", reportPath, ex);
         }
      });
      Aeterna.LOG.info("\n{}", reportText);

      source.sendFeedback(Component.literal(String.format(
         "[Aeterna] %d FPS | Live %d entities: GPU=%d Holo=%d Anim=%d Dyn=%d | SkullsInGpu=%d",
         fps, totalEntities, modeGpu, modeHologram, modeAnimated, modeDynamic + noResident, cellSkullResidents
      )));
      source.sendFeedback(Component.literal(String.format(
         "GPU cells: %d active (%d visible, %.2f MB VRAM, %d pendingRetire), %d retained draws | Culling skipped: %d entities, %d cells",
         activeCells,
         visibleCells,
         GpuRetainedPool.liveBytes() / (1024.0 * 1024.0),
         GpuRetainedPool.pendingRetireCount(),
         GpuRegionBatchManager.retainedDraws,
         SpatialVisibilityCache.entitiesSkipped,
         SpatialVisibilityCache.cellsCulled
      )));
      source.sendFeedback(Component.literal(
         "Anomalies: " + (warnings.isEmpty() ? "none" : String.join("; ", warnings)) + " | Full report saved to " + reportPath.getFileName()
      ));
      return 1;
   }

   private static void appendModelMisses(StringBuilder sb) {
      sb.append("\nModel Cache Misses (Top 10): ");
      if (MODEL_MISSES.isEmpty()) {
         sb.append("none\n");
         return;
      }
      sb.append('\n');
      List<Reference2LongMap.Entry<Class<?>>> list = new ArrayList<>(MODEL_MISSES.reference2LongEntrySet());
      list.sort(Comparator.comparingLong((Reference2LongMap.Entry<Class<?>> e) -> e.getLongValue()).reversed());
      for (int i = 0, n = Math.min(10, list.size()); i < n; i++) {
         var e = list.get(i);
         sb.append(String.format("  %-42s %d%n", e.getKey().getSimpleName(), e.getLongValue()));
      }
   }

   private static void appendMap(StringBuilder sb, String title, Map<String, Long> map) {
      sb.append('\n').append(title).append(": ");
      if (map.isEmpty()) {
         sb.append("none\n");
         return;
      }
      sb.append('\n');
      List<Map.Entry<String, Long>> list = new ArrayList<>(map.entrySet());
      list.sort(Map.Entry.<String, Long>comparingByValue().reversed());
      for (int i = 0, n = Math.min(12, list.size()); i < n; i++) {
         var e = list.get(i);
         sb.append(String.format("  %-42s %d%n", e.getKey(), e.getValue()));
      }
   }
}
