package io.github.aeterna;

import com.adm.utils.skyblock.LocationUtils;
import com.adm.utils.skyblock.dungeon.DungeonUtils;
import com.engineerclient.p3sim.P3Sim;
import io.github.aeterna.gpu.GpuRegionBatchManager;
import io.github.aeterna.gpu.ItemGpuBatchManager;
import io.github.aeterna.gui.RetainedHudCache;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.Writer;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;

public final class FrameWatch {
   public static final int HUD_MASK_HOTBAR = 1 << 0;
   public static final int HUD_MASK_MODS = 1 << 1;
   public static final int HUD_MASK_ENG_STATIC = 1 << 2;
   public static final int HUD_MASK_ENG_DYN = 1 << 3;
   public static final int HUD_MASK_STATIC = 1 << 4;
   public static final int HUD_MASK_ENG_SLOW = 1 << 5;

   // look-after / slow / poll: Tunables.fw* (guessed, on the Profiler HUD and in settings), read live by the sampler thread
   private static final long WINDOW_NANOS = 10_000_000_000L;
   // a frame this long is a hang: every thread's stack each second until it ends; Vulkan's submit gives up after 5 s and crashes
   static final long HANG_NANOS = 1_000_000_000L;
   private static final int STACK_DEPTH = 80;
   private static volatile boolean active;
   private static volatile int session;
   private static volatile Thread gameThread;
   private static volatile Thread presentThread;
   private static volatile long frameStart;
   private static volatile long frameIndex;

   // Per-frame phase timings & HUD rebuild mask written on Render thread, published via frameStart/frameIndex.
   private static long curExtractNs;
   private static long curWorldNs;
   private static long curHudNs;
   private static long curTickNs;
   private static long curPresentNs;
   private static long gameRenderDoneNs;
   private static int curHudMask;

   private static long lastExtractNs;
   private static long lastWorldNs;
   private static long lastHudNs;
   private static long lastTickNs;
   private static long lastPresentNs;
   private static int lastHudMask;
   private static long lastGcMs;
   private static long lastGcTotalMs = -1L;

   // GPU frames from GpuClock (render thread) to the sampler; single producer, single consumer
   private static final int GPU_RING = 1024;
   private static final long[] gpuFrame = new long[GPU_RING];
   private static final long[] gpuBegan = new long[GPU_RING];
   private static final long[] gpuTotal = new long[GPU_RING];
   private static final long[] gpuSplit = new long[GPU_RING * GpuClock.LABELS];
   private static volatile long gpuWritten;
   private static volatile long gpuRead;
   private static volatile long gpuDropped;

   // Q00b: every finished frame, exactly, from the render thread to the sampler (single producer, single consumer). The sampler
   // used to measure a frame as the gap between two frame starts it happened to see; its park really wakes every ~1.34 ms on
   // Windows (asked 250 us) while frames take 0.4 ms, so it merged ~3 frames into one "frame" (1210-201252: 18,430 F records,
   // 229 real >= 2 ms frames). Each sampler makes its own ring after joining the previous one, so a ring is never resized under
   // a reader or writer. Capacity Tunables.fwFrameRing (guessed); overflow is written to the frames file.
   private static volatile @Nullable FrameRing ring;

   private static final List<GarbageCollectorMXBean> GC_BEANS = ManagementFactory.getGarbageCollectorMXBeans();
   private static volatile String cachedContext = "?|-1|?";
   private static @Nullable String lastCtxScreen;
   private static int lastCtxPlayers = Integer.MIN_VALUE;
   private static int lastCtxAreaHash;

   private FrameWatch() {
   }

   public static boolean running() {
      return active;
   }

   public static void toggle() {
      if (active) {
         active = false;
      } else {
         start();
      }
   }

   public static boolean isActive() {
      return active;
   }

   /** The file the current session writes ("" before the sampler opened it). */
   public static volatile String currentFile = "";

   public static void stop() {
      active = false;
   }

