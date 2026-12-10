package io.github.aeterna.gui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import net.minecraft.client.renderer.item.TrackingItemStackRenderState;
import org.junit.jupiter.api.Test;

// The hotbar itemModels term: a reused resolve target must key only the latest resolution (the per-frame recapture on a
// SkyBlock island came from a reused TrackingItemStackRenderState whose identity list grew on every resolve), and the
// first-cause attribution of keyed-layer captures.
final class HudModelIdentityTest {
   private static final Object MODEL_A = new Object();
   private static final Object MODEL_B = new Object();

   private static void resolve(net.minecraft.client.renderer.item.ItemStackRenderState out, Object... identity) {
      // = ItemModelResolver.updateForTopItem: clear, then the model chain appends its identity elements
      out.clear();
      for (Object o : identity) {
         out.appendModelIdentityElement(o);
      }
   }

   @Test
   void vanillaTrackingStateIsNotReusable() {
      TrackingItemStackRenderState s = new TrackingItemStackRenderState();
      resolve(s, MODEL_A, "tint");
      resolve(s, MODEL_A, "tint");
      assertEquals(4, ((List<?>)s.getModelIdentity()).size(), "26.3: clear() does not reset the tracking list");
   }

   @Test
   void reusedKeyHashesOnlyTheLatestResolution() {
      ModelIdentityKey k = new ModelIdentityKey();
      resolve(k, MODEL_A, "tint");
      long first = k.identityHash();
      for (int i = 0; i < 1000; i++) {
         resolve(k, MODEL_A, "tint");
         assertEquals(first, k.identityHash());
      }
      assertEquals(2, k.elements());
      resolve(k, MODEL_B, "tint");
      assertNotEquals(first, k.identityHash());
      resolve(k, MODEL_A);
      assertNotEquals(first, k.identityHash(), "element count is part of the key");
      resolve(k, MODEL_A, null);
      assertEquals(2, k.elements());
   }

   @Test
   void hotbarKeyNeverUsesTheTrackingState() throws Exception {
      String keys = Files.readString(Path.of("src/aeterna/gui/HudKeys.java"));
      assertFalse(keys.contains("TrackingItemStackRenderState"));
      assertTrue(keys.contains("new ModelIdentityKey()"));
   }

   private static int cause(boolean firstBuild, boolean stale, boolean keyed, long[] units, long[] t, long[] tAt, boolean pov, boolean povAt,
                            long attached, long attachedAt) {
      return HudWaveStats.firstCause(RetainedHudCache.LAYER_HOTBAR_BARS, firstBuild, stale, keyed, units, t, tAt, pov, povAt, attached, attachedAt);
   }

   @Test
   void firstCauseAttribution() {
      long[] units = new long[HudUnits.UNIT_COUNT];
      long[] t = new long[HudKeys.KT_COUNT];
      long[] at = new long[HudKeys.KT_COUNT];
      assertEquals(HudWaveStats.CAUSE_FIRST_BUILD, cause(true, true, true, units, t, at, false, false, 0, 0));
      assertEquals(HudWaveStats.CAUSE_STALE, cause(false, true, true, units, t, at, false, false, 0, 0));
      assertEquals(HudWaveStats.CAUSE_VOLATILE, cause(false, false, false, units, t, at, false, false, 0, 0));
      assertEquals(HudWaveStats.CAUSE_UNATTRIBUTED, cause(false, false, true, units, t, at, false, false, 0, 0));
      assertEquals(HudWaveStats.CAUSE_ATTACHED, cause(false, false, true, units, t, at, false, false, 1, 0));
      assertEquals(HudWaveStats.CAUSE_POV_HIDE, cause(false, false, true, units, t, at, true, false, 1, 0));
      // first term in draw order wins
      t[HudKeys.KT_HEART_ANIM] = 5;
      t[HudKeys.KT_HB_MODELS] = 7;
      assertEquals(HudKeys.KT_HB_MODELS, cause(false, false, true, units, t, at, true, false, 1, 0));
      assertEquals("itemModels", HudWaveStats.CAUSE_NAMES[HudKeys.KT_HB_MODELS]);
      // static-layer terms don't count for the hotbar layer
      long[] t2 = new long[HudKeys.KT_COUNT];
      t2[HudKeys.KT_CHAT] = 9;
      assertEquals(HudWaveStats.CAUSE_UNATTRIBUTED, cause(false, false, true, units, t2, at, false, false, 0, 0));
      units[HudUnits.U_CONTEXT] = HudKeys.LIVE;
      assertEquals(HudWaveStats.CAUSE_LIVE + HudUnits.U_CONTEXT, cause(false, false, true, units, t2, at, false, false, 0, 0));
      assertEquals("live:context", HudWaveStats.CAUSE_NAMES[HudWaveStats.CAUSE_LIVE + HudUnits.U_CONTEXT]);
   }

   @Test
   void pendingPlayerHeadReEvaluatesWithoutStackChange() throws Exception {
      String keys = Files.readString(Path.of("src/aeterna/gui/HudKeys.java"));
      assertTrue(keys.contains("SLOT_HEAD_PENDING"));
      assertTrue(keys.contains("ItemAppearanceCache.hotbarSlotMode("));
      assertTrue(keys.contains("else if (SLOT_HEAD_PENDING[i] && hudTick != SLOT_HEAD_PROBE_TICK[i])"));
      assertEquals(0, io.github.aeterna.ItemAppearanceCache.SLOT_STACK_ONLY);
      assertEquals(1, io.github.aeterna.ItemAppearanceCache.SLOT_HEAD_PENDING);
      assertEquals(2, io.github.aeterna.ItemAppearanceCache.SLOT_DYNAMIC);
   }
}
