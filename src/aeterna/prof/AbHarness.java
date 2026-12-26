package io.github.aeterna.prof;

import adm.ec.settings.impl.BooleanSetting;
import adm.ec.events.core.SubscribeWhile;
import io.github.aeterna.Aeterna;
import io.github.aeterna.Tunables;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.SplittableRandom;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import net.minecraft.util.Util;
import org.jspecify.annotations.Nullable;

/**
 * /aeterna prof auto: one prof session that measures every shipped Performance toggle at once (randomized factorial A/B).
 * Time is cut into blocks (Tunables.abBlockMs). Each block forces every fast factor (AbFactors) ON or OFF independently with
 * P_ON through BooleanSetting.abOverride (memory only, never saved or shown), skips frames that start within
 * Tunables.abSettleMs of the switch, and averages per-frame metrics over the rest. Slow factors are redrawn only at the start
 * of a segment (every Tunables.abSlowHoldMs); when one actually changes, frames before Tunables.abSlowSettleMs has passed are
 * not counted in any block. A block also ends when the context group changes, so no block mixes areas or screens.
 * Every block is streamed to aeterna-prof-<start>.ab-blocks.partial.jsonl as it closes (design header first, flushed per line,
 * on a writer thread), so a crash keeps everything up to the last block; a finished run renames it next to its prof dump.
 * At the end AbAnalysis fits ON-minus-OFF effects (nested under parents) with model and segment-clustered standard errors.
 * Assignments are independent random draws, so scene changes cannot pose as a factor's effect; they only add noise.
 * Render (client) thread only, except the stream writer and the final fit, which work on copied, immutable data.
 */
public final class AbHarness {
   private AbHarness() {}

   // balanced on/off minimises every effect's standard error in a two-level design (derived, not tuned)
   static final double P_ON = 0.5;
   // nearest-rank 99th percentile (the definition of p99)
   private static final double P99 = 0.99;
   static final int SCHEMA = 2;
   private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("MMdd-HHmmss");

   static final int CTX_DC = 0, CTX_BOSS = 1, CTX_HUB = 2, CTX_DH = 3, CTX_PI = 4, CTX_CLICK = 5, CTX_SCREEN = 6, CTX_OTHER = 7, CTX_LOAD = 8;
   static final String[] CTX_NAMES = {"DC", "BOSS", "HUB", "DH", "PI", "CLICK", "SCREEN", "OTHER", "LOAD"};

   static final String[] CORE_NAMES = {"tickUs", "pollEventsUs", "extractWorldUs", "extractGuiUs", "worldSubmitUs", "hudCaptureUs", "presentWaitUs",
      "presentSubmitUs"};
   static final int M_FRAME = 0, M_P99 = 1, M_GPU = 2, M_ALLOC = 3, M_DRAWS = 4, M_CORE0 = 5;

   /** The one place CORE_NAMES maps to counter fields (A/B blocks and prof windows both accumulate through it). */
   static void addCore(long[] acc, ProfCounters c) {
      acc[0] += c.tickNs;
      acc[1] += c.pollEventsNs;
      acc[2] += c.extractWorldNs;
      acc[3] += c.extractGuiNs;
      acc[4] += c.worldSubmitNs;
      acc[5] += c.hudCaptureNs;
      acc[6] += c.presentWaitNs;
      acc[7] += c.presentSubmitNs;
   }
   static final int M_PH0 = M_CORE0 + CORE_NAMES.length;
   static final int M_GPASS0 = M_PH0 + ProfPhases.COUNT;
   static final int METRICS = M_GPASS0 + ProfPassBucket.COUNT;
   static final String[] METRIC_NAMES = metricNames();
   static final String[] COV_NAMES = {"entities", "players", "camRotDeg", "camMove"};

   // --- read by the A/B Run HUD (same thread)
   public static boolean running;
   public static int blocksKept;
   public static int blocksDropped;
   public static int blocksSettling;
   public static int blocksUnfocused;
   // blocks an engine reported as not either arm's cost (taint(); e.g. a Terrain Draw tripwire fallback inside it)
   public static int blocksTainted;
   public static int factorCount;
   public static int slowCount;
   public static int unclassifiedCount;
   public static int segment;
   public static int currentCtx = CTX_OTHER;
   private static long runStartNs;
   private static long runSeconds;
   private static String runTs = "";

   private static AbFactors.Factor[] factors = new AbFactors.Factor[0];
   private static int[] fastIdx = new int[0];
   private static int[] slowIdx = new int[0];
   private static boolean[] on = new boolean[0];
   private static int[] onBlocks = new int[0];
   private static List<AbFactors.Skipped> skipped = new ArrayList<>();
   private static AbAnalysis.@Nullable Spec spec;
   private static SplittableRandom rng = new SplittableRandom(0L);
   private static long seed;
   private static long blockNs;
   private static long settleNs;
   private static long slowHoldNs;
   private static long slowSettleNs;
   private static int blockMsUsed;
   private static int settleMsUsed;
   private static int slowHoldMsUsed;
   private static int slowSettleMsUsed;
   private static int blockSeq;
   private static int loadSkips;
   private static int slowFlips;
   private static long lastSegNs;
   private static long lastSlowFlipNs;
   private static long settleUntilNs;
   private static boolean segFlip;
   private static final ArrayList<AbBlock> BLOCKS = new ArrayList<>();
   private static @Nullable ExecutorService writer;
   private static @Nullable Stream stream;

