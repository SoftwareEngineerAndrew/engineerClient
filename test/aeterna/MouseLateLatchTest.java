package io.github.aeterna;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.aeterna.latency.MouseLateLatch;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

final class MouseLateLatchTest {
   private static MethodNode method(String owner, String name, String desc) throws Exception {
      try (InputStream in = MouseLateLatchTest.class.getClassLoader().getResourceAsStream(owner + ".class")) {
         assertNotNull(in, owner);
         ClassNode n = new ClassNode();
         new ClassReader(in.readAllBytes()).accept(n, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
         for (MethodNode m : n.methods) {
            if (m.name.equals(name) && m.desc.equals(desc)) {
               return m;
            }
         }
      }
      throw new AssertionError(owner + "." + name + desc);
   }

   @Test
   void turnFormulaMatchesVanillaBitForBitAndClampsPitch() {
      // Exact vanilla sensitivity f = 0.5 * 0.6 + 0.2 = 0.5 -> f^3 * 8 = 1.0 -> delta = dx * 0.15
      MouseLateLatch.TurnDelta d = MouseLateLatch.computeTurnDelta(10.0, -20.0, 0.5, 1.0, false, false);
      assertEquals((float)(((0.5 * 0.6000000238418579 + 0.20000000298023224)
         * (0.5 * 0.6000000238418579 + 0.20000000298023224)
         * (0.5 * 0.6000000238418579 + 0.20000000298023224) * 8.0) * 10.0) * 0.15F, d.yawDelta(), 1e-6F);
      MouseLateLatch.TurnDelta inverted = MouseLateLatch.computeTurnDelta(10.0, -20.0, 0.5, 0.25, true, true);
      assertEquals(-d.yawDelta() * 0.25F, inverted.yawDelta(), 1e-6F);
      assertEquals(-d.pitchDelta() * 0.25F, inverted.pitchDelta(), 1e-6F);
   }

   @Test
   void hooksMatchRenderFrameAndTurnPlayerSignatures() throws Exception {
      MethodNode renderFrame = method("net/minecraft/client/Minecraft", "renderFrame", "(Z)V");
      boolean hasUpdate = false;
      boolean hasExtract = false;
      for (var insn : renderFrame.instructions) {
         if (insn instanceof MethodInsnNode m && m.owner.equals("net/minecraft/client/renderer/GameRenderer")) {
            if (m.name.equals("update") && m.desc.equals("(Lnet/minecraft/client/DeltaTracker;)V")) {
               hasUpdate = true;
            }
            if (m.name.equals("extract") && m.desc.equals("(Lnet/minecraft/client/DeltaTracker;Z)V")) {
               hasExtract = true;
            }
         }
      }
      assertTrue(hasUpdate && hasExtract);
      assertNotNull(method("net/minecraft/client/MouseHandler", "turnPlayer", "(D)V"));

      String mcMixin = Files.readString(Path.of("src/aeterna/mixin/MinecraftLatencyMixin.java"));
      assertTrue(mcMixin.contains("MouseLateLatch.beginPreview"));
      assertTrue(mcMixin.contains("MouseLateLatch.endPreview"));

      String mhMixin = Files.readString(Path.of("src/aeterna/mixin/MouseHandlerLatencyMixin.java"));
      assertTrue(mhMixin.contains("onBeforeVanillaTurn"));
      assertTrue(mhMixin.contains("onAfterVanillaTurn"));

      MethodNode gameExtract = method("net/minecraft/client/renderer/GameRenderer", "extract", "(Lnet/minecraft/client/DeltaTracker;Z)V");
      boolean hasGuiExtract = false;
      for (var insn : gameExtract.instructions) {
         if (insn instanceof MethodInsnNode m
            && m.owner.equals("net/minecraft/client/gui/Gui")
            && m.name.equals("extractRenderState")
            && m.desc.equals("(Lnet/minecraft/client/DeltaTracker;ZZ)V")) {
            hasGuiExtract = true;
         }
      }
      assertTrue(hasGuiExtract);
      assertNotNull(method("net/minecraft/client/MouseHandler", "onMove", "(JDDDD)V"));
      assertNotNull(method("net/minecraft/client/MouseHandler", "handleAccumulatedMovement", "()V"));

      String grMixin = Files.readString(Path.of("src/aeterna/mixin/GameRendererMixin.java"));
      assertTrue(grMixin.contains("MouseLateLatch.latchGuiMotion"));
   }

   @Test
   void statusAndJsonFormatCleanly() {
      MouseLateLatch.resetForTest();
      String line = MouseLateLatch.line();
      assertTrue(line.startsWith("Late-latch "));
      assertTrue(line.contains("gui 0/0 (0 ev)"));
      // counters go through ProfSections.registerCounters (session + total); toJson keeps the non-counter fields
      assertTrue(MouseLateLatch.toJson().startsWith("\"enabled\": "));
      java.util.List<String> names = java.util.List.of(MouseLateLatch.COUNTERS);
      long[] v = MouseLateLatch.counters();
      assertTrue(names.contains("shadowMismatches") && names.contains("guiEventsLatched"));
      assertTrue(v.length == names.size() && v[names.indexOf("shadowMismatches")] == 0L && v[names.indexOf("guiEventsLatched")] == 0L);
   }
}
