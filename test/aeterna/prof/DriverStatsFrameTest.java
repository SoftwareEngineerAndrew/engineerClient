package io.github.aeterna.prof;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.lwjgl.vulkan.KHRSwapchain;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

// DriverStats with Polydium's present thread: per-frame values divide by rendered frames (renderFrame), never by presents (0 when
// Polydium presents from its worker); counters written off the render thread are atomic, never lost and merged into every
// snapshot; the summary / window JSON name the present path, keep every old key and say what changed.
final class DriverStatsFrameTest {
   // far from CleanupWaveTest's sequence and jumped per test: every test starts on a fresh, unbucketed frame boundary
   private static final AtomicLong SEQ = new AtomicLong(7_000_000_000L);

   private static final String[] OLD_SUMMARY_KEYS = {
      "frames", "queueSubmitsPerFrame", "encoderSubmitsPerFrame", "cmdBuffersPerSubmit", "stagesPerSubmit", "waitSemOpsPerSubmit",
      "signalSemOpsPerSubmit", "driverSubmitUsPerFrame", "driverSubmitUsPerCall", "encoderSubmitInclUsPerFrame", "encoderSubmitExclUsPerFrame",
      "awaitsPerFrame", "awaitFastPct", "awaitUsPerFrame", "semWaitsPerFrame", "semWaitUsPerFrame", "semWaitUsPerCall", "fenceAwaits",
      "fenceAwaitUsTotal", "presentUsPerFrame", "acquireUsPerFrame", "blitUsPerFrame", "presentSuboptimal", "presentOutOfDate",
      "swapchainRecreates", "swapchainConfigureMsTotal", "histLabels", "driverSubmitHist", "semWaitHist", "submitsPerFrameHist0to5plus",
      "cmdBuffersPerSubmitHist0to5plus", "swapchain", "submitThread", "presentThread", "swapchainEvents",
   };

   private static final String[] OLD_WINDOW_KEYS = {
      "presents", "submitsPerFrame", "cmdBufsPerSubmit", "drvSubmitUs", "drvSubmitUsPerCall", "submitInclUs", "submitExclUs", "semWaitsPerFrame",
      "semWaitUs", "awaitFastPct", "fenceAwaits", "presentUs", "acquireUs", "subopt", "ood", "recreates", "mode", "images", "submitHist",
   };

   private static long boundary() {
      long s = SEQ.addAndGet(1_000L);
      DriverStats.onFrame(s);
      return s;
   }

   private static long[] snap() {
      long[] a = new long[DriverStats.COUNT];
      DriverStats.snapshot(a);
      return a;
   }

   private static void onPresentWorker(Runnable r) throws InterruptedException {
      Thread t = new Thread(r, "Polydium Present");
      t.start();
      t.join();
   }

   private static long hist(long[] now, long[] from, int base, int buckets) {
      long n = 0L;
      for (int i = 0; i < buckets; i++) n += now[base + i] - from[base + i];
      return n;
   }

   private static ClassNode classNode(String internal, int flags) throws Exception {
      ClassNode c = new ClassNode();
      try (InputStream in = DriverStatsFrameTest.class.getClassLoader().getResourceAsStream(internal + ".class")) {
         assertTrue(in != null, internal + " not on the test classpath");
         new ClassReader(in.readAllBytes()).accept(c, flags);
      }
      return c;
   }

   private static List<AnnotationNode> annotations(List<AnnotationNode> visible, List<AnnotationNode> invisible) {
      List<AnnotationNode> all = new ArrayList<>();
      if (visible != null) all.addAll(visible);
      if (invisible != null) all.addAll(invisible);
      return all;
   }

   private static Object value(AnnotationNode a, String key) {
      if (a.values == null) return null;
      for (int i = 0; i + 1 < a.values.size(); i += 2) {
         if (key.equals(a.values.get(i))) return a.values.get(i + 1);
      }
      return null;
   }