   /** The id of the latest session (start() increments it). */
   public static int session() {
      return session;
   }

   /** Stops only session {@code id} (audit 4: a prof never stops a frame watch the user restarted meanwhile). */
   public static boolean stop(int id) {
      if (active && session == id) {
         active = false;
         return true;
      }
      return false;
   }

   // the latest sampler thread: the next one joins it before touching the GPU ring or opening a file
   private static volatile @org.jspecify.annotations.Nullable Thread samplerThread;

   public static void start() {
      if (!active) {
         gameThread = null;
         presentThread = null;
         frameStart = 0L;
         lastGcTotalMs = totalGcTimeMs();
         resetCurrentFrameMetrics();
         currentFile = "";
         int id = ++session;
         active = true;
         Thread prev = samplerThread;
         Thread sampler = new Thread(() -> run(id, prev), "Aeterna frame watch");
         samplerThread = sampler;
         sampler.setDaemon(true);
         sampler.setPriority(10);
         sampler.start();
      }
   }

   static long frameIndex() {
      return frameIndex;
   }

   static void gpuFrame(long frame, long began, long total, long[] split) {
      long w = gpuWritten;
      if (w - gpuRead >= GPU_RING) {
         gpuDropped++;
         return;
      }
      int i = (int)(w & (GPU_RING - 1));
      gpuFrame[i] = frame;
      gpuBegan[i] = began;
      gpuTotal[i] = total;
      System.arraycopy(split, 0, gpuSplit, i * GpuClock.LABELS, GpuClock.LABELS);
      gpuWritten = w + 1;
   }

   public static void recordExtractNs(long ns) {
      if (active) {
         curExtractNs += ns;
      }
   }

   public static void recordWorldNs(long ns) {
      if (active) {
         curWorldNs += ns;
      }
   }

   public static void recordHudNs(long ns) {
      if (active) {
         curHudNs += ns;
      }
   }

   public static void recordTickNs(long ns) {
      if (active) {
         curTickNs += ns;
      }
   }

   public static void markGameRenderDone() {
      if (active) {
         gameRenderDoneNs = System.nanoTime();
      }
   }

   public static void recordPresentFromRenderDone() {
      if (active && gameRenderDoneNs != 0L) {
         curPresentNs += System.nanoTime() - gameRenderDoneNs;
         gameRenderDoneNs = 0L;
      }
   }

   public static void recordHudRebuild(int maskBit) {
      if (active) {
         curHudMask |= maskBit;
      }
   }

   public static void updateTickContext(Minecraft mc) {
      if (!active) {
         return;
      }
      try {
         Screen open = mc.gui.screen();
         String screen = open == null ? "none" : open.getClass().getSimpleName();
         int players = mc.level == null ? -1 : mc.level.players().size();
         String phase;
         if (P3Sim.INSTANCE.getInSim()) {
            phase = "P3Sim";
         } else if (DungeonUtils.INSTANCE.getInBoss()) {
            phase = "DungeonBoss";
         } else if (DungeonUtils.INSTANCE.getInClear()) {
            phase = "DungeonClear";
         } else {
            phase = LocationUtils.INSTANCE.getCurrentArea().name();
         }
         int areaHash = phase.hashCode();
         if (players != lastCtxPlayers || !screen.equals(lastCtxScreen) || areaHash != lastCtxAreaHash) {
            lastCtxScreen = screen;
            lastCtxPlayers = players;
            lastCtxAreaHash = areaHash;
            cachedContext = screen + "|" + players + "|" + phase;
         }
      } catch (RuntimeException ignored) {
      }
   }

