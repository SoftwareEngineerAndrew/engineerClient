package io.github.aeterna;

import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;
import net.minecraft.world.entity.player.PlayerSkin;

/**
 * P66: SkinManager.createLookup, called while a player's skin is still downloading, returns a supplier that on EVERY get() does
 * future.getNow(empty).filter(secure test).orElse(default). PlayerInfo caches that supplier for the player's lifetime and
 * AbstractClientPlayer.getSkin calls it on every extract of every player (prof 1210-201252: 0.42% of render samples, all in
 * CompletableFuture.reportJoin, plus a capturing predicate per call). A CompletableFuture completes once, so after it completed
 * normally the supplier's answer is fixed (same object every time): it is taken once and then returned. Completion is checked
 * BEFORE the delegate runs, so a future finishing in between is only cached on the next call; an exceptional or cancelled future
 * is never cached (vanilla's getNow keeps throwing). Off-thread readers share the answer: PlayerSkin is an immutable record.
 */
public final class SkinLookupResolve implements Supplier<PlayerSkin> {
   public static volatile boolean enabled = true;

   public static long wrapped;
   public static long resolved;
   public static long pendingCalls;

   private final CompletableFuture<Optional<PlayerSkin>> future;
   private final Supplier<PlayerSkin> vanilla;
   private PlayerSkin answer;

   private SkinLookupResolve(CompletableFuture<Optional<PlayerSkin>> future, Supplier<PlayerSkin> vanilla) {
      this.future = future;
      this.vanilla = vanilla;
   }

   public static Supplier<PlayerSkin> wrap(CompletableFuture<Optional<PlayerSkin>> future, Supplier<PlayerSkin> vanilla) {
      if (!enabled || future == null || vanilla == null) {
         return vanilla;
      }
      wrapped++;
      return new SkinLookupResolve(future, vanilla);
   }

   @Override
   public PlayerSkin get() {
      PlayerSkin a = answer;
      if (a != null) {
         return a;
      }
      boolean done = future.isDone() && !future.isCompletedExceptionally();
      PlayerSkin s = vanilla.get();
      if (done && s != null) {
         answer = s;
         resolved++;
      } else {
         pendingCalls++;
      }
      return s;
   }

   public static final String[] COUNTERS = {"wrapped", "resolved", "pendingCalls"};

   public static long[] counters() {
      return new long[] {wrapped, resolved, pendingCalls};
   }
}
