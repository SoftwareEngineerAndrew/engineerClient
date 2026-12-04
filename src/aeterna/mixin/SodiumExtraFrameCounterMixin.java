package io.github.aeterna.mixin;

import io.github.aeterna.Aeterna;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Skips Sodium Extra's per-frame {@code FrameCounter.onFrame()} allocation and 500 ms percentile
 * stream-sorting when Sodium Extra's own FPS overlay and F3 debug overlay are both hidden.
 */
@Pseudo
@Mixin(targets = "me.flashyreese.mods.sodiumextra.client.FrameCounter", remap = false)
abstract class SodiumExtraFrameCounterMixin {
   @Unique
   private static boolean aeterna$initAttempted;

   @Unique
   private static boolean aeterna$initSucceeded;

   @Unique
   private static Method aeterna$optionsMethod;

   @Unique
   private static Field aeterna$extraSettingsField;

   @Unique
   private static Field aeterna$showFpsField;

   @Unique
   private static Field aeterna$showFpsExtendedField;

   @Unique
   private static boolean aeterna$isSodiumExtraFpsEnabled() {
      if (!aeterna$initAttempted) {
         aeterna$initAttempted = true;
         try {
            Class<?> clientMod = Class.forName("me.flashyreese.mods.sodiumextra.client.SodiumExtraClientMod");
            aeterna$optionsMethod = clientMod.getMethod("options");
            Object opts = aeterna$optionsMethod.invoke(null);
            aeterna$extraSettingsField = opts.getClass().getField("extraSettings");
            Object extra = aeterna$extraSettingsField.get(opts);
            Class<?> extraClass = extra.getClass();
            aeterna$showFpsField = extraClass.getField("showFps");
            aeterna$showFpsExtendedField = extraClass.getField("showFPSExtended");
            aeterna$initSucceeded = true;
         } catch (Throwable t) {
            Aeterna.LOG.warn("SodiumExtraFrameCounterMixin reflection init failed; keeping FrameCounter active", t);
            aeterna$initSucceeded = false;
         }
      }
      if (!aeterna$initSucceeded) {
         return true;
      }
      try {
         Object opts = aeterna$optionsMethod.invoke(null);
         Object extra = aeterna$extraSettingsField.get(opts);
         return aeterna$showFpsField.getBoolean(extra) || aeterna$showFpsExtendedField.getBoolean(extra);
      } catch (Throwable t) {
         return true;
      }
   }

   @Inject(method = "onFrame", at = @At("HEAD"), cancellable = true, remap = false)
   private void aeterna$skipHiddenFrameCounter(CallbackInfo ci) {
      if (!Aeterna.enabled) {
         return;
      }
      Minecraft mc = Minecraft.getInstance();
      if (mc != null && mc.debugEntries != null && mc.debugEntries.isOverlayVisible()) {
         return;
      }
      if (!aeterna$isSodiumExtraFpsEnabled()) {
         ci.cancel();
      }
   }
}
