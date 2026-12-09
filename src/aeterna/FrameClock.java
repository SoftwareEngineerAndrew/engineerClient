package io.github.aeterna;

// Start of the current and previous frame as Minecraft.renderFrame reads it (MinecraftLatencyMixin). Render thread.
public final class FrameClock {
   private FrameClock() {}

   private static long frameStartNs;
   private static long prevFrameStartNs;
   private static long frames;

   public static void frameStarted(long nanos) {
      prevFrameStartNs = frameStartNs;
      frameStartNs = nanos;
      frames++;
   }

   public static long frameStartNs() {
      return frameStartNs;
   }

   public static long prevFrameStartNs() {
      return prevFrameStartNs;
   }

   public static long frames() {
      return frames;
   }
}
