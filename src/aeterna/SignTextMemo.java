package io.github.aeterna;

/**
 * P26: MoreCulling 1.9.2's CullingUtils.cullSignText asks isSignTextEmpty (javap @10) for every sign every frame, which builds
 * getString() for every line. SignText's messages list is final and edits create a new SignText, so the answer is fixed per
 * object except through translatable components, which resolve via the current language: the memo is stored on the SignText
 * (Holder) under an epoch bumped after every Language.inject (LanguageInjectSignMemoMixin; every resource reload injects).
 * Render thread only.
 */
public final class SignTextMemo {
   public static volatile boolean enabled = true;
   // starts at 1: a fresh SignText's epoch field is 0 = unknown
   private static int epoch = 1;

   public static long hits;
   public static long misses;
   public static long reloads;

   public interface Holder {
      int aeterna$signEmptyEpoch();

      boolean aeterna$signEmpty();

      void aeterna$setSignEmpty(int epoch, boolean empty);
   }

   private SignTextMemo() {
   }

   public static int epoch() {
      return epoch;
   }

   /** After Language.inject: the language translatable lines resolve through just changed. */
   public static void invalidate() {
      epoch++;
      reloads++;
   }

   public static final String[] COUNTERS = {"hits", "misses", "reloads"};

   public static long[] counters() {
      return new long[] {hits, misses, reloads};
   }

   public static String line() {
      return "Sign empty memo " + (enabled ? "on" : "off") + " hits " + hits + " misses " + misses;
   }
}
