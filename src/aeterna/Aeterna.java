package io.github.aeterna;

import io.github.aeterna.culling.SpatialVisibilityCache;
import io.github.aeterna.gpu.*;
import io.github.aeterna.gui.*;
import java.io.*;
import java.nio.file.*;
import java.util.Properties;
import net.fabricmc.fabric.api.client.command.v2.*;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;
import org.slf4j.*;

public final class Aeterna {
   public static final Logger LOG = LoggerFactory.getLogger("Aeterna");
   private static final Path CONFIG = FabricLoader.getInstance().getConfigDir().resolve("aeterna.properties");
   public static @Nullable Runnable onSettingsChanged;
   private static boolean initialized;
   public static boolean enabled = true, nameTagLayouts = true, vertexReplay = true, nameTagReplay = true;
   public static boolean submitReplay = true, gpuRetained = true, spatialCulling = true, hologramFastPath = true, retainSkullBlocks = true;
   public static final int NAMETAG_WALL_ENTITYCULLING = 0, NAMETAG_WALL_ALWAYS = 1, NAMETAG_WALL_INSTANT = 2;
   public static int nametagWallMode = NAMETAG_WALL_INSTANT, serverBlockUpdateRadius = 24;
   public static boolean alwaysShowStarredThroughWalls = true, partialNametagOcclusion = false, dynamicCrosshair = false;
   public static boolean guiItemCache = true, guiTextCache = true, retainedHud = true, refreshRateCap = true, frameWatch = false;
   public static boolean immediateServerBlockUpdates = true, cacheWindowTitle = true, dedupMouseRelease = true, highPriorityNetworkThread = true, fastPacketCompression = true;
   public static final int MENU_CURSOR_NORMAL = 0, MENU_CURSOR_INSTANT_OPEN = 1;
   public static int menuCursorMode = MENU_CURSOR_NORMAL, entityInterpolationSteps = 3;

   public static void initFromEngineerClient() {
      if (initialized) return;
      initialized = true;
      load();
      String prop = System.getProperty("aeterna.enabled");
      if (prop != null) enabled = Boolean.parseBoolean(prop);
      LOG.info("Aeterna engine {}", enabled ? "on" : "off");
      if (ModCompat.HAS_BLOCK_ENTITY_MESHING_MOD) LOG.info("Detected OBE/BBE; yielding skull block retention to block entity meshing mod");
      if (ModCompat.HAS_POLYDIUM_TEXT_CACHE) LOG.info("Detected Polydium PreparedTextCache; yielding GUI prepared-text cache to Polydium");
      if (frameWatch) FrameWatch.start();

      ClientPlayConnectionEvents.DISCONNECT.register((h, mc) -> { clearAllCaches(); GpuRetainedPool.closeAll(); });
      ClientCommandRegistrationCallback.EVENT.register((dispatcher, ctx) -> dispatcher.register(
         ClientCommands.literal("aeterna").executes(c -> status(c.getSource()))
            .then(ClientCommands.literal("on").executes(c -> toggle(c.getSource(), true)))
            .then(ClientCommands.literal("off").executes(c -> toggle(c.getSource(), false)))
            .then(ClientCommands.literal("reset").executes(c -> resetStats(c.getSource())))
            .then(ClientCommands.literal("report").executes(c -> Diagnostics.writeAndReport(c.getSource())))
            .then(ClientCommands.literal("probe").executes(c -> { MotionProbe.start(); c.getSource().sendFeedback(Component.literal("[Aeterna] Probing other players' movement for 20 seconds")); return 1; }))
            .then(ClientCommands.literal("framewatch").executes(c -> { FrameWatch.toggle(); c.getSource().sendFeedback(Component.literal("[Aeterna] Frame watch " + (FrameWatch.running() ? "on: recording every slow frame" : "stopping"))); return 1; }))
            .then(ClientCommands.literal("prof")
               .executes(c -> io.github.aeterna.prof.AeternaProfiler.status(c.getSource()))
               .then(ClientCommands.literal("start")
                  .executes(c -> io.github.aeterna.prof.AeternaProfiler.start(c.getSource(), 30))
                  .then(ClientCommands.argument("seconds", com.mojang.brigadier.arguments.IntegerArgumentType.integer(0, 300))
                     .executes(c -> io.github.aeterna.prof.AeternaProfiler.start(c.getSource(), com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(c, "seconds")))))
               .then(ClientCommands.literal("stop").executes(c -> io.github.aeterna.prof.AeternaProfiler.stop(c.getSource())))
               .then(ClientCommands.literal("status").executes(c -> io.github.aeterna.prof.AeternaProfiler.status(c.getSource())))
               .then(ClientCommands.literal("dump").executes(c -> io.github.aeterna.prof.AeternaProfiler.dump(c.getSource()))))
            .then(ClientCommands.literal("verify").executes(c -> { StateVerifier.active = !StateVerifier.active; StateVerifier.reset(); return status(c.getSource()); }))
            .then(ClientCommands.literal("nametagwalls")
               .then(ClientCommands.literal("entityculling").executes(c -> setNametagWallMode(c.getSource(), NAMETAG_WALL_ENTITYCULLING)))
               .then(ClientCommands.literal("always").executes(c -> setNametagWallMode(c.getSource(), NAMETAG_WALL_ALWAYS)))
               .then(ClientCommands.literal("instant").executes(c -> setNametagWallMode(c.getSource(), NAMETAG_WALL_INSTANT))))));
   }

