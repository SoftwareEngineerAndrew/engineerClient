package io.github.aeterna.gpu;

/**
 * RenderTypeFeatureRenderer.Group's {@code canReorder} (= vanilla's {@code !strictlyOrdered}). Vanilla passes true for every phase
 * except the translucent one, whose submits are sorted back to front and must draw in that order; there, canReorder = true lets
 * getOrAddDraw append a submit to an EARLIER draw of the same render type (A,B,A becomes AA,B), which changes how translucent
 * surfaces blend over each other. So by default the gate returns vanilla's value unchanged; "Reorder Translucent Draws" (off by
 * default, not vanilla) restores the old forced-true behaviour as an A/B switch. Counters: every Group constructed, how many were
 * strictly ordered, how many of those were forced reorderable.
 */
public final class TranslucentReorderGate {
   // A/B: Entity Engine > Reorder Translucent Draws. Off = vanilla.
   public static volatile boolean reorderTranslucent = false;

   public static long groups;
   public static long strictGroups;
   public static long forcedGroups;

   private TranslucentReorderGate() {
   }

   /** Pure decision (tests): the canReorder a Group gets for vanilla's value, Aeterna's master switch and the A/B switch. */
   public static boolean decide(boolean vanillaCanReorder, boolean aeternaEnabled, boolean reorderTranslucent) {
      return vanillaCanReorder || aeternaEnabled && reorderTranslucent;
   }

   /** Group.<init> HEAD (counters are diagnostics only). */
   public static boolean canReorder(boolean vanillaCanReorder) {
      groups++;
      if (!vanillaCanReorder) {
         strictGroups++;
      }
      boolean out = decide(vanillaCanReorder, io.github.aeterna.Aeterna.enabled, reorderTranslucent);
      if (out != vanillaCanReorder) {
         forcedGroups++;
      }
      return out;
   }

   public static String describe() {
      return String.format(java.util.Locale.ROOT, "Reorder translucent %s | groups %d strict %d forced %d",
         reorderTranslucent ? "ON (not vanilla)" : "off (vanilla)", groups, strictGroups, forcedGroups);
   }

   public static String json() {
      return String.format(java.util.Locale.ROOT, "{\"reorderTranslucent\": %b, \"groups\": %d, \"strictGroups\": %d, \"forcedGroups\": %d}",
         reorderTranslucent, groups, strictGroups, forcedGroups);
   }
}
