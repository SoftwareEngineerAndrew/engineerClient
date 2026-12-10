package io.github.aeterna.gui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import net.minecraft.network.chat.Component;
import net.minecraft.world.phys.AABB;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

// GUI wave (G-*): atlas batch hook targets + Polydium contract, cell-fit proof, tooltip contributor keys, screen release,
// §k default, item-model-input targets, non-destructive tooltip hooks.
final class GuiWaveTest {
   private static ClassNode node(String internalName) throws Exception {
      try (InputStream in = GuiWaveTest.class.getClassLoader().getResourceAsStream(internalName + ".class")) {
         assertNotNull(in, internalName + " not on the test classpath");
         return read(in.readAllBytes());
      }
   }

   private static ClassNode read(byte[] bytes) {
      ClassNode n = new ClassNode();
      new ClassReader(bytes).accept(n, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
      return n;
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
         if (insn instanceof MethodInsnNode call && call.owner.equals(owner) && call.name.equals(name) && call.desc.equals(desc)) {
            n++;
         }
      }
      return n;
   }

   private static final String ISRS = "net/minecraft/client/renderer/item/ItemStackRenderState";

   // G-V1: every call the batch hooks inside drawToSlot exists exactly once, and vanilla null-checks both try-with-resources
   // resources (the deferred path returns null for them)
   @Test
   void atlasBatchHookTargetsExistOnceInDrawToSlot() throws Exception {
      ClassNode atlas = node("net/minecraft/client/gui/render/GuiItemAtlas");
      MethodNode draw = method(atlas, "drawToSlot", "(IIZL" + ISRS + ";)V");
      assertEquals(1, calls(draw, ISRS, "usesBlockLight", "()Z"));
      assertEquals(1, calls(draw, ISRS, "submit", "(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;III)V"));
      assertEquals(1, calls(draw, "net/minecraft/client/renderer/feature/FeatureRenderDispatcher", "prepareFrame",
         "(Lnet/minecraft/client/renderer/SubmitNodeStorage;)Lnet/minecraft/client/renderer/feature/FeatureRenderDispatcher$PreparedFrame;"));
      assertEquals(1, calls(draw, "com/mojang/renderpearl/api/commands/CommandEncoder", "createRenderPass",
         "(Ljava/util/function/Supplier;Lcom/mojang/renderpearl/api/textures/GpuTextureView;Ljava/util/Optional;Lcom/mojang/renderpearl/api/textures/GpuTextureView;Ljava/util/OptionalDouble;)Lcom/mojang/renderpearl/api/commands/RenderPass;"));
      assertEquals(1, calls(draw, "com/mojang/blaze3d/systems/RenderSystem", "bindDefaultUniforms", "(Lcom/mojang/renderpearl/api/commands/RenderPass;)V"));
      assertEquals(1, calls(draw, "net/minecraft/client/renderer/feature/FeatureRenderDispatcher", "renderAllFeatures",
         "(Lcom/mojang/renderpearl/api/commands/RenderPass;Lnet/minecraft/client/renderer/feature/FeatureRenderDispatcher$PreparedFrame;)V"));
      // the per-cell scissor the batch must prove redundant (G-B1)
      assertEquals(1, calls(draw, "com/mojang/blaze3d/systems/RenderSystem", "enableScissorForRenderTypeDraws", "(IIII)V"));
      int ifnull = 0;
      for (AbstractInsnNode insn : draw.instructions) {
         if (insn instanceof JumpInsnNode j && j.getOpcode() == Opcodes.IFNULL) {
            ifnull++;
         }
      }
      assertTrue(ifnull >= 4, "try-with-resources null-checks both resources on the normal and exceptional paths: " + ifnull);
      // submit comes before prepareFrame: the deferred submit is taken before the skipped prepare
      int submitAt = -1;
      int prepareAt = -1;
      int i = 0;
      for (AbstractInsnNode insn : draw.instructions) {
         if (insn instanceof MethodInsnNode call) {
            if (call.name.equals("submit") && call.owner.equals(ISRS)) {
               submitAt = i;
            } else if (call.name.equals("prepareFrame")) {
               prepareAt = i;
            }
         }
         i++;
      }
      assertTrue(submitAt >= 0 && submitAt < prepareAt);

      ClassNode layer = node(ISRS + "$LayerRenderState");
      assertTrue(layer.fields.stream().anyMatch(f -> f.name.equals("extents") && f.desc.equals("Ljava/util/function/Supplier;")), "LayerRenderState.extents");
      ClassNode isrs = node(ISRS);
      method(isrs, "getModelBoundingBox", "()Lnet/minecraft/world/phys/AABB;");
      // RenderType.prepare captures the render-type scissor (why a shared prepare can't keep per-cell scissors)
      MethodNode prepare = method(node("net/minecraft/client/renderer/rendertype/RenderType"), "prepare", null);
      assertEquals(1, calls(prepare, "com/mojang/blaze3d/systems/RenderSystem", "getScissorStateForRenderTypeDraws",
         "()Lcom/mojang/blaze3d/systems/ScissorState;"));
   }