   // --- current block
   private static boolean recording;
   private static long blockStartNs;
   private static long countFromNs;
   private static int blockCtx = -1;
   private static String blockCtxKey = "";
   private static boolean blockFocused;
   private static @org.jspecify.annotations.Nullable String blockTaint;
   private static int frames;
   private static int settleFrames;
   private static long sumFrameNs;
   private static long sumAlloc;
   private static long sumDraws;
   private static final long[] SUM_CORE = new long[CORE_NAMES.length];
   private static final long[] SUM_PHASE = new long[ProfPhases.COUNT];
   private static final long[] SUM_GPASS = new long[ProfPassBucket.COUNT];
   private static long sumGpuNs;
   private static int gpuFrames;
   private static double sumEntities;
   private static double sumCamRot;
   private static double sumCamMove;
   private static int players;
   // per-frame durations of the counted frames, for p99; grows by doubling (capacity only, no effect on results)
   private static long[] frameBuf = new long[4096];
   private static boolean havePose;
   private static float lastYRot;
   private static float lastXRot;
   private static double lastX;
   private static double lastY;
   private static double lastZ;

   private static String[] metricNames() {
      String[] n = new String[METRICS];
      n[M_FRAME] = "frameUs";
      n[M_P99] = "p99Us";
      n[M_GPU] = "gpuUs";
      n[M_ALLOC] = "allocKB";
      n[M_DRAWS] = "draws";
      System.arraycopy(CORE_NAMES, 0, n, M_CORE0, CORE_NAMES.length);
      for (int i = 0; i < ProfPhases.COUNT; i++) {
         n[M_PH0 + i] = "ph." + ProfPhases.NAMES[i];
      }
      for (int i = 0; i < ProfPassBucket.COUNT; i++) {
         n[M_GPASS0 + i] = "gpu." + ProfPassBucket.NAMES[i];
      }
      return n;
   }

   /** Context group of a prof context ("screen" simple class name, area/phase name as AeternaProfiler.updateTickContext builds it). */
   static int ctxGroup(String screen, String area) {
      switch (screen) {
         case "none":
            return switch (area) {
               case "DungeonClear" -> CTX_DC;
               case "DungeonBoss", "P3Sim" -> CTX_BOSS;
               case "Hub" -> CTX_HUB;
               case "DungeonHub" -> CTX_DH;
               case "PrivateIsland" -> CTX_PI;
               default -> CTX_OTHER;
            };
         case "AdmClickGui", "MenuScreen":
            return CTX_CLICK;
         case "LevelLoadingScreen", "ReceivingLevelScreen", "ConnectScreen", "ProgressScreen", "GenericMessageScreen", "DisconnectedScreen":
            return CTX_LOAD;
         default:
            return CTX_SCREEN;
      }
   }

   /** Pure check of the timing tunables; null when usable. */
   static @Nullable String checkTimings(int blockMs, int settleMs, int slowHoldMs, int slowSettleMs) {
      if (settleMs >= blockMs) {
         return "A/B Settle (" + settleMs + " ms) must be shorter than A/B Block (" + blockMs + " ms)";
      }
      if (slowHoldMs < blockMs) {
         return "A/B Slow Hold (" + slowHoldMs + " ms) must be at least A/B Block (" + blockMs + " ms): slow toggles are redrawn at block starts";
      }
      if (slowSettleMs >= slowHoldMs) {
         return "A/B Slow Settle (" + slowSettleMs + " ms) must be shorter than A/B Slow Hold (" + slowHoldMs + " ms), or no frame after a slow switch counts";
      }
      return null;
   }

   /** Resolves factors and checks the tunables before the prof session starts; returns an error message or null. */
   // scope of the prepared run and its screening round (0 = not a screening run); render thread
   static AbFactors.Scope scope = AbFactors.Scope.ALL;
   static int screenRound;

   static @Nullable String prepare(long seedArg) {
      return prepare(seedArg, AbFactors.Scope.ALL, 0);
   }