   @Test
   void perFrameDividesByRenderedFramesNotPresents() {
      long s = boundary();
      long[] from = snap();
      // frame 1: three 40 us submits and one vanilla present; frame 2: three submits, presented elsewhere
      for (int i = 0; i < 3; i++) DriverStats.onQueueSubmit(40_000L, 1, 1, 1, 1);
      DriverStats.onPresent(100_000L, false, false);
      DriverStats.onFrame(s + 1);
      for (int i = 0; i < 3; i++) DriverStats.onQueueSubmit(40_000L, 1, 1, 1, 1);
      DriverStats.onFrame(s + 2);
      long[] now = snap();
      assertEquals(2L, DriverStats.d(now, from, DriverStats.FRAMES));
      assertEquals(1L, DriverStats.d(now, from, DriverStats.PRESENTS));
      assertEquals(3.0, DriverStats.perFrame(now, from, DriverStats.QUEUE_SUBMITS), 1e-9, "6 submits over 2 frames, not over 1 present");
      assertEquals(120.0, DriverStats.usPerFrame(now, from, DriverStats.DRIVER_SUBMIT_NS), 1e-9);
      assertEquals(50.0, DriverStats.usPerFrame(now, from, DriverStats.PRESENT_NS), 1e-9);
      assertEquals(2L, now[DriverStats.H_SUBMITS_PER_FRAME + 3] - from[DriverStats.H_SUBMITS_PER_FRAME + 3], "one bucket per frame, taken at onFrame");
      assertEquals(2L, hist(now, from, DriverStats.H_SUBMITS_PER_FRAME, DriverStats.SPF_BUCKETS));
   }

   @Test
   void frameWithoutAnObservedStartIsCountedButNotBucketed() {
      long s = boundary();
      long[] from = snap();
      DriverStats.onQueueSubmit(40_000L, 1, 1, 1, 1);
      // renderFrame calls s+1..s+4 happened while on() was false: the frame closed here is partial
      DriverStats.onFrame(s + 5);
      DriverStats.onQueueSubmit(40_000L, 1, 1, 1, 1);
      DriverStats.onFrame(s + 6);
      long[] now = snap();
      assertEquals(2L, DriverStats.d(now, from, DriverStats.FRAMES));
      assertEquals(1L, hist(now, from, DriverStats.H_SUBMITS_PER_FRAME, DriverStats.SPF_BUCKETS));
      assertEquals(1L, now[DriverStats.H_SUBMITS_PER_FRAME + 1] - from[DriverStats.H_SUBMITS_PER_FRAME + 1]);
   }

