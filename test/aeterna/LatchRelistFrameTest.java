package io.github.aeterna;

import static io.github.aeterna.CleanupWaveTest.method;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.engineerclient.culling.CullMask;
import com.engineerclient.culling.CullState;
import com.engineerclient.culling.TileRule;
import com.engineerclient.performance.ChunkBuildState;
import it.unimi.dsi.fastutil.longs.Long2ReferenceOpenHashMap;
import java.io.InputStream;
import java.lang.reflect.Field;
import net.caffeinemc.mods.sodium.client.render.chunk.lists.ChunkRenderList;
import net.caffeinemc.mods.sodium.client.render.chunk.lists.VisibleChunkCollector;
import net.caffeinemc.mods.sodium.client.render.chunk.region.RenderRegion;
import net.caffeinemc.mods.sodium.client.render.chunk.region.RenderRegionManager;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

// Running into a 2x2 room grows the graph mask, so the frame's lists come from Sodium's frustum walk (stale-graph fallback).
// When the late latch then uploads results it builds the lists again; at the frame finalizeRenderLists already used, Sodium's
// collector skips every region that build listed and their terrain is missing for that frame (sky shows through).
final class LatchRelistFrameTest {
   private static final String MIXIN = "com/engineerclient/mixin/sodium/ChunkBuildManagerMixin";

   @Test
   void twoByTwoRoomEntryWalksTheListsAgainInTheLatch() {
      try {
         long corridor = TileRule.INSTANCE.bit(1, 2);
         long room = TileRule.INSTANCE.bit(2, 2) | TileRule.INSTANCE.bit(3, 2) | TileRule.INSTANCE.bit(2, 3) | TileRule.INSTANCE.bit(3, 3);
         CullState.setMasks(new CullMask(corridor | TileRule.INSTANCE.bit(2, 2)), new CullMask(corridor | TileRule.INSTANCE.bit(2, 2)));
         long before = CullState.growthEpoch;
         CullState.setMasks(new CullMask(corridor | room), new CullMask(room));
         assertNotEquals(before, CullState.growthEpoch);
         assertEquals(room & ~TileRule.INSTANCE.bit(2, 2), CullState.grownTiles);
         // armed fallback = updateImmediately: the latch re-runs the walk after its uploads
         assertEquals(ChunkBuildState.LIST_WALK, ChunkBuildState.listDecision(true, false, false, false));
      } finally {
         CullState.INSTANCE.clear();
      }
   }

   @Test
   void sodiumCollectorSkipsRegionsAlreadyListedAtTheSameFrame() throws Exception {
      RenderRegion region = new RenderRegion(0, 1, 0, null);
      Field flags = RenderRegion.class.getDeclaredField("sectionFlags");
      flags.setAccessible(true);
      java.util.Arrays.fill((byte[])flags.get(region), (byte)1);
      RenderRegionManager regions = (RenderRegionManager)unsafe().allocateInstance(RenderRegionManager.class);
      Long2ReferenceOpenHashMap<RenderRegion> map = new Long2ReferenceOpenHashMap<>();
      map.put(RenderRegion.key(0, 1, 0), region);
      Field f = RenderRegionManager.class.getDeclaredField("regions");
      f.setAccessible(true);
      f.set(regions, map);

      VisibleChunkCollector first = new VisibleChunkCollector(regions, 7);
      first.visit(1, 5, 1);
      first.visit(2, 5, 1);
      assertEquals(1, first.getUnsortedRenderLists().size());

      VisibleChunkCollector sameFrame = new VisibleChunkCollector(regions, 7);
      sameFrame.visit(1, 5, 1);
      assertEquals(0, sameFrame.getUnsortedRenderLists().size(), "Sodium lists a region once per frame");

      VisibleChunkCollector nextFrame = new VisibleChunkCollector(regions, 8);
      nextFrame.visit(1, 5, 1);
      assertEquals(1, nextFrame.getUnsortedRenderLists().size());
      ChunkRenderList list = nextFrame.getUnsortedRenderLists().get(0);
      assertEquals(1, list.getSectionsWithGeometryCount());
   }

   @Test
   void latchAdvancesSodiumFrameBeforeEveryListBuild() throws Exception {
      ClassNode n = new ClassNode();
      try (InputStream in = LatchRelistFrameTest.class.getClassLoader().getResourceAsStream(MIXIN + ".class")) {
         new ClassReader(in.readAllBytes()).accept(n, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
      }
      MethodNode latch = method(n, "ec$latch", null);
      int lastBump = -1;
      int builds = 0;
      int i = 0;
      for (AbstractInsnNode insn : latch.instructions) {
         if (insn instanceof FieldInsnNode fi && fi.getOpcode() == Opcodes.PUTFIELD && fi.name.equals("frame")) {
            lastBump = i;
         }
         if (insn instanceof MethodInsnNode m && (m.name.equals("readRenderListFromTree") || m.name.equals("renderOutOfGraph"))) {
            builds++;
            assertTrue(lastBump >= 0, m.name + " in the latch runs at the frame finalizeRenderLists already listed");
         }
         if (insn instanceof MethodInsnNode m && m.name.equals("processChunkBuilds")) {
            lastBump = -1;
         }
         i++;
      }
      assertEquals(2, builds);
   }

   private static sun.misc.Unsafe unsafe() throws Exception {
      Field f = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
      f.setAccessible(true);
      return (sun.misc.Unsafe)f.get(null);
   }
}