   static @Nullable String prepare(long seedArg, AbFactors.Scope sc, int round) {
      if (running) {
         return "an A/B run is already active";
      }
      List<String> leaked = new ArrayList<>();
      int n = AbFactors.clearLeakedOverrides(leaked);
      if (n > 0) {
         Aeterna.LOG.warn("[AB][LEAK] cleared={} at=prepare settings={}", n, leaked);
      }
      int b = Tunables.abBlockMs;
      int st = Tunables.abSettleMs;
      int sh = Tunables.abSlowHoldMs;
      int ss = Tunables.abSlowSettleMs;
      String bad = checkTimings(b, st, sh, ss);
      if (bad != null) {
         return bad;
      }
      AbFactors.Resolved r = AbFactors.resolve(sc);
      if (!r.stale().isEmpty()) {
         for (String k : r.stale()) {
            Aeterna.LOG.error("[AB][STALE] key=\"{}\" (AbFactors names a Performance setting that does not exist: renamed or removed)", k);
         }
         return "AbFactors names " + r.stale().size() + " setting(s) that no longer exist: " + String.join(", ", r.stale());
      }
      if (r.factors().isEmpty()) {
         return "no Performance toggles to test";
      }
      skipped = r.skipped();
      factors = r.factors().toArray(new AbFactors.Factor[0]);
      scope = sc;
      screenRound = round;
      Aeterna.LOG.info("[AB][SCOPE] mode={} label={} round={} factors={} only={}", sc.mode(), sc.label(), round, factors.length, sc.only());
      int f = factors.length;
      on = new boolean[f];
      onBlocks = new int[f];
      int slow = 0;
      int unclassified = 0;
      for (AbFactors.Factor x : factors) {
         slow += x.slow() ? 1 : 0;
         unclassified += x.classified() ? 0 : 1;
      }
      fastIdx = new int[f - slow];
      slowIdx = new int[slow];
      String[] ids = new String[f];
      int[][] anc = new int[f][];
      boolean[] slowBits = new boolean[f];
      for (int i = 0, fi = 0, si = 0; i < f; i++) {
         AbFactors.Factor x = factors[i];
         if (x.slow()) {
            slowIdx[si++] = i;
         } else {
            fastIdx[fi++] = i;
         }
         on[i] = x.raw();
         ids[i] = x.id();
         anc[i] = x.ancestors();
         slowBits[i] = x.slow();
      }
      spec = new AbAnalysis.Spec(ids, anc, slowBits, METRIC_NAMES, COV_NAMES, CTX_NAMES, CTX_LOAD);
      factorCount = f;
      slowCount = slow;
      unclassifiedCount = unclassified;
      seed = seedArg != 0L ? seedArg : System.nanoTime();
      rng = new SplittableRandom(seed);
      blockMsUsed = b;
      settleMsUsed = st;
      slowHoldMsUsed = sh;
      slowSettleMsUsed = ss;
      blockNs = b * 1_000_000L;
      settleNs = st * 1_000_000L;
      slowHoldNs = sh * 1_000_000L;
      slowSettleNs = ss * 1_000_000L;
      return null;
   }

   /** Starts randomizing; the prof session is already active. */
   static void begin(long nowNs, int seconds, int ctx, String ctxKey) {
      BLOCKS.clear();
      blocksKept = 0;
      blocksDropped = 0;
      blocksSettling = 0;
      blocksUnfocused = 0;
      blocksTainted = 0;
      loadSkips = 0;
      blockSeq = 0;
      segment = 0;
      slowFlips = 0;
      lastSegNs = Long.MIN_VALUE;
      lastSlowFlipNs = Long.MIN_VALUE;
      settleUntilNs = Long.MIN_VALUE;
      segFlip = false;
      havePose = false;
      runStartNs = nowNs;
      runSeconds = seconds;
      runTs = LocalDateTime.now().format(TS);
      running = true;
      Minecraft mc = Minecraft.getInstance();
      Aeterna.LOG.info(
         "[AB][START] seed={} factors={} slow={} unclassified={} skipped={} blockMs={} settleMs={} slowHoldMs={} slowSettleMs={} seconds={} pOn={} fpsLimit={} vsync={}",
         seed, factors.length, slowCount, unclassifiedCount, skipped.size(), blockMsUsed, settleMsUsed, slowHoldMsUsed, slowSettleMsUsed, seconds, P_ON,
         mc.options.framerateLimit().get(), mc.options.enableVsync().get());
      for (int i = 0; i < factors.length; i++) {
         AbFactors.Factor x = factors[i];
         Aeterna.LOG.info("[AB][FACTOR] i={} id={} key=\"{}\" settings={} slow={} classified={} raw={} parents={}", i, x.id(), x.key(), x.s().length, x.slow(),
            x.classified(), x.raw(), parentIds(x));
         if (!x.classified()) {
            Aeterna.LOG.warn("[AB][UNCLASSIFIED] key=\"{}\" (randomized every block; add it to AbFactors FAST, SLOW or EXCLUDED)", x.key());
         }
      }
      for (AbFactors.Skipped s : skipped) {
         Aeterna.LOG.info("[AB][SKIP] module=\"{}\" setting=\"{}\" reason=\"{}\"", s.module(), s.setting(), s.reason());
      }
      Path dir = FabricLoader.getInstance().getGameDir();
      Stream s = new Stream(dir.resolve("aeterna-prof-" + runTs + ".ab-blocks.partial.jsonl"));
      stream = s;
      ExecutorService w = Executors.newSingleThreadExecutor(r -> {
         Thread t = new Thread(r, "Aeterna-AB-Writer");
         t.setDaemon(true);
         return t;
      });
      writer = w;
      String header = "{\"kind\":\"design\",\"schemaVersion\":" + SCHEMA + ",\"runTs\":\"" + runTs + "\",\"design\":" + designJson() + "}";
      w.execute(() -> s.write(header));
      Aeterna.LOG.info("[AB][STREAM] file={}", s.partial.getFileName());
      startBlock(nowNs, ctx, ctxKey);
   }