   @Test
   void polydiumWorkerCountersMergeIntoSnapshot() throws Exception {
      long s = boundary();
      assertTrue(DriverStats.onRenderThread(), "onFrame's thread is the render thread");
      long[] from = snap();
      long[] plainBefore = DriverStats.T.clone();
      AtomicBoolean workerSawRenderThread = new AtomicBoolean(true);
      // the worker runs the frame's last vkQueueSubmit2 (handed off) and the present
      onPresentWorker(() -> {
         workerSawRenderThread.set(DriverStats.onRenderThread());
         DriverStats.onQueueSubmit(30_000L, 1, 1, 2, 1);
         DriverStats.onPolydiumPresent(300_000L, 0);
      });
      DriverStats.onPolydiumWait(20_000L);
      DriverStats.onFrame(s + 1);
      long[] now = snap();
      assertFalse(workerSawRenderThread.get());
      // the worker never wrote the plain render-thread array...
      assertEquals(plainBefore[DriverStats.QUEUE_SUBMITS], DriverStats.T[DriverStats.QUEUE_SUBMITS]);
      assertEquals(plainBefore[DriverStats.PT_WORKER_PRESENTS], DriverStats.T[DriverStats.PT_WORKER_PRESENTS]);
      assertEquals(plainBefore[DriverStats.PT_WORKER_PRESENT_NS], DriverStats.T[DriverStats.PT_WORKER_PRESENT_NS]);
      assertEquals(plainBefore[DriverStats.DRIVER_SUBMIT_NS], DriverStats.T[DriverStats.DRIVER_SUBMIT_NS]);
      // ...yet every snapshot and total() carries its work
      assertEquals(1L, DriverStats.d(now, from, DriverStats.QUEUE_SUBMITS));
      assertEquals(1L, DriverStats.d(now, from, DriverStats.OFF_THREAD_SUBMITS));
      assertEquals(30_000L, DriverStats.d(now, from, DriverStats.OFF_THREAD_SUBMIT_NS));
      assertEquals(30_000L, DriverStats.d(now, from, DriverStats.DRIVER_SUBMIT_NS));
      assertEquals(1L, DriverStats.d(now, from, DriverStats.PT_WORKER_PRESENTS));
      assertEquals(0L, DriverStats.d(now, from, DriverStats.PT_INLINE_PRESENTS));
      assertEquals(0L, DriverStats.d(now, from, DriverStats.PRESENTS));
      assertEquals(1L, DriverStats.allPresents(now, from));
      assertEquals(now[DriverStats.PT_WORKER_PRESENTS], DriverStats.total(DriverStats.PT_WORKER_PRESENTS));
      assertEquals(300.0, DriverStats.usPerFrame(now, from, DriverStats.PT_WORKER_PRESENT_NS), 1e-9);
      assertEquals(20.0, DriverStats.usPerFrame(now, from, DriverStats.PT_WAIT_NS), 1e-9);
      assertEquals(1L, now[DriverStats.H_PT_PRESENT + DriverStats.histBucket(300_000L)] - from[DriverStats.H_PT_PRESENT + DriverStats.histBucket(300_000L)]);
      assertEquals(1L, now[DriverStats.H_PT_WAIT + DriverStats.histBucket(20_000L)] - from[DriverStats.H_PT_WAIT + DriverStats.histBucket(20_000L)]);
      assertEquals(1L, now[DriverStats.H_SUBMITS_PER_FRAME + 1] - from[DriverStats.H_SUBMITS_PER_FRAME + 1], "the worker's submit counts in its frame");
      assertEquals(DriverStats.PATH_POLYDIUM_WORKER, DriverStats.presentPath(now, from));
      assertEquals("Polydium Present", DriverStats.presentThread);
      assertEquals("Polydium Present", DriverStats.presentWorkerThread);
   }

   @Test
   void polydiumHandoffWaitInsideSubmitIsExcludedFromEncoderSubmitExcl() {
      long s = boundary();
      long[] from = snap();
      DriverStats.onEncoderSubmitBegin();
      DriverStats.onAwait(20_000L, false);
      DriverStats.onPolydiumWait(70_000L);
      long excl = DriverStats.onEncoderSubmitEnd(200_000L);
      DriverStats.onFrame(s + 1);
      long[] now = snap();
      assertEquals(110_000L, excl);
      assertEquals(200.0, DriverStats.usPerFrame(now, from, DriverStats.ENC_SUBMIT_INCL_NS), 1e-9);
      assertEquals(110.0, DriverStats.usPerFrame(now, from, DriverStats.ENC_SUBMIT_EXCL_NS), 1e-9);
      assertEquals(70.0, DriverStats.usPerFrame(now, from, DriverStats.PT_WAIT_IN_SUBMIT_NS), 1e-9);
   }

   @Test
   void vulkanAwaitHeadReturnAvoidCallbackInfoAllocation() throws Exception {
      ClassNode c = classNode("io/github/aeterna/mixin/ProfVulkanEncoderMixin", ClassReader.SKIP_CODE);
      for (MethodNode m : c.methods) {
         if (m.name.equals("aeterna$profWaitStart") || m.name.equals("aeterna$profWaitEnd")) {
            for (Type t : Type.getArgumentTypes(m.desc)) {
               assertFalse(t.getDescriptor().contains("CallbackInfo"), m.name + " must not allocate CallbackInfo");
            }
         }
      }
   }

