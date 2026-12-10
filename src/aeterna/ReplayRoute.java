package io.github.aeterna;

import java.util.Locale;
import org.jspecify.annotations.Nullable;

// Replay gate route of one keyed state class. The gate (StateKey compare, then recording / replaying the submits) pays off only
// where the replays it enables save more than the compares and recordings cost, which depends on the class's draw path and moves
// with it, so it is measured. Per gated entity, against submitting it the vanilla way:
//   net = h * (V - R) - G - m * (C - V)
// G the compare; V, R, C what an entity's submit plus the prepare of the submits it made cost when submitted plainly, replayed,
// recorded; h, m the share of gated entities replayed, recorded. net < 0 routes the class to vanilla: no compare, nothing recorded
// (RenderStateCache.replayGate's gate-off branch, which is vanilla's submit). A vanilla-routed class is gated again for
// Tunables.replayRouteProbeFrames frames every Tunables.replayRouteProbeEvery, so a change in any term brings it back.
// Measuring is sampled: only on every Tunables.replayRouteSampleEvery-th frame (and probe frames) are the compare, submit and
// prepare timed; each term is a sum over those frames smoothed over Tunables.replayRouteWindow of them (a running mean until then).
public final class ReplayRoute {
   // gated frames before a class's terms are steady: the first fills the key (never equal), the second records what the third replays
   static final int WARMUP = 2;
   static final int PLAIN = StateKey.SUB_PLAIN;
   static final int RECORD = StateKey.SUB_RECORD;
   static final int REPLAY = StateKey.SUB_REPLAY;

   // Render Engine > Visuals > Route Replay By Cost. Off = every keyed class gated every frame (measured all the same).
   public static volatile boolean enabled = true;

   private static ReplayRoute[] all = new ReplayRoute[16];
   private static int count;
   // some class is timed this frame: the submit wrap looks its state's route up only then
   public static boolean anyMeasuring;
   // set during a timed entity submit: the submit records created take it (HintHolder.aeterna$costSlot), their prepare is timed into it
   public static @Nullable Object owner;
   private static Slot[] slots = new Slot[64];
   private static int slotsUsed;
   // System.nanoTime calls made for routing (2 per timed region) and what one costs here (measured once)
   public static long timerCalls;
   private static double nanoTimeNs = Double.NaN;

   final String name;
   boolean gate = true;
   // this frame: the gate runs (gate route or a probe), the costs are timed, the compare / rate terms are timed (steady gated frames)
   boolean gateRuns = true;
   boolean measuring;
   boolean rateMeasured;
   // consecutive frames the gate ran for this class
   int run;
   // this frame's sums
   long fGated;
   long fGateNs;
   final long[] fSubs = new long[3];
   final long[] fNs = new long[3];
   // smoothed sums per measured frame and how many frames went into each
   double eGated;
   double eGateNs;
   double eReplays;
   double eRecords;
   long rateSamples;
   final double[] eN = new double[3];
   final double[] eNs = new double[3];
   final long[] costSamples = new long[3];
   double net = Double.NaN;
   public long toVanilla;
   public long toGate;
   public long vanillaFrames;
   public long gateFrames;

   ReplayRoute(String name) {
      this.name = name;
   }

   static synchronized void register(ReplayRoute r) {
      if (count == all.length) {
         all = java.util.Arrays.copyOf(all, count * 2);
      }
      all[count++] = r;
   }

   /** Per keyed class's expected saving of the gate per gated entity, ns (negative = the gate costs more than vanilla). */
   static double net(double g, double h, double m, double v, double r, double c) {
      return h * (v - r) - g - m * (c - v);
   }

   /** RenderStateCache.newFrame: folds what the last frame measured, re-decides every route and sets this frame's flags. */
   static void newFrame(long frame) {
      int every = Math.max(1, Tunables.replayRouteSampleEvery);
      int probeEvery = Math.max(1, Tunables.replayRouteProbeEvery);
      int probeFrames = Math.max(WARMUP + 1, Tunables.replayRouteProbeFrames);
      boolean sample = frame % every == 0L;
      boolean probe = frame % probeEvery < probeFrames;
      boolean any = false;
      for (int i = 0; i < count; i++) {
         ReplayRoute r = all[i];
         if (r.measuring) {
            r.fold();
         }
         r.decide();
         r.frame(sample, probe);
         any |= r.measuring;
      }
      anyMeasuring = any;
      for (int i = 0; i < slotsUsed; i++) {
         slots[i].route = null;
      }
      slotsUsed = 0;
      owner = null;
   }

