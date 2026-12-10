package io.github.aeterna.gui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import net.minecraft.client.renderer.state.gui.pip.PictureInPictureRenderState;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import org.joml.Matrix3x2f;
import org.joml.Matrix3x2fc;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;

// Capture renderer PiP set, content-hashed item PiPs, live hotbar slots, volatile pass-through and the per-frame HUD key
// allocations: mixin targets against 26.3 / Fabric bytecode plus the pure decisions.
final class HudLiveSlotsTest {
   private static ClassNode node(String internalName) throws Exception {
      try (InputStream in = HudLiveSlotsTest.class.getClassLoader().getResourceAsStream(internalName + ".class")) {
         assertNotNull(in, internalName + " not on the test classpath");
         ClassNode n = new ClassNode();
         new ClassReader(in.readAllBytes()).accept(n, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
         return n;
      }
   }

   private static MethodNode method(ClassNode c, String name, String desc) {
      for (MethodNode m : c.methods) {
         if (m.name.equals(name) && (desc == null || m.desc.equals(desc))) {
            return m;
         }
      }
      throw new AssertionError(c.name + "." + name + desc + " missing");
   }

   private static int calls(MethodNode m, String owner, String name) {
      int n = 0;
      for (AbstractInsnNode insn : m.instructions) {
         if (insn instanceof MethodInsnNode call && (owner == null || call.owner.equals(owner)) && call.name.equals(name)) {
            n++;
         }
      }
      return n;
   }

   private static String src(String path) throws Exception {
      return Files.readString(Path.of(path)).replace("\r\n", "\n");
   }

   // ---- V1: the capture renderer gets every mod picture-in-picture renderer ----

   @Test
   void captureRendererRunsFabricsPipHook() throws Exception {
      ClassNode mixin = node("net/fabricmc/fabric/mixin/client/rendering/GuiRendererMixin");
      MethodNode ready = method(mixin, "fabric_onReady", "()V");
      assertEquals(1, calls(ready, "net/fabricmc/fabric/impl/client/rendering/PictureInPictureRendererRegistryImpl", "onReady"),
         "Fabric adds mod PiP renderers only in fabric_onReady");
      assertTrue(mixin.interfaces.contains("net/fabricmc/fabric/impl/client/rendering/GuiRendererExtensions"));
      MethodNode onReady = method(node("net/fabricmc/fabric/impl/client/rendering/PictureInPictureRendererRegistryImpl"), "onReady", null);
      assertEquals(2, calls(onReady, "java/util/Map", "put"), "each mod factory's renderer goes into the renderer's map");

      ClassNode cache = node("io/github/aeterna/gui/RetainedHudCache");
      MethodNode capture = method(cache, "captureRenderer", null);
      assertEquals(1, calls(capture, "net/fabricmc/fabric/impl/client/rendering/GuiRendererExtensions", "fabric_onReady"),
         "capture renderer without mod PiPs: Invincibility Timer icons vanish from captured layers");

      ClassNode guiRenderer = node("net/minecraft/client/gui/render/GuiRenderer");
      assertTrue(guiRenderer.fields.stream().anyMatch(f -> f.name.equals("pictureInPictureRenderers")), "26.3 PiP renderer map");
   }

   // ---- V2: item PiPs are content-hashed, other PiPs stay volatile ----

   private interface KeyedPip extends PictureInPictureRenderState, ContentHashedPip {
   }

   private static KeyedPip keyed(long hash, int x) {
      Matrix3x2f pose = new Matrix3x2f();
      return (KeyedPip)Proxy.newProxyInstance(KeyedPip.class.getClassLoader(), new Class<?>[] {KeyedPip.class}, (p, m, a) -> switch (m.getName()) {
         case "pipContentHash" -> hash;
         case "x0" -> x;
         case "x1" -> x + 16;
         case "y0", "y1" -> 0;
         case "scale" -> 16.0F;
         case "pose" -> (Matrix3x2fc)pose;
         case "hashCode" -> System.identityHashCode(p);
         default -> null;
      });
   }

   @Test
   void contentHashedPipIsKeyedByItsHashAndPosition() throws Exception {
      GuiContentHasher h = new GuiContentHasher();
      h.begin();
      h.add(keyed(42L, 0), 1);
      long a = h.hash();
      assertFalse(h.isVolatile(), "texture is a pure function of the state: no per-frame recapture");
      h.begin();
      h.add(keyed(42L, 0), 1);
      assertEquals(a, h.hash(), "fresh but equal states hash equal");
      h.begin();
      h.add(keyed(43L, 0), 1);
      assertNotEquals(a, h.hash(), "other model");
      h.begin();
      h.add(keyed(42L, 5), 1);
      assertNotEquals(a, h.hash(), "moved");

      ClassNode state = node("com/adm/utils/render/ItemStateRenderer$State");
      assertTrue(state.interfaces.contains("io/github/aeterna/gui/ContentHashedPip"));
      ClassNode renderer = node("com/adm/utils/render/ItemStateRenderer");
      MethodNode ready = method(renderer, "textureIsReadyToBlit", null);
      assertEquals(1, calls(ready, "kotlin/jvm/internal/Intrinsics", "areEqual"), "re-renders exactly when State.equals changes");
   }

   // ---- G3: live hotbar slots ----

   @Test
   void hotbarSlotHooksMatch26_3Bytecode() throws Exception {
      String hud = "net/minecraft/client/gui/Hud";
      ClassNode c = node(hud);
      String slotDesc = "(Lnet/minecraft/client/gui/GuiGraphicsExtractor;IILnet/minecraft/client/DeltaTracker;Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/item/ItemStack;I)V";
      MethodNode hotbar = method(c, "extractItemHotbar", "(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/client/DeltaTracker;)V");
      int sites = 0;
      for (AbstractInsnNode insn : hotbar.instructions) {
         if (insn instanceof MethodInsnNode call && call.owner.equals(hud) && call.name.equals("extractSlot")) {
            assertEquals(slotDesc, call.desc);
            sites++;
         }
      }
      assertEquals(3, sites, "9 hotbar slots + left/right offhand");
      // seed starts at 1 and is post-incremented per call: slot = seed - 1, offhand = 10
      boolean seedOne = false;
      for (AbstractInsnNode insn : hotbar.instructions) {
         if (insn.getOpcode() == org.objectweb.asm.Opcodes.ICONST_1 && insn.getNext() instanceof VarInsnNode v && v.getOpcode() == org.objectweb.asm.Opcodes.ISTORE) {
            seedOne = true;
            break;
         }
      }
      assertTrue(seedOne);
      method(c, "extractSlot", slotDesc);
      method(c, "getCameraPlayer", "()Lnet/minecraft/world/entity/player/Player;");
      String mixin = src("src/aeterna/mixin/HudRetainedCacheMixin.java");
      assertTrue(mixin.contains("method = \"extractItemHotbar\""));
      assertTrue(mixin.contains("Lnet/minecraft/client/gui/Hud;extractSlot(" + slotDesc.substring(1, slotDesc.length() - 2)));
   }

   @Test
   void liveSlotsKeepTheHotbarOutOfTheCompositeAndRedoOnConflict() throws Exception {
      int all = 0b111111;
      int mask = RetainedHudCache.planCompositeRun(all, 1, 6);
      assertEquals(0, mask & 1, "slots drawn after the hotbar blit must land before the next layer");
      assertEquals(0b111110, mask);
      String cache = src("src/aeterna/gui/RetainedHudCache.java");
      assertTrue(cache.contains("int forced = HotbarLiveSlots.liveMask() != 0 ? 1 : 0;"));
      assertTrue(cache.contains("if (hotbar && HotbarLiveSlots.conflicted(graphics)) {"));
      String keys = src("src/aeterna/gui/HudKeys.java");
      assertTrue(keys.contains("int live = HotbarLiveSlots.plannedMask;"), "the live set is part of the hotbar key");
   }

   @Test
   void slotClaimCoversVanillaDecorations() {
      // count text "64" at x+19-2-11, y+9, 9 high, +1 shadow; bar at x+2..x+15, y+13..y+15: all inside the square + 2
      int x = 100;
      int y = 200;
      int[] claim = {x - 2, y - 2, x + 18, y + 18};
      int[][] parts = {{x, y, x + 16, y + 16}, {x + 6, y + 9, x + 18, y + 18}, {x + 2, y + 13, x + 15, y + 15}};
      for (int[] p : parts) {
         assertTrue(p[0] >= claim[0] && p[1] >= claim[1] && p[2] <= claim[2] && p[3] <= claim[3]);
      }
      // the next slot (20 to the right) never touches it
      assertTrue(x + 20 >= claim[2]);
   }

   // ---- G2: volatile pass-through ----

   @Test
   void volatileLayersPassThroughAndLeaveTheComposite() throws Exception {
      String cache = src("src/aeterna/gui/RetainedHudCache.java");
      assertTrue(cache.contains("PASS[i] = HudWaveStats.volatilePassThrough && layer.lastVolatile;"));
      assertTrue(cache.contains("forced |= 1 << i;"));
      assertTrue(cache.contains("if (PASS[i] && PASS_SEEN[i] && !PASS_VOLATILE[i]) {"));
      String mixin = src("src/aeterna/mixin/HudRetainedCacheMixin.java");
      for (String piece : new String[] {"aeterna$hotbarEffects", "aeterna$hotbarBossBar", "aeterna$staticDemo", "aeterna$staticOverlayMessage",
         "aeterna$staticTitle", "aeterna$staticChat", "aeterna$layerStaticPackets", "aeterna$layerHotbarAndBars"}) {
         int i = mixin.indexOf("private void " + piece + "(");
         assertTrue(i >= 0, piece);
         assertTrue(mixin.substring(i, mixin.indexOf("\n   }\n", i)).contains("RetainedHudCache.beginPass("), piece + " extracts live while passing through");
      }
   }

   // ---- small per-frame costs ----

   @Test
   void engineerKeysReadStateHashesWithoutBoxing() throws Exception {
      ClassNode cache = node("com/engineerclient/hud/EngineerHudCache");
      MethodNode fp = method(cache, "computeFingerprint", null);
      MethodNode widget = method(cache, "hashWidget", null);
      for (MethodNode m : new MethodNode[] {fp, widget}) {
         assertEquals(0, calls(m, "kotlin/jvm/functions/Function0", "invoke"), "Function0<Long>.invoke boxes a Long per widget per frame");
         assertEquals(0, calls(m, "java/lang/String", "equals"));
         assertEquals(0, calls(m, "kotlin/jvm/internal/Intrinsics", "areEqual"));
      }
      assertEquals(0, calls(fp, "com/engineerclient/hud/StateHash", "hash"));
      assertEquals(1, calls(widget, "com/engineerclient/hud/StateHash", "hash"));
   }

   @Test
   void componentHashesAreCachedUntilTheRootChanges() {
      MutableComponent c = Component.literal("Mana 100/200");
      int first = HudKeys.componentHash(c);
      assertEquals(c.hashCode(), first);
      long misses = HudKeys.componentHashMisses;
      assertEquals(first, HudKeys.componentHash(c));
      assertEquals(misses, HudKeys.componentHashMisses, "same instance: no tree walk");
      c.append("!");
      assertEquals(c.hashCode(), HudKeys.componentHash(c), "appended in place");
      c.withStyle(Style.EMPTY.withBold(true));
      assertEquals(c.hashCode(), HudKeys.componentHash(c), "restyled in place");
      assertEquals(0, HudKeys.componentHash(null));
   }

   @Test
   void captureGraphicsAreReused() throws Exception {
      String cache = src("src/aeterna/gui/RetainedHudCache.java");
      MethodNode begin = method(node("io/github/aeterna/gui/RetainedHudCache"), "beginCapture",
         "(Lnet/minecraft/client/Minecraft;Z)Lnet/minecraft/client/gui/GuiGraphicsExtractor;");
      int news = 0;
      for (AbstractInsnNode insn : begin.instructions) {
         if (insn.getOpcode() == org.objectweb.asm.Opcodes.NEW) {
            news++;
         }
      }
      assertEquals(1, news, "only when the mouse / GUI size moved or a scissor leaked");
      assertTrue(cache.contains("g.pose().clear();"));
   }
}