   private static String parentIds(AbFactors.Factor x) {
      StringBuilder sb = new StringBuilder("[");
      for (int a : x.ancestors()) {
         if (sb.length() > 1) {
            sb.append(',');
         }
         sb.append(factors[a].id());
      }
      return sb.append(']').toString();
   }

   private static void set(int i, boolean v) {
      on[i] = v;
      int o = v ? 1 : 0;
      for (BooleanSetting b : factors[i].s()) {
         b.abOverride = o;
      }
   }

   private static void startBlock(long nowNs, int ctx, String ctxKey) {
      blockStartNs = nowNs;
      blockCtx = ctx;
      blockCtxKey = ctxKey;
      currentCtx = ctx;
      blockFocused = true;
      blockTaint = null;
      frames = 0;
      settleFrames = 0;
      sumFrameNs = 0L;
      sumAlloc = 0L;
      sumDraws = 0L;
      Arrays.fill(SUM_CORE, 0L);
      Arrays.fill(SUM_PHASE, 0L);
      Arrays.fill(SUM_GPASS, 0L);
      sumGpuNs = 0L;
      gpuFrames = 0;
      sumEntities = 0.0;
      sumCamRot = 0.0;
      sumCamMove = 0.0;
      recording = ctx != CTX_LOAD;
      if (!recording) {
         loadSkips++;
         return;
      }
      for (int i : fastIdx) {
         set(i, rng.nextDouble() < P_ON);
      }
      // segments advance with time even without slow factors: they are the clusters of the robust standard errors
      if (lastSegNs == Long.MIN_VALUE || nowNs - lastSegNs >= slowHoldNs) {
         lastSegNs = nowNs;
         segment++;
         boolean flipped = false;
         for (int i : slowIdx) {
            boolean v = rng.nextDouble() < P_ON;
            flipped |= v != on[i];
            set(i, v);
         }
         segFlip = flipped;
         if (flipped) {
            settleUntilNs = nowNs + slowSettleNs;
            lastSlowFlipNs = nowNs;
            slowFlips++;
         }
         if (slowIdx.length > 0) {
            boolean[] bits = new boolean[slowIdx.length];
            for (int j = 0; j < slowIdx.length; j++) {
               bits[j] = on[slowIdx[j]];
            }
            Aeterna.LOG.info("[AB][SEG] seg={} flipped={} slow={} settleUntilMs={}", segment, flipped, bitString(bits),
               AbAnalysis.num((Math.max(settleUntilNs, nowNs) - runStartNs) / 1e6));
         }
      }
      countFromNs = Math.max(nowNs + settleNs, settleUntilNs);
      // re-evaluates conditional subscriptions and bumps HudVersions.settings, exactly as a GUI click would
      SubscribeWhile.INSTANCE.changed();
   }

   /**
    * One finished frame (called from AeternaProfiler.onFrameStart before the phase arrays are cleared). The frame ran from
    * frameStartNs to nowNs; a switch made here applies from the next frame on.
    */
   static void onFrame(long frameStartNs, long nowNs, long frameNs, long frameAlloc, ProfCounters c, ProfPhases ph, int ctx, String ctxKey,
      int playersNow) {
      try {
         Minecraft mc = Minecraft.getInstance();
         LocalPlayer pl = mc.player;
         float dRot = 0.0F;
         double dMove = 0.0;
         if (pl != null) {
            float yr = pl.getYRot();
            float xr = pl.getXRot();
            double px = pl.getX();
            double py = pl.getY();
            double pz = pl.getZ();
            if (havePose) {
               dRot = Math.abs(Mth.wrapDegrees(yr - lastYRot)) + Math.abs(xr - lastXRot);
               double dx = px - lastX;
               double dy = py - lastY;
               double dz = pz - lastZ;
               dMove = Math.sqrt(dx * dx + dy * dy + dz * dz);
            }
            havePose = true;
            lastYRot = yr;
            lastXRot = xr;
            lastX = px;
            lastY = py;
            lastZ = pz;
         } else {
            havePose = false;
         }

         if (ctx != blockCtx) {
            // the frame that just ended already ran in the new context: it belongs to neither block
            closeBlock();
            startBlock(nowNs, ctx, ctxKey);
            return;
         }
         if (recording) {
            if (frameStartNs < countFromNs) {
               settleFrames++;
            } else {
               if (frames == frameBuf.length) {
                  frameBuf = Arrays.copyOf(frameBuf, frameBuf.length * 2);
               }
               frameBuf[frames++] = frameNs;
               sumFrameNs += frameNs;
               sumAlloc += frameAlloc;
               sumDraws += c.totalDraws();
               addCore(SUM_CORE, c);
               long[] pn = ph.frameNs;
               for (int i = 0; i < SUM_PHASE.length; i++) {
                  SUM_PHASE[i] += pn[i];
               }
               ClientLevel lvl = mc.level;
               sumEntities += lvl == null ? 0 : lvl.getEntityCount();
               sumCamRot += dRot;
               sumCamMove += dMove;
               players = playersNow;
               if (!mc.isWindowActive()) {
                  blockFocused = false;
               }
            }
         }
         if (nowNs - blockStartNs >= blockNs) {
            closeBlock();
            startBlock(nowNs, ctx, ctxKey);
         }
      } catch (Throwable t) {
         Aeterna.LOG.error("[AB][ERROR] at=onFrame block={} {}", blockSeq, t.toString(), t);
         abort("error " + t);
      }
   }

