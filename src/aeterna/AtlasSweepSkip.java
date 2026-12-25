package io.github.aeterna;

/**
 * P65: vanilla DynamicAtlasAllocator.endFrame (the GUI item atlas, every frame) walks every used slot with removeIf to free the
 * ones marked discardAfterFrame (prof 1210-201252: 0.64% of render-thread samples, all in the HashMap walk). The mark is set only
 * by getOrAllocate(key, true) (26.3 javap: the only true writes are its OR on a hit and its store on a new slot) and the sweep's
 * own lambda resets it; Polydium touches only the slot's externalState. So with no discard request since the last sweep, no slot
 * can match and the sweep frees nothing: skipped. One flag per allocator (AtlasSweepSkipMixin).
 */
public final class AtlasSweepSkip {
   public static volatile boolean enabled = true;

   public static long swept;
   public static long skipped;
   public static long discardRequests;

   private AtlasSweepSkip() {
   }

   public static final String[] COUNTERS = {"swept", "skipped", "discardRequests"};

   public static long[] counters() {
      return new long[] {swept, skipped, discardRequests};
   }

   public static String line() {
      return "Atlas sweep skip " + (enabled ? "on" : "off") + " swept " + swept + " skipped " + skipped + " discards " + discardRequests;
   }
}
