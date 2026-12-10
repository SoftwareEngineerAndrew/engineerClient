package io.github.aeterna;

import io.github.aeterna.culling.SpatialVisibilityCache;
import io.github.aeterna.gpu.GpuRegionBatchManager;
import io.github.aeterna.gpu.GpuRetainedPool;
import io.github.aeterna.gpu.HologramGpuBatchManager;
import io.github.aeterna.gpu.ItemGpuBatchManager;
import io.github.aeterna.gpu.RigidGpuBatchManager;
import io.github.aeterna.gui.GuiItemCache;
import io.github.aeterna.gui.GuiTextCache;
import io.github.aeterna.gui.RetainedHudCache;
import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents.Disconnect;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class Aeterna {
   public static final Logger LOG = LoggerFactory.getLogger("Aeterna");
   private static final Path CONFIG = FabricLoader.getInstance().getConfigDir().resolve("aeterna.properties");
   public static @Nullable Runnable onSettingsChanged;
   private static boolean initialized;
   public static boolean enabled = true;
   public static boolean nameTagLayouts = true;
   public static boolean vertexReplay = true;
   public static boolean nameTagReplay = true;
   public static boolean submitReplay = true;
   public static boolean spatialCulling = true;
   public static boolean hologramFastPath = true;
   public static boolean retainSkullBlocks = true;
   // Wall name tag modes: VANILLA (default); ALWAYS keeps tags of occlusion-culled entities; INSTANT ("Hide") draws tags
   // depth-tested so blocks in front cover them.
   public static final int NAMETAG_WALL_VANILLA = 0;
   public static final int NAMETAG_WALL_ALWAYS = 1;
   public static final int NAMETAG_WALL_INSTANT = 2;
   public static int nametagWallMode = NAMETAG_WALL_VANILLA;
   // Entity Culling > Behind-Wall Mob Rays (opt-in); spatialCulling alone skips only what vanilla + Sodium would.
   public static boolean wallRayCulling = false;
   public static boolean alwaysShowStarredThroughWalls = true;
   public static boolean solidCrosshair = false;
   public static boolean guiItemCache = true;
   public static boolean guiTextCache = true;
   public static boolean retainedHud = true;
   // Live entity states: moving mobs/players keep one state object re-extracted in place each frame (A/B: vanilla fresh state).
   public static boolean reuseEntityStates = true;
   // Change-cache held/worn item models, armor copies, light and name tags on live states (A/B toggle).
   public static boolean entityAppearanceCache = true;
   // Pre pose-only (A/B off) keys only: periodic name/light recheck those keys need (they miss team formatting and in-place light
   // changes). The default pose-only keys have a change signal for every input and never use it. Guessed.
   public static int entityStateRecheckTicks = 5;
   // Collapse a packet batch's chain of level swaps (Hypixel login -> dimension_switch -> level) into one renderer init.
   public static boolean coalesceLevelSwaps = true;
   public static boolean frameWatch = false;
   public static boolean immediateServerBlockUpdates = true;
   public static int serverBlockUpdateRadius = 24;
   public static boolean cacheWindowTitle = true;
   public static boolean highPriorityNetworkThread = true;

   public static void initFromEngineerClient() {
      if (initialized) {
         return;
      }
      initialized = true;
      load();
      String property = System.getProperty("aeterna.enabled");
      if (property != null) {
         enabled = Boolean.parseBoolean(property);
      }

      LOG.info("Aeterna engine {}", enabled ? "on" : "off");
      if (ModCompat.HAS_BLOCK_ENTITY_MESHING_MOD) {
         LOG.info("Detected OBE/BBE; yielding skull block retention to block entity meshing mod");
      }
      if (ModCompat.HAS_POLYDIUM_TEXT_CACHE) {
         LOG.info("Detected Polydium PreparedTextCache; yielding GUI prepared-text cache to Polydium");
      }
      if (frameWatch) {
         FrameWatch.start();
      }

      ClientPlayConnectionEvents.DISCONNECT.register((Disconnect)(handler, mc) -> {
         clearAllCaches();
         GpuRetainedPool.closeAll();
      });
      ClientCommandRegistrationCallback.EVENT
         .register(
            (ClientCommandRegistrationCallback)(dispatcher, context) -> dispatcher.register(
               ClientCommands.literal("aeterna")
                  .executes(c -> status(c.getSource()))
                  .then(ClientCommands.literal("on").executes(c -> toggle(c.getSource(), true)))
                  .then(ClientCommands.literal("off").executes(c -> toggle(c.getSource(), false)))
                  .then(ClientCommands.literal("reset").executes(c -> {
                     RenderStateCache.stored = 0L;
                     RenderStateCache.rebuilt = 0L;
                     RenderStateCache.hits = 0L;
                     LiveStateStats.reset();
                     TextLayoutCache.misses = 0L;
                     TextLayoutCache.hits = 0L;
                     VertexReplay.built = 0L;
                     VertexReplay.replayed = 0L;
                     NameTagReplay.built = 0L;
                     NameTagReplay.replayed = 0L;
                     SubmitReplay.built = 0L;
                     SubmitReplay.replayed = 0L;
                     GpuRegionBatchManager.cellUploads = 0L;
                     GpuRegionBatchManager.retainedDraws = 0L;
                     RigidGpuBatchManager.resetStats();
                     HologramGpuBatchManager.resetStats();
                     ItemGpuBatchManager.resetStats();
                     SpatialVisibilityCache.resetStats();
                     GuiItemCache.hits = 0L;
                     GuiItemCache.misses = 0L;
                     GuiTextCache.hits = 0L;
                     GuiTextCache.misses = 0L;
                     Diagnostics.reset();
                     StateVerifier.reset();
                     return status(c.getSource());
                  }))
                  .then(ClientCommands.literal("report").executes(c -> Diagnostics.writeAndReport(c.getSource())))
                  .then(ClientCommands.literal("probe").executes(c -> {
                     MotionProbe.start();
                     c.getSource().sendFeedback(Component.literal("[Aeterna] Probing other players' movement for 20 seconds"));
                     return 1;
                  }))
                  .then(
                     ClientCommands.literal("framewatch")
                        .executes(
                           c -> {
                              FrameWatch.toggle();
                              c.getSource().sendFeedback(
                                 Component.literal(
                                    "[Aeterna] Frame watch " + (FrameWatch.running() ? "on: recording every slow frame" : "stopping")
                                 )
                              );
                              return 1;
                           }
                        )
                  )
                  .then(
                     ClientCommands.literal("prof")
                        .executes(c -> io.github.aeterna.prof.AeternaProfiler.status(c.getSource()))
                        .then(
                           ClientCommands.literal("start")
                              .executes(c -> io.github.aeterna.prof.AeternaProfiler.start(c.getSource(), 30))
                              .then(
                                 ClientCommands.argument("seconds", com.mojang.brigadier.arguments.IntegerArgumentType.integer(0, 300))
                                    .executes(c -> io.github.aeterna.prof.AeternaProfiler.start(
                                       c.getSource(),
                                       com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(c, "seconds")
                                    ))
                              )
                        )
                        .then(
                           ClientCommands.literal("auto")
                              .executes(c -> io.github.aeterna.prof.AeternaProfiler.startAuto(c.getSource(), 0, 0L))
                              .then(
                                 ClientCommands.argument("seconds", com.mojang.brigadier.arguments.IntegerArgumentType.integer(1, 3600))
                                    .executes(c -> io.github.aeterna.prof.AeternaProfiler.startAuto(
                                       c.getSource(), com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(c, "seconds"), 0L
                                    ))
                                    .then(
                                       ClientCommands.argument("seed", com.mojang.brigadier.arguments.LongArgumentType.longArg())
                                          .executes(c -> io.github.aeterna.prof.AeternaProfiler.startAuto(
                                             c.getSource(),
                                             com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(c, "seconds"),
                                             com.mojang.brigadier.arguments.LongArgumentType.getLong(c, "seed")
                                          ))
                                    )
                              )
                        )
                        .then(ClientCommands.literal("stop").executes(c -> io.github.aeterna.prof.AeternaProfiler.stop(c.getSource())))
                        .then(ClientCommands.literal("status").executes(c -> io.github.aeterna.prof.AeternaProfiler.status(c.getSource())))
                        .then(ClientCommands.literal("dump").executes(c -> io.github.aeterna.prof.AeternaProfiler.dump(c.getSource())))
                  )
                  .then(ClientCommands.literal("verify").executes(c -> {
                     StateVerifier.active = !StateVerifier.active;
                     StateVerifier.reset();
                     return status(c.getSource());
                  }))
                  .then(
                     ClientCommands.literal("nametagwalls")
                        .then(ClientCommands.literal("vanilla").executes(c -> setNametagWallMode(c.getSource(), NAMETAG_WALL_VANILLA)))
                        .then(ClientCommands.literal("always").executes(c -> setNametagWallMode(c.getSource(), NAMETAG_WALL_ALWAYS)))
                        .then(ClientCommands.literal("instant").executes(c -> setNametagWallMode(c.getSource(), NAMETAG_WALL_INSTANT)))
                  )
            )
         );
   }

   // called on world swap (handleLogin/handleRespawn): clears world-resident state while keeping VRAM pools,
   // rigid/item mesh caches, HUD TextureTargets, and text/GUI glyph caches warm across warps.
   // inside handleLogin/handleRespawn: each step isolated, so a throw neither disconnects nor skips the other clears
   public static void onWorldSwap() {
      HookGuard.run(HookGuard.WORLD_SWAP_RENDER_STATES, RenderStateCache::invalidateAll);
      HookGuard.run(HookGuard.WORLD_SWAP_REGION_BATCHES, GpuRegionBatchManager::clearAll);
      HookGuard.run(HookGuard.WORLD_SWAP_RIGID_BATCHES, RigidGpuBatchManager::onWorldSwap);
      HookGuard.run(HookGuard.WORLD_SWAP_HOLOGRAM_BATCHES, HologramGpuBatchManager::clearAll);
      HookGuard.run(HookGuard.WORLD_SWAP_OVERLAY_BATCHES, io.github.aeterna.gpu.OverlayGpuBatchManager::clearAll);
      HookGuard.run(HookGuard.WORLD_SWAP_ITEM_BATCHES, ItemGpuBatchManager::onWorldSwap);
      HookGuard.run(HookGuard.WORLD_SWAP_HUD, RetainedHudCache::invalidateAll);
      HookGuard.run(HookGuard.WORLD_SWAP_VISIBILITY, SpatialVisibilityCache::reset);
      HookGuard.run(HookGuard.WORLD_SWAP_BLOCK_ENTITIES, io.github.aeterna.residency.BlockEntityFilter::onUnload);
      HookGuard.run(HookGuard.WORLD_SWAP_HUD, io.github.aeterna.gui.TooltipCache::clear);
   }

   // called on disconnect, RP reload, toggle-off; must clear every world/entity/GUI/GPU cache -> no stale resident across levels
   public static void clearAllCaches() {
      RenderStateCache.invalidateAll();
      TextLayoutCache.clear();
      VertexReplay.clear();
      GpuRegionBatchManager.clearAll();
      RigidGpuBatchManager.clearAll();
      HologramGpuBatchManager.clearAll();
      io.github.aeterna.gpu.OverlayGpuBatchManager.clearAll();
      ItemGpuBatchManager.clearAll();
      io.github.aeterna.gpu.RetainedModelEngine.clearAll();
      GuiItemCache.clear();
      GuiTextCache.clear();
      ItemAppearanceCache.clear();
      ItemModelMemo.clear();
      ItemRoots.clear();
      io.github.aeterna.gui.ObfuscatedGlyphs.clear();
      io.github.aeterna.gui.TooltipCache.clear();
      RetainedHudCache.destroy();
      SpatialVisibilityCache.reset();
      io.github.aeterna.residency.BlockEntityFilter.onUnload();
   }

   public static void setEnabled(boolean on) {
      enabled = on;
      if (on) {
         RenderStateCache.invalidateAll();
      } else {
         clearAllCaches();
         GpuRetainedPool.closeAll();
      }
   }

   private static int toggle(FabricClientCommandSource source, boolean on) {
      setEnabled(on);
      notifySettingsChanged();
      save();
      return status(source);
   }

   private static int setNametagWallMode(FabricClientCommandSource source, int mode) {
      nametagWallMode = Math.max(0, Math.min(2, mode));
      notifySettingsChanged();
      save();
      String label = switch (nametagWallMode) {
         case NAMETAG_WALL_ALWAYS -> "always show through walls";
         case NAMETAG_WALL_INSTANT -> "hidden by blocks in front (depth-tested)";
         default -> "vanilla";
      };
      source.sendFeedback(Component.literal("[Aeterna] Nametag wall visibility: " + label));
      return 1;
   }

   private static void notifySettingsChanged() {
      Runnable listener = onSettingsChanged;
      if (listener != null) {
         listener.run();
      }
   }

   private static int status(FabricClientCommandSource source) {
      long hits = RenderStateCache.hits;
      long total = hits + RenderStateCache.rebuilt;
      source.sendFeedback(
         Component.literal(
            String.format(
               "Aeterna %s: %d reused, %d rebuilt (%.1f%% reused), %d cached since /aeterna reset",
               enabled ? "on" : "off",
               hits,
               RenderStateCache.rebuilt,
               total == 0L ? 0.0 : 100.0 * hits / total,
               RenderStateCache.stored
            )
         )
      );
      source.sendFeedback(
         Component.literal(
            String.format(
               "Name tag layouts: %d kept, %d laid out. Model and item draws: %d replayed, %d built. Name tag draws: %d replayed, %d built. Armor stand submits: %d replayed, %d run",
               TextLayoutCache.hits,
               TextLayoutCache.misses,
               VertexReplay.replayed,
               VertexReplay.built,
               NameTagReplay.replayed,
               NameTagReplay.built,
               SubmitReplay.replayed,
               SubmitReplay.built
            )
         )
      );
      source.sendFeedback(
         Component.literal(
            String.format(
               "GPU cells: %d active (%d visible, %.2f MB VRAM), %d uploads, %d retained draws | Culling skipped: %d entities, %d cells | Holograms skipped: %d",
               GpuRegionBatchManager.activeCellCount(),
               GpuRegionBatchManager.visibleCellCount(),
               GpuRetainedPool.liveBytes() / (1024.0 * 1024.0),
               GpuRegionBatchManager.cellUploads,
               GpuRegionBatchManager.retainedDraws,
               SpatialVisibilityCache.entitiesSkipped,
               SpatialVisibilityCache.cellsCulled,
               SpatialVisibilityCache.hologramsSkipped
            )
         )
      );
      if (StateVerifier.active || StateVerifier.checked > 0L) {
         source.sendFeedback(
            Component.literal(
               String.format(
                  "Verify %s: %d reused states checked, %d wrong (any differing field), %d other-mod field diffs; fresh states %s (%d new, %d via dispatcher)%s",
                  StateVerifier.active ? "on" : "off",
                  StateVerifier.checked,
                  StateVerifier.wrong,
                  StateVerifier.modFieldDiffs,
                  StateVerifier.freshConstruct ? "constructed" : "OLD dispatcher path",
                  StateVerifier.freshBuilt,
                  StateVerifier.freshViaDispatcher,
                  StateVerifier.wrongFields.isEmpty() ? "" : "; wrong fields: " + StateVerifier.wrongFields
               )
            )
         );
      }

      return 1;
   }

   private static void load() {
      if (!Files.exists(CONFIG)) {
         return;
      }
      Properties properties = new Properties();

         try (Reader reader = Files.newBufferedReader(CONFIG)) {
            properties.load(reader);
            enabled = Boolean.parseBoolean(properties.getProperty("enabled", "true"));
            nameTagLayouts = Boolean.parseBoolean(properties.getProperty("name_tag_layouts", "true"));
            vertexReplay = Boolean.parseBoolean(properties.getProperty("vertex_replay", "true"));
            nameTagReplay = Boolean.parseBoolean(properties.getProperty("name_tag_replay", "true"));
            submitReplay = Boolean.parseBoolean(properties.getProperty("submit_replay", "true"));
            spatialCulling = Boolean.parseBoolean(properties.getProperty("spatial_culling", "true"));
            hologramFastPath = Boolean.parseBoolean(properties.getProperty("hologram_fast_path", "true"));
            retainSkullBlocks = Boolean.parseBoolean(properties.getProperty("retain_skull_blocks", "true"));
            nametagWallMode = parseWallMode(properties.getProperty("nametag_wall_mode", "0"));
            alwaysShowStarredThroughWalls = Boolean.parseBoolean(properties.getProperty("always_show_starred_through_walls", "true"));
            solidCrosshair = Boolean.parseBoolean(properties.getProperty("solid_crosshair", "false"));
            guiItemCache = Boolean.parseBoolean(properties.getProperty("gui_item_cache", "true"));
            guiTextCache = Boolean.parseBoolean(properties.getProperty("gui_text_cache", "true"));
            retainedHud = Boolean.parseBoolean(properties.getProperty("retained_hud", "true"));
            reuseEntityStates = Boolean.parseBoolean(properties.getProperty("reuse_entity_states", "true"));
            entityAppearanceCache = Boolean.parseBoolean(properties.getProperty("entity_appearance_cache", "true"));
            entityStateRecheckTicks = parseClampedInt(properties.getProperty("entity_state_recheck_ticks", "5"), 1, 200, 5);
            coalesceLevelSwaps = Boolean.parseBoolean(properties.getProperty("coalesce_level_swaps", "true"));
            frameWatch = Boolean.parseBoolean(properties.getProperty("frame_watch", "false"));
            serverBlockUpdateRadius = parseClampedInt(properties.getProperty("server_block_update_radius", "24"), 4, 128, 24);
            cacheWindowTitle = Boolean.parseBoolean(properties.getProperty("cache_window_title", "true"));
            highPriorityNetworkThread = Boolean.parseBoolean(properties.getProperty("high_priority_network_thread", "true"));
      } catch (IOException e) {
         LOG.warn("Couldn't read {}", CONFIG, e);
      }
   }

   private static int parseClampedInt(String raw, int min, int max, int fallback) {
      try {
         int v = Integer.parseInt(raw.trim());
         return Math.max(min, Math.min(max, v));
      } catch (NumberFormatException ignored) {
         return fallback;
      }
   }

   private static int parseWallMode(String raw) {
      try {
         int v = Integer.parseInt(raw.trim());
         return Math.max(0, Math.min(2, v));
      } catch (NumberFormatException ignored) {
         return NAMETAG_WALL_VANILLA;
      }
   }

   public static void save() {
      // persisted by EngineerClient Aeterna module; no own props file
      notifySettingsChanged();
   }
}
