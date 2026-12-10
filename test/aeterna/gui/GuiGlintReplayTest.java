package io.github.aeterna.gui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mojang.blaze3d.vertex.PoseStack;
import io.github.aeterna.SubmitProfile;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import net.minecraft.client.renderer.item.ItemStackRenderState.FoilType;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.client.resources.model.geometry.ItemQuads;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

// Glinted atlas cells replayed from kept vertices: the 26.3 facts that make the replay pixel-identical, the replay/fallback
// decision, and the foreign-mixin gate.
final class GuiGlintReplayTest {
   private static final String IFR = "net/minecraft/client/renderer/feature/ItemFeatureRenderer";
   private static final String PASS = "com/mojang/renderpearl/api/commands/RenderPass";

   private static ClassNode node(String internalName) throws Exception {
      try (InputStream in = GuiGlintReplayTest.class.getClassLoader().getResourceAsStream(internalName + ".class")) {
         assertNotNull(in, internalName + " not on the test classpath");
         ClassNode n = new ClassNode();
         new ClassReader(in.readAllBytes()).accept(n, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
         return n;
      }
   }

   private static MethodNode method(ClassNode c, String name) {
      for (MethodNode m : c.methods) {
         if (m.name.equals(name)) {
            return m;
         }
      }
      throw new AssertionError(c.name + "." + name + " missing in 26.3 bytecode");
   }

   private static List<String> calls(MethodNode m, String owner) {
      List<String> out = new ArrayList<>();
      for (AbstractInsnNode insn : m.instructions) {
         if (insn instanceof MethodInsnNode call && call.owner.equals(owner)) {
            out.add(call.name + call.desc);
         }
      }
      return out;
   }

   private static boolean ldc(MethodNode m, String value) {
      for (AbstractInsnNode insn : m.instructions) {
         if (insn instanceof LdcInsnNode l && value.equals(l.cst)) {
            return true;
         }
      }
      return false;
   }

   // The glint is mixed in by the item shader of the same draw: vertices never change with time, only TextureMat does.
   @Test
   void glintIsSinglePassInTheItemShader() throws Exception {
      try (InputStream in = GuiGlintReplayTest.class.getClassLoader().getResourceAsStream("assets/minecraft/shaders/core/item.fsh")) {
         assertNotNull(in);
         String fsh = new String(in.readAllBytes(), StandardCharsets.UTF_8);
         assertTrue(fsh.contains("color.rgb += glintColor.rgb * glintColor.rgb;"));
      }
      try (InputStream in = GuiGlintReplayTest.class.getClassLoader().getResourceAsStream("assets/minecraft/shaders/core/item.vsh")) {
         assertNotNull(in);
         String vsh = new String(in.readAllBytes(), StandardCharsets.UTF_8);
         assertTrue(vsh.contains("texCoordGlint = (TextureMat * vec4(UV0, 0.0, 1.0)).xy;"));
      }
   }

   // Cell.rebuild writes what prepareMainSubmit writes: light + overlay per submit, colour per quad, putBakedQuad with the
   // submit's pose into the quad's glint type; nothing else touches the QuadInstance.
   @Test
   void rebuildMirrorsPrepareMainSubmit() throws Exception {
      MethodNode main = method(node(IFR), "prepareMainSubmit");
      List<String> qi = calls(main, "com/mojang/blaze3d/vertex/QuadInstance");
      assertEquals(List.of("setLightCoords(I)V", "setOverlayCoords(I)V", "setColor(I)V"), qi);
      List<String> material = calls(main, "net/minecraft/client/resources/model/geometry/BakedQuad$MaterialInfo");
      assertTrue(material.contains("itemGlintRenderType()Lnet/minecraft/client/renderer/rendertype/RenderType;"));
      assertTrue(material.contains("itemRenderType()Lnet/minecraft/client/renderer/rendertype/RenderType;"));
      List<String> vc = calls(main, "com/mojang/blaze3d/vertex/VertexConsumer");
      assertTrue(vc.contains("putBakedQuad(Lcom/mojang/blaze3d/vertex/PoseStack$Pose;Lnet/minecraft/client/resources/model/geometry/BakedQuad;Lcom/mojang/blaze3d/vertex/QuadInstance;)V"));
      // the staged builder vanilla writes into is a plain BufferBuilder (default putBakedQuad)
      MethodNode gvb = method(node("net/minecraft/client/renderer/StagedVertexBuffer"), "getVertexBuilder");
      assertTrue(calls(gvb, "com/mojang/blaze3d/vertex/BufferBuilder").stream().anyMatch(s -> s.startsWith("<init>")));
      // solid quads of one submitItem become one solid-phase Submit; translucent ones go to a sorted phase (never replayed)
      MethodNode submit = method(node("net/minecraft/client/renderer/SubmitNodeCollection"), "submitItem");
      List<String> q = calls(submit, "net/minecraft/client/resources/model/geometry/ItemQuads");
      assertTrue(q.contains("solid()Ljava/util/List;") && q.contains("translucent()Ljava/util/List;"));
   }

   // GuiGlintReplay.draw = PreparedRenderType.draw: pipeline, default uniforms, DynamicTransforms written by RenderType.prepare
   // from the model-view copy, vertex buffer, textures, sequential quad indices, one indexed draw.
   @Test
   void drawMirrorsPreparedRenderType() throws Exception {
      MethodNode draw = method(node("net/minecraft/client/renderer/rendertype/PreparedRenderType"), "draw");
      List<String> pass = calls(draw, PASS);
      for (String c : new String[] {"setPipeline", "setUniform", "setVertexBuffer", "setIndexBuffer", "drawIndexed"}) {
         assertTrue(pass.stream().anyMatch(s -> s.startsWith(c + "(")), c);
      }
      assertTrue(ldc(draw, "DynamicTransforms"));
      assertTrue(calls(draw, "com/mojang/blaze3d/systems/RenderSystem").contains("bindDefaultUniforms(L" + PASS + ";)V"));
      MethodNode prepare = method(node("net/minecraft/client/renderer/rendertype/RenderType"), "prepare");
      List<String> rs = calls(prepare, "com/mojang/blaze3d/systems/RenderSystem");
      assertTrue(rs.contains("getModelViewMatrixCopy()Lorg/joml/Matrix4f;"));
      assertTrue(calls(prepare, "net/minecraft/client/renderer/rendertype/RenderType").contains(
         "writeDynamicTransforms(Lorg/joml/Matrix4f;)Lcom/mojang/renderpearl/api/buffers/GpuBufferSlice;"));
      MethodNode exec = method(node("net/minecraft/client/renderer/StagedVertexBuffer"), "getExecuteInfo");
      assertTrue(calls(exec, "com/mojang/blaze3d/systems/RenderSystem").stream().anyMatch(s -> s.startsWith("getSequentialBuffer(")));
      // atlas storages never turn on OIT: the solid phase draws with the type's own pipeline (drawFromBuffer)
      ClassNode atlas = node("net/minecraft/client/gui/render/GuiItemAtlas");
      for (MethodNode m : atlas.methods) {
         assertFalse(calls(m, "net/minecraft/client/renderer/SubmitNodeStorage").stream().anyMatch(s -> s.startsWith("setUseImprovedTransparency")), m.name);
      }
      String src = Files.readString(Path.of("src/aeterna/gui/GuiGlintReplay.java"));
      assertTrue(src.contains("pass.drawIndexed(cell.indexCount, 1, 0, 0, 0)"));
      assertTrue(src.contains("aeterna$writeDynamicTransforms(modelView)"));
      assertTrue(src.contains("RenderSystem.getModelViewMatrixCopy()"));
   }

   // Every SubmitNodeStorage submit goes through order(int): the capture sees anything that is not an item submit when it arrives.
   @Test
   void everyStorageSubmitGoesThroughOrder() throws Exception {
      ClassNode storage = node("net/minecraft/client/renderer/SubmitNodeStorage");
      int submits = 0;
      for (MethodNode m : storage.methods) {
         if (m.name.startsWith("submit") && (m.access & Opcodes.ACC_PUBLIC) != 0) {
            submits++;
            assertTrue(calls(m, "net/minecraft/client/renderer/SubmitNodeStorage").contains("order(I)Lnet/minecraft/client/renderer/SubmitNodeCollection;"), m.name);
         }
      }
      assertTrue(submits >= 10);
   }

   private static GuiGlintReplay.Rec rec(int outline, FoilType foil, ItemQuads quads) {
      GuiGlintReplay.Rec r = new GuiGlintReplay.Rec();
      r.set(new PoseStack().last(), null, 15728880, 0, outline, new int[0], quads, foil);
      return r;
   }

   @Test
   void onlySolidStandardFoilItemSubmitsReplay() {
      ItemQuads empty = new ItemQuads(List.of(), List.of(), List.of());
      ItemQuads translucent = new ItemQuads(List.of(), List.of(), Arrays.asList(new BakedQuad[1]));
      assertNull(GuiGlintReplay.uniformType(List.of(), 0), "nothing submitted");
      assertNull(GuiGlintReplay.uniformType(List.of(rec(0, FoilType.NONE, empty)), 1), "no glint");
      assertNull(GuiGlintReplay.uniformType(List.of(rec(0, FoilType.SPECIAL, empty)), 1), "pose-dependent decal");
      assertNull(GuiGlintReplay.uniformType(List.of(rec(0xFF00FF, FoilType.STANDARD, empty)), 1), "outline");
      assertNull(GuiGlintReplay.uniformType(List.of(rec(0, FoilType.STANDARD, translucent)), 1), "sorted phase");
      assertNull(GuiGlintReplay.uniformType(List.of(rec(0, FoilType.STANDARD, empty)), 1), "no quads to draw");
   }

   @Test
   void quadsCompareByIdentity() {
      List<BakedQuad> a = Arrays.asList(new BakedQuad[2]);
      ItemQuads x = new ItemQuads(a, a, List.of());
      assertTrue(GuiGlintReplay.sameQuads(x, x));
      assertTrue(GuiGlintReplay.sameQuads(x, new ItemQuads(a, new ArrayList<>(a), List.of())), "same quads in a new list");
      assertFalse(GuiGlintReplay.sameQuads(x, new ItemQuads(a, Arrays.asList(new BakedQuad[3]), List.of())));
      assertFalse(GuiGlintReplay.sameQuads(x, new ItemQuads(a, a, Arrays.asList(new BakedQuad[1]))));
   }

   @Test
   void batchCountsReplaysPerGroup() {
      GuiAtlasBatch b = new GuiAtlasBatch();
      b.add(GuiAtlasBatch.GROUP_3D);
      b.addReplay(GuiAtlasBatch.GROUP_3D);
      b.addReplay(GuiAtlasBatch.GROUP_FLAT);
      assertEquals(3, b.count, "replays keep the flush pending");
      assertEquals(1, b.groupCount[GuiAtlasBatch.GROUP_3D]);
      assertEquals(1, b.replayCount[GuiAtlasBatch.GROUP_3D]);
      assertEquals(1, b.replayCount[GuiAtlasBatch.GROUP_FLAT]);
      b.reset();
      assertEquals(0, b.count + b.replayCount[0] + b.replayCount[1]);
   }

   private static ClassNode mixin(String method, String desc, String annotation, String target) {
      ClassNode c = new ClassNode();
      MethodNode m = new MethodNode(Opcodes.ACC_PUBLIC, method, desc, null, null);
      if (annotation != null) {
         AnnotationNode a = new AnnotationNode(annotation);
         a.values = List.of("method", List.of(target));
         m.invisibleAnnotations = List.of(a);
      }
      c.methods = new ArrayList<>(List.of(m));
      return c;
   }

   // A mod's new overload of submitItem (Fabric's MeshView one) is not a hook on vanilla's; a same-descriptor merge or an injector
   // naming it is.
   @Test
   void gateTellsOverloadsFromHooks() {
      Set<String> path = GuiGlintReplay.SKIPPED.get("net/minecraft/client/renderer/SubmitNodeStorage");
      String vanilla = "(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/world/item/ItemDisplayContext;III[ILnet/minecraft/client/resources/model/geometry/ItemQuads;Lnet/minecraft/client/renderer/item/ItemStackRenderState$FoilType;)V";
      String fabric = "(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/world/item/ItemDisplayContext;III[ILnet/minecraft/client/resources/model/geometry/ItemQuads;Lnet/fabricmc/fabric/api/client/renderer/v1/mesh/MeshView;Lnet/minecraft/client/renderer/item/ItemStackRenderState$FoilType;)V";
      assertFalse(SubmitProfile.touches(mixin("submitItem", fabric, null, null), path), "new overload");
      assertTrue(SubmitProfile.touches(mixin("submitItem", vanilla, null, null), path), "implicit overwrite");
      String inject = "Lorg/spongepowered/asm/mixin/injection/Inject;";
      assertTrue(SubmitProfile.touches(mixin("h", "()V", inject, "submitItem"), path), "no descriptor: any overload");
      assertTrue(SubmitProfile.touches(mixin("h", "()V", inject, "submitItem" + vanilla), path));
      assertFalse(SubmitProfile.touches(mixin("h", "()V", inject, "submitItem" + fabric), path));
      Set<String> ifr = GuiGlintReplay.SKIPPED.get(IFR);
      assertTrue(SubmitProfile.touches(mixin("h", "()V", "Lcom/llamalad7/mixinextras/injector/wrapoperation/WrapOperation;", "prepareMainSubmit"), ifr));
      assertFalse(SubmitProfile.touches(mixin("h", "()V", inject, "<init>"), ifr));
   }

   @Test
   void atlasMixinReplaysOrFallsBackToVanilla() throws Exception {
      String src = Files.readString(Path.of("src/aeterna/mixin/GuiItemAtlasBatchMixin.java"));
      assertTrue(src.contains("item.isAnimated() && GuiWaveStats.atlasGlintReplay && GuiGlintReplay.gateOpen()"));
      assertTrue(src.contains("glint.end(this.aeterna$cellX, this.aeterna$cellY, g, this.aeterna$groupStorage(g))"));
      assertTrue(src.contains("case GuiGlintReplay.DEFERRED -> this.aeterna$deferInto(g);"), "not replayable item submits stay batched");
      assertTrue(src.contains("return original.call(dispatcher, glint.capture);"), "not replayable: vanilla prepares the captured submit");
      assertTrue(src.contains("glint.prepare(g)"));
      assertTrue(src.contains("glint.draw(pass, g)"));
      assertTrue(src.indexOf("glint.prepare(g)") < src.indexOf("createRenderPass(() -> \"Batched"), "textures and transforms before the pass opens");
      assertTrue(src.contains("glint.close()"), "atlas re-create releases the kept vertices");
   }
}