   @Test
   void atlasBatchNoLongerReplacesDrawToSlot() throws Exception {
      String src = Files.readString(Path.of("src/aeterna/mixin/GuiItemAtlasBatchMixin.java"));
      assertFalse(src.contains("@Redirect"), "G-V1: drawToSlot must run for real (Polydium @WrapMethod)");
      assertFalse(src.contains("private void drawToSlot("), "no shadow call path that bypasses other mods' wrappers");
      for (String hook : new String[] {"usesBlockLight()Z", "submit(Lcom/mojang/blaze3d/vertex/PoseStack;", "prepareFrame(", "createRenderPass(",
         "bindDefaultUniforms(", "renderAllFeatures("}) {
         assertTrue(src.contains(hook), hook);
      }
   }

   // Polydium contract (TEST instance has guiItemGlint: true): drawToSlot is @WrapMethod-wrapped and the foil is dropped at
   // LayerRenderState.submit (inside drawToSlot, before the deferred prepare) -> the batch keeps Polydium's foil stripping.
   private static Path polydiumJar() throws Exception {
      for (Path mods : List.of(
         Path.of(System.getenv().getOrDefault("APPDATA", ""), "PrismLauncher", "instances", "Skyblock Performance 26.3 TEST", "minecraft", "mods"),
         Path.of(System.getProperty("user.home"), ".local", "share", "PrismLauncher", "instances", "26.3 Public", "minecraft", "mods")
      )) {
         if (Files.isDirectory(mods)) {
            try (var s = Files.list(mods)) {
               Path jar = s.filter(p -> p.getFileName().toString().startsWith("polydium-") && p.getFileName().toString().endsWith(".jar")).findFirst().orElse(null);
               if (jar != null) {
                  return jar;
               }
            }
         }
      }
      Assumptions.assumeTrue(false, "Polydium jar not present on this machine");
      return null;
   }

   @Test
   void polydiumStripsFoilAtSubmitInsideDrawToSlot() throws Exception {
      Path jar = polydiumJar();
      try (ZipFile zip = new ZipFile(jar.toFile())) {
         ClassNode atlasMixin = read(zip.getInputStream(entry(zip, "org/polyfrost/polydium/mixin/client/perf/MixinGuiItemBakeAtlas.class")).readAllBytes());
         boolean wrapsDrawToSlot = false;
         for (MethodNode m : atlasMixin.methods) {
            if (m.visibleAnnotations == null) {
               continue;
            }
            for (AnnotationNode a : m.visibleAnnotations) {
               if (a.desc.equals("Lcom/llamalad7/mixinextras/injector/wrapmethod/WrapMethod;") && deep(a).contains("drawToSlot")) {
                  wrapsDrawToSlot = true;
                  boolean setsFlag = false;
                  for (AbstractInsnNode insn : m.instructions) {
                     if (insn instanceof FieldInsnNode f && f.getOpcode() == Opcodes.PUTSTATIC && f.name.equals("withoutFoil")) {
                        setsFlag = true;
                     }
                  }
                  assertTrue(setsFlag, "Polydium's drawToSlot wrap sets GuiItemGlint.withoutFoil");
               }
            }
         }
         assertTrue(wrapsDrawToSlot, "Polydium wraps GuiItemAtlas.drawToSlot");
         ClassNode foil = read(zip.getInputStream(entry(zip, "org/polyfrost/polydium/mixin/client/perf/MixinGuiItemGlintFoil.class")).readAllBytes());
         assertTrue(deep(foil.invisibleAnnotations).contains("ItemStackRenderState$LayerRenderState"), "foil read hook is on LayerRenderState");
         boolean readsAtSubmit = false;
         for (MethodNode m : foil.methods) {
            String ann = deep(m.visibleAnnotations);
            if (ann.contains("ModifyExpressionValue") && ann.contains("submit") && ann.contains("foilType")) {
               readsAtSubmit = true;
            }
         }
         assertTrue(readsAtSubmit, "Polydium reads withoutFoil at LayerRenderState.submit (submit time, not render time)");
      }
   }

