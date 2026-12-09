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
// late-latch list decision, the pre-mesh grid covers every dungeon tile's chunk columns (= CullMask's grid), the HUD tile mask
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

   // with local variable tables (the @Local captures are pinned by slot)
   private static ClassNode nodeWithLocals(String internalName) throws Exception {
      try (java.io.InputStream in = ProjectIWaveTest.class.getClassLoader().getResourceAsStream(internalName + ".class")) {
         ClassNode n = new ClassNode();
         new org.objectweb.asm.ClassReader(in.readAllBytes()).accept(n, org.objectweb.asm.ClassReader.SKIP_FRAMES);
         return n;
      }
   }

   @Test
   void latchTargetsMatchSodium094() throws Exception {
      ClassNode rsm = nodeWithLocals(RSM);
      MethodNode update = method(rsm, "updateChunks", "(" + VIEWPORT + "Z)V");
      // both paths submit; the normal-path await follows it with the deferred collector (3rd collector local) and the budget local
      assertEquals(2, calls(update, RSM, "submitSectionTasks", "(L" + COLLECTOR + ";L" + COLLECTOR + ";L" + COLLECTOR + ";" + BUDGET + VIEWPORT + ")V"));
      assertTrue(update.localVariables.stream().anyMatch(l -> l.name.equals("deferredCollector") && l.index == 8));
      assertTrue(update.localVariables.stream().anyMatch(l -> l.desc.equals("Lnet/caffeinemc/mods/sodium/client/render/chunk/compile/estimation/LimitedResourceBudget;")));
      MethodNode finalize = method(rsm, "finalizeRenderLists", "(Lnet/minecraft/client/Camera;" + VIEWPORT + FOG + "Z)V");
      assertEquals(1, calls(finalize, "net/caffeinemc/mods/sodium/client/render/chunk/occlusion/AsyncCameraTimingControl", "getShouldRenderSync", "(Lnet/minecraft/client/Camera;)Z"));
      assertEquals(1, calls(finalize, RSM, "renderOutOfGraph", "(" + VIEWPORT + FOG + ")V"));
      assertEquals(1, calls(finalize, RSM, "readRenderListFromTree", "(" + VIEWPORT + FOG + ")V"));
      method(rsm, "processChunkBuilds", "(" + VIEWPORT + "Lnet/caffeinemc/mods/sodium/client/render/chunk/UniformBufferManager;)V");
      method(rsm, "tickVisibleRenders", "()V");
      field(rsm, "buildResults", "Ljava/util/concurrent/ConcurrentLinkedDeque;");
      MethodNode result = method(rsm, "updateWithResult", "(" + VIEWPORT + SECTION + "Lnet/caffeinemc/mods/sodium/client/render/chunk/compile/ChunkBuildOutput;Ljava/util/List;)I");
      // @Local(ordinal = 1) int = the section's flags before the result (slot 6, after sectionIndex)
      assertTrue(result.localVariables.stream().anyMatch(l -> l.desc.equals("I") && l.index == 6));

      ClassNode swr = node("net/caffeinemc/mods/sodium/client/render/SodiumWorldRenderer");
      MethodNode prepare = method(swr, "prepareChunkRendering", "(Lnet/caffeinemc/mods/sodium/client/render/chunk/ChunkRenderMatrices;DDD)V");
      assertEquals(1, calls(prepare, RSM, "prepareChunkRendering", "(Lnet/caffeinemc/mods/sodium/client/render/chunk/ChunkRenderMatrices;DDDZ)V"));
      field(swr, "renderSectionManager", "L" + RSM + ";");
      field(swr, "uniformBufferManager", "Lnet/caffeinemc/mods/sodium/client/render/chunk/UniformBufferManager;");

      ClassNode extractor = node("net/minecraft/client/renderer/extract/LevelExtractor");
      String le = "net/minecraft/client/renderer/extract/LevelExtractor";
      MethodNode extract = method(extractor, "extract", "(Lnet/minecraft/client/DeltaTracker;Lnet/minecraft/client/Camera;F)V");
      assertEquals(1, calls(extract, le, "extractVisibleBlockEntities", "(Lnet/minecraft/client/Camera;FLnet/minecraft/client/renderer/state/level/LevelRenderState;)V"));
      MethodNode entities = method(extractor, "extractVisibleEntities", "(Lnet/minecraft/client/Camera;Lnet/minecraft/client/renderer/culling/Frustum;Lnet/minecraft/client/DeltaTracker;Lnet/minecraft/client/renderer/state/level/LevelRenderState;)V");
      assertEquals(1, calls(entities, le, "isEntityVisible", "(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/client/renderer/culling/Frustum;DDDFJ)Z"));
      // entity extraction comes before the latch site: the recheck covers what it tested
      int entitiesAt = -1;
      int blockEntitiesAt = -1;
      int i = 0;
      for (AbstractInsnNode insn : extract.instructions) {
         if (insn instanceof org.objectweb.asm.tree.MethodInsnNode m && m.owner.equals(le)) {
            if (m.name.equals("extractVisibleEntities")) entitiesAt = i;
            if (m.name.equals("extractVisibleBlockEntities")) blockEntitiesAt = i;
         }
         i++;
      }
      assertTrue(entitiesAt >= 0 && entitiesAt < blockEntitiesAt);
      method(extractor, "extractEntity", "(Lnet/minecraft/world/entity/Entity;F)Lnet/minecraft/client/renderer/entity/state/EntityRenderState;");
      method(extractor, "allChanged", "()V");
   }

   @Test
   void exactPermitAndIdleLaneTargetsMatchSodium094() throws Exception {
      ClassNode collector = node(COLLECTOR);
      MethodNode finished = method(collector, "onJobFinished", "(Lnet/caffeinemc/mods/sodium/client/render/chunk/compile/executor/ChunkJobResult;)V");
      assertEquals(1, calls(finished, "java/util/concurrent/Semaphore", "release", "(I)V"));
      assertEquals(1, calls(method(collector, "addSubmittedJob", "(Lnet/caffeinemc/mods/sodium/client/render/chunk/compile/executor/ChunkJob;)V"), "java/util/List", "add", "(Ljava/lang/Object;)Z"));
      ClassNode typed = node("net/caffeinemc/mods/sodium/client/render/chunk/compile/executor/ChunkJobTyped");
      field(typed, "cancelled", "Z");
      field(typed, "started", "Z");
      field(typed, "task", "Lnet/caffeinemc/mods/sodium/client/render/chunk/compile/tasks/ChunkBuilderTask;");
      method(typed, "setCancelled", "()V");
      MethodNode execute = method(typed, "execute", "(Lnet/caffeinemc/mods/sodium/client/render/chunk/compile/ChunkBuildContext;)V");
      // the result is tied to its job before the consumer runs (exact permits read it in onJobFinished)
      assertEquals(1, calls(execute, "net/caffeinemc/mods/sodium/client/render/chunk/compile/executor/ChunkJobResult", "associateWithChunkTask",
         "(Lnet/caffeinemc/mods/sodium/client/render/chunk/compile/tasks/ChunkBuilderTask;Lnet/caffeinemc/mods/sodium/client/render/chunk/compile/executor/ChunkJob;)V"));
      field(node("net/caffeinemc/mods/sodium/client/render/chunk/compile/executor/ChunkJobResult"), "associatedJob", "Lnet/caffeinemc/mods/sodium/client/render/chunk/compile/executor/ChunkJob;");

      String queueName = "net/caffeinemc/mods/sodium/client/render/chunk/compile/executor/ChunkJobQueue";
      ClassNode queue = node(queueName);
      field(queue, "jobs", "Ljava/util/concurrent/ConcurrentLinkedDeque;");
      field(queue, "jobDurationSum", "Ljava/util/concurrent/atomic/AtomicLong;");
      MethodNode add = method(queue, "add", "(Lnet/caffeinemc/mods/sodium/client/render/chunk/compile/executor/ChunkJob;Z)V");
      assertEquals(1, calls(add, "java/util/concurrent/ConcurrentLinkedDeque", "addLast", "(Ljava/lang/Object;)V"));
      assertEquals(1, calls(add, "java/util/concurrent/atomic/AtomicLong", "addAndGet", "(J)J"));
      assertEquals(1, calls(method(queue, "waitForNextJob", "()Lnet/caffeinemc/mods/sodium/client/render/chunk/compile/executor/ChunkJob;"),
         "java/util/concurrent/atomic/AtomicLong", "addAndGet", "(J)J"));
      method(queue, "getNextTask", "()Lnet/caffeinemc/mods/sodium/client/render/chunk/compile/executor/ChunkJob;");
      method(queue, "size", "()I");
      method(queue, "shutdown", "()Ljava/util/Collection;");
      ClassNode builder = node(BUILDER);
      field(builder, "queue", "L" + queueName + ";");
      method(builder, "getTotalThreadCount", "()I");
   }

   @Test
   void latchListDecisionMirrorsFinalizeRenderLists() {
      // finalizeRenderLists: walk when immediate, or sync and (graph or list update); else the tree when a list update is due
      for (int bits = 0; bits < 16; bits++) {
         boolean imm = (bits & 1) != 0;
         boolean sync = (bits & 2) != 0;
         boolean graph = (bits & 4) != 0;
         boolean list = (bits & 8) != 0;
         int want = imm || sync && (graph || list) ? ChunkBuildState.LIST_WALK : list ? ChunkBuildState.LIST_TREE : ChunkBuildState.LIST_KEEP;
         assertEquals(want, ChunkBuildState.listDecision(imm, sync, graph, list), "bits " + bits);
      }
      // entity tests read built / geometry / block entities / sprites and the cull tree
      assertFalse(ChunkBuildState.entityStateFlipped(9, 9, 1));
      assertTrue(ChunkBuildState.entityStateFlipped(0, 8, 1));
      assertTrue(ChunkBuildState.entityStateFlipped(9, 8, 0));
      assertTrue(ChunkBuildState.entityStateFlipped(9, 9, 2));
   }

   @Test
   void unmatchedInjectorsAreReported() {
      ClassNode mixin = new ClassNode();
      mixin.name = "m/Mixin";
      MethodNode hit = new MethodNode(Opcodes.ACC_PRIVATE, "ec$hit", "()V", null, null);
      hit.invisibleAnnotations = new java.util.ArrayList<>(java.util.List.of(new org.objectweb.asm.tree.AnnotationNode("Lorg/spongepowered/asm/mixin/injection/Inject;")));
      MethodNode miss = new MethodNode(Opcodes.ACC_PRIVATE, "ec$miss", "(Z)Z", null, null);
      miss.invisibleAnnotations = new java.util.ArrayList<>(java.util.List.of(new org.objectweb.asm.tree.AnnotationNode("Lcom/llamalad7/mixinextras/injector/v2/WrapWithCondition;")));
      MethodNode plain = new MethodNode(Opcodes.ACC_PUBLIC, "ec$accessor", "()I", null, null);
      mixin.methods.add(hit);
      mixin.methods.add(miss);
      mixin.methods.add(plain);
      ClassNode target = new ClassNode();
      target.name = "t/Target";
      MethodNode body = new MethodNode(Opcodes.ACC_PUBLIC, "run", "()V", null, null);
      body.instructions.add(new org.objectweb.asm.tree.MethodInsnNode(Opcodes.INVOKESPECIAL, "t/Target", "handler$zza000$ec$hit", "()V"));
      target.methods.add(body);
      assertEquals(java.util.List.of("ec$miss"), MixinGate.unmatchedHandlers(target, mixin));
   }

   @Test
   void sodiumVersionRange() {
      assertTrue(MixinGate.inRange("0.9.3+mc26.3"));
      assertTrue(MixinGate.inRange("0.9.4+mc26.3"));
      assertTrue(MixinGate.inRange("0.9.9"));
      assertFalse(MixinGate.inRange("0.10.0+mc26.3"));
      assertFalse(MixinGate.inRange("0.9.2"));
      assertFalse(MixinGate.inRange("not a version"));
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
      assertTrue(ChunkBuildState.latchEnabled);
      assertTrue(ChunkBuildState.premeshIdleLane);
      assertEquals(1000L, Tunables.DEF_CHUNK_BUILD_STALL_LOG_MS);
      assertEquals(1, Tunables.DEF_PREMESH_IDLE_DEPTH_PER_THREAD);
      assertTrue(ChunkBuildState.premeshEnabled);
      assertTrue(ChunkBuildState.staleFallbackEnabled);
      assertFalse(ChunkBuildState.graphSkipEnabled, "graph skip is an experiment: off by default");
      assertFalse(ChunkBuildState.graphSkipShadow);
      assertTrue(SodiumRendererPool.enabled);
      assertTrue(GuiTileMask.enabled);
   }
}
