package io.github.aeterna.gui;

/**
 * Capture cadence of the third-party (other mods') HUD layer, derived from what that content does instead of a fixed rate.
 *
 * Old (switch off, or content hash off): captured once per HUD tick (20 Hz); the content hash skips the GPU flush when nothing
 * changed. That caps mod HUDs that move between ticks (real-time timers, interpolated bars) at 20 FPS, and is the right rate for
 * everything else (mod HUD state changes on the client tick).
 *
 * Adaptive (HUD Engine > Adaptive Mod HUD Cadence):
 *  - tick mode = the old rule. When a tick's capture changed, one more capture later in the same tick probes for a change
 *    between ticks (at most once per {@code probeTicks} ticks, so content that only changes on ticks costs at most one extra
 *    capture per probe interval).
 *  - a probe that sees a change = content moves between ticks: frame mode, captured every frame (the hash still skips unchanged
 *    flushes; the layer's churn moves it out of the composite).
 *  - frame mode returns to tick mode after {@code quietTicks} ticks in a row with at most one change each (only tick-aligned or
 *    no movement), immediately on a volatile capture (its hash can't tell change from no change: every frame would flush), when
 *    the layer has nothing to capture, or when the switch / content hash goes off.
 * Pure state (no game classes): pinned by ThirdPartyCadenceTest. Render thread only.
 */
public final class ThirdPartyCadence {
   public static final int MODE_TICK = 0;
   public static final int MODE_FRAME = 1;

   public static final int EXIT_QUIET = 0;
   public static final int EXIT_VOLATILE = 1;
   public static final int EXIT_OFF = 2;
   public static final int EXIT_IDLE = 3;
   static final String[] EXIT_NAMES = {"quiet", "volatile", "off", "idle"};

   private static final int NO_TICK = Integer.MIN_VALUE;

   int mode = MODE_TICK;
   private int tick = NO_TICK;
   private int capturesThisTick;
   private int changesThisTick;
   private boolean probePending;
   private int lastProbeTick = NO_TICK;
   private int quietTicks;
   // last transition, for logs/overlay
   int lastExitReason = -1;
   int lastTransitionTick = NO_TICK;

   // monotonic counters (HUD Engine HUD rates via HudWaveStats, prof hudWave)
   long tickCaptures;
   long probeCaptures;
   long probeChanged;
   long frameCaptures;
   long intraTickChanges;
   long enters;
   long frameModeTicks;
   final long[] exits = new long[EXIT_NAMES.length];

   public int mode() {
      return this.mode;
   }

   public boolean probePending() {
      return this.probePending;
   }

   /**
    * Whether the layer should be captured this frame. {@code adaptive=false} is exactly the old rule
    * ({@link RetainedHudCache#shouldRebuildThirdPartyModHuds}) and leaves frame mode.
    */
   public boolean wantsCapture(boolean adaptive, boolean hasContent, int hudTick, int lastTick, boolean sleeping, int quietTicksLimit) {
      boolean base = RetainedHudCache.shouldRebuildThirdPartyModHuds(hasContent, hudTick, lastTick, sleeping);
      if (!adaptive) {
         if (this.mode == MODE_FRAME) {
            exit(EXIT_OFF, hudTick);
         }
         this.probePending = false;
         return base;
      }
      roll(hudTick, quietTicksLimit);
      return base || this.mode == MODE_FRAME || this.probePending;
   }

   /** Nothing can draw in the third-party slot this frame (no attached element): tick mode, no pending probe. */
   public void idle(int hudTick) {
      if (this.mode == MODE_FRAME) {
         exit(EXIT_IDLE, hudTick);
      }
      this.probePending = false;
   }

   /** A completed (not failed) capture of the layer. {@code changed} = the capture flushed new pixels. */
   public void onCapture(int hudTick, boolean changed, boolean volatileContent, int probeTicks) {
      if (hudTick != this.tick) {
         // capture in a tick wantsCapture hasn't seen (adaptive just turned on): start tracking it
         this.tick = hudTick;
         this.capturesThisTick = 0;
         this.changesThisTick = 0;
         this.probePending = false;
      }
      this.capturesThisTick++;
      boolean realChange = changed && !volatileContent;
      if (this.mode == MODE_FRAME) {
         this.frameCaptures++;
         if (volatileContent) {
            exit(EXIT_VOLATILE, hudTick);
            return;
         }
         if (realChange && ++this.changesThisTick >= 2) {
            this.intraTickChanges++;
         }
         return;
      }
      if (this.probePending && this.capturesThisTick > 1) {
         this.probeCaptures++;
         this.probePending = false;
         if (realChange) {
            this.probeChanged++;
            this.intraTickChanges++;
            this.changesThisTick++;
            this.mode = MODE_FRAME;
            this.quietTicks = 0;
            this.enters++;
            this.lastTransitionTick = hudTick;
         }
         return;
      }
      this.tickCaptures++;
      if (realChange) {
         this.changesThisTick++;
         if (this.lastProbeTick == NO_TICK || hudTick - this.lastProbeTick >= Math.max(1, probeTicks)) {
            this.probePending = true;
            this.lastProbeTick = hudTick;
         }
      }
   }

   public void reset() {
      this.mode = MODE_TICK;
      this.tick = NO_TICK;
      this.capturesThisTick = 0;
      this.changesThisTick = 0;
      this.probePending = false;
      this.lastProbeTick = NO_TICK;
      this.quietTicks = 0;
   }

   // a new HUD tick closes the previous one: frame mode counts it quiet (<= 1 change) or not
   private void roll(int hudTick, int quietTicksLimit) {
      if (hudTick == this.tick) {
         return;
      }
      if (this.tick != NO_TICK && this.mode == MODE_FRAME) {
         this.frameModeTicks++;
         this.quietTicks = this.changesThisTick <= 1 ? this.quietTicks + 1 : 0;
         if (this.quietTicks >= Math.max(1, quietTicksLimit)) {
            exit(EXIT_QUIET, hudTick);
         }
      }
      this.tick = hudTick;
      this.capturesThisTick = 0;
      this.changesThisTick = 0;
      this.probePending = false;
   }

   private void exit(int reason, int hudTick) {
      this.mode = MODE_TICK;
      this.quietTicks = 0;
      this.exits[reason]++;
      this.lastExitReason = reason;
      this.lastTransitionTick = hudTick;
   }

   long exitsTotal() {
      long n = 0L;
      for (long e : this.exits) {
         n += e;
      }
      return n;
   }
}