   // Polydium bakes a STANDARD glint out of the atlas cell only for flat models (usesBlockLight false); on a block-lit model the
   // foil keeps vanilla's setAnimated, so the cell is redrawn every frame (guiWave atlasAnimated). A per-frame atlas draw of a
   // block-lit enchanted item is vanilla behaviour, not a cache miss.
   @Test
   void polydiumBakesGlintOnlyForFlatModels() throws Exception {
      try (ZipFile zip = new ZipFile(polydiumJar().toFile())) {
         ClassNode model = read(zip.getInputStream(entry(zip, "org/polyfrost/polydium/mixin/client/perf/MixinGuiItemBakeModel.class")).readAllBytes());
         assertTrue(deep(model.invisibleAnnotations).contains("CuboidItemModelWrapper"));
         MethodNode bake = method(model, "polydium$bakeFoil", null);
         assertEquals(1, calls(bake, "net/minecraft/client/renderer/item/ModelRenderProperties", "usesBlockLight", "()Z"));
         assertEquals(1, calls(bake, ISRS, "setAnimated", "()V"));
      }
   }

   // annotation values flattened to text (nested @At etc. included)
   private static String deep(Object o) {
      if (o == null) {
         return "";
      }
      if (o instanceof AnnotationNode a) {
         return a.desc + "(" + deep(a.values) + ")";
      }
      if (o instanceof List<?> l) {
         StringBuilder sb = new StringBuilder();
         for (Object x : l) {
            sb.append(deep(x)).append(',');
         }
         return sb.toString();
      }
      if (o instanceof String[] arr) {
         return String.join(",", arr);
      }
      return String.valueOf(o);
   }

   private static ZipEntry entry(ZipFile zip, String name) {
      ZipEntry e = zip.getEntry(name);
      assertNotNull(e, name);
      return e;
   }

   // G-B1: the scissor is provably a no-op only when geometry stays < half a pixel past the cell edge
   @Test
   void cellFitIsExactAtThePixelCentreBoundary() {
      int px = 32;
      double half = 0.5 / px;
      assertTrue(GuiAtlasBatch.fitsCell(new AABB(-0.5, -0.5, -0.5, 0.5, 0.5, 0.5), px, true), "standard 16x16 item fills its cell exactly");
      assertTrue(GuiAtlasBatch.fitsCell(new AABB(-0.5 - half * 0.99, -0.5, 0, 0.5, 0.5, 0), px, true), "less than half a pixel past: no pixel centre covered");
      assertFalse(GuiAtlasBatch.fitsCell(new AABB(-0.5 - half, -0.5, 0, 0.5, 0.5, 0), px, true), "half a pixel past can touch a centre");
      assertFalse(GuiAtlasBatch.fitsCell(new AABB(-0.4, -0.4, 0, 0.4, 0.62, 0), px, true), "oversized but not flagged oversized_in_gui");
      assertFalse(GuiAtlasBatch.fitsCell(new AABB(-0.1, -0.1, 0, 0.1, 0.1, 0), px, false), "a layer without extents: bounds unknown");
      assertTrue(GuiAtlasBatch.fitsCell(new AABB(-0.5, -0.5, -9, 0.5, 0.5, 9), px, true), "depth is not scissored");
   }