   private static int resetStats(FabricClientCommandSource source) {
      RenderStateCache.stored = RenderStateCache.rebuilt = RenderStateCache.hits = TextLayoutCache.misses = TextLayoutCache.hits = 0L;
      VertexReplay.built = VertexReplay.replayed = NameTagReplay.built = NameTagReplay.replayed = SubmitReplay.built = SubmitReplay.replayed = 0L;
      GpuRegionBatchManager.cellUploads = GpuRegionBatchManager.retainedDraws = GuiItemCache.hits = GuiItemCache.misses = GuiTextCache.hits = GuiTextCache.misses = 0L;
      RigidGpuBatchManager.resetStats(); HologramGpuBatchManager.resetStats(); ItemGpuBatchManager.resetStats(); SpatialVisibilityCache.resetStats();
      Diagnostics.reset(); StateVerifier.reset();
      return status(source);
   }

   // called on world swap (handleLogin/handleRespawn): clears world-resident state while keeping VRAM pools,
   // rigid/item mesh caches, HUD TextureTargets, and text/GUI glyph caches warm across warps.
   public static void onWorldSwap() {
      RenderStateCache.invalidateAll();
      GpuRegionBatchManager.clearAll();
      RigidGpuBatchManager.onWorldSwap();
      HologramGpuBatchManager.clearAll();
      ItemGpuBatchManager.onWorldSwap();
      RetainedHudCache.invalidateAll();
      SpatialVisibilityCache.reset();
   }

   // called on disconnect, RP reload, toggle-off; must clear every world/entity/GUI/GPU cache -> no stale resident across levels
   public static void clearAllCaches() {
      RenderStateCache.invalidateAll(); TextLayoutCache.clear(); VertexReplay.clear();
      GpuRegionBatchManager.clearAll(); RigidGpuBatchManager.clearAll(); HologramGpuBatchManager.clearAll(); ItemGpuBatchManager.clearAll();
      GuiItemCache.clear(); GuiTextCache.clear(); io.github.aeterna.gui.ObfuscatedGlyphs.clear(); RetainedHudCache.destroy(); SpatialVisibilityCache.reset();
   }

   public static void setEnabled(boolean on) {
      enabled = on;
      if (on) RenderStateCache.invalidateAll();
      else { io.github.aeterna.latency.VirtualGuiCursor.forceReleaseIfDeferred(); clearAllCaches(); GpuRetainedPool.closeAll(); }
   }

   private static int toggle(FabricClientCommandSource source, boolean on) { setEnabled(on); notifySettingsChanged(); return status(source); }

   private static int setNametagWallMode(FabricClientCommandSource source, int mode) {
      nametagWallMode = Math.clamp(mode, 0, 2); notifySettingsChanged();
      String label = switch (nametagWallMode) { case NAMETAG_WALL_ALWAYS -> "always show through walls"; case NAMETAG_WALL_INSTANT -> "instant hide behind walls (Sodium)"; default -> "EntityCulling default"; };
      source.sendFeedback(Component.literal("[Aeterna] Nametag wall visibility: " + label));
      return 1;
   }

   private static void notifySettingsChanged() { if (onSettingsChanged != null) onSettingsChanged.run(); }