   @Test
   void inlinePolydiumPresentsAndTheirResultCodes() {
      long s = boundary();
      long[] from = snap();
      DriverStats.onPolydiumPresent(80_000L, KHRSwapchain.VK_SUBOPTIMAL_KHR);
      DriverStats.onFrame(s + 1);
      DriverStats.onPolydiumPresent(80_000L, KHRSwapchain.VK_ERROR_OUT_OF_DATE_KHR);
      DriverStats.onFrame(s + 2);
      long[] now = snap();
      assertEquals(2L, DriverStats.d(now, from, DriverStats.PT_INLINE_PRESENTS));
      assertEquals(0L, DriverStats.d(now, from, DriverStats.PT_WORKER_PRESENTS));
      assertEquals(80.0, DriverStats.usPerFrame(now, from, DriverStats.PT_INLINE_PRESENT_NS), 1e-9);
      assertEquals(DriverStats.PATH_POLYDIUM_INLINE, DriverStats.presentPath(now, from));
      // out of date flags the swapchain suboptimal too, as VulkanGpuSurface does
      assertEquals(2L, DriverStats.d(now, from, DriverStats.PRESENT_SUBOPTIMAL));
      assertEquals(1L, DriverStats.d(now, from, DriverStats.PRESENT_OUT_OF_DATE));
   }

   @Test
   void workerAndRenderThreadSubmitsAreNeverLost() throws Exception {
      boundary();
      long[] from = snap();
      int n = 200_000;
      Thread worker = new Thread(() -> {
         for (int i = 0; i < n; i++) DriverStats.onQueueSubmit(1_000L, 1, 1, 0, 0);
      }, "Polydium Present");
      worker.start();
      for (int i = 0; i < n; i++) DriverStats.onQueueSubmit(1_000L, 1, 1, 0, 0);
      worker.join();
      long[] now = snap();
      assertEquals(2L * n, DriverStats.d(now, from, DriverStats.QUEUE_SUBMITS));
      assertEquals((long)n, DriverStats.d(now, from, DriverStats.OFF_THREAD_SUBMITS));
      assertEquals(2L * n * 1_000L, DriverStats.d(now, from, DriverStats.DRIVER_SUBMIT_NS));
      assertEquals(2L * n, hist(now, from, DriverStats.H_SUBMIT, DriverStats.HIST_BUCKETS));
   }

   @Test
   void presentPathNamesTheHookThatFired() {
      long[] from = new long[DriverStats.COUNT];
      long[] now = new long[DriverStats.COUNT];
      assertEquals(DriverStats.PATH_IDLE, DriverStats.presentPath(now, from));
      now[DriverStats.FRAMES] = 60;
      assertEquals(DriverStats.PATH_NONE, DriverStats.presentPath(now, from), "frames but nothing acquired, blitted or presented");
      now[DriverStats.ACQUIRES] = 60;
      assertEquals(DriverStats.PATH_UNHOOKED, DriverStats.presentPath(now, from), "images acquired but no present hook fired");
      now[DriverStats.PRESENTS] = 60;
      assertEquals(DriverStats.PATH_VANILLA, DriverStats.presentPath(now, from));
      // vanilla only: Polydium's await hook has nothing to see
      assertEquals(DriverStats.HOOK_IDLE, DriverStats.hookState(now, from, DriverStats.PT_WAITS));
      now[DriverStats.PT_WORKER_PRESENTS] = 1;
      assertEquals(DriverStats.PATH_MIXED, DriverStats.presentPath(now, from), "Polydium armed for only some frames");
      now[DriverStats.PRESENTS] = 0;
      assertEquals(DriverStats.PATH_POLYDIUM_WORKER, DriverStats.presentPath(now, from));
      now[DriverStats.PT_INLINE_PRESENTS] = 1;
      assertEquals(DriverStats.PATH_POLYDIUM_WORKER, DriverStats.presentPath(now, from), "FramePath moving frames inline is still the present thread");
      now[DriverStats.PT_WORKER_PRESENTS] = 0;
      assertEquals(DriverStats.PATH_POLYDIUM_INLINE, DriverStats.presentPath(now, from));
   }