   public static void newFrame() {
      if (active) {
         if (gameThread == null) {
            gameThread = Thread.currentThread();
         }

         lastExtractNs = curExtractNs;
         lastWorldNs = curWorldNs;
         lastHudNs = curHudNs;
         lastTickNs = curTickNs;
         lastPresentNs = curPresentNs;
         lastHudMask = curHudMask;
         long gcNow = totalGcTimeMs();
         lastGcMs = lastGcTotalMs >= 0L ? Math.max(0L, gcNow - lastGcTotalMs) : 0L;
         lastGcTotalMs = gcNow;
         resetCurrentFrameMetrics();

         long now = System.nanoTime();
         long prevStart = frameStart;
         FrameRing rg = ring;
         if (prevStart != 0L && rg != null) {
            rg.publish(frameIndex, prevStart, now - prevStart, lastExtractNs, lastWorldNs, lastHudNs, lastTickNs, lastPresentNs, lastHudMask, lastGcMs);
         }
         // start before index: a sampler that reads the old index then the new start sees a ~0 ns old frame and takes no sample
         frameStart = now;
         frameIndex++;
      }
   }

   private static void resetCurrentFrameMetrics() {
      curExtractNs = 0L;
      curWorldNs = 0L;
      curHudNs = 0L;
      curTickNs = 0L;
      curPresentNs = 0L;
      gameRenderDoneNs = 0L;
      curHudMask = 0;
   }

   private static long totalGcTimeMs() {
      long total = 0L;
      for (int i = 0, n = GC_BEANS.size(); i < n; i++) {
         long t = GC_BEANS.get(i).getCollectionTime();
         if (t > 0L) {
            total += t;
         }
      }
      return total;
   }

   public static String formatHudMask(int mask) {
      if (mask == 0) {
         return "none";
      }
      StringBuilder sb = new StringBuilder(32);
      if ((mask & HUD_MASK_HOTBAR) != 0) sb.append("HOTBAR");
      if ((mask & HUD_MASK_MODS) != 0) { if (sb.length() > 0) sb.append('|'); sb.append("MODS"); }
      if ((mask & HUD_MASK_ENG_STATIC) != 0) { if (sb.length() > 0) sb.append('|'); sb.append("ENG_STATIC"); }
      if ((mask & HUD_MASK_ENG_SLOW) != 0) { if (sb.length() > 0) sb.append('|'); sb.append("ENG_SLOW"); }
      if ((mask & HUD_MASK_ENG_DYN) != 0) { if (sb.length() > 0) sb.append('|'); sb.append("ENG_DYN"); }
      if ((mask & HUD_MASK_STATIC) != 0) { if (sb.length() > 0) sb.append('|'); sb.append("STATIC"); }
      return sb.toString();
   }

   public static boolean shouldCapturePresentThread(StackTraceElement[] stack) {
      int limit = Math.min(8, stack.length);
      for (int i = 0; i < limit; i++) {
         if (stack[i].getClassName().contains("PresentThread")) {
            return true;
         }
      }
      return false;
   }

   private static @Nullable Thread findPresentThread() {
      Thread t = presentThread;
      if (t != null && t.isAlive()) {
         return t;
      }
      for (Thread candidate : Thread.getAllStackTraces().keySet()) {
         String name = candidate.getName();
         if (name.contains("Present") || name.contains("present")) {
            presentThread = candidate;
            return candidate;
         }
      }
      return null;
   }

   private static double toMs(long nanos) {
      return Math.round(nanos / 10000.0) / 100.0;
   }

   private static boolean live(int id) {
      return active && session == id;
   }

   private static void run(int id, @org.jspecify.annotations.Nullable Thread prev) {
      // audit 4: a stop + start can overlap the previous sampler's last loop pass and final drain: wait for it to exit, so the GPU
      // ring keeps a single consumer and its file is closed before this one opens
      if (prev != null) {
         try {
            prev.join();
         } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return;
         }
      }
      if (!live(id)) {
         return;
      }
      gpuRead = gpuWritten;
      FrameRing rg = new FrameRing(Integer.highestOneBit(Math.max(1024, Tunables.fwFrameRing)));
      ring = rg;
      while (gameThread == null && live(id)) {
         LockSupport.parkNanos(1000000L);
      }

