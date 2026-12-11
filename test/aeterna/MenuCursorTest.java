package io.github.aeterna;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.aeterna.latency.CursorReleaseTimer;
import io.github.aeterna.latency.InstantMenuCursor;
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
   void instantCursorHooksMatchMinecraftBytecodeAndPreserveAdmNoCursorReset() throws Exception {
      String latency = Files.readString(Path.of("src/aeterna/mixin/MouseHandlerLatencyMixin.java"));
      assertTrue(latency.contains("priority = 900"), "Latency mixin wraps inside ADM MouseHandlerMixin (priority 1000)");
      assertTrue(latency.contains("@WrapOperation(") && latency.contains(RELEASE_TARGET));
      assertTrue(latency.contains("aeterna$applyRelativeMotionWhileDeferred"));
      assertTrue(latency.contains("aeterna$cancelDeferredReleaseOnGrab"));
      assertTrue(latency.contains("aeterna$skipResyncWhileDeferred"));

      String mcMixin = Files.readString(Path.of("src/aeterna/mixin/MinecraftLatencyMixin.java"));
      assertTrue(mcMixin.contains("target = \"Lcom/mojang/renderpearl/api/device/GpuSurface;present()V\", shift = At.Shift.AFTER"));
      assertFalse(mcMixin.contains("aeterna$flushCursorAfterSubmit"), "Q15: release after present, not before it");
      MethodNode renderFrame = method("net/minecraft/client/Minecraft", "renderFrame", "(Z)V");
      assertEquals(1, calls(renderFrame, "com/mojang/renderpearl/api/device/GpuSurface", "present"),
         "renderFrame presents once so the post-present flush runs right after it");

      MethodNode onMove = method("net/minecraft/client/MouseHandler", "onMove", "(JDDDD)V");
      assertNotNull(onMove);
      assertNotNull(method("net/minecraft/client/MouseHandler", "grabMouse", "()V"));
      assertNotNull(method("net/minecraft/client/MouseHandler", "resyncMousePosition", "()V"));

      String aeternaKt = Files.readString(Path.of("src/performance/AeternaModule.kt"));
      assertTrue(aeternaKt.contains("\"Instant Menu Cursor\", false"), "Instant Menu Cursor defaults off until tested in-game");
      assertFalse(Files.readString(Path.of("src/resources/aeterna.mixins.json")).contains("InputConstantsMouseMixin"));
   }

   @Test
   void instantMenuCursorStateMachineTracksMovesGrabsAndFallbacks() {
      boolean prevEnabled = InstantMenuCursor.enabled;
      InstantMenuCursor.resetForTest();
      try {
         assertFalse(prevEnabled, "InstantMenuCursor must default off");
         assertFalse(InstantMenuCursor.isDeferred());

         assertEquals(0.0, InstantMenuCursor.clampCoord(-12.5, 1920));
         assertEquals(1919.0, InstantMenuCursor.clampCoord(1950.0, 1920));
         assertEquals(960.0, InstantMenuCursor.clampCoord(960.0, 1920));
         assertEquals(0.0, InstantMenuCursor.clampCoord(50.0, 0));

         InstantMenuCursor.beginDefer(null, 960.0, 540.0);
         assertTrue(InstantMenuCursor.isDeferred());
         assertEquals(960.0, InstantMenuCursor.targetX());
         assertEquals(540.0, InstantMenuCursor.targetY());

         InstantMenuCursor.updatePosition(1010.5, 512.0);
         assertEquals(1010.5, InstantMenuCursor.targetX());
         assertEquals(512.0, InstantMenuCursor.targetY());
         assertEquals(1L, InstantMenuCursor.relMovesApplied);

         assertTrue(InstantMenuCursor.cancelOnGrab());
         assertFalse(InstantMenuCursor.isDeferred());
         assertEquals(1L, InstantMenuCursor.cancelledOnGrab);
         assertFalse(InstantMenuCursor.cancelOnGrab());

         InstantMenuCursor.beginDefer(null, 500.0, 300.0);
         InstantMenuCursor.flushIfDeferred(false);
         assertFalse(InstantMenuCursor.isDeferred());
         assertEquals(1L, InstantMenuCursor.fallbackFlushes);
      } finally {
         InstantMenuCursor.resetForTest();
         InstantMenuCursor.enabled = prevEnabled;
      }
   }

   @Test
   void releaseTimerTracksBothSyncAndDeferredCosts() {
      long n = CursorReleaseTimer.count;
      long t = CursorReleaseTimer.totalNs;
      long dn = CursorReleaseTimer.deferredCount;
      long dt = CursorReleaseTimer.deferredTotalNs;
      CursorReleaseTimer.record(2_000_000L);
      CursorReleaseTimer.record(1_000_000L);
      CursorReleaseTimer.recordDeferred(1_500_000L);
      assertEquals(n + 2, CursorReleaseTimer.count);
      assertEquals(t + 3_000_000L, CursorReleaseTimer.totalNs);
      assertEquals(1_000_000L, CursorReleaseTimer.lastNs);
      assertTrue(CursorReleaseTimer.maxNs >= 2_000_000L);
      assertEquals(dn + 1, CursorReleaseTimer.deferredCount);
      assertEquals(dt + 1_500_000L, CursorReleaseTimer.deferredTotalNs);
      assertEquals(1_500_000L, CursorReleaseTimer.deferredLastNs);
      assertTrue(CursorReleaseTimer.deferredMaxNs >= 1_500_000L);
      assertTrue(CursorReleaseTimer.line().startsWith("Cursor release: "));
      assertTrue(CursorReleaseTimer.toJson().contains("\"deferred\": "));
   }
}
