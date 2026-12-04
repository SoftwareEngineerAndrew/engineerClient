package io.github.aeterna;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

public final class FrameWatch {
   // Start sampling at 1 ms so any frame reaching the 2 ms slow threshold has stack samples.
   private static final long LOOK_AFTER_NANOS = 1_000_000L;
   private static final long SLOW_NANOS = 2_000_000L;
   private static final long POLL_NANOS = 250_000L;
   private static final long WINDOW_NANOS = 10_000_000_000L;
   private static final int STACK_DEPTH = 80;
   private static volatile boolean active;
   private static volatile Thread gameThread;
   private static volatile long frameStart;
   private static volatile long frameIndex;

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

   public static void start() {
      if (!active) {
         gameThread = null;
         frameStart = 0L;
         active = true;
         Thread sampler = new Thread(FrameWatch::run, "Aeterna frame watch");
         sampler.setDaemon(true);
         sampler.setPriority(10);
         sampler.start();
      }
   }

   public static void newFrame() {
      if (active) {
         if (gameThread == null) {
            gameThread = Thread.currentThread();
         }

         frameStart = System.nanoTime();
         frameIndex++;
      }
   }

   private static void run() {
      while (gameThread == null && active) {
         LockSupport.parkNanos(1000000L);
      }

      Thread game = gameThread;
      String name = "aeterna-frames-" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("MMdd-HHmmss")) + ".txt";
      Path path = FabricLoader.getInstance().getGameDir().resolve(name);
      Aeterna.LOG.info("Frame watch writing to {}", name);

      try (Writer out = new FrameWatch.BackgroundFile(path)) {
         out.write("# frame watch: S = a sample inside a slow frame (>= 2 ms), W = all frame lengths in a 10 s window\n");
         long watching = frameStart;
         long watchingIndex = frameIndex;
         List<FrameWatch.Sample> samples = new ArrayList<>();
         String context = "";
         StringBuilder window = new StringBuilder();
         int windowFrames = 0;
         long windowStart = System.nanoTime();
         long lastFlush = windowStart;

         while (active) {
            long start = frameStart;
            long now = System.nanoTime();
            if (start == watching) {
               if (watching != 0L && now - watching > LOOK_AFTER_NANOS) {
                  if (samples.isEmpty()) {
                     context = context();
                  }

                  samples.add(new FrameWatch.Sample(now - watching, game.getStackTrace()));
               }
            } else {
               long length = start - watching;
               if (watching != 0L) {
                  window.append(windowFrames == 0 ? "" : " ").append(Math.round(length / 10000.0) / 100.0);
                  windowFrames++;
                  if (length >= SLOW_NANOS) {
                     long epoch = System.currentTimeMillis() - (now - watching) / 1000000L;

                     for (FrameWatch.Sample s : samples) {
                        out.write(
                           "S,"
                              + epoch
                              + ","
                              + watchingIndex
                              + ","
                              + Math.round(length / 10000.0) / 100.0
                              + ","
                              + Math.round(s.offset / 10000.0) / 100.0
                              + ","
                              + context
                              + ","
                        );

                        for (int i = 0; i < Math.min(STACK_DEPTH, s.stack.length); i++) {
                           if (i > 0) {
                              out.write(59);
                           }

                           out.write(s.stack[i].getClassName());
                           out.write(46);
                           out.write(s.stack[i].getMethodName());
                        }

                        out.write(10);
                     }

                     if (samples.isEmpty()) {
                        out.write("S," + epoch + "," + watchingIndex + "," + Math.round(length / 10000.0) / 100.0 + ",-1," + context + ",\n");
                     }
                  }
               }

               samples.clear();
               watching = start;
               watchingIndex = frameIndex;
               context = "";
            }

            if (now - windowStart > WINDOW_NANOS) {
               out.write("W," + System.currentTimeMillis() + "," + windowFrames + "," + window + "\n");
               window.setLength(0);
               windowFrames = 0;
               windowStart = now;
            }

            if (now - lastFlush > 1000000000L) {
               out.flush();
               lastFlush = now;
            }

            LockSupport.parkNanos(POLL_NANOS);
         }

         out.write("W," + System.currentTimeMillis() + "," + windowFrames + "," + window + "\n");
      } catch (IOException e) {
         Aeterna.LOG.warn("Frame watch stopped: {}", e.toString());
      }

      active = false;
      Minecraft mc = Minecraft.getInstance();
      mc.execute(() -> {
         if (mc.player != null) {
            mc.player.sendSystemMessage(Component.literal("[Aeterna] Frame watch saved: " + name));
         }
      });
   }

   private static String context() {
      try {
         Minecraft mc = Minecraft.getInstance();
         Screen open = mc.gui.screen();
         String screen = open == null ? "none" : open.getClass().getSimpleName();
         int players = mc.level == null ? -1 : mc.level.players().size();
         return screen + "|" + players;
      } catch (RuntimeException e) {
         return "?|?";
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

   private record Sample(long offset, StackTraceElement[] stack) {
   }
}
