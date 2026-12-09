package io.github.aeterna;

import static io.github.aeterna.CleanupWaveTest.calls;
import static io.github.aeterna.CleanupWaveTest.field;
import static io.github.aeterna.CleanupWaveTest.method;
import static io.github.aeterna.CleanupWaveTest.node;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.engineerclient.culling.CullMask;
import com.engineerclient.dungeonpack.pack.DungeonFrame;
import com.engineerclient.performance.ChunkBuildState;
import io.github.aeterna.gpu.SodiumRendererPool;
import io.github.aeterna.gui.GuiTileMask;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.IntInsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;

// Project I (chunk build / Sodium / HUD side): every Sodium 0.9.4 mixin target exists with the shape the mixins assume,
// refresh-deadline math, the pre-mesh grid covers every dungeon tile's chunk columns (= CullMask's grid), the HUD tile mask
// covers every element rect with merged runs that cover exactly the set tiles, and surfaced constants keep their defaults.
final class ProjectIWaveTest {
   private static final String RSM = "net/caffeinemc/mods/sodium/client/render/chunk/RenderSectionManager";
   private static final String COLLECTOR = "net/caffeinemc/mods/sodium/client/render/chunk/compile/executor/ChunkJobCollector";
   private static final String BUILDER = "net/caffeinemc/mods/sodium/client/render/chunk/compile/executor/ChunkBuilder";
   private static final String VIEWPORT = "Lnet/caffeinemc/mods/sodium/client/render/viewport/Viewport;";
   private static final String FOG = "Lnet/caffeinemc/mods/sodium/client/util/FogParameters;";
   private static final String BUDGET = "Lnet/caffeinemc/mods/sodium/client/render/chunk/compile/estimation/UploadResourceBudget;";
   private static final String SECTION = "Lnet/caffeinemc/mods/sodium/client/render/chunk/RenderSection;";
   private static final String GPU_BUFFER = "com/mojang/renderpearl/api/buffers/GpuBuffer";
   private static final String RING = "net/minecraft/client/renderer/MappableRingBuffer";

   @Test
   void renderSectionManagerTargetsMatchSodium094() throws Exception {
      ClassNode rsm = node(RSM);
      MethodNode update = method(rsm, "updateChunks", "(" + VIEWPORT + "Z)V");
      // ordinal 0 = immediate path, ordinal 1 = normal path (ChunkBuildManagerMixin wraps both)
      assertEquals(2, calls(update, COLLECTOR, "awaitCompletion", "(L" + BUILDER + ";)V"));
      method(rsm, "destroy", "()V");
      method(rsm, "submitDeferredSectionTasks", "(L" + COLLECTOR + ";" + BUDGET + ")V");
      method(rsm, "submitSectionTask", "(L" + COLLECTOR + ";" + SECTION + BUDGET + ")V");
      method(rsm, "onSectionAdded", "(III)V");
      method(rsm, "scheduleRebuild", "(IIIZ)V");
      method(rsm, "updateWithResult", "(" + VIEWPORT + SECTION + "Lnet/caffeinemc/mods/sodium/client/render/chunk/compile/ChunkBuildOutput;Ljava/util/List;)I");
      method(rsm, "getSearchDistance", "(" + FOG + ")F");
      MethodNode consume = method(rsm, "consumeCullTaskResults", "(Z)V");
      assertEquals(1, calls(consume, "net/caffeinemc/mods/sodium/client/render/chunk/storage/SectionStorage", "endSafeReadPhase", "()V"));
      MethodNode trees = method(rsm, "prepareRenderTrees", "(" + VIEWPORT + FOG + "Z)V");
      assertEquals(1, calls(trees, RSM, "scheduleAsyncWork", "(" + VIEWPORT + FOG + "Z)V"));
      MethodNode finalize = method(rsm, "finalizeRenderLists", "(Lnet/minecraft/client/Camera;" + VIEWPORT + FOG + "Z)V");
      // the only boolean parameter (ChunkBuildManagerMixin's @ModifyVariable ordinal 0) is updateChunksImmediately
      assertTrue(finalize.desc.endsWith("Z)V"));
      field(rsm, "lastBlockingCollector", "L" + COLLECTOR + ";");
      field(rsm, "builder", "L" + BUILDER + ";");
      field(rsm, "renderSections", "Lnet/caffeinemc/mods/sodium/client/render/chunk/storage/SectionStorage;");
      field(rsm, "renderableSectionTree", "Lnet/caffeinemc/mods/sodium/client/render/chunk/tree/RemovableMultiForest;");
      field(rsm, "regions", "Lnet/caffeinemc/mods/sodium/client/render/chunk/region/RenderRegionManager;");
      field(rsm, "level", "Lnet/minecraft/client/multiplayer/ClientLevel;");
      field(rsm, "needsGraphUpdate", "Z");
      field(rsm, "needsRenderListUpdate", "Z");
      field(rsm, "cameraChanged", "Z");
      field(rsm, "renderLists", "Lnet/caffeinemc/mods/sodium/client/render/chunk/lists/SortedRenderLists;");

      ClassNode collector = node(COLLECTOR);
      field(collector, "semaphore", "Ljava/util/concurrent/Semaphore;");
      field(collector, "submitted", "Ljava/util/List;");
      method(collector, "awaitCompletion", "(L" + BUILDER + ";)V");

      ClassNode section = node("net/caffeinemc/mods/sodium/client/render/chunk/RenderSection");
      field(section, "runningJobs", "Ljava/util/List;");
      method(section, "getChunkX", "()I");
      method(section, "getChunkZ", "()I");
      method(section, "isBuilt", "()Z");
      method(section, "getPendingUpdate", "()I");
   }

