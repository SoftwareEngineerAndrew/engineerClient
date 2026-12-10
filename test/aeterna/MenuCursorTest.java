package io.github.aeterna;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.aeterna.latency.CursorReleaseTimer;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

final class MenuCursorTest {
   private static final String RELEASE_TARGET = "Lcom/mojang/blaze3d/platform/InputConstants;releaseMouse(Lcom/mojang/blaze3d/platform/Window;DD)V";

   private static MethodNode method(String owner, String name, String desc) throws Exception {
      try (InputStream in = MenuCursorTest.class.getClassLoader().getResourceAsStream(owner + ".class")) {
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

   private static int calls(MethodNode m, String owner, String name) {
      int n = 0;
      for (AbstractInsnNode insn : m.instructions) {
         if (insn instanceof MethodInsnNode c && c.owner.equals(owner) && c.name.equals(name)) {
            n++;
         }
      }
      return n;
   }

   // M3: the old ADM inject targeted getWindow (3 calls) and released the cursor 4 times per open
   @Test
   void releaseMouseHasOneSdlReleaseAndThreeGetWindowCalls() throws Exception {
      MethodNode release = method("net/minecraft/client/MouseHandler", "releaseMouse", "()V");
      assertEquals(1, calls(release, "com/mojang/blaze3d/platform/InputConstants", "releaseMouse"));
      assertEquals(3, calls(release, "net/minecraft/client/Minecraft", "getWindow"));
      MethodNode sdl = method("com/mojang/blaze3d/platform/InputConstants", "releaseMouse", "(Lcom/mojang/blaze3d/platform/Window;DD)V");
      assertEquals(1, calls(sdl, "org/lwjgl/sdl/SDLMouse", "SDL_WarpMouseInWindow"));
      assertEquals(1, calls(sdl, "org/lwjgl/sdl/SDLMouse", "SDL_SetWindowRelativeMouseMode"));
   }

   @Test
   void noCursorResetWrapsTheSingleReleaseCall() throws Exception {
      String adm = Files.readString(Path.of("src/adm/mixin/mixins/MouseHandlerMixin.java"));
      assertTrue(adm.contains("@WrapOperation(method = \"releaseMouse\", at = @At(value = \"INVOKE\", target = \"" + RELEASE_TARGET + "\"))"));
      assertFalse(adm.contains("InputConstants.releaseMouse("), "no direct SDL release from the hook");
      assertFalse(adm.contains("getWindow()Lcom/mojang/blaze3d/platform/Window;\")"));
   }

   @Test
   void menuCursorNeverDefersOrDedups() throws Exception {
      String latency = Files.readString(Path.of("src/aeterna/mixin/MouseHandlerLatencyMixin.java"));
      assertFalse(latency.contains("cancellable"), "Instant = vanilla: nothing cancelled");
      assertTrue(latency.contains(RELEASE_TARGET));
      String mixins = Files.readString(Path.of("src/resources/aeterna.mixins.json"));
      assertFalse(mixins.contains("InputConstantsMouseMixin"));
      assertFalse(Files.exists(Path.of("src/aeterna/latency/MouseModeState.java")));
      assertFalse(Files.exists(Path.of("src/aeterna/latency/VirtualGuiCursor.java")));
      // the "Menu Cursor" selector was never read (vanilla is the only mode left): gone, and the migration no longer writes it
      assertFalse(Files.readString(Path.of("src/performance/AeternaModule.kt")).contains("\"Menu Cursor\""));
      assertFalse(Files.readString(Path.of("src/ConfigMigration.kt")).contains("addProperty(\"Menu Cursor\""));
   }

   @Test
   void releaseTimerTracksLastAverageAndMax() {
      long n = CursorReleaseTimer.count;
      long t = CursorReleaseTimer.totalNs;
      CursorReleaseTimer.record(2_000_000L);
      CursorReleaseTimer.record(1_000_000L);
      assertEquals(n + 2, CursorReleaseTimer.count);
      assertEquals(t + 3_000_000L, CursorReleaseTimer.totalNs);
      assertEquals(1_000_000L, CursorReleaseTimer.lastNs);
      assertTrue(CursorReleaseTimer.maxNs >= 2_000_000L);
      assertTrue(CursorReleaseTimer.line().startsWith("Cursor release: "));
   }
}
