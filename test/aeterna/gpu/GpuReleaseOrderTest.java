package io.github.aeterna.gpu;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

// GpuRetainedPool.closeAll (disconnect, Aeterna off, device close): owners retire their buffers BEFORE the pending-retire queue
// is drained, so nothing they hand back stays queued (slabs used to be re-queued after the drain and never closed).
class GpuReleaseOrderTest {
   private static List<String> calls(String internal, String method) throws Exception {
      ClassNode c = new ClassNode();
      try (InputStream in = GpuReleaseOrderTest.class.getClassLoader().getResourceAsStream(internal + ".class")) {
         new ClassReader(in.readAllBytes()).accept(c, ClassReader.SKIP_FRAMES);
      }
      List<String> out = new ArrayList<>();
      for (MethodNode m : c.methods) {
         if (m.name.equals(method)) {
            for (AbstractInsnNode i : m.instructions.toArray()) {
               if (i instanceof MethodInsnNode mi) {
                  out.add(mi.owner.substring(mi.owner.lastIndexOf('/') + 1) + "." + mi.name);
               }
            }
         }
      }
      return out;
   }

   @Test
   void ownersReleaseBeforeTheRetireQueueDrains() throws Exception {
      List<String> c = calls("io/github/aeterna/gpu/GpuRetainedPool", "closeAll");
      int drain = c.indexOf("GpuFence.awaitCompletion");
      for (String owner : List.of("RetainedModelEngine.releaseGpu", "RetainedInstanceStream.close", "SodiumRendererPool.closeAll", "GpuVertexSlabPool.closeAll")) {
         int at = c.indexOf(owner);
         assertTrue(at >= 0 && at < drain, owner + " must run before the drain: " + c);
      }
      assertTrue(c.lastIndexOf("FencedRing.closeRetired") > drain, "retired instance rings are closed too: " + c);
   }
}