   /** GPU time of a harvested frame, total and per pass bucket (a few frames old; settle frames absorb the lag across a switch). */
   static void onGpu(long gpuNs, long[] passNs) {
      if (recording && System.nanoTime() >= countFromNs) {
         sumGpuNs += gpuNs;
         for (int i = 0; i < SUM_GPASS.length; i++) {
            SUM_GPASS[i] += passNs[i];
         }
         gpuFrames++;
      }
   }

   /**
    * Render thread: the running block is not either arm's cost (first reason kept); it is written with its taint and never fitted.
    * No-op outside a run.
    */
   public static void taint(String why) {
      if (recording && blockTaint == null) {
         blockTaint = why;
         Aeterna.LOG.warn("[AB][TAINT] i={} seg={} reason={}", blockSeq, segment, why);
      }
   }

   private static void closeBlock() {
      if (!recording) {
         return;
      }
      recording = false;
      int idx = blockSeq++;
      if (frames == 0) {
         // the whole block sat inside a slow switch's settle window, or nothing ran past the normal settle
         boolean slowSettle = settleUntilNs > blockStartNs + settleNs;
         if (slowSettle) {
            blocksSettling++;
         } else {
            blocksDropped++;
         }
         Aeterna.LOG.info("[AB][DROP] i={} seg={} ctx={} settleFrames={} reason={}", idx, segment, CTX_NAMES[blockCtx], settleFrames,
            slowSettle ? "slowSettle" : "noCountedFrames");
         return;
      }
      double inv = 1.0 / frames;
      double[] m = new double[METRICS];
      m[M_FRAME] = sumFrameNs * inv / 1e3;
      Arrays.sort(frameBuf, 0, frames);
      m[M_P99] = frameBuf[Math.max(0, (int)Math.ceil(P99 * frames) - 1)] / 1e3;
      double gInv = gpuFrames > 0 ? 1.0 / gpuFrames : Double.NaN;
      m[M_GPU] = sumGpuNs * gInv / 1e3;
      m[M_ALLOC] = sumAlloc * inv / 1024.0;
      m[M_DRAWS] = sumDraws * inv;
      for (int i = 0; i < SUM_CORE.length; i++) {
         m[M_CORE0 + i] = SUM_CORE[i] * inv / 1e3;
      }
      for (int i = 0; i < SUM_PHASE.length; i++) {
         m[M_PH0 + i] = SUM_PHASE[i] * inv / 1e3;
      }
      for (int i = 0; i < SUM_GPASS.length; i++) {
         m[M_GPASS0 + i] = SUM_GPASS[i] * gInv / 1e3;
      }
      double[] cov = {sumEntities * inv, players, sumCamRot * inv, sumCamMove * inv};
      boolean[] bits = on.clone();
      double since = lastSlowFlipNs == Long.MIN_VALUE ? Double.NaN : (blockStartNs - lastSlowFlipNs) / 1e6;
      AbBlock b = new AbBlock(idx, (blockStartNs - runStartNs) / 1e6, blockCtx, blockCtxKey, blockFocused, blockTaint, frames, settleFrames, sumFrameNs / 1e6, bits, m,
         cov, segment, segFlip, since);
      BLOCKS.add(b);
      if (blockTaint != null) {
         blocksTainted++;
      } else if (blockFocused) {
         blocksKept++;
         for (int i = 0; i < bits.length; i++) {
            if (bits[i]) {
               onBlocks[i]++;
            }
         }
      } else {
         blocksUnfocused++;
      }
      Stream s = stream;
      ExecutorService w = writer;
      AbAnalysis.Spec sp = spec;
      if (s != null && w != null && sp != null) {
         // formatted on the writer thread: the block's arrays are never touched again here
         w.execute(() -> s.write(AbAnalysis.blockJsonLine(b, sp)));
      }
      Aeterna.LOG.info("[AB][BLOCK] i={} seg={} ctx={} frames={} settle={} focused={} taint={} frameUs={} p99Us={} gpuUs={} allocKB={} draws={} on={}", idx,
         segment, CTX_NAMES[blockCtx], frames, settleFrames, blockFocused, blockTaint, AbAnalysis.num(m[M_FRAME]), AbAnalysis.num(m[M_P99]), AbAnalysis.num(m[M_GPU]),
         AbAnalysis.num(m[M_ALLOC]), AbAnalysis.num(m[M_DRAWS]), bitString(bits));
   }