   @Test
   void rendererPoolTargetsMatchSodium094() throws Exception {
      ClassNode ctx = node("net/caffeinemc/mods/sodium/client/gpu/device/context/VKIndirectContext");
      MethodNode recreate = method(ctx, "recreateRingBuffer", "(I)V");
      int news = 0;
      for (AbstractInsnNode insn : recreate.instructions) {
         if (insn instanceof TypeInsnNode t && t.getOpcode() == Opcodes.NEW && t.desc.equals(RING)) {
            news++;
         }
      }
      assertEquals(1, news, "recreateRingBuffer creates exactly one MappableRingBuffer");
      assertEquals(1, calls(method(ctx, "delete", "()V"), RING, "close", "()V"));
      field(ctx, "ringBuffer", "L" + RING + ";");
      field(ctx, "currentSize", "I");

      ClassNode agg = node("net/caffeinemc/mods/sodium/client/gpu/arena/ArenaAggregator");
      MethodNode get = method(agg, "getBufferOfSizeAtLeast", "(J)L" + GPU_BUFFER + ";");
      assertEquals(1, calls(get, "com/mojang/renderpearl/api/device/GpuDevice", "createBuffer", "(Ljava/util/function/Supplier;IJ)L" + GPU_BUFFER + ";"));
      assertTrue(calls(method(agg, "delete", "()V"), GPU_BUFFER, "close", "()V") >= 1);
      // SodiumRendererPool mirrors the aggregator's free-list length and reuse factor
      boolean eight = false;
      boolean factor = false;
      for (MethodNode m : agg.methods) {
         for (AbstractInsnNode insn : m.instructions) {
            if (m.name.equals("<init>") && insn instanceof IntInsnNode i && i.operand == SodiumRendererPool.FREE_BUFFERS) {
               eight = true;
            }
            if (insn instanceof LdcInsnNode l && l.cst instanceof Float f && f == SodiumRendererPool.MAX_BUFFER_REUSE_SIZE_FACTOR) {
               factor = true;
            }
         }
      }
      boolean staticFactor = agg.fields.stream().anyMatch(f -> f.value instanceof Float v && v == SodiumRendererPool.MAX_BUFFER_REUSE_SIZE_FACTOR);
      assertTrue(eight, "ArenaAggregator free list is no longer " + SodiumRendererPool.FREE_BUFFERS);
      assertTrue(factor || staticFactor, "ArenaAggregator reuse factor is no longer " + SodiumRendererPool.MAX_BUFFER_REUSE_SIZE_FACTOR);

      ClassNode arena = node("net/caffeinemc/mods/sodium/client/gpu/arena/BufferArena");
      assertEquals(1, calls(method(arena, "close", "()V"), GPU_BUFFER, "close", "()V"));
      ClassNode regions = node("net/caffeinemc/mods/sodium/client/render/chunk/region/RenderRegionManager");
      assertEquals(1, calls(method(regions, "delete", "()V"), "net/caffeinemc/mods/sodium/client/gpu/arena/ArenaAggregator", "delete", "()V"));
   }

