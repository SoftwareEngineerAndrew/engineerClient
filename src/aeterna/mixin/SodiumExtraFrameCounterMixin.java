package io.github.aeterna.mixin;
import io.github.aeterna.Aeterna; import java.lang.reflect.*; import net.minecraft.client.Minecraft; import org.spongepowered.asm.mixin.*; import org.spongepowered.asm.mixin.injection.*; import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets = "me.flashyreese.mods.sodiumextra.client.FrameCounter", remap = false)
abstract class SodiumExtraFrameCounterMixin {
   @Unique private static boolean aeterna$initAttempted, aeterna$initSucceeded, aeterna$cachedFpsEnabled = true;
   @Unique private static Object aeterna$cachedExtraSettings;
   @Unique private static Field aeterna$showFpsField, aeterna$showFpsExtendedField;
   @Unique private static int aeterna$pollCountdown;

   @Unique private static boolean aeterna$isSodiumExtraFpsEnabled() {
      if (!aeterna$initAttempted) {
         aeterna$initAttempted = true;
         try {
            Object opts = Class.forName("me.flashyreese.mods.sodiumextra.client.SodiumExtraClientMod").getMethod("options").invoke(null);
            Object extra = opts.getClass().getField("extraSettings").get(opts);
            Class<?> ec = extra.getClass();
            aeterna$cachedExtraSettings = extra;
            aeterna$showFpsField = ec.getField("showFps");
            aeterna$showFpsExtendedField = ec.getField("showFPSExtended");
            aeterna$initSucceeded = true;
            aeterna$cachedFpsEnabled = aeterna$showFpsField.getBoolean(extra) || aeterna$showFpsExtendedField.getBoolean(extra);
            aeterna$pollCountdown = 128;
         } catch (Throwable t) {
            Aeterna.LOG.warn("SodiumExtraFrameCounterMixin reflection init failed; keeping FrameCounter active", t);
            aeterna$initSucceeded = false;
            aeterna$cachedFpsEnabled = true;
         }
         return aeterna$cachedFpsEnabled;
      }
      if (!aeterna$initSucceeded) return true;
      if (--aeterna$pollCountdown <= 0) {
         aeterna$pollCountdown = 128;
         try {
            Object extra = aeterna$cachedExtraSettings;
            aeterna$cachedFpsEnabled = aeterna$showFpsField.getBoolean(extra) || aeterna$showFpsExtendedField.getBoolean(extra);
         } catch (Throwable t) { aeterna$cachedFpsEnabled = true; }
      }
      return aeterna$cachedFpsEnabled;
   }

   @Inject(method = "onFrame", at = @At("HEAD"), cancellable = true, remap = false)
   private void aeterna$skipHiddenFrameCounter(CallbackInfo ci) {
      Minecraft mc = Minecraft.getInstance();
      if (Aeterna.enabled && (mc == null || mc.debugEntries == null || !mc.debugEntries.isOverlayVisible()) && !aeterna$isSodiumExtraFpsEnabled()) ci.cancel();
   }
}