   private static String bitString(boolean[] bits) {
      char[] c = new char[bits.length];
      for (int i = 0; i < bits.length; i++) {
         c[i] = bits[i] ? '1' : '0';
      }
      return new String(c);
   }

   /** Clears every override; also sweeps all settings for strays. Safe to call more than once. */
   private static void restore(String reason) {
      for (AbFactors.Factor x : factors) {
         for (BooleanSetting b : x.s()) {
            b.abOverride = BooleanSetting.AB_NONE;
         }
      }
      List<String> leaked = new ArrayList<>();
      int n = AbFactors.clearLeakedOverrides(leaked);
      if (n > 0) {
         Aeterna.LOG.error("[AB][LEAK] cleared={} at=restore settings={}", n, leaked);
      }
      SubscribeWhile.INSTANCE.changed();
      Aeterna.LOG.info("[AB][RESTORE] reason=\"{}\" factors={}", reason, factors.length);
   }

   // ends the stream: the end line, then close (and rename when finished); the writer thread drains and exits
   private static void endStream(String reason, @Nullable Path rename) {
      Stream s = stream;
      ExecutorService w = writer;
      stream = null;
      writer = null;
      if (s == null || w == null) {
         return;
      }
      String end = "{\"kind\":\"end\",\"run\":" + runJson(reason) + "}";
      w.execute(() -> {
         s.write(end);
         s.close(rename);
      });
      w.shutdown();
   }

   /** Ends the run without results (device close, error). The streamed blocks stay in the .partial file. */
   static void abort(String reason) {
      if (!running) {
         return;
      }
      running = false;
      recording = false;
      restore(reason);
      endStream(reason, null);
      Aeterna.LOG.warn("[AB][ABORT] reason=\"{}\" blocks={} (kept in aeterna-prof-{}.ab-blocks.partial.jsonl)", reason, BLOCKS.size(), runTs);
      BLOCKS.clear();
   }

   /** Ends the run with the prof session: closes the last block, restores settings, fits and writes ab.json off-thread. */
   static void finish(Path dir, String ts, @Nullable FabricClientCommandSource source) {
      if (!running) {
         return;
      }
      closeBlock();
      running = false;
      restore("finish");
      final String blocksName = "aeterna-prof-" + ts + ".ab-blocks.jsonl";
      final String design = designJson();
      final String run = runJson("finish");
      endStream("finish", dir.resolve(blocksName));
      final List<AbBlock> blocks = new ArrayList<>(BLOCKS);
      BLOCKS.clear();
      final AbFactors.Factor[] fs = factors.clone();
      final AbAnalysis.Spec sp = spec;
      final String rts = runTs;
      final int round = screenRound;
      final String abName = "aeterna-prof-" + ts + ".ab.json";
      Util.ioPool().execute(() -> {
         List<String> chat = new ArrayList<>();
         try {
            String results = AbAnalysis.resultsJson(blocks, sp);
            Files.writeString(dir.resolve(abName), "{\"schemaVersion\":" + SCHEMA + ",\"runTs\":\"" + rts + "\",\"design\":" + design + ",\"run\":" + run
               + ",\"results\":" + results + "}", StandardCharsets.UTF_8);
            logEffects(blocks, sp, fs);
            Aeterna.LOG.info("[AB][DONE] file={} blocksFile={} blocks={} factors={}", abName, blocksName, blocks.size(), fs.length);
            chat.add(String.format(Locale.ROOT, "[Aeterna] A/B done: %d blocks, %d toggles -> %s", blocks.size(), fs.length, abName));
            if (round > 0) {
               AbAnalysis.MetricFit mf = AbAnalysis.fitPooled(blocks, sp, M_FRAME);
               chat.add(mf == null ? "[Aeterna] Screening: no frame-time fit (too few blocks); the chain did not advance."
                  : AbScreen.record(dir, round, abName, fs, AbAnalysis.effects(mf, fs.length), mf.fit().clusters));
            }
         } catch (IOException | RuntimeException ex) {
            Aeterna.LOG.error("[AB][ERROR] at=write {}", ex.toString(), ex);
            chat.add("[Aeterna] A/B results failed: " + ex + " (blocks are in " + blocksName + ")");
         }
         Minecraft mc = Minecraft.getInstance();
         mc.execute(() -> {
            for (String line : chat) {
               if (source != null) {
                  source.sendFeedback(Component.literal(line));
               } else if (mc.player != null) {
                  mc.player.sendSystemMessage(Component.literal(line));
               }
            }
         });
      });
   }

