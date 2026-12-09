package io.github.aeterna.prof;

import java.util.Arrays;

/**
 * Exclusive-ish timers for the parts of a frame window (renderFrame HEAD -> next renderFrame HEAD) that the core
 * counters don't cover: runTick packets/tasks/sound/mouse, renderFrame bookkeeping, end-of-frame work, the FPS limiter.
 * Each phase also records Render-thread bytes allocated inside it. Render thread only; zero allocation.
 */
public final class ProfPhases {
   public static final int PACKETS = 0;
   public static final int TASKS = 1;
   public static final int TEXTURES_TICK = 2;
   public static final int SOUND = 3;
   public static final int MOUSE = 4;
   public static final int FULLSCREEN = 5;
   public static final int SURFACE_CONFIGURE = 6;
   public static final int GUI_UPDATE = 7;
   public static final int LEVEL_UPDATE = 8;
   public static final int RENDERER_UPDATE = 9;
   public static final int PICK = 10;
   public static final int PENDING_TASKS = 11;
   public static final int EXTRACT_GUI = 12;
   public static final int GUI_RENDER = 13;
   public static final int POST_EFFECTS = 14;
   public static final int DYNAMIC_UNIFORMS_RESET = 15;
   public static final int LEVEL_END_FRAME = 16;
   public static final int FPS_LIMIT = 17;
   public static final int COUNT = 18;

   public static final String[] NAMES = {
      "packets", "tasks", "texturesTick", "sound", "mouse", "fullscreenCheck", "surfaceConfigure", "guiUpdate", "levelUpdate",
      "rendererUpdate", "pick", "pendingRenderTasks", "extractGui", "guiRender", "postEffects", "dynamicUniformsReset",
      "levelEndFrame", "fpsLimiter"
   };

   // Phases already inside a core counter (extractGui is split out of GameRenderer.extract) -> not added again to the
   // accounted sum. Queue submit / present / acquire are core counters (Vulkan mixins), not phases.
   static final boolean[] NESTED_IN_CORE = new boolean[COUNT];

   static {
      NESTED_IN_CORE[EXTRACT_GUI] = true;
   }

   final long[] frameNs = new long[COUNT];
   final long[] frameAlloc = new long[COUNT];
   final long[] sumNs = new long[COUNT];
   final long[] sumAlloc = new long[COUNT];
   final long[] maxNs = new long[COUNT];
   private final long[] startNs = new long[COUNT];
   private final long[] startAlloc = new long[COUNT];

   void begin(int phase, long allocNow) {
      this.startNs[phase] = System.nanoTime();
      this.startAlloc[phase] = allocNow;
   }

   void end(int phase, long allocNow) {
      long s = this.startNs[phase];
      if (s == 0L) {
         return;
      }
      long dt = System.nanoTime() - s;
      this.startNs[phase] = 0L;
      this.frameNs[phase] += dt;
      this.frameAlloc[phase] += Math.max(0L, allocNow - this.startAlloc[phase]);
   }

   // Phases accounted outside the core counters, for the unaccounted computation.
   long frameExtraAccountedNs() {
      long sum = 0L;
      for (int i = 0; i < COUNT; i++) {
         if (!NESTED_IN_CORE[i]) {
            sum += this.frameNs[i];
         }
      }
      return sum;
   }

   void endFrame() {
      for (int i = 0; i < COUNT; i++) {
         long ns = this.frameNs[i];
         this.sumNs[i] += ns;
         this.sumAlloc[i] += this.frameAlloc[i];
         if (ns > this.maxNs[i]) {
            this.maxNs[i] = ns;
         }
      }
      Arrays.fill(this.frameNs, 0L);
      Arrays.fill(this.frameAlloc, 0L);
   }

   void reset() {
      Arrays.fill(this.frameNs, 0L);
      Arrays.fill(this.frameAlloc, 0L);
      Arrays.fill(this.sumNs, 0L);
      Arrays.fill(this.sumAlloc, 0L);
      Arrays.fill(this.maxNs, 0L);
      Arrays.fill(this.startNs, 0L);
   }
}