   private static int status(FabricClientCommandSource source) {
      long hits = RenderStateCache.hits, total = hits + RenderStateCache.rebuilt;
      source.sendFeedback(Component.literal(String.format("Aeterna %s: %d reused, %d rebuilt (%.1f%% reused), %d cached since /aeterna reset",
         enabled ? "on" : "off", hits, RenderStateCache.rebuilt, total == 0L ? 0.0 : 100.0 * hits / total, RenderStateCache.stored)));
      source.sendFeedback(Component.literal(String.format("Name tag layouts: %d kept, %d laid out. Model and item draws: %d replayed, %d built. Name tag draws: %d replayed, %d built. Armor stand submits: %d replayed, %d run",
         TextLayoutCache.hits, TextLayoutCache.misses, VertexReplay.replayed, VertexReplay.built, NameTagReplay.replayed, NameTagReplay.built, SubmitReplay.replayed, SubmitReplay.built)));
      source.sendFeedback(Component.literal(String.format("GPU cells: %d active (%d visible, %.2f MB VRAM), %d uploads, %d retained draws | Culling skipped: %d entities, %d cells | Holograms skipped: %d",
         GpuRegionBatchManager.activeCellCount(), GpuRegionBatchManager.visibleCellCount(), GpuRetainedPool.liveBytes() / (1024.0 * 1024.0),
         GpuRegionBatchManager.cellUploads, GpuRegionBatchManager.retainedDraws, SpatialVisibilityCache.entitiesSkipped, SpatialVisibilityCache.cellsCulled, SpatialVisibilityCache.hologramsSkipped)));
      if (StateVerifier.active || StateVerifier.checked > 0L) source.sendFeedback(Component.literal(String.format(
         "Verify %s: %d reused states checked, %d wrong, %d with a name, light or glow change still pending%s",
         StateVerifier.active ? "on" : "off", StateVerifier.checked, StateVerifier.wrong, StateVerifier.late, StateVerifier.wrongFields.isEmpty() ? "" : "; wrong fields: " + StateVerifier.wrongFields)));
      return 1;
   }

   private static void load() {
      if (!Files.exists(CONFIG)) return;
      Properties p = new Properties();
      try (Reader reader = Files.newBufferedReader(CONFIG)) {
         p.load(reader);
         enabled = prop(p, "enabled", true); nameTagLayouts = prop(p, "name_tag_layouts", true); vertexReplay = prop(p, "vertex_replay", true);
         nameTagReplay = prop(p, "name_tag_replay", true); submitReplay = prop(p, "submit_replay", true); gpuRetained = prop(p, "gpu_retained", true);
         spatialCulling = prop(p, "spatial_culling", true); hologramFastPath = prop(p, "hologram_fast_path", true); retainSkullBlocks = prop(p, "retain_skull_blocks", true);
         nametagWallMode = propInt(p, "nametag_wall_mode", 0, 2, NAMETAG_WALL_ENTITYCULLING, NAMETAG_WALL_INSTANT);
         alwaysShowStarredThroughWalls = prop(p, "always_show_starred_through_walls", true); partialNametagOcclusion = prop(p, "partial_nametag_occlusion", false);
         dynamicCrosshair = prop(p, "dynamic_crosshair", false); guiItemCache = prop(p, "gui_item_cache", true); guiTextCache = prop(p, "gui_text_cache", true);
         retainedHud = prop(p, "retained_hud", true); refreshRateCap = prop(p, "refresh_rate_cap", true); frameWatch = prop(p, "frame_watch", false);
         immediateServerBlockUpdates = prop(p, "immediate_server_block_updates", true); serverBlockUpdateRadius = propInt(p, "server_block_update_radius", 4, 128, 24, 24);
         cacheWindowTitle = prop(p, "cache_window_title", true); dedupMouseRelease = prop(p, "dedup_mouse_release", true);
         highPriorityNetworkThread = prop(p, "high_priority_network_thread", true); fastPacketCompression = prop(p, "fast_packet_compression", true);
         if (prop(p, "virtual_gui_cursor", false)) menuCursorMode = MENU_CURSOR_INSTANT_OPEN;
         entityInterpolationSteps = propInt(p, "entity_interpolation_steps", 1, 3, 3, 3);
      } catch (IOException e) { LOG.warn("Couldn't read {}", CONFIG, e); }
   }

   private static boolean prop(Properties p, String k, boolean def) { return Boolean.parseBoolean(p.getProperty(k, Boolean.toString(def))); }
   private static int propInt(Properties p, String k, int min, int max, int bad, int def) {
      String raw = p.getProperty(k); if (raw == null) return def;
      try { return Math.clamp(Integer.parseInt(raw.trim()), min, max); } catch (NumberFormatException ignored) { return bad; }
   }
   public static void save() { notifySettingsChanged(); }
}