   void frame(boolean sample, boolean probe) {
      boolean probing = enabled && !this.gate && probe;
      this.gateRuns = !enabled || this.gate || probing;
      this.run = this.gateRuns ? this.run + 1 : 0;
      this.rateMeasured = this.gateRuns && this.run > WARMUP && (sample || probing);
      this.measuring = sample || this.rateMeasured;
      if (this.gateRuns) {
         this.gateFrames++;
      } else {
         this.vanillaFrames++;
      }
   }

   private static double ew(double e, double x, long n) {
      // running mean of the first window samples, then exponential with the window's weight
      double a = 1.0 / Math.min(n, Math.max(1, Tunables.replayRouteWindow));
      return e + a * (x - e);
   }

   void fold() {
      if (this.rateMeasured && this.fGated > 0L) {
         long n = ++this.rateSamples;
         this.eGated = ew(this.eGated, this.fGated, n);
         this.eGateNs = ew(this.eGateNs, this.fGateNs, n);
         this.eReplays = ew(this.eReplays, this.fSubs[REPLAY], n);
         this.eRecords = ew(this.eRecords, this.fSubs[RECORD], n);
      }
      for (int k = 0; k < 3; k++) {
         if (this.fSubs[k] > 0L) {
            long n = ++this.costSamples[k];
            this.eN[k] = ew(this.eN[k], this.fSubs[k], n);
            this.eNs[k] = ew(this.eNs[k], this.fNs[k], n);
         }
         this.fSubs[k] = 0L;
         this.fNs[k] = 0L;
      }
      this.fGated = 0L;
      this.fGateNs = 0L;
   }

   double cost(int kind) {
      return this.costSamples[kind] == 0L ? Double.NaN : this.eNs[kind] / this.eN[kind];
   }

   double hitRate() {
      return this.rateSamples == 0L ? Double.NaN : this.eReplays / this.eGated;
   }

   double recordRate() {
      return this.rateSamples == 0L ? Double.NaN : this.eRecords / this.eGated;
   }

   double gateCost() {
      return this.rateSamples == 0L ? Double.NaN : this.eGateNs / this.eGated;
   }

   // keeps the route while a term it needs is unmeasured: the gate (G, rates), vanilla (V), and R / C once they occur
   void decide() {
      double g = this.gateCost();
      double v = this.cost(PLAIN);
      double h = this.hitRate();
      double m = this.recordRate();
      if (Double.isNaN(g) || Double.isNaN(v)) {
         return;
      }
      double r = h > 0.0 ? this.cost(REPLAY) : 0.0;
      double c = m > 0.0 ? this.cost(RECORD) : 0.0;
      if (Double.isNaN(r) || Double.isNaN(c)) {
         return;
      }
      this.net = net(g, h, m, v, r, c);
      boolean gate = this.net >= 0.0;
      if (gate != this.gate) {
         if (gate) {
            this.toGate++;
         } else {
            this.toVanilla++;
         }
         this.gate = gate;
      }
   }

   /** RenderStateCache.replayGate on a timed frame: one compare of this class took ns. */
   void gated(long ns) {
      this.fGated++;
      this.fGateNs += ns;
      timerCalls += 2;
   }

   /** The entity submit wrap: a timed live state's route this frame, null = not timed. */
   public static @Nullable ReplayRoute measuringFor(Object state) {
      if (!(state instanceof SubmitHolder holder) || !holder.aeterna$liveRefresh()) {
         return null;
      }
      StateKey.Plan p = StateKey.planOf(state.getClass());
      ReplayRoute r = p == null ? null : p.route;
      return r != null && r.measuring ? r : null;
   }

   /** A slot the submits of one timed entity carry to their prepare (its kind is known once the submit returns). */
   public static Slot acquire(ReplayRoute route) {
      if (slotsUsed == slots.length) {
         slots = java.util.Arrays.copyOf(slots, slotsUsed * 2);
      }
      Slot s = slots[slotsUsed];
      if (s == null) {
         s = slots[slotsUsed] = new Slot();
      }
      slotsUsed++;
      s.route = route;
      s.kind = -1;
      return s;
   }