   @Test
   void acquireAndBlitReportUnhookedInsteadOfZero() {
      long[] from = new long[DriverStats.COUNT];
      long[] now = new long[DriverStats.COUNT];
      now[DriverStats.FRAMES] = 60;
      now[DriverStats.PT_WORKER_PRESENTS] = 60;
      now[DriverStats.ACQUIRES] = 60;
      now[DriverStats.ACQUIRE_NS] = 60L * 20_000L;
      // the blit hook never fired although 60 frames were presented
      assertEquals(DriverStats.HOOK_HOOKED, DriverStats.hookState(now, from, DriverStats.ACQUIRES));
      assertEquals(DriverStats.HOOK_UNHOOKED, DriverStats.hookState(now, from, DriverStats.BLITS));
      JsonObject w = JsonParser.parseString(DriverStats.windowJson(now, from)).getAsJsonObject();
      assertEquals(20.0, w.get("acquireUs").getAsDouble(), 1e-9);
      assertTrue(w.get("blitUs").isJsonNull());
      assertEquals("unhooked", w.get("blitHook").getAsString());
      assertEquals("hooked", w.get("acquireHook").getAsString());
      JsonObject s = JsonParser.parseString(DriverStats.toJson(now, from)).getAsJsonObject();
      assertTrue(s.get("blitUsPerFrame").isJsonNull());
      assertEquals(20.0, s.get("acquireUsPerFrame").getAsDouble(), 1e-9);
      assertEquals("unhooked", s.get("blitHook").getAsString());
      assertEquals("unhooked", DriverStats.hudUs(now, from, DriverStats.BLIT_NS, DriverStats.BLITS));
      assertEquals("20us", DriverStats.hudUs(now, from, DriverStats.ACQUIRE_NS, DriverStats.ACQUIRES));
      // Polydium presented but its hand-off never drained: the await hook is gone, not "0 us of waiting"
      assertEquals(DriverStats.HOOK_UNHOOKED, DriverStats.hookState(now, from, DriverStats.PT_WAITS));
      assertTrue(w.get("handoffWaitUs").isJsonNull());
      assertEquals("unhooked", w.get("handoffWaitHook").getAsString());
      assertTrue(s.get("handoffWaitUsPerFrame").isJsonNull());
      assertEquals("unhooked", s.get("handoffWaitHook").getAsString());
      assertEquals("unhooked", DriverStats.hudUs(now, from, DriverStats.PT_WAIT_NS, DriverStats.PT_WAITS));
      // nothing presented at all (minimized): idle, and the value stays a number
      long[] idle = new long[DriverStats.COUNT];
      idle[DriverStats.FRAMES] = 60;
      assertEquals(DriverStats.HOOK_IDLE, DriverStats.hookState(idle, from, DriverStats.BLITS));
      assertEquals(0.0, JsonParser.parseString(DriverStats.windowJson(idle, from)).getAsJsonObject().get("blitUs").getAsDouble());
   }

