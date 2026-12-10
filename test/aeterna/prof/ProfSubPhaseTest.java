package io.github.aeterna.prof;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.aeterna.Tunables;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;

// World sub-phase timers: every target exists in 26.3 bytecode with the return type the handler signature assumes
// (a CallbackInfo handler on a non-void target crashes at mixin apply), names line up, nested phases are not double counted.
final class ProfSubPhaseTest {
   private static ClassNode node(String internalName) throws Exception {
      try (InputStream in = ProfSubPhaseTest.class.getClassLoader().getResourceAsStream(internalName + ".class")) {
         assertNotNull(in, internalName);
         ClassNode cn = new ClassNode();
         new ClassReader(in).accept(cn, ClassReader.SKIP_CODE);
         return cn;
      }
   }

   // every overload of name must exist and be void (or non-void when wantVoid is false)
   private static void assertTargets(String owner, String name, boolean wantVoid) throws Exception {
      ClassNode cn = node(owner);
      int found = 0;
      for (MethodNode m : cn.methods) {
         if (m.name.equals(name)) {
            found++;
            boolean isVoid = Type.getReturnType(m.desc) == Type.VOID_TYPE;
            assertEquals(wantVoid, isVoid, owner + "." + name + m.desc);
         }
      }
      assertTrue(found > 0, owner + "." + name + " missing");
   }

   @Test
   void vanillaTargetsExistWithAssumedReturnTypes() throws Exception {
      assertTargets("net/minecraft/client/renderer/extract/LevelExtractor", "extractVisibleEntities", true);
      assertTargets("net/minecraft/client/renderer/extract/LevelExtractor", "extractVisibleBlockEntities", true);
      assertTargets("net/minecraft/client/renderer/LevelRenderer", "submitFeatures", true);
      assertTargets("net/minecraft/client/renderer/LevelRenderer", "submitEntities", true);
      assertTargets("net/minecraft/client/renderer/feature/FeatureRenderDispatcher", "prepareFrame", false);
      String frame = "net/minecraft/client/renderer/feature/FeatureRenderDispatcher$PreparedFrame";
      for (String m : new String[]{"executeSolid", "executeTranslucent", "executeTranslucentAfterTerrain", "executeOit", "executeSeeThrough",
         "executeAlwaysOnTop", "executeOutline"}) {
         assertTargets(frame, m, true);
      }
      assertTargets("net/minecraft/client/particle/ParticleEngine", "extract", true);
   }

   @Test
   void phaseTableIsConsistent() {
      assertEquals(ProfPhases.COUNT, ProfPhases.NAMES.length);
      assertTrue(ProfPhases.COUNT <= Long.SIZE, "phaseHooksSeen is a long bitmask");
      Set<String> seen = new HashSet<>();
      for (String n : ProfPhases.NAMES) {
         assertTrue(seen.add(n), "duplicate phase name " + n);
      }
      for (int i = ProfPhases.X_ENTITIES; i <= ProfPhases.HUD_KEYS; i++) {
         assertTrue(ProfPhases.NESTED_IN_CORE[i], ProfPhases.NAMES[i] + " is inside a core counter; adding it again double counts");
      }
      assertFalse(ProfPhases.NESTED_IN_CORE[ProfPhases.PACKETS]);
      assertEquals("hudKeys", ProfPhases.NAMES[ProfPhases.HUD_KEYS]);
      assertEquals("rExecOutline", ProfPhases.NAMES[ProfPhases.R_EXEC_OUTLINE]);
   }

   @Test
   void phaseAddAccumulatesWithinAFrameAndClearsAtFrameEnd() {
      ProfPhases p = new ProfPhases();
      p.add(ProfPhases.HUD_KEYS, 1_000L);
      p.add(ProfPhases.HUD_KEYS, 500L);
      p.add(ProfPhases.HUD_KEYS, -5L);
      assertEquals(1_500L, p.frameNs[ProfPhases.HUD_KEYS]);
      p.endFrame();
      assertEquals(0L, p.frameNs[ProfPhases.HUD_KEYS]);
      assertEquals(1_500L, p.sumNs[ProfPhases.HUD_KEYS]);
   }

   @Test
   void newMixinsAreRegisteredAndSodiumOneIsGated() throws Exception {
      String json = Files.readString(Path.of("src/resources/aeterna.mixins.json"), StandardCharsets.UTF_8);
      for (String m : new String[]{"ProfFeaturePhasesMixin", "ProfParticlePhasesMixin", "ProfPreparedFramePhasesMixin", "ProfSodiumPhasesMixin",
         "ProfWorldExtractPhasesMixin", "ProfWorldRenderPhasesMixin"}) {
         assertTrue(json.contains("\"" + m + "\""), m + " not registered");
      }
      String plugin = Files.readString(Path.of("src/aeterna/mixin/AeternaMixinPlugin.java"), StandardCharsets.UTF_8);
      int at = plugin.indexOf("\"io.github.aeterna.mixin.ProfSodiumPhasesMixin\"");
      assertTrue(at > 0 && plugin.indexOf("return HAS_SODIUM;", at) > at, "Sodium phase mixin only with Sodium");
   }

   @Test
   void abTunablesKeepTheirShippedDefaults() {
      assertEquals(500, Tunables.DEF_AB_BLOCK_MS);
      assertEquals(150, Tunables.DEF_AB_SETTLE_MS);
      assertEquals(300, Tunables.DEF_AB_SECONDS);
      assertEquals(900, Tunables.DEF_AB_MAX_SECONDS);
      assertTrue(Tunables.DEF_AB_SETTLE_MS > 50, "settle must outlast one client tick so every module's tick sync has applied a switch");
      assertTrue(Tunables.toJson().contains("\"abBlockMs\": 500"));
   }
}