   @Test
   void deadlineMathFromRefreshPeriod() {
      assertEquals(6_944_444L, ChunkBuildState.periodFor(144.0F));
      assertEquals(16_666_667L, ChunkBuildState.periodFor(60.0F));
      assertEquals(0L, ChunkBuildState.periodFor(0.0F));
      assertEquals(0L, ChunkBuildState.periodFor(Float.NaN));
      assertEquals(0L, ChunkBuildState.periodFor(-1.0F));
      long saved = ChunkBuildState.refreshPeriodNs;
      long savedInterval = ChunkBuildState.lastFrameIntervalNs;
      try {
         ChunkBuildState.refreshPeriodNs = ChunkBuildState.periodFor(144.0F);
         long submit = 1_000_000_000L;
         long deadline = ChunkBuildState.deadlineFor(submit);
         assertEquals(submit + 6_944_444L, deadline);
         // 240 fps frames (4.17 ms): a frame whose successor still starts before the deadline does not wait; the last frame
         // starting before the deadline (its successor would start after it) waits
         ChunkBuildState.lastFrameIntervalNs = 4_166_667L;
         assertFalse(ChunkBuildState.due(submit + 1_000_000L, deadline));
         assertFalse(ChunkBuildState.due(submit + 2_777_776L, deadline));
         assertTrue(ChunkBuildState.due(submit + 2_777_777L, deadline));
         assertTrue(ChunkBuildState.due(submit + 4_166_667L, deadline));
         // 60 fps frames (16.7 ms) at a 144 Hz deadline: due on the very next frame (old one-frame behaviour)
         ChunkBuildState.lastFrameIntervalNs = 16_666_667L;
         assertTrue(ChunkBuildState.due(submit + 16_666_667L, deadline));
         // no refresh rate: deadline = submit, always due on the next frame (one-frame fallback)
         ChunkBuildState.refreshPeriodNs = 0L;
         assertEquals(submit, ChunkBuildState.deadlineFor(submit));
         ChunkBuildState.lastFrameIntervalNs = 1L;
         assertTrue(ChunkBuildState.due(submit + 1L, ChunkBuildState.deadlineFor(submit)));
      } finally {
         ChunkBuildState.refreshPeriodNs = saved;
         ChunkBuildState.lastFrameIntervalNs = savedInterval;
      }
   }

   @Test
   void premeshGridCoversEveryDungeonTile() {
      assertEquals(CullMask.Companion.getMIN(), ChunkBuildState.GRID_MIN);
      assertEquals(CullMask.Companion.getSPAN(), ChunkBuildState.GRID_SPAN);
      assertEquals(-13, ChunkBuildState.GRID_MIN);
      assertEquals(13, ChunkBuildState.GRID_SPAN);
      boolean[] covered = new boolean[ChunkBuildState.GRID_SPAN * ChunkBuildState.GRID_SPAN];
      for (int t = 0; t < DungeonFrame.TILE_COUNT; t++) {
         // every block column of the tile plus its gap column on both sides
         int x0 = DungeonFrame.INSTANCE.tileMin(t % DungeonFrame.TILES) - 1;
         int z0 = DungeonFrame.INSTANCE.tileMin(t / DungeonFrame.TILES) - 1;
         for (int x = x0; x <= x0 + DungeonFrame.TILE_SIZE + 1; x++) {
            for (int z = z0; z <= z0 + DungeonFrame.TILE_SIZE + 1; z++) {
               int cx = Math.floorDiv(x, 16);
               int cz = Math.floorDiv(z, 16);
               assertTrue(ChunkBuildState.inGrid(cx, cz), "tile " + t + " block " + x + "," + z + " outside the pre-mesh grid");
               assertTrue(cx >= ChunkBuildState.TILE_CX0[t] && cx <= ChunkBuildState.TILE_CX1[t] && cz >= ChunkBuildState.TILE_CZ0[t] && cz <= ChunkBuildState.TILE_CZ1[t]);
               covered[(cz - ChunkBuildState.GRID_MIN) * ChunkBuildState.GRID_SPAN + (cx - ChunkBuildState.GRID_MIN)] = true;
            }
         }
      }
      // the grid is exactly the union: nothing pre-meshed outside the dungeon
      for (boolean c : covered) {
         assertTrue(c);
      }
   }

