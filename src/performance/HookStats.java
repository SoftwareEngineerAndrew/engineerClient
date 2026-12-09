package com.engineerclient.performance;

// Counters written from mixins (mixin classes can't be referenced, Kotlin objects add a getter hop): read by HookEngine's
// overlay and /aeterna prof "hookWave". Plain longs: written on one thread each (noted per field), read at 2 Hz.
public final class HookStats {
   private HookStats() {}

   // render thread: Mannequin shouldRender checks / hidden (P3 Sim bots)
   public static long simBotChecks;
   public static long simBotHidden;

   // sound thread: MonoSourceMixin AL_MAX_GAIN calls made / skipped. Switch: Hook Engine > Sound Gain Only When Boosted
   // (false = set on every setVolume, old).
   public static volatile boolean monoGainOnlyWhenBoosted = true;
   public static long monoGainSets;
   public static long monoGainSkipped;

   // render thread: HUD on-screen clamp (OnScreen) HUDs drawn moved / positions computed; switch in OnScreen
   public static long hudClampMoved;
   public static long hudClampChecks;

   // ClientLevelMixin particle spawn gate calls (any thread that spawns particles; mostly client) and
   // BossBarHealthOverlayMixin bar gate calls (render thread). Event reuse counters: com.adm.events.core.EventReuse.
   public static long particleGateCalls;
   public static long bossBarGateCalls;
}