   @Test
   void jsonKeepsOldKeysAndAddsFramesPathAndDefinitions() {
      long[] from = new long[DriverStats.COUNT];
      long[] now = new long[DriverStats.COUNT];
      now[DriverStats.FRAMES] = 100;
      now[DriverStats.QUEUE_SUBMITS] = 300;
      now[DriverStats.OFF_THREAD_SUBMITS] = 100;
      now[DriverStats.OFF_THREAD_SUBMIT_NS] = 100L * 40_000L;
      now[DriverStats.PT_WORKER_PRESENTS] = 100;
      now[DriverStats.PT_WORKER_PRESENT_NS] = 100L * 250_000L;
      now[DriverStats.PT_WAITS] = 400;
      now[DriverStats.PT_WAIT_NS] = 100L * 30_000L;
      now[DriverStats.PT_WAIT_IN_SUBMIT_NS] = 100L * 10_000L;
      now[DriverStats.ACQUIRES] = 100;
      now[DriverStats.BLITS] = 100;

      JsonObject s = JsonParser.parseString(DriverStats.toJson(now, from)).getAsJsonObject();
      for (String k : OLD_SUMMARY_KEYS) assertTrue(s.has(k), "summary lost " + k);
      assertEquals(100L, s.get("frames").getAsLong());
      assertEquals(100L, s.get("presents").getAsLong());
      assertEquals(0L, s.get("presentsVanilla").getAsLong());
      assertEquals("frames", s.get("perFrameBasis").getAsString());
      assertEquals("polydium-present-thread", s.get("presentPath").getAsString());
      assertEquals(3.0, s.get("queueSubmitsPerFrame").getAsDouble(), 1e-9);
      assertEquals(1.0, s.get("offThreadQueueSubmitsPerFrame").getAsDouble(), 1e-9);
      assertEquals(250.0, s.get("polydiumWorkerPresentUsPerFrame").getAsDouble(), 1e-9);
      assertEquals(30.0, s.get("handoffWaitUsPerFrame").getAsDouble(), 1e-9);
      assertEquals(10.0, s.get("handoffWaitInSubmitUsPerFrame").getAsDouble(), 1e-9);
      assertEquals(4.0, s.get("handoffWaitsPerFrame").getAsDouble(), 1e-9);
      assertEquals(40.0, s.get("offThreadDriverSubmitUsPerFrame").getAsDouble(), 1e-9);
      assertEquals("hooked", s.get("acquireHook").getAsString());
      assertEquals("hooked", s.get("handoffWaitHook").getAsString());
      String defs = s.get("definitions").getAsString();
      assertTrue(defs.contains("153aca86") && defs.contains("encoderSubmitExcl") && defs.contains("frames-in-flight"), defs);
      assertTrue(s.has("presentWorkerThread") && s.has("polydiumPresentHist") && s.has("handoffWaitHist"));

      JsonObject w = JsonParser.parseString(DriverStats.windowJson(now, from)).getAsJsonObject();
      for (String k : OLD_WINDOW_KEYS) assertTrue(w.has(k), "window lost " + k);
      assertEquals(100L, w.get("frames").getAsLong());
      assertEquals(100L, w.get("presents").getAsLong());
      assertEquals("polydium-present-thread", w.get("presentPath").getAsString());
      assertEquals(250.0, w.get("ptWorkerPresentUs").getAsDouble(), 1e-9);
      assertEquals(40.0, w.get("offThreadDrvSubmitUs").getAsDouble(), 1e-9);
      assertEquals("hooked", w.get("handoffWaitHook").getAsString());
      assertEquals(30.0, w.get("handoffWaitUs").getAsDouble(), 1e-9);
      assertEquals(3.0, w.get("submitsPerFrame").getAsDouble(), 1e-9);
   }

   // Descriptors from Polydium 1.4.37's PresentThread (javap): public static int queuePresent(VkQueue, long, long, int), public static void await().
   private static final Set<String> POLYDIUM_TARGETS = Set.of("queuePresent(Lorg/lwjgl/vulkan/VkQueue;JJI)I", "await()V");
   private static final Set<String> INJECTORS = Set.of(
      "Lorg/spongepowered/asm/mixin/injection/Inject;", "Lorg/spongepowered/asm/mixin/injection/ModifyVariable;",
      "Lcom/llamalad7/mixinextras/injector/ModifyReturnValue;");

