package io.github.aeterna;

/**
 * Start of the current and previous frame, read where Minecraft.renderFrame takes its frame start (MinecraftLatencyMixin). Render
 * thread.
 *
 * <p>Time base: {@link #frameStartNs()} is {@code System.nanoTime()}, the base every EC event stamp uses (swing starts, packet
 * arrivals, clicks), so "time since an event at this frame" is a plain subtraction. Vanilla's own frame start is
 * {@code Util.getNanos()}, which on 26.3 is NOT System.nanoTime: Minecraft's constructor installs RenderSystem.initBackendSystem()'s
 * clock as Util's time source (the backend's ticks since its init; 1210 SwingTrace: offset ~ -133,037 s). Mixing the two broke
 * every event-relative animation (SwingClock froze swings at 0; Render Time glides never ran). Code relating to vanilla's own
 * timers reads Util.getNanos() itself.
 */
public final class FrameClock {
   private FrameClock() {}

   private static long frameStartNs;
   private static long prevFrameStartNs;
   private static long frames;

   /** At renderFrame's frame start (its first Util.getNanos): sampled on the System.nanoTime() base. */
   public static void frameStarted() {
      prevFrameStartNs = frameStartNs;
      frameStartNs = System.nanoTime();
      frames++;
   }

   /** System.nanoTime() at this frame's start (EC event base). */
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
