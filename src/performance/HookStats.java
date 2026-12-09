package com.engineerclient.performance;

// Counters written from mixins (mixin classes can't be referenced, Kotlin objects add a getter hop): read by HookEngine's
// overlay and /aeterna prof "hookWave". Plain longs: written on one thread each (noted per field), read at 2 Hz.
public final class HookStats {
   private HookStats() {}

   // render thread: Mannequin shouldRender checks / hidden (P3 Sim bots)
   public static long simBotChecks;
   public static long simBotHidden;
}