      Thread game = gameThread;
      String base = "aeterna-frames-" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("MMdd-HHmmss"));
      String name = base + ".txt";
      Path dir = FabricLoader.getInstance().getGameDir();
      // a session started in the same second as the last one's file gets a suffix instead of truncating it
      for (int k = 2; Files.exists(dir.resolve(name)); k++) {
         name = base + "-" + k + ".txt";
      }
      Path path = dir.resolve(name);
      String savedName = name;
      Aeterna.LOG.info("Frame watch writing to {}", name);
      currentFile = name;

      try (Writer out = new FrameWatch.BackgroundFile(path)) {
         out.write("# frame watch v4 (" + Tunables.describeFrameWatch() + "): S = sample in slow frame, F = slow frame phases/HUD/GC, P = PresentThread stack, W = 10s frame lengths, D = 10s cache deltas\n");
         out.write("# v4: F/W lengths are exact per frame (render-thread ring); v3 merged the frames between two sampler wakes\n");
         out.write("# G = slow GPU frame ms per pass, same frame index as F; GW = 10s GPU frame lengths; GA = 10s GPU ms per frame by pass\n");
         out.write("# H = hang (frame >= 1s), each second: frame start epoch, frame index, ms so far, thread, state, stack\n");
         GpuWindow gpu = new GpuWindow();
         long nextHang = HANG_NANOS;
         boolean gpuFailNoted = false;
         long sampledIndex = -1L;
         long hangIndex = -1L;
         long windowDroppedBase = 0L;
         List<FrameWatch.Sample> samples = new ArrayList<>();
         String context = "";
         StringBuilder window = new StringBuilder();
         int windowFrames = 0;
         long windowStart = System.nanoTime();
         long lastFlush = windowStart;

         long prevHudRebuilds = RetainedHudCache.totalRebuilds();
         long prevHudReuses = RetainedHudCache.totalReuses();
         long prevCellUploads = GpuRegionBatchManager.cellUploads;
         long prevItemUploads = ItemGpuBatchManager.meshUploads;
         long prevItemHits = ItemGpuBatchManager.itemHits;
         long prevVertexHits = VertexReplay.replayed;
         long prevVertexMisses = VertexReplay.built;

         while (live(id)) {
            gpu.drain(out);
            if (!gpuFailNoted && GpuClock.failed()) {
               gpuFailNoted = true;
               out.write("# GPU timestamps unavailable on this driver: no G lines\n");
            }
            // the frame running now: index read before start (newFrame writes start before index)
            long curIndex = frameIndex;
            long curStart = frameStart;
            long now = System.nanoTime();
            long age = curStart == 0L ? 0L : now - curStart;
            if (curIndex != hangIndex) {
               hangIndex = curIndex;
               nextHang = HANG_NANOS;
            }
            if (curStart != 0L && age >= nextHang) {
               writeHang(out, System.currentTimeMillis() - age / 1000000L, curIndex, toMs(age), Thread.getAllStackTraces(), Thread.currentThread());
               out.flush();
               nextHang += HANG_NANOS;
            } else if (curStart != 0L && age > Tunables.fwLookAfterUs * 1000L && age < HANG_NANOS) {
               if (curIndex != sampledIndex) {
                  sampledIndex = curIndex;
                  context = cachedContext;
               }
               StackTraceElement[] gameStack = game.getStackTrace();
               // the frame may have ended while the stack was taken: keep the sample only if it is still the same frame
               if (frameIndex == curIndex) {
                  StackTraceElement[] presentStack = null;
                  if (shouldCapturePresentThread(gameStack)) {
                     Thread pt = findPresentThread();
                     if (pt != null) {
                        presentStack = pt.getStackTrace();
                     }
                  }
                  samples.add(new FrameWatch.Sample(curIndex, age, gameStack, presentStack));
               }
            }

            // every frame that finished since the last pass, with its exact length and phases
            long written = rg.written;
            for (long r = rg.read; r < written; r++) {
               int i = (int)(r & rg.mask);
               long index = rg.index[i];
               long length = rg.length[i];
               window.append(windowFrames == 0 ? "" : " ").append(toMs(length));
               windowFrames++;
               if (length >= Tunables.fwSlowUs * 1000L) {
                  long epoch = System.currentTimeMillis() - (now - rg.start[i]) / 1000000L;
                  double lengthMs = toMs(length);
                  String ctx = index == sampledIndex && !context.isEmpty() ? context : cachedContext;
                  int b = i * FrameRing.PHASES;
                  out.write("F," + epoch + "," + index + "," + lengthMs + ",extract=" + toMs(rg.phases[b]) + ",world=" + toMs(rg.phases[b + 1])
                     + ",hud=" + toMs(rg.phases[b + 2]) + ",tick=" + toMs(rg.phases[b + 3]) + ",present=" + toMs(rg.phases[b + 4])
                     + ",hudRebuilt=" + formatHudMask(rg.hudMask[i]) + ",gc=" + rg.gcMs[i] + "," + ctx + "\n");
                  boolean any = false;
                  for (FrameWatch.Sample smp : samples) {
                     if (smp.frame != index) {
                        continue;
                     }
                     any = true;
                     double offMs = toMs(smp.offset);
                     out.write("S," + epoch + "," + index + "," + lengthMs + "," + offMs + "," + ctx + ",");
                     writeStack(out, smp.stack);
                     if (smp.presentStack != null) {
                        out.write("P," + epoch + "," + index + "," + offMs + ",");
                        writeStack(out, smp.presentStack);
                     }
                  }
                  if (!any) {
                     out.write("S," + epoch + "," + index + "," + lengthMs + ",-1," + ctx + ",\n");
                  }
               }
               // samples of this frame or older are done (an older one belonged to a frame that ended under the slow line)
               samples.removeIf(smp -> smp.frame <= index);
            }
            rg.read = written;

            if (now - windowStart > WINDOW_NANOS) {
               long ts = System.currentTimeMillis();
               long dropped = rg.dropped;
               out.write("W," + ts + "," + windowFrames + "," + window + "\n");
               if (dropped != windowDroppedBase) {
                  out.write("# frame ring overflow: " + (dropped - windowDroppedBase) + " frames not recorded this window (raise Frame Watch Ring)\n");
                  windowDroppedBase = dropped;
               }
               gpu.flush(out, ts);

               long curHudRebuilds = RetainedHudCache.totalRebuilds();
               long curHudReuses = RetainedHudCache.totalReuses();
               long curCellUploads = GpuRegionBatchManager.cellUploads;
               long curItemUploads = ItemGpuBatchManager.meshUploads;
               long curItemHits = ItemGpuBatchManager.itemHits;
               long curVertexHits = VertexReplay.replayed;
               long curVertexMisses = VertexReplay.built;
               Runtime rt = Runtime.getRuntime();
               long usedMb = (rt.totalMemory() - rt.freeMemory()) >> 20;
               long maxMb = rt.maxMemory() >> 20;
               out.write(
                  "D,"
                     + ts
                     + ","
                     + windowFrames
                     + ",hudRebuilds="
                     + (curHudRebuilds - prevHudRebuilds)
                     + ",hudReuses="
                     + (curHudReuses - prevHudReuses)
                     + ",cellUploads="
                     + (curCellUploads - prevCellUploads)
                     + ",itemUploads="
                     + (curItemUploads - prevItemUploads)
                     + ",itemHits="
                     + (curItemHits - prevItemHits)
                     + ",vertexHits="
                     + (curVertexHits - prevVertexHits)
                     + ",vertexMisses="
                     + (curVertexMisses - prevVertexMisses)
                     + ",heapMB="
                     + usedMb
                     + "/"
                     + maxMb
                     + "\n"
               );
               prevHudRebuilds = curHudRebuilds;
               prevHudReuses = curHudReuses;
               prevCellUploads = curCellUploads;
               prevItemUploads = curItemUploads;
               prevItemHits = curItemHits;
               prevVertexHits = curVertexHits;
               prevVertexMisses = curVertexMisses;

               window.setLength(0);
               windowFrames = 0;
               windowStart = now;
            }

            if (now - lastFlush > 1000000000L) {
               out.flush();
               lastFlush = now;
            }

            LockSupport.parkNanos(Tunables.fwPollUs * 1000L);
         }

         long endTs = System.currentTimeMillis();
         out.write("W," + endTs + "," + windowFrames + "," + window + "\n");
         if (session == id) {
            gpu.drain(out);
         }
         gpu.flush(out, endTs);
      } catch (IOException e) {
         Aeterna.LOG.warn("Frame watch stopped: {}", e.toString());
      }

      if (session == id) {
         active = false;
      }
      Minecraft mc = Minecraft.getInstance();
      mc.execute(() -> {
         if (mc.player != null) {
            mc.player.sendSystemMessage(Component.literal("[Aeterna] Frame watch saved: " + savedName));
         }
      });
   }

   static void writeHang(Writer out, long epoch, long frame, double ms, Map<Thread, StackTraceElement[]> stacks, Thread self) throws IOException {
      for (Map.Entry<Thread, StackTraceElement[]> e : stacks.entrySet()) {
         Thread t = e.getKey();
         if (t == self) {
            continue;
         }
         out.write("H," + epoch + "," + frame + "," + ms + "," + t.getName().replace(',', ' ') + "," + t.getState() + ",");
         writeStack(out, e.getValue());
      }
   }

   private static void writeStack(Writer out, StackTraceElement[] stack) throws IOException {
      for (int i = 0; i < Math.min(STACK_DEPTH, stack.length); i++) {
         if (i > 0) {
            out.write(59);
         }
         out.write(stack[i].getClassName());
         out.write(46);
         out.write(stack[i].getMethodName());
      }
      out.write(10);
   }

   // sampler thread only
   private static final class GpuWindow {
      private final StringBuilder lengths = new StringBuilder();
      private final long[] sum = new long[GpuClock.LABELS];
      private int frames;
      private long total;
      private long max;
      private long untimed = GpuClock.untimed;
      private long dropped = gpuDropped;
      private long overflowed = GpuClock.overflowed;
      private long lost = GpuClock.lost;

      void drain(Writer out) throws IOException {
         long w = gpuWritten;
         for (long r = gpuRead; r < w; r++) {
            int i = (int)(r & (GPU_RING - 1));
            long t = gpuTotal[i];
            int base = i * GpuClock.LABELS;
            lengths.append(frames == 0 ? "" : " ").append(toMs(t));
            frames++;
            total += t;
            if (t > max) {
               max = t;
            }
            for (int l = 0; l < GpuClock.LABELS; l++) {
               sum[l] += gpuSplit[base + l];
            }
            if (t >= Tunables.fwSlowUs * 1000L) {
               long epoch = System.currentTimeMillis() - (System.nanoTime() - gpuBegan[i]) / 1000000L;
               StringBuilder line = new StringBuilder(160).append("G,").append(epoch).append(',').append(gpuFrame[i]).append(',').append(toMs(t));
               for (int l = 0; l < GpuClock.LABELS; l++) {
                  double ms = toMs(gpuSplit[base + l]);
                  if (ms > 0.0) {
                     line.append(',').append(GpuClock.NAMES[l]).append('=').append(ms);
                  }
               }
               out.write(line.append(',').append(cachedContext).append('\n').toString());
            }
         }
         gpuRead = w;
      }

      void flush(Writer out, long ts) throws IOException {
         long u = GpuClock.untimed;
         long d = gpuDropped;
         long o = GpuClock.overflowed;
         long x = GpuClock.lost;
         if (frames > 0 || u != untimed) {
            out.write("GW," + ts + "," + frames + ",untimed=" + (u - untimed) + ",dropped=" + (d - dropped) + ",overflowed=" + (o - overflowed) + ",lost=" + (x - lost) + "," + lengths + "\n");
         }
         if (frames > 0) {
            StringBuilder line = new StringBuilder(200).append("GA,").append(ts).append(',').append(frames)
               .append(",gpu=").append(toMs(total / frames)).append(",max=").append(toMs(max));
            for (int l = 0; l < GpuClock.LABELS; l++) {
               line.append(',').append(GpuClock.NAMES[l]).append('=').append(toMs(sum[l] / frames));
            }
            out.write(line.append('\n').toString());
         }
         untimed = u;
         dropped = d;
         overflowed = o;
         lost = x;
         lengths.setLength(0);
         java.util.Arrays.fill(sum, 0L);
         frames = 0;
         total = 0L;
         max = 0L;
      }
   }

   private static final class BackgroundFile extends Writer {
      private final BufferedWriter file;
      private final ExecutorService disk = Executors.newSingleThreadExecutor(r -> {
         Thread t = new Thread(r, "Aeterna frame watch writer");
         t.setDaemon(true);
         return t;
      });
      private StringBuilder buffer = new StringBuilder();

      BackgroundFile(Path path) throws IOException {
         this.file = Files.newBufferedWriter(path, StandardCharsets.UTF_8);
      }

      @Override
      public void write(char[] chars, int off, int len) {
         this.buffer.append(chars, off, len);
      }

      @Override
      public void write(String text) {
         this.buffer.append(text);
      }

      @Override
      public void write(int c) {
         this.buffer.append((char)c);
      }

      @Override
      public void flush() {
         String chunk = this.buffer.toString();
         this.buffer = new StringBuilder(chunk.length() + 1024);
         this.disk.execute(() -> {
            try {
               this.file.write(chunk);
               this.file.flush();
            } catch (IOException e) {
               Aeterna.LOG.warn("Frame watch write failed: {}", e.toString());
            }
         });
      }

      @Override
      public void close() throws IOException {
         this.flush();
         this.disk.shutdown();

         try {
            this.disk.awaitTermination(10L, TimeUnit.SECONDS);
         } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
         }

         this.file.close();
      }
   }

   /** One sampler's exact frame log: render thread writes (publish), that sampler reads; single producer, single consumer. */
   static final class FrameRing {
      static final int PHASES = 5;
      final int mask;
      final long[] index;
      final long[] start;
      final long[] length;
      final long[] phases;
      final int[] hudMask;
      final long[] gcMs;
      volatile long written;
      volatile long read;
      volatile long dropped;

      FrameRing(int capacity) {
         if (Integer.bitCount(capacity) != 1) {
            throw new IllegalArgumentException("capacity " + capacity);
         }
         mask = capacity - 1;
         index = new long[capacity];
         start = new long[capacity];
         length = new long[capacity];
         phases = new long[capacity * PHASES];
         hudMask = new int[capacity];
         gcMs = new long[capacity];
      }

      void publish(long frame, long startNs, long lengthNs, long extract, long world, long hud, long tick, long present, int mask, long gc) {
         long w = written;
         if (w - read > this.mask) {
            dropped++;
            return;
         }
         int i = (int)(w & this.mask);
         index[i] = frame;
         start[i] = startNs;
         length[i] = lengthNs;
         int b = i * PHASES;
         phases[b] = extract;
         phases[b + 1] = world;
         phases[b + 2] = hud;
         phases[b + 3] = tick;
         phases[b + 4] = present;
         hudMask[i] = mask;
         gcMs[i] = gc;
         written = w + 1;
      }
   }

   private record Sample(long frame, long offset, StackTraceElement[] stack, StackTraceElement @Nullable [] presentStack) {
   }
}
