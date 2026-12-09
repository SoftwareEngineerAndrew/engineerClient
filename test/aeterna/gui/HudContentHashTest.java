package io.github.aeterna.gui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.gui.render.TextureSetup;
import net.minecraft.client.renderer.state.gui.GuiElementRenderState;
import net.minecraft.client.renderer.state.gui.pip.PictureInPictureRenderState;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

// Retained HUD content hash, composite runs, attached-element key terms, depthless targets and freeing on persistent
// bypass: every mixin target against the real 26.3 bytecode plus the pure decisions behind them.
final class HudContentHashTest {
   private static ClassNode node(String internalName) throws Exception {
      try (InputStream in = HudContentHashTest.class.getClassLoader().getResourceAsStream(internalName + ".class")) {
         assertNotNull(in, internalName + " not on the test classpath");
         ClassNode n = new ClassNode();
         new ClassReader(in.readAllBytes()).accept(n, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
         return n;
      }
   }

   private static String src(String path) throws Exception {
      return Files.readString(Path.of(path)).replace("\r\n", "\n");
   }

   private static MethodNode method(ClassNode c, String name, String desc) {
      for (MethodNode m : c.methods) {
         if (m.name.equals(name) && (desc == null || m.desc.equals(desc))) {
            return m;
         }
      }
      throw new AssertionError(c.name + "." + name + desc + " missing in 26.3 bytecode");
   }

   private static int calls(MethodNode m, String owner, String name, String desc) {
      int n = 0;
      for (AbstractInsnNode insn : m.instructions) {
         if (insn instanceof MethodInsnNode call && call.owner.equals(owner) && call.name.equals(name) && (desc == null || call.desc.equals(desc))) {
            n++;
         }
      }
      return n;
   }

   private static void field(ClassNode c, String name, String desc) {
      assertTrue(c.fields.stream().anyMatch(f -> f.name.equals(name) && f.desc.equals(desc)), c.name + "." + name + " " + desc + " missing");
   }

   // ---- mixin targets ----

   @Test
   void guiRenderStateHooksMatch26_3Bytecode() throws Exception {
      String state = "net/minecraft/client/renderer/state/gui/GuiRenderState";
      ClassNode gs = node(state);
      String find = "(Lnet/minecraft/client/renderer/state/gui/ScreenArea;)Z";
      method(gs, "findAppropriateNode", find);
      // every element add funnels through findAppropriateNode exactly once (the single accepted-element hook)
      for (String[] add : new String[][] {
         {"addItem", "(Lnet/minecraft/client/renderer/state/gui/GuiItemRenderState;)V"},
         {"addText", "(Lnet/minecraft/client/renderer/state/gui/GuiTextRenderState;)V"},
         {"addGuiElement", "(Lnet/minecraft/client/renderer/state/gui/GuiElementRenderState;)V"},
         {"addPicturesInPictureState", "(Lnet/minecraft/client/renderer/state/gui/pip/PictureInPictureRenderState;)V"}
      }) {
         assertEquals(1, calls(method(gs, add[0], add[1]), state, "findAppropriateNode", find), add[0]);
      }
      method(gs, "addBlitToCurrentLayer", "(Lnet/minecraft/client/renderer/state/gui/BlitRenderState;)V");
      method(gs, "addGlyphToCurrentLayer", "(Lnet/minecraft/client/renderer/state/gui/GuiElementRenderState;)V");
      field(gs, "strata", "Ljava/util/List;");
      field(gs, "firstStratumAfterBlur", "I");
      // reset: exactly one Integer.MAX_VALUE constant (the zero-alloc @ModifyConstant reset hook)
      int maxConsts = 0;
      for (AbstractInsnNode insn : method(gs, "reset", "()V").instructions) {
         if (insn instanceof LdcInsnNode ldc && Integer.valueOf(Integer.MAX_VALUE).equals(ldc.cst)) {
            maxConsts++;
         }
      }
      assertEquals(1, maxConsts);

      ClassNode text = node("net/minecraft/client/renderer/state/gui/GuiTextRenderState");
      field(text, "font", "Lnet/minecraft/client/gui/Font;");
      field(text, "text", "Lnet/minecraft/util/FormattedCharSequence;");
      for (String f : new String[] {"x", "y", "color", "backgroundColor"}) {
         field(text, f, "I");
      }
      field(text, "dropShadow", "Z");
      field(text, "includeEmpty", "Z");
   }

   @Test
   void textureWritePathsExistOnTheFrontendEncoder() throws Exception {
      ClassNode enc = node("com/mojang/renderpearl/frontend/FrontendCommandEncoder");
      String tex = "Lcom/mojang/renderpearl/api/textures/GpuTexture;";
      method(enc, "createRenderPass", "(Lcom/mojang/renderpearl/api/commands/RenderPassDescriptor;)Lcom/mojang/renderpearl/api/commands/RenderPass;");
      method(enc, "clearColorTexture", "(" + tex + "Lorg/joml/Vector4fc;)V");
      method(enc, "clearColorAndDepthTextures", "(" + tex + "Lorg/joml/Vector4fc;" + tex + "D)V");
      method(enc, "clearColorAndDepthTextures", "(" + tex + "Lorg/joml/Vector4fc;" + tex + "DIIIII)V");
      method(enc, "writeToTexture", "(" + tex + "Lcom/mojang/blaze3d/platform/NativeImage;)V");
      method(enc, "writeToTexture", "(" + tex + "Lcom/mojang/blaze3d/platform/NativeImage;IIII)V");
      method(enc, "writeToTexture", "(" + tex + "Ljava/nio/ByteBuffer;IIIIII)V");
      method(enc, "copyBufferToTexture", "(Lcom/mojang/renderpearl/api/buffers/GpuBufferSlice;IIII" + tex + "IIIIII)V");
      method(enc, "copyTextureToTexture", "(" + tex + tex + "IIIIIII)V");
      // the 3 convenience overloads build a descriptor and delegate to the hooked one
      int delegating = 0;
      for (MethodNode m : enc.methods) {
         if (m.name.equals("createRenderPass") && !m.desc.startsWith("(Lcom/mojang/renderpearl/api/commands/RenderPassDescriptor;")) {
            delegating += calls(m, "com/mojang/renderpearl/frontend/FrontendCommandEncoder", "createRenderPass", null) > 0 ? 1 : 0;
         }
      }
      assertEquals(3, delegating);
      for (String impl : new String[] {"com/mojang/renderpearl/backend/vulkan/VulkanGpuTexture", "com/mojang/renderpearl/backend/opengl/GlTexture"}) {
         assertEquals("com/mojang/renderpearl/backend/common/BaseGpuTexture", node(impl).superName, impl + " must extend BaseGpuTexture (version field)");
      }
   }

   @Test
   void depthlessTargetsAreSafeForEveryGuiPipeline() throws Exception {
      // GuiRenderer only touches the target's depth when hasDepth() (draw range) or in the blur branch (tracked per capture)
      ClassNode gr = node("net/minecraft/client/gui/render/GuiRenderer");
      MethodNode range = method(gr, "executeDrawRange", null);
      assertEquals(1, calls(range, "com/mojang/blaze3d/pipeline/RenderTarget", "hasDepth", "()Z"));
      MethodNode draw = method(gr, "draw", "()V");
      assertEquals(1, calls(draw, "com/mojang/renderpearl/api/commands/CommandEncoder", "clearDepthTexture", null), "depth cleared only before the blur range");
      assertEquals(1, calls(draw, "net/minecraft/client/renderer/GameRenderer", "processBlurEffect", "()V"));
      // RenderTarget accepts a null depth format (skips the depth texture)
      ClassNode rt = node("com/mojang/blaze3d/pipeline/RenderTarget");
      boolean nullChecked = false;
      for (AbstractInsnNode insn : method(rt, "createBuffers", "(II)V").instructions) {
         if (insn instanceof FieldInsnNode f && f.name.equals("depthFormat") && insn.getNext() != null && insn.getNext().getOpcode() == Opcodes.IFNULL) {
            nullChecked = true;
         }
      }
      assertTrue(nullChecked, "RenderTarget.createBuffers must skip depth for a null depth format");

      // every GUI pipeline vanilla has (text/glyph pipelines included) has no depth-stencil state
      Class<?> pipelines = Class.forName("net.minecraft.client.renderer.RenderPipelines");
      int checked = 0;
      for (Field f : pipelines.getFields()) {
         if (Modifier.isStatic(f.getModifiers()) && f.getType() == RenderPipeline.class && f.getName().startsWith("GUI")) {
            RenderPipeline p = (RenderPipeline)f.get(null);
            assertFalse(p.wantsDepthTexture(), f.getName() + " has a depth state: retained HUD targets would need depth");
            checked++;
         }
      }
      assertTrue(checked >= 9, "GUI pipelines found: " + checked);
      // glyphs added at flush time (after the capture is hashed) only use GUI text pipelines
      ClassNode glyphs = node("net/minecraft/client/gui/font/GlyphRenderTypes");
      for (MethodNode m : glyphs.methods) {
         for (AbstractInsnNode insn : m.instructions) {
            if (insn instanceof FieldInsnNode f && f.owner.equals("net/minecraft/client/renderer/RenderPipelines")) {
               assertTrue(f.name.startsWith("GUI"), "glyph pipeline " + f.name);
            }
         }
      }
      String cache = src("src/aeterna/gui/RetainedHudCache.java");
      assertTrue(cache.contains("depth ? GpuFormat.D32_FLOAT : null"));
      assertTrue(cache.contains("boolean depth = wantsDepth || layer.targetHasDepth && target != null;"), "depth kept once allocated (no thrash)");
      assertTrue(cache.contains(".clearColorTexture(target.getColorTexture(), CLEAR_ZERO)"));
   }

   @Test
   void hudHooksAllocateNoCallbackInfo() throws Exception {
      for (String mixin : new String[] {
         "io/github/aeterna/mixin/GuiRenderStateFlagMixin", "io/github/aeterna/mixin/TextureContentVersionMixin"
      }) {
         ClassNode c = node(mixin);
         for (MethodNode m : c.methods) {
            assertFalse(m.desc.contains("CallbackInfo"), mixin + "." + m.name + " takes a CallbackInfo (allocates per call)");
            assertFalse(m.desc.contains("Operation;"), mixin + "." + m.name + " is a WrapOperation (allocates per call)");
         }
      }
   }

   // ---- capture content decisions ----

   @Test
   void unchangedCapturesSkipTheFlushIncludingEmptyToEmpty() {
      // unchanged non-volatile content on a live target: skip
      assertTrue(RetainedHudCache.captureUnchanged(true, true, true, true, true, false, true, 42L, 42L, true));
      // empty -> empty: skip (no composite either)
      assertTrue(RetainedHudCache.captureUnchanged(true, true, false, false, false, false, false, 0L, 0L, true));
      // drawn -> empty, empty -> drawn: changed
      assertFalse(RetainedHudCache.captureUnchanged(true, true, true, true, false, false, true, 42L, 42L, true));
      assertFalse(RetainedHudCache.captureUnchanged(true, true, false, false, true, false, false, 0L, 42L, true));
      // different content, volatile content, invalid previous hash, dead target, depth layout change, first build, A/B off
      assertFalse(RetainedHudCache.captureUnchanged(true, true, true, true, true, false, true, 42L, 43L, true));
      assertFalse(RetainedHudCache.captureUnchanged(true, true, true, true, true, true, true, 42L, 42L, true));
      assertFalse(RetainedHudCache.captureUnchanged(true, true, true, true, true, false, false, 42L, 42L, true));
      assertFalse(RetainedHudCache.captureUnchanged(true, true, true, false, true, false, true, 42L, 42L, true));
      assertFalse(RetainedHudCache.captureUnchanged(true, true, true, true, true, false, true, 42L, 42L, false));
      assertFalse(RetainedHudCache.captureUnchanged(true, false, true, true, true, false, true, 42L, 42L, true));
      assertFalse(RetainedHudCache.captureUnchanged(false, true, true, true, true, false, true, 42L, 42L, true));
      assertFalse(RetainedHudCache.captureUnchanged(false, true, false, false, false, false, false, 0L, 0L, true));
   }

   @Test
   void unchangedCaptureNeverRebuildsTheComposite() throws Exception {
      // the composite is rebuilt only when a member's content version moved since it was built (an UNCHANGED capture keeps
      // the version) or its membership changed; versions survive overlay frames and failed captures
      String cache = src("src/aeterna/gui/RetainedHudCache.java");
      assertTrue(cache.contains("if (mask != 0 && compositeStale(mask)) {"));
      assertTrue(cache.contains("SCHEDULE_ORDER[i].version != COMPOSITE_VERSIONS[i]"));
      int unchanged = cache.indexOf("HudWaveStats.contentHash, layer.hasContent, layer.hasDrawnContent,");
      int bump = cache.indexOf("layer.version++;\n      if (!submitted) {");
      assertTrue(unchanged > 0 && bump > unchanged, "an unchanged capture returns before the version bump");
      assertFalse(cache.contains("anyRebuilt"), "old 'any successful capture rebuilds the composite' flag is gone");
   }

   @Test
   void compositeRunsKeepHighChurnLayersOutAndPreserveZOrder() {
      int all = 0b111111;
      assertEquals(all, RetainedHudCache.planCompositeRun(all, 0, 6), "nothing busy: everything composited (old behaviour)");
      assertEquals(0b001111, RetainedHudCache.planCompositeRun(all, 0b010000, 6), "busy Engineer fast layer splits off; z-order run below it");
      assertEquals(0b111100, RetainedHudCache.planCompositeRun(all, 0b000010, 6), "busy third-party layer: run above it wins (4 > 1)");
      assertEquals(0, RetainedHudCache.planCompositeRun(0b110001, 0b010000, 6), "no run with >= 3 drawn layers: all direct");
      assertEquals(0, RetainedHudCache.planCompositeRun(0b000011, 0, 6), "<= 2 drawn layers: direct blits (original rule)");
      assertEquals(0, RetainedHudCache.planCompositeRun(0b101001, 0b000100, 6), "split leaves runs of 1 and 2 drawn layers");
      assertEquals(0b111000, RetainedHudCache.planCompositeRun(0b111011, 0b000100, 6), "excluded slot splits the run; larger side wins");
      // composite only ever covers consecutive non-excluded layers
      for (int drawn = 0; drawn < 64; drawn++) {
         for (int ex = 0; ex < 64; ex++) {
            int m = RetainedHudCache.planCompositeRun(drawn, ex, 6);
            assertEquals(0, m & ex, "excluded layer inside the composite");
            assertEquals(m, m & drawn);
            if (m != 0) {
               int lo = Integer.numberOfTrailingZeros(m);
               int hi = 31 - Integer.numberOfLeadingZeros(m);
               for (int i = lo; i <= hi; i++) {
                  assertEquals(0, ex & (1 << i), "composite run crosses an excluded layer");
               }
               assertTrue(Integer.bitCount(m) > 2);
            }
         }
      }
   }

   @Test
   void persistentBypassesFreeTargetsShortOnesKeepThem() {
      assertTrue(RetainedHudCache.isPersistentBypass(RetainedHudCache.BYPASS_ENGINE_OFF));
      assertTrue(RetainedHudCache.isPersistentBypass(RetainedHudCache.BYPASS_HUD_CACHING_OFF));
      assertTrue(RetainedHudCache.isPersistentBypass(RetainedHudCache.BYPASS_GNETUM));
      for (int r : new int[] {
         RetainedHudCache.BYPASS_NONE, RetainedHudCache.BYPASS_STATE_VERIFIER, RetainedHudCache.BYPASS_NO_WORLD, RetainedHudCache.BYPASS_HUD_HIDDEN,
         RetainedHudCache.BYPASS_LOADING_SCREEN, RetainedHudCache.BYPASS_HUD_EDITOR
      }) {
         assertFalse(RetainedHudCache.isPersistentBypass(r), RetainedHudCache.BYPASS_NAMES[r]);
      }
      assertEquals(9, RetainedHudCache.BYPASS_NAMES.length);
      assertEquals(3, io.github.aeterna.Tunables.DEF_HUD_COMPOSITE_CHURN_LIMIT, "guessed default, surfaced in Tuning");
   }

   // ---- content hasher ----

   private record Rect(RenderPipeline pipeline, TextureSetup textureSetup, int x0, int y0, int x1, int y1, int color) implements GuiElementRenderState {
      @Override
      public void buildVertices(VertexConsumer consumer) {
      }

      @Override
      public ScreenRectangle scissorArea() {
         return null;
      }

      @Override
      public ScreenRectangle bounds() {
         return new ScreenRectangle(this.x0, this.y0, this.x1 - this.x0, this.y1 - this.y0);
      }
   }

   // identity-hashed element (no hashCode override): may be a reused instance mutated in place
   private static final class Mutable implements GuiElementRenderState {
      int color;

      @Override
      public void buildVertices(VertexConsumer consumer) {
      }

      @Override
      public RenderPipeline pipeline() {
         return null;
      }

      @Override
      public TextureSetup textureSetup() {
         return null;
      }

      @Override
      public ScreenRectangle scissorArea() {
         return null;
      }

      @Override
      public ScreenRectangle bounds() {
         return new ScreenRectangle(0, 0, 1, 1);
      }
   }

   private static long hashOf(GuiContentHasher h, Object... elementsAndStrata) {
      h.begin();
      for (int i = 0; i < elementsAndStrata.length; i += 2) {
         h.add((net.minecraft.client.renderer.state.gui.ScreenArea)elementsAndStrata[i], (Integer)elementsAndStrata[i + 1]);
      }
      return h.hash();
   }

   @Test
   void contentHashIsStableForEqualContentAndSensitiveToOrderStrataAndValues() {
      GuiContentHasher h = new GuiContentHasher();
      TextureSetup none = TextureSetup.noTexture();
      Rect a = new Rect(null, none, 0, 0, 10, 10, 0xFFFFFFFF);
      Rect b = new Rect(null, none, 5, 5, 20, 20, 0xFF00FF00);
      long ab = hashOf(h, a, 1, b, 1);
      assertFalse(h.isVolatile());
      assertEquals(2, h.elements());
      assertEquals(ab, hashOf(h, new Rect(null, none, 0, 0, 10, 10, 0xFFFFFFFF), 1, new Rect(null, none, 5, 5, 20, 20, 0xFF00FF00), 1),
         "fresh but equal records hash equal");
      assertNotEquals(ab, hashOf(h, b, 1, a, 1), "draw order");
      assertNotEquals(ab, hashOf(h, a, 1, b, 2), "stratum");
      assertNotEquals(ab, hashOf(h, a, 1, new Rect(null, none, 5, 5, 20, 20, 0xFF00FF01), 1), "colour");
      assertNotEquals(ab, hashOf(h, a, 1), "element count");
      long empty = hashOf(h);
      assertEquals(empty, hashOf(h), "empty -> empty hashes equal");
   }

   @Test
   void identityHashedPictureInPictureAndUnversionedTexturesAreVolatile() {
      GuiContentHasher h = new GuiContentHasher();
      long before = GuiContentHasher.VOL_ELEMENTS[GuiContentHasher.VOL_IDENTITY_HASH];
      hashOf(h, new Mutable(), 1);
      assertTrue(h.isVolatile());
      assertEquals(before + 1, GuiContentHasher.VOL_ELEMENTS[GuiContentHasher.VOL_IDENTITY_HASH]);

      PictureInPictureRenderState pip = (PictureInPictureRenderState)Proxy.newProxyInstance(
         PictureInPictureRenderState.class.getClassLoader(), new Class<?>[] {PictureInPictureRenderState.class}, (p, m, args) -> switch (m.getName()) {
            case "hashCode" -> 7;
            case "x0", "x1", "y0", "y1" -> 0;
            case "scale" -> 1.0F;
            default -> null;
         });
      hashOf(h, pip, 1);
      assertTrue(h.isVolatile(), "PiP renders from mutable entity/model state at flush time");

      GpuTextureView plain = view((GpuTexture)Proxy.newProxyInstance(GpuTexture.class.getClassLoader(), new Class<?>[] {GpuTexture.class}, (p, m, a) -> null));
      hashOf(h, new Rect(null, TextureSetup.singleTexture(plain, null), 0, 0, 1, 1, 0), 1);
      assertTrue(h.isVolatile(), "texture without a content version");
   }

   private static GpuTextureView view(GpuTexture texture) {
      return (GpuTextureView)Proxy.newProxyInstance(GpuTextureView.class.getClassLoader(), new Class<?>[] {GpuTextureView.class}, (p, m, a) -> switch (m.getName()) {
         case "texture" -> texture;
         case "hashCode" -> System.identityHashCode(p);
         case "equals" -> p == a[0];
         default -> null;
      });
   }

   @Test
   void inPlaceTextureWritesChangeTheHash() {
      AtomicInteger version = new AtomicInteger();
      GpuTexture texture = (GpuTexture)Proxy.newProxyInstance(
         GpuTexture.class.getClassLoader(), new Class<?>[] {GpuTexture.class, GpuTextureContentVersion.class}, (p, m, a) -> switch (m.getName()) {
            case "aeterna$contentVersion" -> version.get();
            case "aeterna$bumpContentVersion" -> {
               version.incrementAndGet();
               yield null;
            }
            case "hashCode" -> System.identityHashCode(p);
            default -> null;
         });
      TextureSetup setup = TextureSetup.singleTexture(view(texture), null);
      GuiContentHasher h = new GuiContentHasher();
      long first = hashOf(h, new Rect(null, setup, 0, 0, 16, 16, -1), 1);
      assertFalse(h.isVolatile());
      assertEquals(first, hashOf(h, new Rect(null, setup, 0, 0, 16, 16, -1), 1), "same pixels");
      ((GpuTextureContentVersion)texture).aeterna$bumpContentVersion();
      assertNotEquals(first, hashOf(h, new Rect(null, setup, 0, 0, 16, 16, -1), 1), "minimap-style in-place upload must recapture");
   }

   // ---- third-party elements on roots inside the hotbar / static captures ----

   @Test
   void attachmentsOnNonSleepRootsAreProbedAndKeyTheirLayer() throws Exception {
      AtomicInteger calls = new AtomicInteger();
      net.minecraft.resources.Identifier id = net.minecraft.resources.Identifier.fromNamespaceAndPath("hudcontenttest", "bossbar_probe");
      net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry.attachElementAfter(
         net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements.BOSS_BAR, id, (g, dt) -> calls.incrementAndGet());
      HudRegistryScan.refresh();
      assertTrue(HudRegistryScan.attachedSum(HudRegistryScan.HOTBAR_LAYER_ROOTS) >= 1, "boss bar is drawn by the hotbar capture");
      int ran = HudRegistryScan.extractAttachedProbe(HudRegistryScan.HOTBAR_LAYER_ROOTS, null, null);
      assertTrue(ran >= 1);
      assertTrue(calls.get() >= 1, "probe runs the attached element (the vanilla boss bar itself is never run by the probe)");

      assertEquals(0L, RetainedHudCache.probeAttachedTerm(new int[] {HudRegistryScan.DEMO_TIMER}, null, null, 5), "nothing attached: no probe");

      String cache = src("src/aeterna/gui/RetainedHudCache.java");
      assertTrue(cache.contains("hotbarAttachedTerm = probeAttachedTerm(HudRegistryScan.HOTBAR_LAYER_ROOTS"));
      assertTrue(cache.contains("staticAttachedTerm = probeAttachedTerm(HudRegistryScan.STATIC_LAYER_ROOTS"));
      // every root whose vanilla element is drawn by the static capture is in STATIC_LAYER_ROOTS
      String mixin = src("src/aeterna/mixin/HudRetainedCacheMixin.java");
      String[] wraps = mixin.split("@WrapOperation");
      for (int i = 1; i < wraps.length; i++) {
         String w = wraps[i];
         if (!w.contains("capturingLayer() == RetainedHudCache.LAYER_STATIC_PACKETS") && !w.contains("capturingLayer() == RetainedHudCache.LAYER_HOTBAR_BARS") || w.contains("extractTitle(")) {
            continue;
         }
         int at = w.indexOf("HudRegistryScan.extractAttachedOnly(HudRegistryScan.");
         assertTrue(at >= 0, w.substring(0, 160));
         String rootName = w.substring(at + "HudRegistryScan.extractAttachedOnly(HudRegistryScan.".length()).split(",")[0];
         Object v = HudRegistryScan.class.getField(rootName).get(null);
         int[] wanted = v instanceof int[] group ? group : new int[] {(Integer)v};
         int[] roots = w.contains("LAYER_HOTBAR_BARS") ? HudRegistryScan.HOTBAR_LAYER_ROOTS : HudRegistryScan.STATIC_LAYER_ROOTS;
         for (int root : wanted) {
            assertTrue(java.util.Arrays.stream(roots).anyMatch(r -> r == root), rootName + " missing from its layer's probe roots");
         }
      }
      assertTrue(java.util.Arrays.stream(HudRegistryScan.STATIC_LAYER_ROOTS).anyMatch(r -> r == HudRegistryScan.TITLE_AND_SUBTITLE));
   }

   @Test
   void actionBarHidingIsRoutedNotReplaced() throws Exception {
      String vis = src("src/render/Visibility.kt");
      assertFalse(vis.contains("HudElementRegistry.replaceElement("), "AGENTS.md hide routing: no replaceElement wrappers");
      String mixin = src("src/aeterna/mixin/HudRetainedCacheMixin.java");
      int at = mixin.indexOf("aeterna$staticOverlayMessage");
      assertTrue(at > 0);
      String body = mixin.substring(at, mixin.indexOf("@WrapOperation", at));
      assertTrue(body.contains("Visibility.hidesActionBar()") && body.contains("HudRegistryScan.extractAttachedOnly(HudRegistryScan.OVERLAY_MESSAGE"));
      String cache = src("src/aeterna/gui/HudKeys.java");
      assertTrue(cache.contains("boolean hideActionBar = Visibility.hidesActionBar();"), "static layer key term");
   }
}