   @Test
   void atlasBatchCountsPerLightingGroup() {
      GuiAtlasBatch b = new GuiAtlasBatch();
      b.add(GuiAtlasBatch.GROUP_FLAT);
      b.add(GuiAtlasBatch.GROUP_3D);
      b.add(GuiAtlasBatch.GROUP_3D);
      assertEquals(3, b.count);
      assertEquals(1, b.groupCount[GuiAtlasBatch.GROUP_FLAT]);
      assertEquals(2, b.groupCount[GuiAtlasBatch.GROUP_3D]);
      b.reset();
      assertEquals(0, b.count);
      assertEquals(0, b.groupCount[0] + b.groupCount[1]);
   }

   // G-V3: a contributor's version is part of the key; the switch off restores the old key
   @Test
   void tooltipContributorVersionInvalidatesTheCachedLines() {
      AtomicInteger fetches = new AtomicInteger();
      TooltipCache.registerContributor("test-contributor", fetches::get);
      Object stack = new Object();
      Object screen = new Object();
      List<Component> lines = List.of();
      int e = TooltipCache.epochForTest();
      boolean was = GuiWaveStats.tooltipContributors;
      try {
         GuiWaveStats.tooltipContributors = true;
         int k0 = TooltipCache.contributorKey();
         TooltipCache.storeKeyForTest(stack, 3, 0, screen, e, k0, false, lines);
         assertTrue(TooltipCache.hit(stack, 3, 0, screen, e, TooltipCache.contributorKey()));
         fetches.incrementAndGet();
         assertFalse(TooltipCache.hit(stack, 3, 0, screen, e, TooltipCache.contributorKey()), "async fetch landed -> rebuild (no stuck Loading...)");
         GuiWaveStats.tooltipContributors = false;
         assertEquals(0, TooltipCache.contributorKey(), "switch off = previous key");
      } finally {
         GuiWaveStats.tooltipContributors = was;
         TooltipCache.clear();
      }
   }

   // G-B2: no screen / stack reference survives a release or clear
   @Test
   void tooltipCacheReleasesTheKeyedScreen() {
      Object screen = new Object();
      TooltipCache.storeKeyForTest(new Object(), 1, 0, screen, 0, false, List.of());
      TooltipCache.releaseScreen(new Object());
      assertTrue(TooltipCache.holdsReferences(), "another screen's removal keeps this key");
      TooltipCache.releaseScreen(screen);
      assertFalse(TooltipCache.holdsReferences());
      String aeterna = read("src/aeterna/Aeterna.java");
      int swap = aeterna.indexOf("public static void onWorldSwap()");
      int clearAll = aeterna.indexOf("public static void clearAllCaches()");
      int inSwap = aeterna.indexOf("TooltipCache::clear", swap);
      if (inSwap < 0 || inSwap > clearAll) inSwap = aeterna.indexOf("TooltipCache.clear()", swap);
      assertTrue(inSwap > swap && inSwap < clearAll, "world swap clears it");
      assertTrue(aeterna.indexOf("TooltipCache.clear()", clearAll) > clearAll, "cache clear clears it");
   }

   // G-B6: no exclusive redirects on extractTooltip
   @Test
   void tooltipHooksAreNonDestructive() {
      String src = read("src/aeterna/mixin/ContainerTooltipCacheMixin.java");
      assertFalse(src.contains("@Redirect"));
      assertEquals(2, count(src, "@WrapOperation("));
      assertEquals(1, count(src, "@WrapWithCondition("));
   }