   // every factor's pooled effect on the headline metrics goes to the log (ab.json has every metric and context)
   private static void logEffects(List<AbBlock> blocks, AbAnalysis.Spec sp, AbFactors.Factor[] fs) {
      int[] headline = {M_FRAME, M_P99, M_GPU, M_ALLOC, M_DRAWS};
      for (int metric : headline) {
         AbAnalysis.MetricFit mf = AbAnalysis.fitPooled(blocks, sp, metric);
         if (mf == null) {
            continue;
         }
         AbRegression.Fit fit = mf.fit();
         Aeterna.LOG.info("[AB][FIT] metric={} ctx=pooled n={} p={} dof={} clusters={} r2={} sigma={}", METRIC_NAMES[metric], fit.n, fit.p, fit.dof,
            fit.clusters, AbAnalysis.num(fit.r2), AbAnalysis.num(fit.sigma));
         for (AbAnalysis.Effect e : AbAnalysis.effects(mf, fs.length)) {
            String atDefaults = "";
            if (AbAnalysis.hasDescendants(sp, e.factor()) && fit.kept[1 + e.factor()]) {
               double[] d = AbAnalysis.effectAtDefaults(mf, sp, e.factor());
               atDefaults = " atDefaults=" + AbAnalysis.num(d[0]) + " atDefaultsT=" + AbAnalysis.num(AbAnalysis.tOf(d[0], d[1], d[2], fit.clusters));
            }
            Aeterna.LOG.info("[AB][EFFECT] metric={} ctx=pooled factor={} slow={} effect={} se={} seCluster={} t={}{}", METRIC_NAMES[metric],
               fs[e.factor()].id(), fs[e.factor()].slow(), AbAnalysis.num(e.effect()), AbAnalysis.num(e.se()), AbAnalysis.num(e.seCluster()),
               AbAnalysis.num(e.t()), atDefaults);
         }
         for (int i = 0; i < fs.length; i++) {
            int col = mf.leakCol()[i];
            if (col >= 0 && fit.kept[col]) {
               double e = fit.beta[col];
               Aeterna.LOG.info("[AB][LEAKFIT] metric={} factor={} effect={} se={} seCluster={} t={} (non-zero: the setting acts while a parent is off)",
                  METRIC_NAMES[metric], fs[i].id(), AbAnalysis.num(e), AbAnalysis.num(fit.se[col]), AbAnalysis.num(fit.seCluster[col]),
                  AbAnalysis.num(AbAnalysis.tOf(e, fit.se[col], fit.seCluster[col], fit.clusters)));
            }
         }
      }
   }

   private static String runJson(String reason) {
      StringBuilder sb = new StringBuilder(256 + onBlocks.length * 6);
      sb.append("{\"reason\":\"").append(AbAnalysis.esc(reason)).append("\",\"durationSec\":").append(AbAnalysis.num((System.nanoTime() - runStartNs) / 1e9))
         .append(",\"blocks\":").append(blockSeq).append(",\"blocksKept\":").append(blocksKept).append(",\"blocksDropped\":").append(blocksDropped)
         .append(",\"blocksSettling\":").append(blocksSettling).append(",\"blocksUnfocused\":").append(blocksUnfocused).append(",\"blocksTainted\":").append(blocksTainted).append(",\"loadSkips\":")
         .append(loadSkips).append(",\"segments\":").append(segment).append(",\"slowFlips\":").append(slowFlips).append(",\"onBlocks\":[");
      for (int i = 0; i < onBlocks.length; i++) {
         if (i > 0) {
            sb.append(',');
         }
         sb.append(onBlocks[i]);
      }
      return sb.append("]}").toString();
   }