   @Test
   void polydiumMixinIsOptionalExactAndAllocationFree() throws Exception {
      ClassNode c = classNode("io/github/aeterna/mixin/ProfPolydiumPresentThreadMixin", ClassReader.SKIP_CODE);
      List<AnnotationNode> classAnns = annotations(c.visibleAnnotations, c.invisibleAnnotations);
      assertTrue(classAnns.stream().anyMatch(a -> a.desc.equals("Lorg/spongepowered/asm/mixin/Pseudo;")), "must be @Pseudo: Polydium is optional");
      AnnotationNode mixin = classAnns.stream().filter(a -> a.desc.equals("Lorg/spongepowered/asm/mixin/Mixin;")).findFirst().orElseThrow();
      assertEquals(List.of("org.polyfrost.polydium.client.perf.PresentThread"), value(mixin, "targets"));
      assertEquals(Boolean.FALSE, value(mixin, "remap"));
      int handlers = 0;
      Set<String> hooked = new java.util.HashSet<>();
      for (MethodNode m : c.methods) {
         for (AnnotationNode a : annotations(m.visibleAnnotations, m.invisibleAnnotations)) {
            if (!INJECTORS.contains(a.desc)) continue;
            handlers++;
            assertEquals(0, value(a, "require"), m.name + " must not fail the game when Polydium changes");
            assertEquals(Boolean.FALSE, value(a, "remap"), m.name);
            @SuppressWarnings("unchecked") List<String> methods = (List<String>)value(a, "method");
            for (String target : methods) {
               assertTrue(POLYDIUM_TARGETS.contains(target), m.name + " targets " + target);
               hooked.add(target);
            }
            assertTrue((m.access & Opcodes.ACC_STATIC) != 0, m.name + ": PresentThread's methods are static");
            for (Type t : Type.getArgumentTypes(m.desc)) {
               String d = t.getDescriptor();
               assertFalse(d.equals("Lorg/spongepowered/asm/mixin/injection/callback/CallbackInfoReturnable;")
                  || d.equals("Lcom/llamalad7/mixinextras/injector/wrapoperation/Operation;"), m.name + " allocates per present / drain: " + d);
            }
         }
      }
      assertEquals(4, handlers, "queuePresent HEAD + RETURN, await HEAD + RETURN");
      assertEquals(POLYDIUM_TARGETS, hooked);
   }

   @Test
   void polydiumMixinIsGatedOnPolydiumAndRegistered() throws Exception {
      ClassNode plugin = classNode("io/github/aeterna/mixin/AeternaMixinPlugin", 0);
      List<Object> ldc = new ArrayList<>();
      for (MethodNode m : plugin.methods) {
         for (AbstractInsnNode n : m.instructions.toArray()) {
            if (n instanceof LdcInsnNode l) ldc.add(l.cst);
         }
      }
      assertTrue(ldc.contains("io.github.aeterna.mixin.ProfPolydiumPresentThreadMixin"));
      assertTrue(ldc.contains("org/polyfrost/polydium/client/perf/PresentThread.class"));
      assertTrue(ldc.contains("polydium"));
      String json;
      try (InputStream in = DriverStatsFrameTest.class.getClassLoader().getResourceAsStream("aeterna.mixins.json")) {
         json = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
      }
      assertTrue(json.contains("\"ProfPolydiumPresentThreadMixin\""));
   }

   @Test
   void renderFrameHeadClosesTheDriverFrameBeforeTheProfilerFrame() throws Exception {
      ClassNode c = classNode("io/github/aeterna/mixin/MinecraftLatencyMixin", 0);
      MethodNode head = c.methods.stream().filter(m -> m.name.equals("aeterna$syncWindowFocusState")).findFirst().orElseThrow();
      int onFrame = -1;
      int profiler = -1;
      int i = 0;
      for (AbstractInsnNode n : head.instructions.toArray()) {
         if (n instanceof MethodInsnNode mi) {
            if (mi.owner.equals("io/github/aeterna/prof/DriverStats") && mi.name.equals("onFrame") && mi.desc.equals("()V")) onFrame = i;
            if (mi.owner.equals("io/github/aeterna/prof/AeternaProfiler") && mi.name.equals("onFrameStart")) profiler = i;
         }
         i++;
      }
      assertTrue(onFrame >= 0, "renderFrame HEAD must count the frame");
      assertTrue(profiler > onFrame, "a profiler window flushed in onFrameStart must already hold the frame it closes");
   }
}
