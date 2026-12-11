package io.github.aeterna.gui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

// Epoch HUD keys: keys and widget hashes are reused only between epochs, every frame-varying vanilla term is recomputed on
// reused frames, frame-token widgets are rehashed every frame, and the shadow check is off by default.
final class HudEpochKeysTest {
   private static ClassNode node(String internalName) throws Exception {
      try (InputStream in = HudEpochKeysTest.class.getClassLoader().getResourceAsStream(internalName + ".class")) {
         assertNotNull(in, internalName);
         ClassNode n = new ClassNode();
         new ClassReader(in.readAllBytes()).accept(n, 0);
         return n;
      }
   }

   private static MethodNode method(ClassNode c, String name) {
      return c.methods.stream().filter(m -> m.name.equals(name)).findFirst().orElseThrow(() -> new AssertionError(c.name + "." + name));
   }

   private static Set<String> callNames(MethodNode m) {
      Set<String> out = new HashSet<>();
      for (AbstractInsnNode i : m.instructions) {
         if (i instanceof MethodInsnNode c) {
            out.add(c.name);
         }
      }
      return out;
   }

   private static boolean reads(MethodNode m, String owner, String name) {
      for (AbstractInsnNode i : m.instructions) {
         if (i instanceof FieldInsnNode f && f.owner.equals(owner) && f.name.equals(name)) {
            return true;
         }
      }
      return false;
   }

   @Test
   void shadowOffEpochOnByDefault() {
      assertTrue(HudWaveStats.epochKeys);
      assertFalse(HudWaveStats.epochKeysShadow);
      assertEquals(HudWaveStats.COUNT, HudWaveStats.NAMES.length);
   }

   // every reader of a clock or the partial tick is recomputed on a reused frame
   @Test
   void frameVaryingTermsRecomputedOnReusedFrames() throws Exception {
      ClassNode keys = node("io/github/aeterna/gui/HudKeys");
      Set<String> refresh = callNames(method(keys, "refreshFrameKeys"));
      for (String m : new String[] {"plan", "hotbarTerms", "statusTerms", "actionbarTerm", "titleTerm", "bossTerms", "chatTerms"}) {
         assertTrue(refresh.contains(m), m);
      }
      // reused between epochs: tick / packet / setting state only
      for (String m : new String[] {"effectsTerms", "contextTerms", "vehicleMaxHearts", "toolHighlightAlpha"}) {
         assertFalse(refresh.contains(m), m);
      }
      Set<String> allowed = new TreeSet<>(refresh);
      // called from recomputed terms, the two entry points, and pure formulas whose float inputs come from their callers
      allowed.addAll(Set.of("versionedItemTerms", "mixItem", "modelTerm", "statusKeyAfterCapture", "computeVanillaKeys", "refreshFrameKeys",
         "overlayMessageAlpha", "overlayMessageColor", "titleAlpha", "cooldownRows", "hotbarAttackProgress", "shouldAnimateHearts"));
      Set<String> notRecomputed = new TreeSet<>();
      for (MethodNode m : keys.methods) {
         boolean floatParam = false;
         for (Type t : Type.getArgumentTypes(m.desc)) {
            floatParam |= t == Type.FLOAT_TYPE;
         }
         Set<String> calls = callNames(m);
         boolean clock = calls.contains("getMillis") || calls.contains("getProgress") || calls.contains("getGameTimeDeltaPartialTick");
         if ((clock || floatParam) && !allowed.contains(m.name)) {
            notRecomputed.add(m.name);
         }
      }
      assertEquals(Set.of(), notRecomputed, "frame-varying term not recomputed on reused frames");
      // hotbar terms recomputed whenever they read the partial tick, a cooldown or a dynamic model
      ClassNode hk = keys;
      assertTrue(reads(method(hk, "versionedItemTerms"), "io/github/aeterna/gui/HudKeys", "hotbarFrameVariant"));
      assertTrue(reads(method(hk, "refreshFrameKeys"), "io/github/aeterna/gui/HudKeys", "hotbarFrameVariant"));
   }

   // status / hotbar terms take the hide mask from module state (Player Display, in SkyBlock) that moves outside any epoch:
   // a reused frame reads it fresh and falls back to the full keys when it (or spectator) differs from the keyed one
   @Test
   void reusedFrameRereadsHideMask() throws Exception {
      Set<String> refresh = callNames(method(node("io/github/aeterna/gui/HudKeys"), "refreshFrameKeys"));
      assertTrue(refresh.contains("vanillaHideMask"));
      assertTrue(refresh.contains("getPlayerMode"));
      assertTrue(refresh.contains("computeVanillaKeys"));
   }

