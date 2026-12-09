package io.github.aeterna;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.aeterna.prof.DriverStats;
import java.io.InputStream;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

// Cleanup wave: driver telemetry mixin targets exist in 26.3 bytecode with the shape the mixins assume, surfaced tunables
// default to the literals they replaced, DriverStats bookkeeping (exclusive submit, histograms, per-frame submits).
final class CleanupWaveTest {
   static ClassNode node(String internalName) throws Exception {
      try (InputStream in = CleanupWaveTest.class.getClassLoader().getResourceAsStream(internalName + ".class")) {
         assertNotNull(in, internalName + " not on the test classpath");
         ClassNode n = new ClassNode();
         new ClassReader(in.readAllBytes()).accept(n, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
         return n;
      }
   }

   static MethodNode method(ClassNode c, String name, String desc) {
      for (MethodNode m : c.methods) {
         if (m.name.equals(name) && (desc == null || m.desc.equals(desc))) {
            return m;
         }
      }
      throw new AssertionError(c.name + "." + name + desc + " missing in 26.3 bytecode");
   }

   static int calls(MethodNode m, String owner, String name, String desc) {
      int n = 0;
      for (AbstractInsnNode insn : m.instructions) {
         if (insn instanceof MethodInsnNode call && call.owner.equals(owner) && call.name.equals(name) && (desc == null || call.desc.equals(desc))) {
            n++;
         }
      }
      return n;
   }

   static void field(ClassNode c, String name, String desc) {
      assertTrue(c.fields.stream().anyMatch(f -> f.name.equals(name) && f.desc.equals(desc)), c.name + "." + name + " " + desc + " missing");
   }

   @Test
   void driverTelemetryTargetsExistWithAssumedShape() throws Exception {
      String enc = "com/mojang/renderpearl/backend/vulkan/VulkanCommandEncoder";
      ClassNode encoder = node(enc);
      MethodNode submit = method(encoder, "submit", "()V");
      // The frames-in-flight wait is nested inside submit exactly once (exclusive submit time depends on it).
      assertEquals(1, calls(submit, enc, "awaitSubmitCompletion", "(JJ)Z"));
      assertEquals(1, calls(submit, "com/mojang/renderpearl/backend/vulkan/VulkanQueue$Submission", "close", "()V"));
      MethodNode await = method(encoder, "awaitSubmitCompletion", "(JJ)Z");
      assertEquals(1, calls(await, "org/lwjgl/vulkan/VK12", "vkWaitSemaphores", "(Lorg/lwjgl/vulkan/VkDevice;Lorg/lwjgl/vulkan/VkSemaphoreWaitInfo;J)I"));
      // GpuFence.awaitCompletion is the other caller (counted as a fence await outside submit).
      assertEquals(1, calls(method(node(enc + "$1"), "awaitCompletion", "(J)Z"), enc, "awaitSubmitCompletion", "(JJ)Z"));

      ClassNode sub = node("com/mojang/renderpearl/backend/vulkan/VulkanQueue$Submission");
      assertEquals(1, calls(method(sub, "close", "()V"), "org/lwjgl/vulkan/KHRSynchronization2", "vkQueueSubmit2KHR",
         "(Lorg/lwjgl/vulkan/VkQueue;Lorg/lwjgl/vulkan/VkSubmitInfo2$Buffer;J)I"));
      method(sub, "executeCommands", "(Lorg/lwjgl/vulkan/VkCommandBuffer;)V");
      method(sub, "waitSemaphore", "(JJJ)V");
      method(sub, "signalSemaphore", "(JJJ)V");
      field(sub, "stages", "Lit/unimi/dsi/fastutil/objects/ReferenceArrayList;");

      ClassNode surf = node("com/mojang/renderpearl/backend/vulkan/VulkanGpuSurface");
      method(surf, "configure", "(Lcom/mojang/renderpearl/api/device/GpuSurface$Configuration;)V");
      method(surf, "present", "()V");
      method(surf, "acquireNextTexture", "()V");
      field(surf, "swapchainImages", "Lit/unimi/dsi/fastutil/longs/LongList;");
      field(surf, "supportedPresentModes", "Ljava/util/Set;");
      field(surf, "swapchainSuboptimal", "Z");
      field(surf, "swapchainOutOfDate", "Z");
      field(surf, "swapchainWidth", "I");
      field(surf, "swapchainHeight", "I");

      field(node("net/minecraft/world/entity/decoration/ArmorStand"), "BABY_DIMENSIONS", "Lnet/minecraft/world/entity/EntityDimensions;");
   }

   @Test
   void blockEntityFilterTargetsExistWithAssumedShape() throws Exception {
      String be = "net/minecraft/world/level/block/entity/BlockEntity";
      String dispatcher = "net/minecraft/client/renderer/blockentity/BlockEntityRenderDispatcher";
      String tryDesc = "(L" + be + ";FLnet/minecraft/client/renderer/feature/ModelFeatureRenderer$CrumblingOverlay;Z)Lnet/minecraft/client/renderer/blockentity/state/BlockEntityRenderState;";
      ClassNode extractor = node("net/minecraft/client/renderer/extract/LevelExtractor");
      MethodNode m = method(extractor, "extractVisibleBlockEntities", null);
      assertEquals(1, calls(m, "net/minecraft/client/renderer/chunk/SectionMesh", "getRenderableBlockEntities", "()Ljava/util/List;"));
      assertEquals(1, calls(m, "net/minecraft/client/renderer/chunk/SectionRenderDispatcher$RenderSection", "getVisibility", "(JJ)F"));
      assertEquals(2, calls(m, dispatcher, "tryExtractRenderState", tryDesc), "section loop + global loop");
      boolean fade = false;
      for (AbstractInsnNode insn : m.instructions) {
         if (insn instanceof org.objectweb.asm.tree.LdcInsnNode ldc && Float.valueOf(0.3F).equals(ldc.cst)) fade = true;
      }
      assertTrue(fade, "vanilla's 0.3 section visibility threshold (VANILLA_MIN_SECTION_VISIBILITY)");
      // the section list is the method's first List store (ModifyVariable STORE ordinal 0) and the only long local is the fade time
      int longStores = 0;
      for (AbstractInsnNode insn : m.instructions) {
         if (insn.getOpcode() == org.objectweb.asm.Opcodes.LSTORE) longStores++;
      }
      assertEquals(1, longStores, "@Local long fadeMs must be unambiguous");
      field(extractor, "level", "Lnet/minecraft/client/multiplayer/ClientLevel;");
      method(node(dispatcher), "tryExtractRenderState", tryDesc);
      ClassNode level = node("net/minecraft/client/multiplayer/ClientLevel");
      method(level, "destroyBlockProgress", "(ILnet/minecraft/core/BlockPos;I)V");
      method(level, "removeProgress", "(Lnet/minecraft/server/level/BlockDestructionProgress;)V");
      method(node(be), "setBlockState", "(Lnet/minecraft/world/level/block/state/BlockState;)V");
      method(node("net/minecraft/world/level/block/entity/SkullBlockEntity"), "animation",
         "(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/block/entity/SkullBlockEntity;)V");

      ClassNode sodium = node("net/caffeinemc/mods/sodium/client/render/SodiumWorldRenderer");
      MethodNode sm = method(sodium, "extractBlockEntities", null);
      String region = "net/caffeinemc/mods/sodium/client/render/chunk/region/RenderRegion";
      assertEquals(1, calls(sm, region, "getCulledBlockEntities", "(I)[L" + be + ";"));
      assertEquals(1, calls(sm, region, "getGlobalBlockEntities", "(I)[L" + be + ";"));
      assertTrue(sm.desc.contains("Lit/unimi/dsi/fastutil/longs/Long2ObjectMap;") && sm.desc.contains("Lnet/minecraft/client/renderer/state/level/LevelRenderState;"));
   }

   @Test
   void smallDebtFixesStayFixed() throws Exception {
      // vignette: one blit in extractVignette (recorded + replayed per tick key), key inputs exist
      ClassNode hud = node("net/minecraft/client/gui/Hud");
      assertEquals(1, calls(method(hud, "extractVignette", "(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/world/entity/Entity;)V"),
         "net/minecraft/client/gui/GuiGraphicsExtractor", "blit",
         "(Lcom/mojang/renderpearl/api/pipeline/RenderPipeline;Lnet/minecraft/resources/Identifier;IIFFIIIII)V"));
      method(hud, "getGuiTicks", "()I");
      field(hud, "vignetteBrightness", "F");
      String rhc = java.nio.file.Files.readString(java.nio.file.Path.of("src/aeterna/gui/RetainedHudCache.java"));
      int fast = rhc.indexOf("public static void extractCameraFast(");
      assertTrue(fast > 0 && rhc.indexOf("Visibility.drawsVignette()", fast) > fast,
         "camera fast path must apply EC's No Vignette like HudOverlayMixin does on the full path");
      // TextLayoutCache: the String-keyed miss reason is only built with -Daeterna.debugText
      String tlc = java.nio.file.Files.readString(java.nio.file.Path.of("src/aeterna/TextLayoutCache.java"));
      int reason = tlc.indexOf("\"other position \" +");
      assertTrue(reason > 0 && tlc.lastIndexOf("if (DEBUG)", reason) > tlc.lastIndexOf("misses++", reason));
      // Early Pickup / arrow / item / sheep hides: decided once in the prefilter, the shouldRender hook is fallback-only
      String mixins = java.nio.file.Files.readString(java.nio.file.Path.of("src/resources/engineerclient.mixins.json"));
      assertTrue(!mixins.contains("\"EarlyPickupMixin\""));
      String bridge = java.nio.file.Files.readString(java.nio.file.Path.of("src/culling/EntityVisibilityBridge.kt"));
      assertTrue(bridge.contains("EarlyPickup.hides(entity)"));
      String hide = java.nio.file.Files.readString(java.nio.file.Path.of("src/mixin/OwnArrowsHideMixin.java"));
      assertTrue(hide.contains("ecHideDecidedThisFrame") && hide.contains("ModifyReturnValue") && !hide.contains("cancellable = true"));
      // Sodium collector hook (require = 0 there): the add it wraps must exist exactly once
      ClassNode collector = node("net/caffeinemc/mods/sodium/client/render/chunk/lists/VisibleChunkCollector");
      assertEquals(1, calls(method(collector, "visit", "(III)V"), "net/caffeinemc/mods/sodium/client/render/chunk/lists/ChunkRenderList", "add", "(I)V"));
   }

   @Test
   void tunableDefaultsEqualTheLiteralsTheyReplaced() {
      assertEquals(0.55, Tunables.DEF_VIS_PAD);
      assertEquals(0.75, Tunables.DEF_VIS_TOP_PAD_NAMED);
      assertEquals(2.0F, Tunables.DEF_VIS_FALLBACK_WIDTH);
      assertEquals(3.0F, Tunables.DEF_VIS_FALLBACK_HEIGHT);
      assertEquals(16, Tunables.DEF_RAYCAST_BUDGET);
      assertEquals(2.0, Tunables.DEF_CAMERA_JUMP);
      assertEquals(20, Tunables.DEF_LOAD_GRACE_TICKS);
      assertEquals(576.0, Tunables.DEF_LOS_NEAR_DIST * Tunables.DEF_LOS_NEAR_DIST);
      assertEquals(0.25, Tunables.DEF_LOS_STATIC_DISP);
      assertEquals(0.5, Tunables.DEF_LOS_NEAR_OCCLUDED_DISP);
      assertEquals(1.5, Tunables.DEF_LOS_FAR_OCCLUDED_DISP);
      assertEquals(2.0, Tunables.DEF_LOS_VISIBLE_DISP);
      assertEquals(4, Tunables.DEF_LOS_DEFER_AGE);
      assertEquals(7, Tunables.DEF_LOS_STATIC_MAX_AGE);
      assertEquals(5, Tunables.DEF_RIGID_LIGHT_RECHECK);
      assertEquals(10, Tunables.DEF_SKULL_LIGHT_RECHECK);
      assertEquals(5, Tunables.DEF_STATE_SLOW_CHECK_SPREAD);
      assertEquals(1200, Tunables.DEF_STATE_EXPIRY_TICKS);
      assertEquals(200, Tunables.DEF_STATE_EXPIRY_SPREAD);
      assertEquals(2, Tunables.DEF_HUD_DIRECT_BLIT_MAX_LAYERS);
      assertEquals(5_000_000_000L, Tunables.DEF_TEXT_IDLE_TTL_MS * 1_000_000L);
      assertEquals(500_000_000L, Tunables.DEF_TEXT_PRESSURE_TTL_MS * 1_000_000L);
      assertEquals(8192, Tunables.DEF_TEXT_MAX_SLOTS);
      assertEquals(128, Tunables.DEF_PROF_NAME_CAP);
      // live values start at the defaults
      assertEquals(Tunables.DEF_VIS_PAD, Tunables.visPad);
      assertEquals(Tunables.DEF_TEXT_IDLE_TTL_MS * 1_000_000L, Tunables.textIdleTtlNs);
      assertEquals(Tunables.DEF_RAYCAST_BUDGET, Tunables.raycastBudget);
   }

   @Test
   void losReuseUnchangedAtDefaults() {
      // occluded, near (<24 blocks): max age 0, 0.5 move
      assertTrue(io.github.aeterna.culling.SpatialVisibilityCache.isBodyLosStillValid(10L, 10L, 1, 1, 0, 0, 0, 5, 5, 5, 0.4, 0, 0, 5, 5, 5, 0, false));
      assertTrue(!io.github.aeterna.culling.SpatialVisibilityCache.isBodyLosStillValid(10L, 10L, 1, 1, 0, 0, 0, 5, 5, 5, 0.6, 0, 0, 5, 5, 5, 0, false));
      // still: reused up to age 7 with < 0.25 moves, not at 8
      assertTrue(io.github.aeterna.culling.SpatialVisibilityCache.isBodyLosStillValid(10L, 17L, 1, 1, 0, 0, 0, 5, 5, 5, 0.2, 0, 0, 5, 5, 5, 0, true));
      assertTrue(!io.github.aeterna.culling.SpatialVisibilityCache.isBodyLosStillValid(10L, 18L, 1, 1, 0, 0, 0, 5, 5, 5, 0.2, 0, 0, 5, 5, 5, 0, true));
      // defer only under 4 ticks
      assertTrue(io.github.aeterna.culling.SpatialVisibilityCache.canDeferRoutineRaycast(true, 5, 3L, true, false));
      assertTrue(!io.github.aeterna.culling.SpatialVisibilityCache.canDeferRoutineRaycast(true, 5, 4L, true, false));
   }

   @Test
   void driverStatsSplitsNestedWaitAndBucketsSubmits() {
      long[] from = new long[DriverStats.COUNT];
      long[] now = new long[DriverStats.COUNT];
      DriverStats.snapshot(from);
      // one frame: encoder submit 200us containing a 150us real semaphore wait, one 40us driver submit with 2 cmd buffers
      DriverStats.onEncoderSubmitBegin();
      DriverStats.onQueueSubmit(40_000L, 1, 2, 1, 1);
      DriverStats.onSemaphoreWait(150_000L);
      DriverStats.onAwait(150_000L, true);
      long excl = DriverStats.onEncoderSubmitEnd(200_000L);
      assertEquals(50_000L, excl);
      DriverStats.onPresent(60_000L, false, false);
      // a fence wait outside submit is not subtracted from any submit
      DriverStats.onAwait(10_000L, false);
      DriverStats.snapshot(now);
      assertEquals(1L, DriverStats.d(now, from, DriverStats.PRESENTS));
      assertEquals(1.0, DriverStats.perFrame(now, from, DriverStats.QUEUE_SUBMITS));
      assertEquals(2.0, DriverStats.ratio(now, from, DriverStats.CMD_BUFFERS, DriverStats.QUEUE_SUBMITS));
      assertEquals(200.0, DriverStats.usPerFrame(now, from, DriverStats.ENC_SUBMIT_INCL_NS), 1e-9);
      assertEquals(50.0, DriverStats.usPerFrame(now, from, DriverStats.ENC_SUBMIT_EXCL_NS), 1e-9);
      assertEquals(1L, DriverStats.d(now, from, DriverStats.FENCE_AWAITS));
      assertEquals(1L, DriverStats.d(now, from, DriverStats.AWAIT_FAST));
      assertEquals(1L, now[DriverStats.H_SUBMIT + DriverStats.histBucket(40_000L)] - from[DriverStats.H_SUBMIT + DriverStats.histBucket(40_000L)]);
      assertEquals(1L, now[DriverStats.H_SUBMITS_PER_FRAME + 1] - from[DriverStats.H_SUBMITS_PER_FRAME + 1]);
      assertEquals(1L, now[DriverStats.H_CMDBUF_PER_SUBMIT + 2] - from[DriverStats.H_CMDBUF_PER_SUBMIT + 2]);
   }

   @Test
   void histogramBucketsArePowerOfTwoMicroseconds() {
      assertEquals(0, DriverStats.histBucket(0L));
      assertEquals(0, DriverStats.histBucket(7_999L));
      assertEquals(1, DriverStats.histBucket(8_000L));
      assertEquals(2, DriverStats.histBucket(16_000L));
      assertEquals(3, DriverStats.histBucket(40_000L));
      assertEquals(7, DriverStats.histBucket(600_000L));
      assertEquals(9, DriverStats.histBucket(2_048_000L));
      assertEquals(9, DriverStats.histBucket(50_000_000L));
      assertEquals(DriverStats.HIST_BUCKETS, DriverStats.HIST_LABELS.length);
   }
}