   @Test
   void tileMaskCoversEveryElementRect() {
      Random rnd = new Random(0x7113);
      for (int round = 0; round < 400; round++) {
         int guiW = 200 + rnd.nextInt(600);
         int guiH = 150 + rnd.nextInt(400);
         int tile = 1 + rnd.nextInt(16);
         GuiTileMask.configure(guiW, guiH, tile);
         int cols = GuiTileMask.cols;
         int rows = GuiTileMask.rows;
         int words = GuiTileMask.words;
         long[] mask = new long[GuiTileMask.length()];
         int n = 1 + rnd.nextInt(30);
         int[][] rects = new int[n][];
         for (int i = 0; i < n; i++) {
            int l = rnd.nextInt(guiW + 20) - 10;
            int t = rnd.nextInt(guiH + 20) - 10;
            int r = l + 1 + rnd.nextInt(80);
            int b = t + 1 + rnd.nextInt(40);
            rects[i] = new int[]{l, t, r, b};
            GuiTileMask.mark(mask, tile, cols, rows, words, l, t, r, b);
         }
         int[] out = new int[4 * GuiTileMask.maxRects(cols, rows)];
         int[] open = new int[cols + 2];
         int runs = GuiTileMask.runs(mask, cols, rows, words, out, open);
         // runs cover exactly the set cells, each once
         int[] hits = new int[cols * rows];
         for (int k = 0; k < runs; k++) {
            for (int y = out[k * 4 + 1]; y <= out[k * 4 + 3]; y++) {
               for (int x = out[k * 4]; x <= out[k * 4 + 2]; x++) {
                  hits[y * cols + x]++;
               }
            }
         }
         for (int y = 0; y < rows; y++) {
            for (int x = 0; x < cols; x++) {
               assertEquals(GuiTileMask.get(mask, words, x, y) ? 1 : 0, hits[y * cols + x], "cell " + x + "," + y + " round " + round);
            }
         }
         // every on-screen pixel of every element rect (padded by 1, as the bbox) lies in a set cell
         for (int[] rc : rects) {
            for (int y = Math.max(0, rc[1] - 1); y < Math.min(guiH, rc[3] + 1); y++) {
               for (int x = Math.max(0, rc[0] - 1); x < Math.min(guiW, rc[2] + 1); x++) {
                  assertTrue(GuiTileMask.get(mask, words, x / tile, y / tile), "pixel " + x + "," + y + " of rect not covered, round " + round);
               }
            }
         }
      }
      assertEquals(1, GuiTileMask.tileFor(1, 4.0));
      assertEquals(8, GuiTileMask.tileFor(32, 4.0));
      assertEquals(16, GuiTileMask.tileFor(32, 2.0));
      assertEquals(32, GuiTileMask.tileFor(32, 0.5));
   }

   @Test
   void projectITunableDefaults() {
      assertEquals(32, Tunables.DEF_HUD_BLIT_TILE_PX);
      assertEquals(Tunables.DEF_HUD_BLIT_TILE_PX, Tunables.hudBlitTilePx);
      assertEquals(8, SodiumRendererPool.FREE_BUFFERS);
      assertEquals(1.4F, SodiumRendererPool.MAX_BUFFER_REUSE_SIZE_FACTOR);
      assertTrue(ChunkBuildState.deadlineEnabled);
      assertTrue(ChunkBuildState.premeshEnabled);
      assertTrue(ChunkBuildState.staleFallbackEnabled);
      assertFalse(ChunkBuildState.graphSkipEnabled, "graph skip is an experiment: off by default");
      assertFalse(ChunkBuildState.graphSkipShadow);
      assertTrue(SodiumRendererPool.enabled);
      assertTrue(GuiTileMask.enabled);
   }
}