   // render thread (reads options and tunables)
   private static String designJson() {
      Minecraft mc = Minecraft.getInstance();
      StringBuilder sb = new StringBuilder(8192 + factors.length * 240);
      sb.append("{\"blockMs\":").append(blockMsUsed).append(",\"settleMs\":").append(settleMsUsed).append(",\"slowHoldMs\":").append(slowHoldMsUsed)
         .append(",\"slowSettleMs\":").append(slowSettleMsUsed).append(",\"seed\":").append(seed).append(",\"pOn\":").append(P_ON)
         .append(",\"weight\":\"countedMs\",\"cluster\":\"seg\",\"coding\":\"nested\",\"seconds\":").append(runSeconds)
         .append(",\"scope\":\"").append(scope.mode().name().toLowerCase(Locale.ROOT)).append("\",\"scopeLabel\":\"").append(AbAnalysis.esc(scope.label()))
         .append("\",\"screenRound\":").append(screenRound).append(",\"screenT\":").append(AbAnalysis.num(Tunables.abScreenT));
      try {
         sb.append(",\"fpsLimit\":").append(mc.options.framerateLimit().get()).append(",\"vsync\":").append(mc.options.enableVsync().get())
            .append(",\"renderDistance\":").append(mc.options.getEffectiveRenderDistance());
      } catch (RuntimeException ignored) {
      }
      sb.append(",\"tunables\":").append(Tunables.toJson());
      sb.append(",\"factors\":[");
      for (int i = 0; i < factors.length; i++) {
         AbFactors.Factor x = factors[i];
         if (i > 0) {
            sb.append(',');
         }
         sb.append("{\"id\":\"").append(AbAnalysis.esc(x.id())).append("\",\"key\":\"").append(AbAnalysis.esc(x.key())).append("\",\"module\":\"")
            .append(AbAnalysis.esc(x.module())).append("\",\"setting\":\"").append(AbAnalysis.esc(x.setting())).append("\",\"default\":").append(x.def())
            .append(",\"raw\":").append(x.raw()).append(",\"slow\":").append(x.slow()).append(",\"classified\":").append(x.classified())
            .append(",\"settings\":").append(x.s().length);
         if (x.s().length > 1) {
            // a group factor's members, so the run file alone says exactly what was forced together
            sb.append(",\"members\":[");
            for (int j = 0; j < x.s().length; j++) {
               sb.append(j > 0 ? ",\"" : "\"").append(AbAnalysis.esc(x.s()[j].getName())).append('"');
            }
            sb.append(']');
         }
         sb.append(",\"parents\":[");
         int[] a = x.ancestors();
         for (int j = 0; j < a.length; j++) {
            if (j > 0) {
               sb.append(',');
            }
            sb.append('"').append(AbAnalysis.esc(factors[a[j]].id())).append('"');
         }
         sb.append("]}");
      }
      sb.append("],\"skipped\":[");
      for (int i = 0; i < skipped.size(); i++) {
         AbFactors.Skipped s = skipped.get(i);
         if (i > 0) {
            sb.append(',');
         }
         sb.append("{\"module\":\"").append(AbAnalysis.esc(s.module())).append("\",\"setting\":\"").append(AbAnalysis.esc(s.setting()))
            .append("\",\"reason\":\"").append(AbAnalysis.esc(s.reason())).append("\"}");
      }
      sb.append("],\"metrics\":");
      appendNames(sb, METRIC_NAMES);
      sb.append(",\"covariates\":");
      appendNames(sb, COV_NAMES);
      sb.append(",\"contexts\":");
      appendNames(sb, CTX_NAMES);
      return sb.append('}').toString();
   }

   private static void appendNames(StringBuilder sb, String[] names) {
      sb.append('[');
      for (int i = 0; i < names.length; i++) {
         if (i > 0) {
            sb.append(',');
         }
         sb.append('"').append(names[i]).append('"');
      }
      sb.append(']');
   }

   /** The streamed block file. Writer thread only after construction (tasks of one single-thread executor run in order). */
   private static final class Stream {
      final Path partial;
      private @Nullable BufferedWriter out;
      private boolean failed;

      Stream(Path partial) {
         this.partial = partial;
      }

      void write(String line) {
         if (failed) {
            return;
         }
         try {
            if (out == null) {
               out = Files.newBufferedWriter(partial, StandardCharsets.UTF_8);
            }
            out.write(line);
            out.newLine();
            // per line, so a crash keeps every closed block
            out.flush();
         } catch (IOException e) {
            failed = true;
            Aeterna.LOG.error("[AB][STREAM] at=write file={} {}", partial.getFileName(), e.toString());
         }
      }

      void close(@Nullable Path rename) {
         try {
            if (out != null) {
               out.close();
            }
         } catch (IOException e) {
            Aeterna.LOG.error("[AB][STREAM] at=close file={} {}", partial.getFileName(), e.toString());
         }
         out = null;
         if (rename != null && !failed) {
            try {
               Files.move(partial, rename, StandardCopyOption.REPLACE_EXISTING);
               Aeterna.LOG.info("[AB][STREAM] renamed={} to={}", partial.getFileName(), rename.getFileName());
            } catch (IOException e) {
               Aeterna.LOG.error("[AB][STREAM] at=rename file={} {}", partial.getFileName(), e.toString());
            }
         }
      }
   }

   // --- A/B Run HUD text (built only when the HUD layer redraws)
   public static long hudSecond() {
      return hudSecond(System.nanoTime());
   }

   public static long hudSecond(long nowNs) {
      return running ? (nowNs - runStartNs) / 1_000_000_000L : 0L;
   }

   public static String hudLine1() {
      return String.format(Locale.ROOT, "A/B run %d/%ds | blocks %d kept %d dropped %d settling %d unfocused %d tainted | seg %d | ctx %s", hudSecond(),
         runSeconds, blocksKept, blocksDropped, blocksSettling, blocksUnfocused, blocksTainted, segment, CTX_NAMES[currentCtx]);
   }

   public static String hudLine2() {
      return String.format(Locale.ROOT, "%s%s: toggles %d (%d slow, %d unclassified) | %s", scope.label(), screenRound > 0 ? " round " + screenRound : "",
         factorCount, slowCount, unclassifiedCount, Tunables.describeAb());
   }
}
