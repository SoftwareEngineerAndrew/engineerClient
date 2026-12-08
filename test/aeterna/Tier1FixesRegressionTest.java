package io.github.aeterna;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.engineerclient.culling.TileRule;
import io.github.aeterna.gui.RetainedHudCache;
import kotlin.ranges.IntRange;
import org.joml.FrustumIntersection;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;

final class Tier1FixesRegressionTest {
   @Test
   void frustumTestAabRejectsAllSixOutsidePlanesAndAcceptsInsideOrIntersecting() {
      // Standard perspective looking down -Z from origin: near=1, far=100, fov=90 deg, aspect=1
      Matrix4f proj = new Matrix4f().perspective((float)Math.toRadians(90.0), 1.0f, 1.0f, 100.0f);
      FrustumIntersection fi = new FrustumIntersection(proj);

      // Inside (-2)
      assertEquals(FrustumIntersection.INSIDE, fi.intersectAab(-1f, -1f, -20f, 1f, 1f, -10f));
      assertTrue(fi.testAab(-1f, -1f, -20f, 1f, 1f, -10f));

      // Intersecting (-1)
      assertEquals(FrustumIntersection.INTERSECT, fi.intersectAab(-50f, -1f, -20f, 1f, 1f, -10f));
      assertTrue(fi.testAab(-50f, -1f, -20f, 1f, 1f, -10f));

      // Outside all 6 planes (0..5: left, right, bottom, top, near, far)
      float[][] outsideBoxes = {
         {-100f, -1f, -20f, -50f, 1f, -10f}, // left (plane 0)
         {50f, -1f, -20f, 100f, 1f, -10f},   // right (plane 1)
         {-1f, -100f, -20f, 1f, -50f, -10f}, // bottom (plane 2)
         {-1f, 50f, -20f, 1f, 100f, -10f},   // top (plane 3)
         {-0.1f, -0.1f, -0.5f, 0.1f, 0.1f, -0.2f}, // in front of near plane (plane 4)
         {-1f, -1f, -200f, 1f, 1f, -150f}    // beyond far (plane 5)
      };
      int seenPlanesMask = 0;
      for (float[] b : outsideBoxes) {
         int code = fi.intersectAab(b[0], b[1], b[2], b[3], b[4], b[5]);
         assertTrue(code >= 0 && code <= 5, "Expected outside plane 0..5, got " + code);
         seenPlanesMask |= (1 << code);
         assertFalse(fi.testAab(b[0], b[1], b[2], b[3], b[4], b[5]), "testAab must return false for plane " + code);
      }
      assertEquals(0b111111, seenPlanesMask, "Should have exercised all 6 outside planes 0..5");
   }

   @Test
   void tileRuleSpanMatchesTilesAtAcrossRange() {
      for (int block = -300; block <= 300; block++) {
         IntRange range = TileRule.INSTANCE.tilesAt(block);
         int span = TileRule.INSTANCE.span(block);
         if (range.isEmpty()) {
            assertEquals(-1, span, "Empty range at block " + block);
         } else {
            assertTrue(span >= 0, "Non-empty range at block " + block);
            assertEquals(range.getFirst(), span / 6, "First tile mismatch at block " + block);
            assertEquals(range.getLast(), span % 6, "Last tile mismatch at block " + block);
         }
      }
   }

   @Test
   void retainedHudCacheClampsConstantAlphaTimers() {
      // overlayMessageTime > 20 clamps to 21; 0..20 remain distinct
      int clamped = RetainedHudCache.clampOverlayMessageTime(21);
      for (int t = 22; t <= 60; t++) {
         assertEquals(clamped, RetainedHudCache.clampOverlayMessageTime(t));
      }
      for (int t = 0; t <= 20; t++) {
         assertEquals(t, RetainedHudCache.clampOverlayMessageTime(t));
      }

      // toolHighlightTimer > 10 clamps to 11; 0..10 remain distinct
      int toolClamped = RetainedHudCache.clampToolHighlightTimer(11);
      for (int t = 12; t <= 40; t++) {
         assertEquals(toolClamped, RetainedHudCache.clampToolHighlightTimer(t));
      }
      for (int t = 0; t <= 10; t++) {
         assertEquals(t, RetainedHudCache.clampToolHighlightTimer(t));
      }

      // titleTime in constant-alpha stay window (fadeOut, stay + fadeOut] clamps to fadeOut + 1
      int fadeIn = 10, stay = 70, fadeOut = 20;
      int stayClamped = RetainedHudCache.clampTitleTime(fadeOut + 1, fadeIn, stay, fadeOut);
      for (int t = fadeOut + 1; t <= stay + fadeOut; t++) {
         assertEquals(stayClamped, RetainedHudCache.clampTitleTime(t, fadeIn, stay, fadeOut));
      }
      assertEquals(0, RetainedHudCache.clampTitleTime(0, fadeIn, stay, fadeOut));
      assertEquals(15, RetainedHudCache.clampTitleTime(15, fadeIn, stay, fadeOut));
      assertEquals(stay + fadeOut + 1, RetainedHudCache.clampTitleTime(stay + fadeOut + 1, fadeIn, stay, fadeOut));
   }
}
