package io.github.aeterna.prof;

import java.util.Locale;
import net.minecraft.SharedConstants;

/**
 * Two legs of every server packet's visual latency (latency audit L3 first leg + L4). Observation only: nothing is sent, held or
 * reordered.
 *  - queueWait: netty arrival of a server tick's ping -> the ServerTickMarker queued right behind it handled on the client thread.
 *    That is exactly how long the tick's packets waited: Minecraft.runTick drains the queue once per frame, before its tick loop
 *    (javap, 26.3), so this is the frame-gated part.
 *  - tickPhase: client tick start - netty arrival of the newest server tick, once per new server tick. What Minecraft applies only
 *    in a client tick (entity lerp steps, particle adds, block entity ticks) waits this long after arriving.
 * Hypixel stamps one server tick per ping packet (ServerUtils.onPacket); other servers use the packet-burst estimate. Client
 * thread only. Reset at each /aeterna prof start.
 */
public final class NetLatency {
   /** log2 microsecond buckets: 0 = under 1 us, b = [2^(b-1), 2^b) us; the last also holds everything longer (about 2 s up). */
   public static final int WAIT_BUCKETS = 23;
   /** one tick in 1 ms bins (the reported unit) + an overflow bin: the client tick came a whole tick or more after the data. */
   public static final int PHASE_BINS = SharedConstants.MILLIS_PER_TICK + 1;

   static final long[] WAIT = new long[WAIT_BUCKETS];
   static final long[] PHASE = new long[PHASE_BINS];
   static long waitN;
   static long waitSumNs;
   static long waitMaxNs;
   static long phaseN;
   static long phaseSumNs;
   static long phaseMaxNs;

   private NetLatency() {
   }

   public static void queueWait(long ns) {
      if (ns < 0L) {
         ns = 0L;
      }
      long us = ns / 1000L;
      int b = us == 0L ? 0 : Math.min(WAIT_BUCKETS - 1, 64 - Long.numberOfLeadingZeros(us));
      WAIT[b]++;
      waitN++;
      waitSumNs += ns;
      if (ns > waitMaxNs) {
         waitMaxNs = ns;
      }
   }

   public static void tickPhase(long ns) {
      if (ns < 0L) {
         ns = 0L;
      }
      PHASE[(int)Math.min(PHASE_BINS - 1, ns / 1_000_000L)]++;
      phaseN++;
      phaseSumNs += ns;
      if (ns > phaseMaxNs) {
         phaseMaxNs = ns;
      }
   }

   public static void resetSession() {
      java.util.Arrays.fill(WAIT, 0L);
      java.util.Arrays.fill(PHASE, 0L);
      waitN = waitSumNs = waitMaxNs = 0L;
      phaseN = phaseSumNs = phaseMaxNs = 0L;
   }

   /** Upper bound (us) of the bucket holding quantile q; the last bucket reports the max. -1 = no samples. */
   static long waitQuantileUs(double q) {
      int b = bucketOf(WAIT, waitN, q);
      if (b < 0) {
         return -1L;
      }
      return b == WAIT_BUCKETS - 1 ? waitMaxNs / 1000L : 1L << b;
   }

   /** Upper bound (ms) of the bin holding quantile q; the overflow bin reports the max. -1 = no samples. */
   static long phaseQuantileMs(double q) {
      int b = bucketOf(PHASE, phaseN, q);
      if (b < 0) {
         return -1L;
      }
      return b == PHASE_BINS - 1 ? phaseMaxNs / 1_000_000L : b + 1L;
   }

   private static int bucketOf(long[] h, long n, double q) {
      if (n == 0L) {
         return -1;
      }
      long need = Math.max(1L, (long)Math.ceil(q * n));
      long seen = 0L;
      for (int i = 0; i < h.length; i++) {
         seen += h[i];
         if (seen >= need) {
            return i;
         }
      }
      return h.length - 1;
   }

   public static String json() {
      StringBuilder sb = new StringBuilder(1024);
      sb.append("{\"queueWait\": {\"n\": ").append(waitN)
         .append(", \"avgUs\": ").append(waitN == 0L ? 0L : waitSumNs / waitN / 1000L)
         .append(", \"p50UsAtMost\": ").append(waitQuantileUs(0.5))
         .append(", \"p90UsAtMost\": ").append(waitQuantileUs(0.9))
         .append(", \"p99UsAtMost\": ").append(waitQuantileUs(0.99))
         .append(", \"maxUs\": ").append(waitMaxNs / 1000L)
         .append(", \"log2UsHist\": [");
      for (int i = 0; i < WAIT_BUCKETS; i++) {
         sb.append(i > 0 ? ", " : "").append(WAIT[i]);
      }
      sb.append("]}, \"tickPhase\": {\"n\": ").append(phaseN)
         .append(", \"avgMs\": ").append(String.format(Locale.ROOT, "%.2f", phaseN == 0L ? 0.0 : phaseSumNs / (double)phaseN / 1e6))
         .append(", \"p50MsAtMost\": ").append(phaseQuantileMs(0.5))
         .append(", \"p90MsAtMost\": ").append(phaseQuantileMs(0.9))
         .append(", \"maxMs\": ").append(String.format(Locale.ROOT, "%.2f", phaseMaxNs / 1e6))
         .append(", \"lateTicks\": ").append(PHASE[PHASE_BINS - 1])
         .append(", \"msHist\": [");
      for (int i = 0; i < PHASE_BINS; i++) {
         sb.append(i > 0 ? ", " : "").append(PHASE[i]);
      }
      return sb.append("]}}").toString();
   }

   public static String hudLine() {
      return String.format(Locale.ROOT, "Lat queue p50<=%dus p99<=%dus max %.1fms | tick phase avg %.1fms p90<=%dms late %d (n %d)",
         waitQuantileUs(0.5), waitQuantileUs(0.99), waitMaxNs / 1e6, phaseN == 0L ? 0.0 : phaseSumNs / (double)phaseN / 1e6,
         phaseQuantileMs(0.9), PHASE[PHASE_BINS - 1], phaseN);
   }
}