   @Test
   void worldResetForcesFullKeys() throws Exception {
      HudKeys.fullDue = false;
      HudKeys.clearWorldRefs();
      assertTrue(HudKeys.fullDue);
   }

   @Test
   void epochsReadEveryInput() throws Exception {
      MethodNode begin = method(node("io/github/aeterna/gui/RetainedHudCache"), "beginMainHudFrame");
      MethodNode fp = method(node("com/engineerclient/hud/EngineerHudCache"), "computeFingerprint");
      for (MethodNode m : new MethodNode[] {begin, fp}) {
         for (String v : new String[] {"packets", "settings", "input"}) {
            assertTrue(reads(m, "io/github/aeterna/gui/HudVersions", v), m.name + " " + v);
         }
      }
      assertTrue(callNames(begin).contains("refreshFrameKeys"));
      String keyMixin = Files.readString(Path.of("src/aeterna/mixin/HudKeyInputEpochMixin.java"));
      String mouseMixin = Files.readString(Path.of("src/aeterna/mixin/HudMouseInputEpochMixin.java"));
      for (String m : new String[] {"keyPress", "charTyped"}) {
         assertTrue(keyMixin.contains("@Inject(method = \"" + m + "\", at = @At(\"HEAD\"))"), m);
      }
      for (String m : new String[] {"onButton", "onScroll"}) {
         assertTrue(mouseMixin.contains("@Inject(method = \"" + m + "\", at = @At(\"HEAD\"))"), m);
      }
      String json = Files.readString(Path.of("src/resources/aeterna.mixins.json"));
      assertTrue(json.contains("\"HudKeyInputEpochMixin\"") && json.contains("\"HudMouseInputEpochMixin\""));
      // the handlers the mixins target exist in 26.3
      assertTrue(callNames(method(node("net/minecraft/client/MouseHandler"), "onScroll")).size() > 0);
      method(node("net/minecraft/client/KeyboardHandler"), "keyPress");
      method(node("net/minecraft/client/KeyboardHandler"), "charTyped");
      method(node("net/minecraft/client/MouseHandler"), "onButton");
   }

   // a widget is rehashed on a reused frame iff its last hash read frameToken or it is fast-tier
   @Test
   void frameTokenMarksTheWidget() throws Exception {
      Class<?> c = Class.forName("com.engineerclient.hud.EngineerHudCache");
      Object cache = c.getField("INSTANCE").get(null);
      Field flag = c.getDeclaredField("frameTokenRead");
      flag.setAccessible(true);
      flag.setBoolean(cache, false);
      c.getMethod("tickWhile", boolean.class).invoke(cache, true);
      assertFalse(flag.getBoolean(cache));
      c.getMethod("frameToken").invoke(cache);
      assertTrue(flag.getBoolean(cache));
      MethodNode fp = method(node("com/engineerclient/hud/EngineerHudCache"), "computeFingerprint");
      assertTrue(reads(fp, "com/engineerclient/hud/EngineerHudCache", "hudFrameDep"));
      MethodNode widget = method(node("com/engineerclient/hud/EngineerHudCache"), "hashWidget");
      assertTrue(reads(widget, "com/engineerclient/hud/EngineerHudCache", "frameTokenRead"));
   }

   // Q11: reuse frames hash only the live list against the const folds of the last full walk; the base (area / sim flags,
   // read directly) differing from the walk's sends the frame back to a full walk
   @Test
   void reuseFramesHashOnlyTheLiveList() throws Exception {
      MethodNode fp = method(node("com/engineerclient/hud/EngineerHudCache"), "computeFingerprint");
      for (String f : new String[] {"liveIdx", "liveCount", "constS", "constSlow", "constD", "constBase"}) {
         assertTrue(reads(fp, "com/engineerclient/hud/EngineerHudCache", f), f);
      }
      String src = Files.readString(Path.of("src/hud/EngineerHudCache.kt"));
      assertTrue(src.contains("if (reuse && !shadow && base == constBase) {"));
      assertTrue(src.contains("val live = tier == TIER_FAST || hudFrameDep[i]"));
      assertTrue(src.contains("HudWaveStats.ENG_LIVE_FOLD_FRAMES") && src.contains("HudWaveStats.ENG_FULL_FOLD_FRAMES"));
   }
}
