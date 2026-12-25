package io.github.aeterna;

/**
 * P64: vanilla Player.tick asks ItemStack.matches(lastItemInMainHand, mainHand) every tick (javap @272) to notice a hand swap.
 * lastItemInMainHand is a copy, so the two are never the same object and the check deep-compares every component; on Skyblock
 * items (long lore, custom data) that was 0.36 us/frame, ~45 us on each tick frame (prof 1210-201252, LocalPlayer.tick).
 *
 * <p>The answer is a function of (item, count, components) of both stacks. item and components are final fields; count is
 * written only by setCount; every write to a PatchedDataComponentMap's patch map happens after its ensureMapOwnership (javap: set,
 * remove, applyPatch, restorePatch, clearPatch; every map is built copy-on-write), which bumps the map's ComponentVersionHolder version (PatchedDataComponentMapMixin). Component values
 * are immutable by vanilla's contract, and a mutated shared value would be equally invisible to vanilla's own compare (copy()
 * shares values). So: same two objects, same counts, same write stamps = same answer as last time. Per-player memo fields
 * (PlayerHandStackMemoMixin): a ServerPlayer's tick runs on the integrated server thread.
 */
public final class HandStackMemo {
   public static volatile boolean enabled = true;

   public static long hits;
   public static long misses;

   private HandStackMemo() {
   }

   public static final String[] COUNTERS = {"hits", "misses"};

   public static long[] counters() {
      return new long[] {hits, misses};
   }

   public static String line() {
      return "Hand stack memo " + (enabled ? "on" : "off") + " hits " + hits + " misses " + misses;
   }
}