   // G-V2: default = vanilla's own pick; ASCII is opt-in
   @Test
   void obfuscatedTextDefaultsToVanillaPool() {
      assertFalse(GuiWaveStats.obfuscatedAsciiOnly, "default must be vanilla's full same-width pool");
      String mixin = read("src/mixin/ScreenTweaksObfuscatedMixin.java");
      assertTrue(mixin.contains("if (GuiWaveStats.obfuscatedAsciiOnly)"), "ASCII pool only behind the opt-in switch");
      assertTrue(mixin.contains("picked = op.call(source, random, width)"), "vanilla getRandomGlyph otherwise");
      String module = read("src/performance/AeternaModule.kt");
      assertTrue(module.contains("BooleanSetting(\"ASCII-Only Obfuscated Text\", false"), "opt-in toggle, off by default");
      assertTrue(module.contains("Visible change: §k"), "description says it changes the look");
   }

   @Test
   void guiItemCacheHasARealSwitch() {
      String module = read("src/performance/AeternaModule.kt");
      assertFalse(module.contains("Aeterna.guiItemCache = true"), "no longer force-set");
      assertTrue(module.contains("Aeterna.guiItemCache = guiItemCacheSetting"));
   }

   // G-V4 targets: reload hook + the decision-node fields the accessors read + the lambda captures ItemModelInputs reflects on
   @Test
   void itemModelInputTargetsExistIn26_3() throws Exception {
      ClassNode mm = node("net/minecraft/client/resources/model/ModelManager");
      method(mm, "apply", "(Lnet/minecraft/client/resources/model/ModelManager$ReloadState;)V");
      assertTrue(mm.fields.stream().anyMatch(f -> f.name.equals("bakedItemStackModels") && f.desc.equals("Ljava/util/Map;")));
      ClassNode sw = node("net/minecraft/client/renderer/item/SelectItemModel$UnbakedSwitch");
      assertTrue(sw.methods.stream().anyMatch(m -> m.name.startsWith("lambda$createModelGetter$")
         && m.desc.startsWith("(Lit/unimi/dsi/fastutil/objects/Object2ObjectMap;") && m.desc.endsWith(")Lnet/minecraft/client/renderer/item/ItemModel;")),
         "select children live in a captured Object2ObjectMap");
      ClassNode cu = node("net/minecraft/client/renderer/item/ConditionalItemModel$Unbaked");
      assertTrue(cu.methods.stream().anyMatch(m -> m.name.startsWith("lambda$adaptProperty$")
         && m.desc.startsWith("(Lnet/minecraft/client/renderer/item/properties/conditional/ConditionalItemModelProperty;")),
         "context-swapped conditional property captures the original property");
   }

   @Test
   void instanceEntryMatchesOnlyTheSameDecisionPath() {
      Object a = new Object();
      Object b = new Object();
      Object leaf = new Object();
      assertTrue(GuiItemCache.samePath(null, 0, null, 0));
      assertTrue(GuiItemCache.samePath(new Object[] {a, leaf}, 2, new Object[] {a, leaf, null}, 2));
      assertFalse(GuiItemCache.samePath(new Object[] {a, leaf}, 2, new Object[] {b, leaf}, 2), "different node chosen");
      assertFalse(GuiItemCache.samePath(new Object[] {a, leaf}, 2, null, 0), "decision vs no decision");
      assertFalse(GuiItemCache.samePath(new Object[] {a, leaf}, 2, new Object[] {a, leaf, leaf}, 3));
   }

   @Test
   void guiWaveJsonAndNames() {
      assertEquals(GuiWaveStats.COUNT, GuiWaveStats.NAMES.length);
      String json = GuiWaveStats.toJson();
      for (String key : new String[] {"\"config\"", "\"counters\"", "\"itemModels\"", "\"tooltipContributors\"", "\"atlasBoundsFallback\""}) {
         assertTrue(json.contains(key), key);
      }
      assertTrue(GuiWaveStats.windowJson().startsWith("{"));
   }

   private static String read(String path) {
      try {
         return Files.readString(Path.of(path));
      } catch (java.io.IOException e) {
         throw new AssertionError(e);
      }
   }

   private static int count(String s, String sub) {
      int n = 0;
      for (int i = s.indexOf(sub); i >= 0; i = s.indexOf(sub, i + 1)) {
         n++;
      }
      return n;
   }
}