   /** The entity submit wrap, after the submit: what it was and what it took. */
   public static void submitted(Slot slot, int kind, long ns) {
      ReplayRoute r = slot.route;
      slot.kind = kind;
      if (r != null) {
         r.fSubs[kind]++;
         r.fNs[kind] += ns;
         timerCalls += 2;
      }
   }

   /** A prepare wrap: preparing one submit of a timed entity took ns. */
   public static void prepared(Object slot, long ns) {
      Slot s = (Slot)slot;
      ReplayRoute r = s.route;
      if (r != null && s.kind >= 0) {
         r.fNs[s.kind] += ns;
         timerCalls += 2;
      }
   }

   public static final class Slot {
      @Nullable ReplayRoute route;
      int kind = -1;
   }

   static double nanoTimeNs() {
      if (Double.isNaN(nanoTimeNs)) {
         long sink = 0L;
         for (int i = 0; i < 20_000; i++) {
            sink += System.nanoTime();
         }
         long t0 = System.nanoTime();
         for (int i = 0; i < 100_000; i++) {
            sink += System.nanoTime();
         }
         nanoTimeNs = (System.nanoTime() - t0) / 100_000.0 + (sink == 42L ? 1e-9 : 0.0);
      }
      return nanoTimeNs;
   }

   /** Timing cost of routing per frame, ns (prof / HUD). */
   static double overheadNsPerFrame() {
      long frames = Math.max(1L, LiveStateStats.frames);
      return timerCalls * nanoTimeNs() / frames;
   }

   private static String fmt(double v) {
      return Double.isNaN(v) ? "-" : String.format(Locale.ROOT, "%.0f", v);
   }

   /** "G net +123ns" for one class (Entity States HUD). */
   String hudText() {
      return (this.gate ? "G" : "V") + " net " + (Double.isNaN(this.net) ? "?" : String.format(Locale.ROOT, "%+.0fns", this.net))
         + (this.toGate + this.toVanilla > 0L ? " sw " + this.toVanilla + "/" + this.toGate : "");
   }

   String json() {
      return String.format(Locale.ROOT,
         "{\"route\": \"%s\", \"netNs\": %s, \"gateNs\": %s, \"vanillaNs\": %s, \"replayNs\": %s, \"recordNs\": %s, \"hitRate\": %s, \"recordRate\": %s, "
            + "\"gatedPerFrame\": %s, \"toVanilla\": %d, \"toGate\": %d, \"gateFrames\": %d, \"vanillaFrames\": %d}",
         this.gate ? "gate" : "vanilla", num(this.net), num(this.gateCost()), num(this.cost(PLAIN)), num(this.cost(REPLAY)), num(this.cost(RECORD)),
         num(this.hitRate()), num(this.recordRate()), num(this.rateSamples == 0L ? Double.NaN : this.eGated), this.toVanilla, this.toGate,
         this.gateFrames, this.vanillaFrames);
   }

   private static String num(double v) {
      return Double.isNaN(v) ? "null" : String.format(Locale.ROOT, "%.3f", v);
   }

   /** Entity States HUD: switch, sampling, timing overhead. */
   public static String hudLine() {
      return String.format(Locale.ROOT, "route %s 1/%df ovh %.0fns/f", enabled ? "on" : "OFF", Tunables.replayRouteSampleEvery, overheadNsPerFrame());
   }

   /** Routing summary for prof: switch, sampling, timing overhead. */
   public static String summaryJson() {
      return String.format(Locale.ROOT,
         "{\"enabled\": %s, \"sampleEvery\": %d, \"window\": %d, \"probeEvery\": %d, \"probeFrames\": %d, \"nanoTimeNs\": %.1f, \"timerCalls\": %d, \"overheadNsPerFrame\": %.1f}",
         enabled, Tunables.replayRouteSampleEvery, Tunables.replayRouteWindow, Tunables.replayRouteProbeEvery, Tunables.replayRouteProbeFrames,
         nanoTimeNs(), timerCalls, overheadNsPerFrame());
   }
}
